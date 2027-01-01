package com.ziptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.ziptv.app.LinkMemory.Companion.toJson
import com.ziptv.app.LinkMemory.Companion.toLink
import com.ziptv.sources.SourceLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** A movie or episode kept on the phone. [login] = the playlist its ids belong to, [folder] = its own folder under the downloads one. */
data class Download(
    val item: Playable, val login: String, val folder: String, val state: State, val bytes: Long = 0, val fraction: Float = 0f,
    val note: String? = null, val file: String? = null, val subtitle: String? = null,
    /** What it was being fetched from: carried on from there after a stop. */
    val link: SourceLink? = null,
    /** Smart downloads: seen to the end, and the key of the episode fetched in its place ("" = there is none). */
    val watched: Boolean = false, val next: String? = null,
) {
    enum class State { Queued, Running, Done, Failed }
}

/**
 * Downloads (phones): one at a time, in the app's private folder, so nothing else on the phone can open or see them.
 * They come through the LAN server like playback does ([AppModel.proxied]): it sends the headers a host wants and picks a
 * dropped file up at the byte it stopped. HLS links are saved as their segments plus a playlist that names the copies.
 */
class Downloads(private val model: AppModel, private val dir: File?) {
    val supported get() = dir != null
    /** Room left on the phone. */
    fun free() = dir?.parentFile?.usableSpace ?: 0L
    var list by mutableStateOf<List<Download>>(emptyList()); private set
    private val index = dir?.let { File(it, "downloads.json") }
    private val mobileFile = dir?.let { File(it, "mobile_data") }
    var onMobileData by mutableStateOf(mobileFile?.exists() == true); private set
    private val smartOff = dir?.let { File(it, "smart_off") }
    /** Finishing a downloaded episode fetches the next one; the seen one goes once that's here. */
    var smart by mutableStateOf(smartOff?.exists() != true); private set
    private val qualityFile = dir?.let { File(it, "quality") }
    /** Settings > Download quality: the tallest picture a download picks (1080 / 720 / 480). Lower = smaller files. */
    var maxHeight by mutableStateOf(qualityFile?.takeIf { it.exists() }?.let { runCatching { it.readText().trim().toInt() }.getOrNull() } ?: 1080); private set
    fun setQuality(h: Int) { maxHeight = h; runCatching { qualityFile?.writeText(h.toString()) } } // applies to downloads that start next
    private var job: Job? = null
    private var running: Job? = null

    init {
        runCatching {
            val a = JSONArray(index!!.readText())
            list = (0 until a.length()).mapNotNull { i -> runCatching { a.getJSONObject(i).toDownload() }.getOrNull() }
        }
    }

    private fun JSONObject.toDownload(): Download? {
        fun s(k: String) = optString(k).ifEmpty { null }
        val state = Download.State.valueOf(getString("state")).let { if (it == Download.State.Running) Download.State.Queued else it }
        return Download(getJSONObject("item").toPlayable() ?: return null, getString("login"), getString("folder"), state, optLong("bytes"),
            optDouble("fraction", 0.0).toFloat(), s("note").takeIf { state == Download.State.Failed }, s("file"), s("subtitle"),
            optJSONObject("link")?.let { runCatching { it.toLink() }.getOrNull() }, optBoolean("watched"), if (has("next")) getString("next") else null)
    }

    private fun save() {
        val text = JSONArray(list.map { d ->
            JSONObject().put("item", d.item.toJson()).put("login", d.login).put("folder", d.folder).put("state", d.state.name).put("bytes", d.bytes)
                .put("fraction", d.fraction.toDouble()).putOpt("note", d.note).putOpt("file", d.file).putOpt("subtitle", d.subtitle).putOpt("link", d.link?.toJson())
                .put("watched", d.watched).putOpt("next", d.next)
        }).toString()
        val f = index ?: return
        runCatching { f.parentFile?.mkdirs(); val t = File(f.path + ".tmp"); t.writeText(text); t.renameTo(f) }
    }

    private fun update(folder: String, persist: Boolean = false, change: (Download) -> Download) {
        list = list.map { if (it.folder == folder) change(it) else it }
        if (persist) save()
    }

    private fun mine(d: Download) = d.login == model.active?.id || Extras.isExt(d.item.streamId)
    fun of(key: String?): Download? = list.firstOrNull { it.item.progressKey == key && mine(it) }

    /** [item]'s download, also when it was saved from another copy of the title (another playlist, the built-in catalog, "Dune 4K"). */
    fun find(item: Playable): Download? = of(item.progressKey) ?: item.source?.let { q -> list.filter { it.item.kind == item.kind && sameTitle(q, it.item.source) }.let { l -> l.firstOrNull { it.state == Download.State.Done } ?: l.firstOrNull() } }

    /** [item] from this phone when it's downloaded, wherever in the app it was started. */
    fun local(item: Playable): Playable = if (item.file != null) item else find(item)?.let { playable(it, item) } ?: item

    private fun playable(d: Download, item: Playable = d.item): Playable? {
        val f = d.file?.takeIf { d.state == Download.State.Done }?.let { File(File(dir, d.folder), it) }?.takeIf { it.exists() } ?: return null
        fun uri(x: File) = "file://" + x.toURI().rawPath // three slashes, which VLC needs; Path.toUri isn't on Android 7
        return item.copy(file = uri(f), fileSubtitle = d.subtitle?.let { uri(File(File(dir, d.folder), it)) })
    }

    fun play(d: Download) {
        val p = playable(d) ?: return
        // Another playlist's title: its ids mean something else in this one, so it plays without touching Continue watching.
        model.play(if (mine(d)) p else p.copy(kind = PlayKind.Recording, url = p.file!!, source = null, seriesId = null), full = true)
    }

    fun add(item: Playable) {
        if (!supported || item.progressKey == null || find(item) != null) return
        list = list + Download(item, model.active?.id.orEmpty(), java.util.UUID.randomUUID().toString(), Download.State.Queued)
        save(); start()
    }

    fun retry(d: Download) { update(d.folder, true) { it.copy(state = Download.State.Queued, note = null) }; start() }

    fun remove(d: Download) {
        val was = list.firstOrNull { it.folder == d.folder } ?: return
        if (model.nowPlaying?.file?.contains(d.folder) == true) model.stop()
        list = list.filterNot { it.folder == d.folder }
        save()
        val stopping = running.takeIf { was.state == Download.State.Running }
        stopping?.cancel()
        model.scope.launch(Dispatchers.IO) { stopping?.join(); File(dir!!, d.folder).deleteRecursively() }
    }

    /** Settings > Downloads: clear every download, or only episodes seen to the end (smart downloads marks those). */
    fun removeAll(watchedOnly: Boolean) = list.filter { !watchedOnly || it.watched }.forEach(::remove)

    fun toggleMobileData() {
        onMobileData = !onMobileData
        runCatching { if (onMobileData) mobileFile?.writeText("1") else mobileFile?.delete() }
    }

    fun toggleSmart() {
        smart = !smart
        runCatching { if (smart) smartOff?.delete() else smartOff?.writeText("1") }
        start()
    }

    /** [item] was seen to the end. */
    fun watched(item: Playable) {
        val d = list.firstOrNull { item.file?.contains(it.folder) == true } ?: of(item.progressKey) ?: return
        if (!smart || item.kind != PlayKind.Episode || d.watched || d.state != Download.State.Done) return
        update(d.folder, true) { it.copy(watched = true) }
        start()
    }

    private fun needsNext(d: Download) = smart && d.watched && d.next == null && d.state == Download.State.Done && mine(d)

    /** Queues the first episode after [d] that isn't on the phone. False = couldn't look it up. */
    private suspend fun fetchNext(d: Download): Boolean {
        val have = list.filter(::mine).mapNotNull { it.item.progressKey }.toSet()
        val n = withContext(Dispatchers.IO) { runCatching { model.episodeAfter(d.item, have) } }.getOrElse { return false }
        if (list.none { it.folder == d.folder }) return true // removed meanwhile
        update(d.folder, true) { it.copy(next = n?.progressKey.orEmpty()) }
        n?.let(::add)
        return true
    }

    /** Seen episodes whose replacement is here. One still on screen stays until the next look. */
    private fun tidy() = replaced(list).filter { model.nowPlaying?.file?.contains(it.folder) != true }.forEach(::remove)

    /** Another playlist's titles wait until it's open: their ids mean something else in this one. */
    private fun waiting(d: Download) = d.state == Download.State.Queued && mine(d)

    /** Works through the queue. Also called at launch: what the last run left unfinished carries on. */
    fun start() {
        if (!supported || job?.isActive == true) return
        if (smart) tidy()
        if (list.none { waiting(it) || needsNext(it) }) return
        job = model.scope.launch {
            try {
                val gaveUp = mutableSetOf<String>() // no answer: tried again at the next launch
                while (isActive) {
                    if (smart) tidy()
                    val seen = list.firstOrNull { needsNext(it) && it.folder !in gaveUp }
                    if (seen != null && model.platform.metered() != null) { if (!fetchNext(seen)) gaveUp += seen.folder; continue }
                    val d = list.firstOrNull(::waiting) ?: if (seen != null) { delay(15_000); continue } else break
                    model.platform.downloading(d.item.title, d.fraction)
                    val wait = blocked(d.link?.isProvider ?: true)
                    if (wait != null) { if (d.note != wait) update(d.folder) { it.copy(note = wait) }; delay(5_000); continue }
                    update(d.folder, true) { it.copy(state = Download.State.Running, note = null) }
                    val one = launch { run(list.firstOrNull { it.folder == d.folder } ?: return@launch) }
                    running = one
                    one.join()
                }
            } finally { model.platform.downloading(null, 0f) }
        }
    }

    /** Why nothing may be fetched right now, null = go ahead. */
    private suspend fun blocked(fromProvider: Boolean): String? = when {
        model.platform.metered() == null -> "Waiting for a connection"
        !onMobileData && model.platform.metered() == true -> "Waiting for Wi-Fi"
        fromProvider && model.nowPlaying?.let { it.file == null && it.kind != PlayKind.Recording } == true && model.isSingleConnectionPlan() -> "Waiting: your plan allows one stream at a time"
        else -> null
    }

    private class Paused : IOException()
    private class NoRoom : IOException("Not enough space on this phone")

    private suspend fun run(d: Download) {
        val folder = File(dir!!, d.folder).apply { mkdirs() }
        try {
            // Where the last attempt stopped first; its link may have expired since, then a fresh search starts it over.
            if (d.link != null && fetch(d.folder, folder, d.link)) return
            for (l in choose(model.lineupFor(d.item, 60_000), maxHeight).filter { it.url != d.link?.url }.take(6)) {
                folder.listFiles()?.forEach { it.deleteRecursively() }
                if (fetch(d.folder, folder, l)) return
            }
            update(d.folder, true) { it.copy(state = Download.State.Failed, note = "No source could be downloaded", link = null, bytes = 0, fraction = 0f) }
        } catch (e: CancellationException) { throw e } catch (_: Paused) {
            update(d.folder, true) { it.copy(state = Download.State.Queued) }
        } catch (e: NoRoom) {
            update(d.folder, true) { it.copy(state = Download.State.Failed, note = e.message) }
        } catch (e: Exception) {
            DebugLog.add("Download ${d.item.title}: $e")
            update(d.folder, true) { it.copy(state = Download.State.Failed, note = "Download failed") }
        }
    }

    /** True = saved whole. False = this link doesn't work, try another. */
    private suspend fun fetch(id: String, folder: File, l: SourceLink): Boolean {
        update(id, true) { it.copy(link = l) }
        val title = list.firstOrNull { it.folder == id }?.item?.title.orEmpty()
        val shown = AtomicLong()
        fun progress(bytes: Long, fraction: Float) {
            val t = System.currentTimeMillis(); val last = shown.get()
            if (t - last < 700 || !shown.compareAndSet(last, t)) return
            model.scope.launch { update(id) { it.copy(bytes = bytes, fraction = fraction) }; model.platform.downloading(title, fraction) }
        }
        val name = try {
            coroutineScope {
                // Wi-Fi lost, or something started playing on a one-stream plan: stop here, carry on later.
                val guard = launch { while (true) { delay(3_000); if (blocked(l.isProvider) != null) throw Paused() } }
                val got = withContext(Dispatchers.IO) { save(folder, model.proxied(l), ::progress) }
                guard.cancel()
                got
            }
        } catch (e: CancellationException) { throw e } catch (e: Paused) { throw e } catch (e: NoRoom) { throw e } catch (e: Exception) {
            delay(2_000) // Wi-Fi just dropped? Then it's not the link's fault: keep what we have.
            if (blocked(l.isProvider) != null) throw Paused()
            DebugLog.add("Download $title from ${l.source}: ${e.message}")
            return false
        }
        // An anime SUB link's own subtitles come along; without them it's no use offline.
        val sub = model.chosenSubtitle(l)?.let { url -> withContext(Dispatchers.IO) { runCatching { File(folder, "sub.vtt").writeBytes(get(url)); "sub.vtt" }.getOrNull() } }
        val size = withContext(Dispatchers.IO) { folder.walkTopDown().filter { it.isFile }.sumOf { it.length() } }
        update(id, true) { it.copy(state = Download.State.Done, file = name, subtitle = sub, bytes = size, fraction = 1f, note = null, link = null) }
        model.error = "Downloaded $title"
        return true
    }

    private fun room(need: Long) { if (dir!!.usableSpace < need + KEEP_FREE) throw NoRoom() }

    private fun get(url: String): ByteArray = open(url).let { c -> try { if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}"); c.inputStream.use { it.readBytes() } } finally { c.disconnect() } }

    private fun open(url: String, from: Long = 0) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000; readTimeout = 45_000
        if (from > 0) setRequestProperty("Range", "bytes=$from-")
    }

    /** Saves [url] into [folder]; the name of the file to play. */
    private suspend fun save(folder: File, url: String, progress: (Long, Float) -> Unit): String {
        val file = File(folder, "video")
        var c = open(url, file.length())
        try {
            if (c.responseCode == 416) { c.disconnect(); file.delete(); c = open(url) } // nothing after what we have: not the same file
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            if (c.contentType.orEmpty().contains("mpegurl", ignoreCase = true)) {
                file.delete()
                return Hls(folder, URL(url), ::get, ::room, progress, maxHeight).save(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
            }
            val from = if (c.responseCode == 206) file.length() else 0L
            val left = c.contentLengthLong
            val total = if (left > 0) from + left else -1L
            if (total in 0 until MIN_VIDEO) throw IOException("only $total bytes: not a video")
            room(left.coerceAtLeast(0))
            var done = from
            c.inputStream.use { i ->
                FileOutputStream(file, from > 0).use { o ->
                    val buf = ByteArray(128 * 1024)
                    var checked = done
                    while (true) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        val n = i.read(buf); if (n < 0) break
                        o.write(buf, 0, n); done += n
                        if (done - checked > 64L * 1024 * 1024) { checked = done; room(0) }
                        progress(done, if (total > 0) done.toFloat() / total else 0f)
                    }
                }
            }
            if (total in 0 until Long.MAX_VALUE && done < total) throw IOException("stopped at $done of $total")
            if (done < MIN_VIDEO) throw IOException("only $done bytes: not a video")
            return file.name
        } finally { c.disconnect() }
    }

    internal companion object {
        private const val KEEP_FREE = 300L * 1024 * 1024
        private const val MIN_VIDEO = 1024L * 1024

        private fun plain(title: String) = title.replace(Regex("""\(\d{4}\)|\b(4k|uhd|fhd|hd|2160p|1080p|720p)\b""", RegexOption.IGNORE_CASE), " ").lowercase().filter { it.isLetterOrDigit() }

        /** One film or one episode, by IMDb id, else by name and year (a show's year may be missing, a film's may not: remakes). */
        fun sameTitle(a: SourceQuery, b: SourceQuery?): Boolean {
            if (b == null || a.series != b.series || a.season != b.season || a.episode != b.episode) return false
            if (a.imdb != null && b.imdb != null) return a.imdb == b.imdb
            val (x, y) = a.year?.take(4)?.toIntOrNull() to b.year?.take(4)?.toIntOrNull()
            return plain(a.title).let { it.isNotEmpty() && it == plain(b.title) } && (x == y && x != null || a.series && (x == null || y == null))
        }

        /** What [d] is listed under: its show, or itself for a movie. */
        fun groupOf(d: Download) = if (d.item.kind == PlayKind.Episode) "show:" + plain(showOf(d)) else d.folder
        fun showOf(d: Download) = d.item.source?.title ?: d.item.title.substringBeforeLast(" · ")

        fun replaced(all: List<Download>) = all.filter { d ->
            d.watched && !d.next.isNullOrEmpty() && all.any { it.login == d.login && it.item.progressKey == d.next && it.state == Download.State.Done }
        }

        /** A phone screen gains nothing from 4K, which is 4-10 times the size: the best up to [max]p (Settings, 1080 by
         *  default), then the smallest of the rest. */
        fun choose(ranked: List<SourceLink>, max: Int = 1080): List<SourceLink> =
            ranked.filter { it.probeState >= 0 }.let { ok -> ok.filter { it.height <= max } + ok.filter { it.height > max }.sortedBy { it.height } }
    }
}

/** An HLS stream saved as files: the best variant up to [max]p, its audio playlists, every segment (decrypted), and playlists that name them. */
internal class Hls(private val folder: File, private val base: URL, private val get: (String) -> ByteArray,
                   private val room: (Long) -> Unit = {}, private val progress: (Long, Float) -> Unit = { _, _ -> }, private val max: Int = 1080) {
    private val done = AtomicInteger(); private val total = AtomicInteger(); private val bytes = AtomicLong()

    suspend fun save(text: String): String {
        if ("#EXT-X-STREAM-INF" !in text) { media(text, base, "v", "index.m3u8"); return "index.m3u8" }
        val lines = text.lines().map { it.trim() }
        val variants = lines.indices.filter { lines[it].startsWith("#EXT-X-STREAM-INF") }
            .mapNotNull { i -> lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") }?.let { lines[i] to it } }
        fun height(inf: String) = Regex("""RESOLUTION=\d+x(\d+)""").find(inf)?.groupValues?.get(1)?.toInt() ?: 0
        fun rate(inf: String) = Regex("""[:,]BANDWIDTH=(\d+)""").find(inf)?.groupValues?.get(1)?.toLong() ?: 0
        val fit = variants.filter { height(it.first) <= max }
        // Nothing that small: the smallest there is.
        val (inf, uri) = (if (fit.isNotEmpty()) fit.maxWithOrNull(compareBy({ height(it.first) }, { rate(it.first) }))
            else variants.minWithOrNull(compareBy({ height(it.first) }, { rate(it.first) }))) ?: throw IOException("empty playlist")
        val group = attr(inf, "AUDIO")
        val audio = lines.filter { it.startsWith("#EXT-X-MEDIA") && "TYPE=AUDIO" in it && group != null && attr(it, "GROUP-ID") == group }
        val out = StringBuilder("#EXTM3U\n")
        audio.forEachIndexed { i, l ->
            val u = attr(l, "URI")
            if (u == null) out.append(l).append('\n')
            else { val at = URL(base, u); media(get(at.toString()).toString(Charsets.UTF_8), at, "a$i", "a$i.m3u8"); out.append(l.replace("URI=\"$u\"", "URI=\"a$i.m3u8\"")).append('\n') }
        }
        val at = URL(base, uri)
        media(get(at.toString()).toString(Charsets.UTF_8), at, "v", "v.m3u8")
        out.append(inf.replace(Regex(""",(SUBTITLES|CLOSED-CAPTIONS)=("[^"]*"|NONE)"""), "")).append("\nv.m3u8\n")
        File(folder, "index.m3u8").writeText(out.toString())
        return "index.m3u8"
    }

    private fun attr(line: String, name: String) = Regex("""[:,]$name="([^"]*)"""").find(line)?.groupValues?.get(1)

    private class Key(val bytes: ByteArray, val iv: ByteArray?)

    private suspend fun media(text: String, at: URL, prefix: String, name: String) {
        if ("#EXT-X-ENDLIST" !in text) throw IOException("a live stream")
        if ("#EXT-X-BYTERANGE" in text && "METHOD=AES" in text) throw IOException("encrypted byte ranges")
        val ext = if ("#EXT-X-MAP" in text) "m4s" else "ts"
        val out = StringBuilder()
        val files = LinkedHashMap<String, String>() // address -> file: byte ranges name the same one again and again
        val jobs = mutableListOf<Triple<String, String, Pair<Key, Long>?>>()
        val keys = HashMap<String, ByteArray>()
        var key: Key? = null
        var seq = Regex("""#EXT-X-MEDIA-SEQUENCE:(\d+)""").find(text)?.groupValues?.get(1)?.toLong() ?: 0L
        fun local(u: String, k: Key?) = URL(at, u).toString().let { abs -> files.getOrPut(abs) { "$prefix${files.size}.$ext".also { jobs += Triple(abs, it, k?.let { x -> x to seq }) } } }
        for (l in text.lines().map { it.trim() }.filter { it.isNotEmpty() }) when {
            l.startsWith("#EXT-X-KEY") -> key = when (Regex("""METHOD=([A-Z0-9-]+)""").find(l)?.groupValues?.get(1)) {
                "NONE" -> null
                "AES-128" -> {
                    val u = URL(at, attr(l, "URI") ?: throw IOException("no key")).toString()
                    Key(keys.getOrPut(u) { get(u).also { if (it.size != 16) throw IOException("bad key") } },
                        Regex("""IV=0[xX]([0-9a-fA-F]+)""").find(l)?.groupValues?.get(1)?.padStart(32, '0')?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray())
                }
                else -> throw IOException("protected stream")
            }
            l.startsWith("#EXT-X-MAP") -> { val u = attr(l, "URI") ?: throw IOException("no init segment"); out.append(l.replace("URI=\"$u\"", "URI=\"${local(u, key)}\"")).append('\n') }
            l.startsWith("#") -> out.append(l).append('\n')
            else -> { out.append(local(l, key)).append('\n'); seq++ }
        }
        if (seq == 0L || jobs.isEmpty()) throw IOException("no segments")
        total.addAndGet(jobs.size)
        val limit = Semaphore(4)
        coroutineScope {
            jobs.map { (url, file, k) -> async(Dispatchers.IO) { limit.withPermit { ensureActive(); segment(url, File(folder, file), k) } } }.awaitAll()
        }
        File(folder, name).writeText(out.toString())
    }

    private fun segment(url: String, f: File, key: Pair<Key, Long>?) {
        if (!f.exists()) { // there already: an earlier attempt got it
            var data: ByteArray? = null
            for (i in 0..2) { data = try { get(url).takeIf { it.isNotEmpty() } } catch (e: IOException) { if (i == 2) throw e; null }; if (data != null) break; Thread.sleep(700L * (i + 1)) }
            var b = data ?: throw IOException("an empty segment")
            if (key != null) {
                val iv = key.first.iv ?: ByteArray(16).also { for (n in 0..7) it[15 - n] = (key.second ushr (8 * n)).toByte() }
                b = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding").run {
                    init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key.first.bytes, "AES"), javax.crypto.spec.IvParameterSpec(iv)); doFinal(b)
                }
            }
            room(b.size.toLong())
            val part = File(f.path + ".part"); part.writeBytes(b)
            if (!part.renameTo(f)) throw IOException("couldn't save a segment")
        }
        progress(bytes.addAndGet(f.length()), done.incrementAndGet().toFloat() / total.get())
    }
}

internal fun gb(bytes: Long) = if (bytes >= 1L shl 30) "%.1f GB".format(bytes / (1L shl 30).toDouble()) else "${bytes shr 20} MB"

/** Details and episode rows: download, then its progress, then done. Tapping a started one offers to remove it. */
@Composable
internal fun DownloadButton(model: AppModel, key: String, item: () -> Playable) {
    val dl = model.downloads
    if (!dl.supported) return
    val made = remember(key) { item() }
    val d = dl.list.let { dl.find(made) }
    var asking by remember { mutableStateOf<Download?>(null) }
    when (d?.state) {
        null -> IconAction(Icons.Rounded.Download, "Download", Z.textMuted) { dl.add(item()) }
        Download.State.Done -> IconAction(Icons.Rounded.DownloadDone, "Downloaded", Z.focus) { asking = d }
        Download.State.Failed -> IconAction(Icons.Rounded.ErrorOutline, "Download failed, try again", Z.live) { dl.retry(d) }
        else -> Box(Modifier.clip(RoundedCornerShape(50)).clickable(onClickLabel = "Cancel download") { asking = d }.size(44.dp), contentAlignment = Alignment.Center) {
            if (d.fraction > 0f) CircularProgressIndicator({ d.fraction }, Modifier.size(24.dp), color = Z.focus, trackColor = Z.surfaceHigh, strokeWidth = 3.dp)
            else CircularProgressIndicator(Modifier.size(24.dp), color = Z.focus, trackColor = Z.surfaceHigh, strokeWidth = 3.dp)
        }
    }
    asking?.let { RemoveDownload(model, it) { asking = null } }
}

/** One line on where a download stands (Home row, Settings). */
internal fun status(d: Download) = when (d.state) {
    Download.State.Done -> gb(d.bytes) + if (d.watched) " · watched" else ""
    Download.State.Failed -> "${d.note ?: "Failed"}. Tap to try again"
    Download.State.Queued -> d.note ?: "Queued"
    Download.State.Running -> if (d.fraction > 0f) "${(d.fraction * 100).toInt()}% · ${gb(d.bytes)}" else "Finding a source…"
}

/** One line for a show's downloads. */
internal fun showLine(all: List<Download>): String {
    val failed = all.count { it.state == Download.State.Failed }
    val left = all.count { it.state != Download.State.Done } - failed
    return "${all.size} episode${if (all.size == 1) "" else "s"} · " + when {
        failed > 0 -> "$failed failed"
        left > 0 -> all.firstNotNullOfOrNull { it.note } ?: "$left to download"
        else -> gb(all.sumOf { it.bytes })
    }
}

@Composable
internal fun RemoveDownload(model: AppModel, d: Download, onDismiss: () -> Unit) {
    val done = d.state == Download.State.Done
    androidx.compose.material3.AlertDialog(onDismissRequest = onDismiss, containerColor = Z.surfaceHigh,
        title = { Text(if (done) "Remove download?" else "Cancel download?", style = MaterialTheme.typography.titleLarge) },
        text = { Text(d.item.title, color = Z.textMuted) },
        confirmButton = { TextButton({ model.downloads.remove(d); onDismiss() }) { Text(if (done) "Remove" else "Cancel download", color = Z.live) } },
        dismissButton = { TextButton(onDismiss) { Text("Keep", color = Z.text) } })
}

/** Home: what's on the phone, newest first. */
@Composable
internal fun DownloadsRow(model: AppModel) {
    val dl = model.downloads
    if (dl.list.isEmpty()) return
    var asking by remember { mutableStateOf<Download?>(null) }
    val used = dl.list.sumOf { it.bytes }
    Column {
        RowTitle(if (used > 0) "Downloads · ${gb(used)}" else "Downloads")
        ScrollRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(dl.list.asReversed().groupBy(Downloads::groupOf).entries.toList(), key = { it.key }) { (key, all) ->
                val d = all.first()
                if (d.item.kind == PlayKind.Episode) Box(Modifier.animateItem().width(200.dp)) { // a show is one card; its episodes are in Settings > Downloads
                    ArtCard(ratio = 16f / 9f, onClick = { model.openDownloads(key) }, art = {
                        AsyncImage(d.item.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }) {
                        Text(Downloads.showOf(d), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(showLine(all), color = Z.textMuted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else Box(Modifier.animateItem().width(200.dp)) {
                    ArtCard(ratio = 16f / 9f, enabled = d.state == Download.State.Done || d.state == Download.State.Failed,
                        onClick = { if (d.state == Download.State.Done) dl.play(d) else dl.retry(d) }, art = {
                            AsyncImage(d.item.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = if (d.state == Download.State.Done) 1f else 0.45f)
                            if (d.state == Download.State.Done) Box(Modifier.size(40.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.PlayArrow, null, tint = Color.White)
                            } else Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Z.bg.copy(alpha = 0.6f))) {
                                Box(Modifier.fillMaxWidth(d.fraction.coerceIn(0f, 1f)).fillMaxHeight().background(Z.accentGradient))
                            }
                    }) {
                        Text(d.item.title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(status(d), color = if (d.state == Download.State.Failed) Z.live else Z.textMuted, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Box(Modifier.align(Alignment.TopEnd).size(48.dp).clip(RoundedCornerShape(50)).clickable { asking = d }, contentAlignment = Alignment.Center) {
                        Icon(if (d.state == Download.State.Done) Icons.Rounded.Delete else Icons.Rounded.Close, if (d.state == Download.State.Done) "Remove ${d.item.title}" else "Cancel ${d.item.title}",
                            tint = Color.White, modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.65f)).padding(6.dp).size(18.dp))
                    }
                }
            }
        }
    }
    asking?.let { RemoveDownload(model, it) { asking = null } }
}
