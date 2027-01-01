package com.ziptv.app


import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ziptv.core.ContentKind
import com.ziptv.core.WatchProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/*
 * The phone as the TV's remote: pick on the phone, it plays in ZIPTV Pro on the Fire TV / Android TV.
 * Both apps on one network, one JSON object per line over TCP. A phone pairs once with a code shown on the TV and
 * keeps a token. Finding TVs: the phone asks over UDP, every open TV app answers with its name and port.
 * The TV streams for itself (same playlist there); only what to play and the buttons cross the network.
 */
private const val FIND_PORT = 8791
private const val REMOTE_PORT = 8792
private const val FIND = "ZIPTV-FIND-1"
private const val MAX_LINE = 256 * 1024
private const val MAX_CLIENTS = 8
private const val CODE_TRIES = 5
private const val PAIR_WAIT_MS = 120_000
private const val LOCKOUT_MS = 60_000L

/** One line, never more than [MAX_LINE] bytes of it (it comes from the network). null = closed. */
private fun InputStream.wireLine(): String? {
    val b = ByteArrayOutputStream()
    while (true) {
        val c = read()
        if (c < 0) return null
        if (c == '\n'.code) return b.toString("UTF-8")
        if (b.size() >= MAX_LINE) throw IOException("line too long")
        b.write(c)
    }
}

private fun secret(bytes: Int) = ByteArray(bytes).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
private fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
private fun readJson(f: File) = runCatching { JSONObject(f.readText()) }.getOrDefault(JSONObject())

/** A random id that stays with this install. */
private fun ownId(dir: File): String = File(dir, "remote_id").let { f ->
    runCatching { f.readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: secret(8).also { id -> runCatching { f.writeText(id) } }
}

// ------------------------------------------------------------------ on the TV

/** The TV's side. [status] is asked on [scope] about once a second while a phone is connected; [command] runs there too and
 *  returns an error to show on the phone (null = done). */
class RemoteHost(dir: File, private val name: String, private val scope: CoroutineScope,
                 private val status: () -> JSONObject, private val command: (JSONObject) -> String?) {
    data class Pairing(val phone: String, val code: String)

    /** A phone is asking to connect: its name and the code to type on it. */
    var pairing by mutableStateOf<Pairing?>(null); private set
    var paired by mutableStateOf(0); private set
    /** Port it listens on, 0 = not running. */
    @Volatile var port = 0; private set

    private val file = File(dir, "remote_phones.json")
    private val phones = readJson(file).also { paired = it.length() } // phone id -> {name, token}
    private val id = ownId(dir)
    private var run: Run? = null
    @Volatile private var lockedUntil = 0L
    private var wrongCodes = 0 // across connections: hanging up after a wrong guess doesn't start a new count
    private val pairLock = Any()
    private var pairingClient: Client? = null

    private class Run { @Volatile var closed = false; @Volatile var tcp: ServerSocket? = null; @Volatile var udp: DatagramSocket? = null
        val clients = CopyOnWriteArrayList<Client>(); val open = AtomicInteger() }

    private class Client(val socket: Socket) {
        @Volatile var ok = false
        private val queue = ArrayBlockingQueue<String>(16)
        fun send(j: JSONObject) { queue.offer(j.toString()) } // a phone that stopped reading misses updates, it never holds up the rest
        fun write() {
            try {
                val o = socket.getOutputStream()
                while (!socket.isClosed) { val l = queue.poll(1, java.util.concurrent.TimeUnit.SECONDS) ?: continue; o.write((l + "\n").toByteArray()); o.flush() }
            } catch (_: Exception) { close() }
        }
        fun close() { runCatching { socket.close() } }
    }

    /** While the app is on screen: a TV app in the background can't put a picture up, so it doesn't answer. */
    fun start() {
        if (run != null) return
        val r = Run(); run = r
        thread(name = "remote-host", isDaemon = true) {
            val tcp = runCatching { ServerSocket(REMOTE_PORT) }.recoverCatching { ServerSocket(0) }.getOrNull() ?: return@thread
            r.tcp = tcp; port = tcp.localPort
            if (r.closed) { runCatching { tcp.close() }; return@thread }
            thread(name = "remote-find", isDaemon = true) { answerFinds(r, tcp.localPort) }
            while (!r.closed) {
                val s = try { tcp.accept() } catch (_: Exception) { break }
                if (r.open.get() >= MAX_CLIENTS) { runCatching { s.close() }; continue }
                r.open.incrementAndGet()
                thread(name = "remote-phone", isDaemon = true) {
                    val c = Client(s)
                    r.clients += c
                    try { serve(c) } catch (_: Exception) { } finally {
                        c.close(); r.clients -= c; r.open.decrementAndGet(); endPairing(c)
                    }
                }
            }
        }
        scope.launch { while (isActive && !r.closed) { push(r); delay(1_000) } }
    }

    fun stop() {
        val r = run ?: return
        run = null; port = 0
        r.closed = true
        thread(isDaemon = true) { runCatching { r.tcp?.close() }; runCatching { r.udp?.close() }; r.clients.forEach { it.close() } }
    }

    fun cancelPairing() { synchronized(pairLock) { pairingClient }?.close() }

    /** Every phone has to type a code again. */
    fun forgetPhones() {
        synchronized(phones) { phones.keys().asSequence().toList().forEach { phones.remove(it) }; runCatching { file.writeText("{}") }; paired = 0 }
        run?.clients?.forEach { it.close() }
    }

    private fun push(r: Run) {
        val on = r.clients.filter { it.ok }
        if (on.isNotEmpty()) { val s = JSONObject().put("now", status()); on.forEach { it.send(s) } }
    }

    private fun answerFinds(r: Run, tcpPort: Int) {
        try {
            DatagramSocket(null).use { u ->
                u.reuseAddress = true
                u.bind(InetSocketAddress(FIND_PORT))
                r.udp = u
                val buf = ByteArray(64)
                val answer = JSONObject().put("id", id).put("name", name).put("port", tcpPort).toString().toByteArray()
                while (!r.closed) {
                    val p = DatagramPacket(buf, buf.size)
                    u.receive(p)
                    if (String(p.data, 0, p.length) == FIND) runCatching { u.send(DatagramPacket(answer, answer.size, p.socketAddress)) }
                }
            }
        } catch (_: Exception) { }
    }

    private fun serve(c: Client) {
        thread(name = "remote-write", isDaemon = true) { c.write() }
        c.socket.tcpNoDelay = true
        c.socket.soTimeout = 10_000
        val input = BufferedInputStream(c.socket.getInputStream())
        val hello = JSONObject(input.wireLine() ?: return)
        val phone = hello.optString("id").take(64).ifEmpty { return }
        val phoneName = hello.optString("name").filterNot { it.isISOControl() }.take(40).ifBlank { "A phone" }
        val known = synchronized(phones) { phones.optJSONObject(phone)?.optString("token") }.orEmpty()
        if (known.isNotEmpty() && same(known, hello.optString("token"))) c.send(JSONObject().put("ok", true))
        else {
            val token = pair(c, input, phoneName) ?: return
            synchronized(phones) {
                phones.put(phone, JSONObject().put("name", phoneName).put("token", token))
                runCatching { file.writeText(phones.toString()) }
                paired = phones.length()
            }
            c.send(JSONObject().put("ok", true).put("token", token))
        }
        c.socket.soTimeout = 0
        c.ok = true
        scope.launch { run?.let(::push) }
        while (true) {
            val j = runCatching { JSONObject(input.wireLine() ?: return) }.getOrElse { if (it is IOException) return else null } ?: continue
            scope.launch {
                runCatching { command(j) }.getOrElse { "The TV couldn't do that" }?.let { c.send(JSONObject().put("err", it)) }
                delay(150); run?.let(::push)
            }
        }
    }

    /** Shows a code on the TV and waits for it. The new token, or null = not paired. */
    private fun pair(c: Client, input: InputStream, phoneName: String): String? {
        val code = "%04d".format(SecureRandom().nextInt(10_000))
        synchronized(pairLock) {
            if (pairingClient != null || System.currentTimeMillis() < lockedUntil) {
                c.socket.getOutputStream().write((JSONObject().put("end", "The TV is busy pairing. Try again in a minute.").toString() + "\n").toByteArray())
                return null
            }
            pairingClient = c
            pairing = Pairing(phoneName, code)
        }
        c.socket.soTimeout = PAIR_WAIT_MS
        c.send(JSONObject().put("need", "code"))
        repeat(CODE_TRIES) {
            val typed = JSONObject(input.wireLine() ?: return null).optString("code")
            if (same(code, typed)) { synchronized(pairLock) { wrongCodes = 0 }; endPairing(c); return secret(24) }
            val locked = synchronized(pairLock) {
                (++wrongCodes >= CODE_TRIES).also { if (it) { wrongCodes = 0; lockedUntil = System.currentTimeMillis() + LOCKOUT_MS } } // guessing: 5 tries a minute at 1 in 10,000
            }
            if (locked) return null
            c.send(JSONObject().put("need", "code").put("wrong", true))
        }
        return null
    }

    private fun endPairing(c: Client) = synchronized(pairLock) { if (pairingClient === c) { pairingClient = null; pairing = null } }
}

/** The phone's side: finds TVs, keeps one connected, sends it what to play and which button was pressed. */
class RemoteControl(private val dir: File, private val name: String, private val scope: CoroutineScope,
                    private val onNow: (RemoteNow) -> Unit = {}, private val onMessage: (String) -> Unit = {}) {
    enum class State { Off, Connecting, Code, On }

    var open by mutableStateOf(false)
    var state by mutableStateOf(State.Off); private set
    var tv by mutableStateOf<FoundTv?>(null); private set
    var wrongCode by mutableStateOf(false); private set
    var now by mutableStateOf<RemoteNow?>(null); private set
    var tvs by mutableStateOf<List<FoundTv>>(emptyList()); private set
    var searching by mutableStateOf(false); private set
    val on get() = state == State.On

    private val file = File(dir, "remote_tvs.json")
    private val tokens = readJson(file) // tv id -> token
    private var job: Job? = null
    @Volatile private var socket: Socket? = null
    private var out: Channel<String>? = null

    fun discover() {
        if (searching) return
        searching = true
        tvs = emptyList()
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { find { t -> scope.launch { if (tvs.none { it.id == t.id }) tvs = tvs + t } } } }
            searching = false
        }
    }

    private fun find(found: (FoundTv) -> Unit) = DatagramSocket().use { s ->
        s.broadcast = true
        s.soTimeout = 250
        val ask = FIND.toByteArray()
        fun to(a: InetAddress) { runCatching { s.send(DatagramPacket(ask, ask.size, a, FIND_PORT)) } }
        val mine = NetworkInterface.getNetworkInterfaces().toList().filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }.flatMap { it.interfaceAddresses }
        fun listen(ms: Long) {
            val until = System.currentTimeMillis() + ms
            val buf = ByteArray(1024)
            while (System.currentTimeMillis() < until) {
                val p = DatagramPacket(buf, buf.size)
                try { s.receive(p) } catch (_: java.net.SocketTimeoutException) { continue }
                runCatching {
                    val j = JSONObject(String(p.data, 0, p.length))
                    found(FoundTv(j.getString("id"), j.getString("name").take(60), p.address.hostAddress!!, j.getInt("port")))
                }
            }
        }
        to(InetAddress.getByName("255.255.255.255"))
        mine.mapNotNull { it.broadcast }.forEach(::to)
        listen(800)
        // Many routers and dozing Wi-Fi chips drop broadcasts: ask every address of the home network by itself too.
        for (a in mine.map { it.address }.filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }) {
            val b = a.address
            for (n in 1..254) to(InetAddress.getByAddress(byteArrayOf(b[0], b[1], b[2], n.toByte())))
        }
        listen(2_500)
    }

    fun connect(t: FoundTv) {
        drop()
        tv = t; state = State.Connecting; wrongCode = false
        job = scope.launch {
            var tries = 0
            var wasOn = false
            while (isActive) {
                val end = session(t) { wasOn = true; tries = 0 }
                ensureActive() // disconnected by hand: nothing to say
                if (end == null && wasOn && tries++ < 10) { state = State.Connecting; delay(2_000); continue } // TV restarted, Wi-Fi blinked, phone slept
                onMessage(end ?: if (wasOn) "${t.name} disconnected" else "Couldn't connect to ${t.name}")
                break
            }
            state = State.Off; tv = null; now = null
        }
    }

    fun disconnect() { drop(); state = State.Off; tv = null; now = null }

    private fun drop() {
        job?.cancel(); job = null
        val s = socket; socket = null
        if (s != null) thread(isDaemon = true) { runCatching { s.close() } } // also ends the blocking read
    }

    fun enterCode(code: String) { wrongCode = false; out?.trySend(JSONObject().put("code", code).toString()) }

    /** At once here too, so quick presses add up instead of all starting from the TV's last answer. */
    fun volume(v: Int) { val to = v.coerceIn(0, 100); send("vol", "v" to to); now = now?.copy(volume = to, muted = false) }

    fun send(c: String, vararg args: Pair<String, Any?>) {
        if (on) out?.trySend(JSONObject().put("c", c).apply { args.forEach { (k, v) -> putOpt(k, v) } }.toString())
    }

    /** One connection, until it ends. null = it dropped (worth trying again), else why it's over. */
    private suspend fun session(t: FoundTv, onUp: () -> Unit): String? = try {
        coroutineScope {
            val s = Socket()
            val q = Channel<String>(Channel.UNLIMITED)
            socket = s; out = q
            try {
                withContext(Dispatchers.IO) { s.connect(InetSocketAddress(t.host, t.port), 4_000) }
                s.tcpNoDelay = true
                s.soTimeout = 10_000 // the TV sends its state every second
                launch(Dispatchers.IO) { val o = s.getOutputStream(); for (l in q) { o.write((l + "\n").toByteArray()); o.flush() } }
                q.trySend(JSONObject().put("id", ownId(dir)).put("name", name).put("token", tokens.optString(t.id)).toString())
                val input = BufferedInputStream(s.getInputStream())
                var end: String? = null
                while (true) {
                    val j = JSONObject(withContext(Dispatchers.IO) { input.wireLine() } ?: break)
                    if (j.has("end")) { end = j.getString("end"); break }
                    if (j.has("need")) { s.soTimeout = PAIR_WAIT_MS + 5_000; wrongCode = j.optBoolean("wrong"); state = State.Code }
                    if (j.optBoolean("ok")) {
                        s.soTimeout = 10_000
                        j.optString("token").takeIf { it.isNotEmpty() }?.let { tokens.put(t.id, it); runCatching { file.writeText(tokens.toString()) } }
                        state = State.On; onUp()
                    }
                    j.optString("err").takeIf { it.isNotEmpty() }?.let(onMessage)
                    j.optJSONObject("now")?.let { n -> now = n.toNow().also(onNow) }
                }
                end
            } finally {
                q.close(); runCatching { s.close() }
            }
        }
    } catch (_: IOException) { null } catch (_: org.json.JSONException) { null }
}
