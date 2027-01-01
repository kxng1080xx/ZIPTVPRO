@file:OptIn(ExperimentalWasmJsInterop::class)

package com.ziptv.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.js.Promise
import kotlin.random.Random

// RemoteJvm.kt on the TV. A page can't listen on the network: the background service (service.js, "phones") does, pairs the
// phones, and hands over what they ask for.

private fun jsRemote(body: String): Promise<JsString> = js("ZiptvHost.remote(body)")

class RemoteHost(dir: File, private val name: String, private val scope: CoroutineScope,
                 private val status: () -> JSONObject, private val command: (JSONObject) -> String?) {
    data class Pairing(val phone: String, val code: String)

    var pairing by mutableStateOf<Pairing?>(null); private set
    var paired by mutableStateOf(0); private set
    var port = 0; private set

    private val file = File(dir, "remote_phones.json")
    private var phones = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject()).also { paired = it.length() } // phone id -> {name, token}
    private val id = File(dir, "remote_id").let { f ->
        runCatching { f.readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: Random.nextLong().toULong().toString(16).also { id -> runCatching { f.writeText(id) } }
    }
    private var job: Job? = null

    /** While the app is on screen. Each round tells the service what's on and gets what phones asked for since. */
    fun start() {
        if (job != null) return
        job = scope.launch {
            var errs = JSONArray()
            while (isActive) {
                val ask = JSONObject().put("id", id).put("name", name).put("phones", phones).put("now", status()).put("errs", errs).toString()
                val a = runCatching { JSONObject(jsRemote(ask).await<JsString>().toString()) }.getOrNull()
                if (!isActive) break
                if (a == null) { pairing = null; port = 0; delay(5_000); continue }
                errs = JSONArray()
                port = a.optInt("port")
                pairing = a.optJSONObject("pairing")?.let { Pairing(it.optString("phone"), it.optString("code")) }
                a.optJSONObject("phones")?.let { p ->
                    if (p.toString() != phones.toString()) { phones = p; paired = p.length(); runCatching { file.writeText(p.toString()) } }
                }
                val cmds = a.optJSONArray("cmds") ?: JSONArray()
                for (i in 0 until cmds.length()) {
                    val c = cmds.optJSONObject(i) ?: continue
                    val err = c.optJSONObject("j")?.let { j -> runCatching { command(j) }.getOrElse { "The TV couldn't do that" } } ?: continue
                    errs.put(JSONObject().put("to", c.optInt("from")).put("err", err))
                }
                if (cmds.length() > 0) delay(150) // the player has taken it up by then
            }
        }
    }

    fun stop() { job?.cancel(); job = null; pairing = null; port = 0; tell("stop") }
    fun cancelPairing() = tell("cancel")
    /** Every phone has to type a code again. */
    fun forgetPhones() { phones = JSONObject(); paired = 0; runCatching { file.writeText("{}") }; tell("forget") }
    private fun tell(what: String) { jsRemote(JSONObject().put("do", what).toString()) }
}

/** The phone's side: a TV drives no other TV. */
class RemoteControl(@Suppress("UNUSED_PARAMETER") dir: File, @Suppress("UNUSED_PARAMETER") name: String, @Suppress("UNUSED_PARAMETER") scope: CoroutineScope,
                    @Suppress("UNUSED_PARAMETER") onNow: (RemoteNow) -> Unit = {}, @Suppress("UNUSED_PARAMETER") onMessage: (String) -> Unit = {}) {
    enum class State { Off, Connecting, Code, On }

    var open by mutableStateOf(false)
    val state: State get() = State.Off
    val tv: FoundTv? get() = null
    val wrongCode: Boolean get() = false
    val now: RemoteNow? get() = null
    val tvs: List<FoundTv> get() = emptyList()
    val searching: Boolean get() = false
    val on: Boolean get() = false
    fun discover() = Unit
    fun connect(@Suppress("UNUSED_PARAMETER") t: FoundTv) = Unit
    fun disconnect() = Unit
    fun enterCode(@Suppress("UNUSED_PARAMETER") code: String) = Unit
    fun volume(@Suppress("UNUSED_PARAMETER") v: Int) = Unit
    fun send(@Suppress("UNUSED_PARAMETER") c: String, @Suppress("UNUSED_PARAMETER") vararg args: Pair<String, Any?>) = Unit
}
