package com.ziptv.app

import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.ziptv.core.WebTab

/** What the toolbar needs from the platform's page. The platform sets the actions and keeps the state current. */
class WebControls(nav: String) {
    var back: () -> Unit = {}
    var forward: () -> Unit = {}
    var reload: () -> Unit = {}
    /** TV: the page hands focus up to the toolbar (Up at the top of the page). */
    var focusToolbar: () -> Unit = {}
    /** TV: focus goes into the page (the toolbar button that had it just went away). */
    var focusPage: () -> Unit = {}
    /** TV: the scale the page is drawn at (1 = as the TV reports its size; less = more page on screen). */
    var zoom by mutableStateOf(1f)
    /** A video (or anything) on the page went fullscreen: the whole app goes fullscreen with it. */
    var fullscreen by mutableStateOf(false)
    var exitFullscreen: () -> Unit = {}
    var canGoBack by mutableStateOf(false)
    var title by mutableStateOf("")
    var url by mutableStateOf("")
    /** TV remote: "cursor" or "focus"; the remote's Menu key flips it. */
    var nav by mutableStateOf(nav)
}

fun faviconUrl(url: String): String? =
    runCatching { java.net.URI(url).host }.getOrNull()?.let { "https://www.google.com/s2/favicons?domain=$it&sz=64" }

@Composable
fun WebTabIcon(tab: WebTab, modifier: Modifier = Modifier.size(24.dp)) {
    var failed by remember(tab.url) { mutableStateOf(false) }
    val src = faviconUrl(tab.url)
    if (src == null || failed) Icon(Icons.Rounded.Language, null, modifier, tint = Z.textMuted)
    else AsyncImage(src, null, modifier.clip(RoundedCornerShape(6.dp)), onError = { failed = true })
}

@Composable
fun WebScreen(model: AppModel) {
    val tab = model.webTab ?: return
    // One page per tab; switching tabs starts that site fresh.
    val controls = remember(tab.id, tab.url) { WebControls(tab.nav) }
    val tv = model.platform.device == DeviceClass.Tv
    val toolbar = remember { androidx.compose.ui.focus.FocusRequester() }
    controls.zoom = model.webZoom
    val hidden = model.webBarsHidden && !controls.fullscreen
    // Bars hidden: the first Up at the top of the page brings them back, the next one focuses the toolbar.
    controls.focusToolbar = { if (model.webBarsHidden) model.webBarsHidden = false else runCatching { toolbar.requestFocus() } }
    model.platform.BackHandler(enabled = controls.canGoBack && !model.fullscreen && !controls.fullscreen && !hidden) { controls.back() }
    model.platform.BackHandler(enabled = hidden) { model.webBarsHidden = false }
    model.platform.BackHandler(enabled = controls.fullscreen) { controls.exitFullscreen() }
    androidx.compose.runtime.LaunchedEffect(controls.fullscreen, hidden) { model.webFullscreen = controls.fullscreen || hidden }
    androidx.compose.runtime.DisposableEffect(controls) { onDispose { model.webFullscreen = false } }
    Column(Modifier.fillMaxSize()) {
        if (!controls.fullscreen && !hidden) Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToolButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", Modifier.focusRequester(toolbar), controls.back)
            ToolButton(Icons.AutoMirrored.Rounded.ArrowForward, "Forward", onClick = controls.forward)
            ToolButton(Icons.Rounded.Refresh, "Reload", onClick = controls.reload)
            WebTabIcon(tab, Modifier.padding(start = 8.dp, end = 10.dp).size(20.dp))
            Text(controls.title.ifBlank { tab.name }, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (tv) Text("Zoom ${(model.webZoom * 100).roundToInt()}%", Modifier.focusRing(RoundedCornerShape(50))
                .clip(RoundedCornerShape(50)).clickable { model.cycleWebZoom() }.padding(horizontal = 12.dp, vertical = 8.dp),
                color = Z.text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            // TV remote: cursor or jump between links (the Menu key flips it too).
            if (tv) ToolButton(if (controls.nav == "cursor") Icons.Rounded.Mouse else Icons.Rounded.Link,
                if (controls.nav == "cursor") "Cursor" else "Links") {
                controls.nav = if (controls.nav == "cursor") "focus" else "cursor"
            }
            else ToolButton(Icons.AutoMirrored.Rounded.OpenInNew, "Open in browser") {
                model.platform.openUrl(controls.url.ifBlank { tab.url })
            }
            // Not on PC: WebView2 keeps Escape, so there would be no way back.
            if (model.platform.device != DeviceClass.Desktop) ToolButton(Icons.Rounded.Fullscreen, "Hide bars") { model.webBarsHidden = true; controls.focusPage() }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            model.platform.WebPage(tab, model.adblock, model.adblockOn, controls, Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun ToolButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) =
    Icon(icon, label, modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50))
        .clickable(onClick = onClick).background(androidx.compose.ui.graphics.Color.Transparent).padding(8.dp), tint = Z.text)

/**
 * Runs in every frame of a web tab (movie/TV sites play in embedded players). Many make the bare <video> fullscreen
 * instead of their player, so its controls stay behind and there are none: the browser's own are switched on for as
 * long as it's fullscreen. window.__zipKey('toggle' | 'back' | 'fwd') plays/pauses or skips 10 s on the fullscreen
 * video, passed down to every frame (the TV remote, which can't reach a page's controls in fullscreen).
 */
const val VIDEO_JS = """
(function(){
  if (window.__zipKey) return;
  function full(){ return document.fullscreenElement || document.webkitFullscreenElement; }
  function fix(){
    var e = full();
    document.querySelectorAll('video').forEach(function(v){ if (v.__zipCtl && v !== e) { v.controls = false; v.__zipCtl = 0; } });
    if (e && e.tagName === 'VIDEO' && !e.controls) { e.controls = true; e.__zipCtl = 1; }
  }
  document.addEventListener('fullscreenchange', fix, true);
  document.addEventListener('webkitfullscreenchange', fix, true);
  window.__zipKey = function(c){
    var e = full(), v = e && (e.tagName === 'VIDEO' ? e : e.querySelector('video'));
    if (v) {
      if (c === 'toggle') { if (v.paused) { var p = v.play(); if (p && p.catch) p.catch(function(){}); } else v.pause(); }
      else if (c === 'back') v.currentTime = Math.max(0, v.currentTime - 10);
      else if (c === 'fwd') v.currentTime = v.currentTime + 10;
    }
    for (var i = 0; i < frames.length; i++) try { frames[i].postMessage({ __zipKey: c }, '*'); } catch (x) {}
  };
  addEventListener('message', function(m){ if (m.data && m.data.__zipKey && m.source === parent) window.__zipKey(m.data.__zipKey); });
})();
"""
