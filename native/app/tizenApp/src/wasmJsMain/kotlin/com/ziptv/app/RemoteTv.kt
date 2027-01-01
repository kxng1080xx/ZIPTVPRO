package com.ziptv.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import org.json.JSONObject
import java.io.File

// RemoteJvm.kt on the TV: a Tizen web app can't listen on the LAN or send UDP, so phones can't find or drive it.

class RemoteHost(@Suppress("UNUSED_PARAMETER") dir: File, @Suppress("UNUSED_PARAMETER") name: String, @Suppress("UNUSED_PARAMETER") scope: CoroutineScope,
                 @Suppress("UNUSED_PARAMETER") status: () -> JSONObject, @Suppress("UNUSED_PARAMETER") command: (JSONObject) -> String?) {
    data class Pairing(val phone: String, val code: String)

    val pairing: Pairing? get() = null
    val paired: Int get() = 0
    val port: Int get() = 0
    fun start() = Unit
    fun stop() = Unit
    fun cancelPairing() = Unit
    fun forgetPhones() = Unit
}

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
