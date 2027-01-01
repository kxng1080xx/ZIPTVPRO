@file:OptIn(ExperimentalWasmJsInterop::class, ExperimentalComposeUiApi::class)

package com.ziptv.tv

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.window.ComposeViewport
import com.ziptv.app.App
import com.ziptv.app.AppModel
import com.ziptv.app.DeviceClass
import com.ziptv.app.Platform
import com.ziptv.app.RemoteKey
import com.ziptv.app.VideoPlayer
import kotlinx.browser.document
import kotlinx.coroutines.MainScope

/** Back: the topmost enabled handler wins, like Android's back stack. */
private val backHandlers = mutableStateListOf<Pair<() -> Boolean, () -> Unit>>()

private fun jsOpen(url: String): Boolean = js("ZiptvTv.openUrl(url)")
private fun jsScreenWidth(): Int = js("(window.screen && window.screen.width * (window.devicePixelRatio || 1)) || 1920")
private fun jsModel(): String = js("ZiptvTv.model()")
private fun jsOnBack(f: () -> Boolean): Unit = js("ZiptvTv.onBack(f)")
private fun jsOnArrow(f: (Int) -> Boolean): Unit = js("ZiptvTv.onArrow(f)")
private val ARROWS = listOf(FocusDirection.Up, FocusDirection.Down, FocusDirection.Left, FocusDirection.Right)
private fun jsOnHidden(f: (Boolean) -> Unit): Unit = js("ZiptvTv.onHidden(f)")

class TizenPlatform : Platform {
    override val device = DeviceClass.Tv
    override val cloudPlatform = "apk" // the admin panel and companion pairing treat a TV like the Android one
    override val updatePlatform = "tizen"
    override val appVersion = BuildInfo.VERSION
    override val dataDir = "/ziptv"
    override val deviceName = "Samsung TV"
    override val deviceInfo: String by lazy { jsModel() }
    override val screen4k: Boolean by lazy { jsScreenWidth() >= 3840 || "UHD" in deviceInfo || "4K" in deviceInfo }
    // Samsung TVs since 2018 decode HEVC 10-bit and HDR10 in AVPlay; Dolby Vision and AV1 vary by model, so not claimed.
    override val caps: com.ziptv.sources.DeviceCaps
        get() = com.ziptv.sources.DeviceCaps(screen4k = screen4k, hdr10 = true, hdr10Plus = true, hlg = true,
            dolbyVision = false, hevc10 = true, av1 = false, hi10p = false)
    override fun logoIndexJson(): String? = null // core-worker.js reads it where it's used
    override fun createPlayer(): VideoPlayer = TvPlayer()
    override fun tmdbToken() = BuildInfo.TMDB_TOKEN
    override val canRecord = false
    override fun openUrl(url: String) = jsOpen(url)
    override fun pressKey(k: RemoteKey) = Unit

    @Composable
    override fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
        val entry = remember(onBack) { Pair({ enabled }, onBack) }
        DisposableEffect(entry, enabled) {
            if (enabled) backHandlers.add(entry)
            onDispose { backHandlers.remove(entry) }
        }
    }
}

fun main() {
    val model = AppModel(TizenPlatform(), MainScope())
    // The remote's Back (and Escape on a PC): the open screen's handler, or leave the app from the top.
    jsOnBack { backHandlers.lastOrNull { it.first() }?.second?.invoke()?.let { true } ?: false }
    jsOnHidden { hidden -> if (hidden) { model.player.stop(); model.remoteHost?.stop() } else model.remoteHost?.start() }
    model.start()
    model.remoteHost?.start()
    // No accessibility copy of every screen in the page: keeping it up to date costs the TV time on each key press.
    ComposeViewport(document.getElementById("compose")!!, configure = { isA11YEnabled = false }) {
        val fonts = LocalFontFamilyResolver.current
        var ready by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { runCatching { fonts.preload(SYMBOLS) }; ready = true }
        if (!ready) return@ComposeViewport
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // The Android TV canvas, whatever the screen's pixels: 960dp wide (Theme then scales to 0.9).
            val d = Density(constraints.maxWidth / 960f)
            val focus = LocalFocusManager.current
            // Arrows nobody used move focus (Android does this for the D-pad; the browser doesn't). From the page, not
            // onKeyEvent: that only hears keys once something has the focus, and at start nothing does.
            DisposableEffect(focus) {
                jsOnArrow { d -> focus.moveFocus(ARROWS[d]) || focus.moveFocus(FocusDirection.Next) }
                onDispose { }
            }
            CompositionLocalProvider(LocalDensity provides d) { App(model) }
        }
    }
}
