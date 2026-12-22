package com.ziptv.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.ziptv.app.WebControls
import com.ziptv.app.Z
import com.ziptv.core.AdBlock
import com.ziptv.core.WebTab
import java.io.File

/** Mac web tabs on WebKit (part of macOS), through src/main/objc/zipweb.m. The page is a native view laid over the window. */
private interface ZipWebLib : Library {
    fun zipweb_open(id: Long, window: Pointer, url: String, js: String, proxyPort: Int, cb: MessageCb)
    fun zipweb_frame(id: Long, x: Double, y: Double, width: Double, height: Double)
    fun zipweb_eval(id: Long, js: String)
    fun zipweb_close(id: Long)
    fun interface MessageCb : Callback { fun callback(id: Long, json: String) }
}

/** INIT_JS's three functions, as one message channel. Fullscreen is WebKit's own window, so the app does nothing for it. */
private const val BRIDGE_JS = """
(function(){
  var post = webkit.messageHandlers.zip.postMessage.bind(webkit.messageHandlers.zip), css;
  window.__zipState = function(){ post(JSON.stringify(['state'].concat([].slice.call(arguments)))); };
  window.__zipCss = function(u){ post(JSON.stringify(['css', u])); return new Promise(function(r){ css = r; }); };
  window.__zipCssIs = function(c){ if (css) css(c); };
  window.__zipFull = function(){};
})();
"""

private object WebKit {
    private var proxy = 0
    private var last = 0L
    val pages = java.util.concurrent.ConcurrentHashMap<Long, (List<String>) -> Unit>()
    // JNA callbacks must stay referenced or they get collected while native code still calls them.
    private val message = ZipWebLib.MessageCb { id, json -> pages[id]?.invoke(jsonArgs(json)) }
    val lib: ZipWebLib by lazy {
        Native.load(Native.extractFromResourcePath("/webkit/libzipweb.dylib", WebKit::class.java.classLoader).path,
            ZipWebLib::class.java, mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"))
    }

    fun open(window: ComposeWindow, url: String, adblock: AdBlock, onMessage: (Long, List<String>) -> Unit): Long {
        if (proxy == 0) proxy = adblock.startProxy().toInt()
        val id = ++last
        pages[id] = { onMessage(id, it) }
        lib.zipweb_open(id, Pointer(window.windowHandle), url, BRIDGE_JS + INIT_JS, proxy, message)
        return id
    }

    fun close(id: Long) { pages.remove(id); lib.zipweb_close(id) }
}

@Composable
fun WebKitPage(tab: WebTab, adblock: AdBlock, blockAds: Boolean, controls: WebControls, modifier: Modifier) {
    adblock.setEnabled(blockAds)
    val opened = remember(tab.id, tab.url) {
        adblock.setAllowedHosts(listOfNotNull(runCatching { java.net.URI(tab.url).host }.getOrNull()))
        runCatching {
            // The main window is the only one with web tabs (the other is the undecorated picture-in-picture).
            val window = java.awt.Window.getWindows().filterIsInstance<ComposeWindow>().first { it.isDisplayable && !it.isUndecorated }
            WebKit.open(window, tab.url, adblock) { id, a ->
                if (a.firstOrNull() == "css") WebKit.lib.zipweb_eval(id, "__zipCssIs(${jsonString(adblock.hideCss(a.getOrNull(1).orEmpty()))})")
                else {
                    controls.title = a.getOrNull(1).orEmpty()
                    controls.url = a.getOrNull(2).orEmpty()
                    controls.canGoBack = (a.getOrNull(3)?.toDoubleOrNull() ?: 1.0) > 1
                }
            }.also { id ->
                controls.back = { WebKit.lib.zipweb_eval(id, "history.back()") }
                controls.forward = { WebKit.lib.zipweb_eval(id, "history.forward()") }
                controls.reload = { WebKit.lib.zipweb_eval(id, "location.reload()") }
            }
        }
    }
    val id = opened.getOrNull()
    DisposableEffect(opened) { onDispose { if (id != null) WebKit.close(id) } }
    if (id == null) return Box(modifier, contentAlignment = Alignment.Center) { Text("Couldn't open the page: ${opened.exceptionOrNull()?.message}", color = Z.textMuted) }
    val density = LocalDensity.current.density
    Box(modifier.onGloballyPositioned { c ->
        val b = c.boundsInWindow()
        WebKit.lib.zipweb_frame(id, b.left / density.toDouble(), b.top / density.toDouble(), b.width / density.toDouble(), b.height / density.toDouble())
    })
}
