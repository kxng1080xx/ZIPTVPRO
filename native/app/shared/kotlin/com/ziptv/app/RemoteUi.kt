package com.ziptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage

/** The phone header's way in: lit while a TV is connected. */
@Composable
internal fun RemoteButton(model: AppModel, tint: Color = Z.text) {
    val on = model.remote.state != RemoteControl.State.Off
    IconAction(Icons.Rounded.Cast, if (on) "Watching on TV" else "Watch on TV", if (on) Z.focus else tint) { model.remote.open = true }
}

/** What's on the TV; a tap opens its controls. Phone: a strip on top of the tab bar. */
@Composable
internal fun RemoteBar(model: AppModel, modifier: Modifier = Modifier) {
    val r = model.remote
    if (r.state != RemoteControl.State.On || r.open || (model.fullscreen && model.nowPlaying != null)) return
    val now = r.now
    val playing = now != null && now.state != "idle"
    Row(modifier.fillMaxWidth().background(Z.surfaceHigh).clickable { r.open = true }
        .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Tv, null, tint = Z.focus, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(if (playing) now!!.title else r.tv?.name.orEmpty(), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (playing) r.tv?.name.orEmpty() else "Pick something to play", color = Z.textMuted, style = MaterialTheme.typography.labelMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (playing) Key(if (now!!.state == "paused") Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (now.state == "paused") "Play" else "Pause") { r.send("toggle") }
    }
}

/** Phone: find a TV, type its code, then drive it. */
@Composable
internal fun RemotePanel(model: AppModel) {
    val r = model.remote
    if (!r.open) return
    model.platform.BackHandler(enabled = true) { r.open = false }
    LaunchedEffect(r.state == RemoteControl.State.Off) { if (r.state == RemoteControl.State.Off) r.discover() }
    Box(Modifier.fillMaxSize().background(Z.bg).pointerInput(Unit) { detectTapGestures { } }, contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 460.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Key(Icons.Rounded.KeyboardArrowDown, "Close") { r.open = false }
                Text(if (r.state == RemoteControl.State.Off) "Watch on TV" else r.tv?.name.orEmpty(), Modifier.weight(1f).padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (r.state != RemoteControl.State.Off) BannerButton("Disconnect", primary = false) { r.disconnect() }
            }
            when (r.state) {
                RemoteControl.State.Off -> TvList(r)
                RemoteControl.State.Connecting -> Row(Modifier.padding(top = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = Z.focus, strokeWidth = 2.dp)
                    Text("Connecting…", Modifier.padding(start = 14.dp), color = Z.textMuted)
                }
                RemoteControl.State.Code -> CodeEntry(r)
                RemoteControl.State.On -> Buttons(r)
            }
        }
    }
}

@Composable
private fun TvList(r: RemoteControl) {
    Column(Modifier.padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val shape = RoundedCornerShape(14.dp)
        r.tvs.forEach { t ->
            Row(Modifier.fillMaxWidth().clip(shape).background(Z.surfaceHigh).clickable { r.connect(t) }.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Tv, null, tint = Z.focus)
                Text(t.name, Modifier.padding(start = 16.dp), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (r.searching) Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(20.dp), color = Z.focus, strokeWidth = 2.dp)
            Text("Looking for TVs…", Modifier.padding(start = 14.dp), color = Z.textMuted)
        } else {
            if (r.tvs.isEmpty()) Text("No TV found. Open ZIPTV Pro on your TV, on the same Wi-Fi as this phone.", color = Z.textMuted,
                modifier = Modifier.padding(vertical = 12.dp))
            Row(Modifier.offset(x = (-14).dp).clip(RoundedCornerShape(50)).clickable { r.discover() }.padding(horizontal = 14.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Refresh, null, tint = Z.focus, modifier = Modifier.size(20.dp))
                Text("Search again", Modifier.padding(start = 8.dp), color = Z.focus, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun CodeEntry(r: RemoteControl) {
    var code by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    LaunchedEffect(r.wrongCode) { if (r.wrongCode) code = "" }
    Column(Modifier.padding(top = 28.dp)) {
        OutlinedTextField(code, {
            code = it.filter(Char::isDigit).take(4)
            if (code.length == 4) r.enterCode(code)
        }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true, label = { Text("Code on the TV") }, isError = r.wrongCode && code.isEmpty(),
            supportingText = if (r.wrongCode && code.isEmpty()) ({ Text("Wrong code") }) else null,
            textStyle = MaterialTheme.typography.headlineMedium.copy(letterSpacing = 8.sp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Z.focus, unfocusedBorderColor = Z.surfaceHigh))
    }
}

@Composable
private fun Buttons(r: RemoteControl) {
    val now = r.now
    val playing = now?.takeIf { it.state != "idle" || it.error != null }
    val muted = SolidColor(Z.surfaceHigh)
    if (playing != null) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(96.dp, 72.dp).clip(RoundedCornerShape(12.dp)).background(Z.surfaceHigh), contentAlignment = Alignment.Center) {
                if (playing.live) ChannelLogo(playing.image, Modifier.fillMaxSize(0.7f))
                else AsyncImage(playing.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(playing.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(playing.error ?: if (playing.state == "loading") "Loading…" else playing.subtitle, color = if (playing.error != null) Z.live else Z.textMuted,
                    style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (playing.durationMs > 0) {
            var drag by remember { mutableStateOf<Float?>(null) }
            val at = drag ?: (playing.positionMs.toFloat() / playing.durationMs).coerceIn(0f, 1f)
            Slider(at, { drag = it }, Modifier.padding(top = 8.dp), onValueChangeFinished = {
                drag?.let { r.send("seek", "ms" to (it * playing.durationMs).toLong()) }; drag = null
            }, colors = SliderDefaults.colors(thumbColor = Z.focus, activeTrackColor = Z.accent, inactiveTrackColor = Color.White.copy(alpha = 0.2f)))
            Row(Modifier.fillMaxWidth()) {
                Text(hms((at * playing.durationMs).toLong()), Modifier.weight(1f), color = Z.textMuted, style = MaterialTheme.typography.labelMedium)
                Text(hms(playing.durationMs), color = Z.textMuted, style = MaterialTheme.typography.labelMedium)
            }
        }
        val seekable = playing.durationMs > 0
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            if (playing.skips) Key(Icons.Rounded.SkipPrevious, if (playing.live) "Previous channel" else "Previous episode") { r.send("skip", "d" to -1) }
            if (seekable) Key(Icons.Rounded.Replay10, "Back 10 seconds") { r.send("seek", "ms" to playing.positionMs - 10_000) }
            val paused = playing.state == "paused"
            Key(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (paused) "Play" else "Pause", 64.dp, Z.accentGradient) { r.send("toggle") }
            if (seekable) Key(Icons.Rounded.Forward10, "Forward 10 seconds") { r.send("seek", "ms" to playing.positionMs + 10_000) }
            if (playing.skips) Key(Icons.Rounded.SkipNext, if (playing.live) "Next channel" else "Next episode") { r.send("skip", "d" to 1) }
            Key(Icons.Rounded.Stop, "Stop") { r.send("stop") }
        }
    }
    if (now != null && now.state in setOf("playing", "paused")) { // before that the player has no volume to show
        var drag by remember { mutableStateOf<Float?>(null) }
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Key(if (now.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, if (now.muted) "Unmute" else "Mute") { r.send("mute") }
            Slider(drag ?: if (now.muted) 0f else now.volume.toFloat(), { drag = it }, Modifier.weight(1f).padding(start = 8.dp), valueRange = 0f..100f,
                onValueChangeFinished = { drag?.let { r.volume(it.toInt()) }; drag = null },
                colors = SliderDefaults.colors(thumbColor = Z.focus, activeTrackColor = Z.accent, inactiveTrackColor = Color.White.copy(alpha = 0.2f)))
        }
    }
    if (now?.keys != true) { // a Samsung TV: picked here, played there
        if (now != null && playing == null) Text("Pick something to play", Modifier.padding(top = 24.dp), color = Z.textMuted)
        return
    }
    // The TV's arrows, OK, Back and Home.
    fun key(k: RemoteKey) = r.send("key", "k" to k.name)
    Column(Modifier.fillMaxWidth().padding(top = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(228.dp).clip(RoundedCornerShape(50)).background(Z.surface)) {
            Key(Icons.Rounded.KeyboardArrowUp, "Up", 72.dp, null, Modifier.align(Alignment.TopCenter)) { key(RemoteKey.Up) }
            Key(Icons.Rounded.KeyboardArrowLeft, "Left", 72.dp, null, Modifier.align(Alignment.CenterStart)) { key(RemoteKey.Left) }
            Key(Icons.Rounded.KeyboardArrowRight, "Right", 72.dp, null, Modifier.align(Alignment.CenterEnd)) { key(RemoteKey.Right) }
            Key(Icons.Rounded.KeyboardArrowDown, "Down", 72.dp, null, Modifier.align(Alignment.BottomCenter)) { key(RemoteKey.Down) }
            Box(Modifier.align(Alignment.Center).size(76.dp).clip(RoundedCornerShape(50)).background(Z.surfaceHigh).clickable { key(RemoteKey.Ok) },
                contentAlignment = Alignment.Center) { Text("OK", fontWeight = FontWeight.Bold) }
        }
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            Key(Icons.AutoMirrored.Rounded.ArrowBack, "Back", 56.dp, muted) { key(RemoteKey.Back) }
            Key(Icons.Rounded.Home, "Home", 56.dp, muted) { r.send("home") }
        }
    }
    var query by remember { mutableStateOf("") }
    OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth().padding(top = 22.dp), singleLine = true, label = { Text("Search on the TV") },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { if (query.isNotBlank()) r.send("search", "q" to query.trim()); defaultKeyboardAction(ImeAction.Done) }),
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Z.focus, unfocusedBorderColor = Z.surfaceHigh))
    Spacer(Modifier.height(24.dp))
}

/** A round button, 48 dp or more to hit. */
@Composable
private fun Key(icon: ImageVector, label: String, size: Dp = 48.dp, fill: Brush? = null, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(modifier.size(size).clip(shape).then(if (fill != null) Modifier.background(fill) else Modifier).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, tint = Z.text, modifier = Modifier.size(if (size > 56.dp) 34.dp else 26.dp))
    }
}

/** TV: a phone wants to be the remote. The code proves whoever holds it can see this screen. */
@Composable
internal fun PairingDialog(model: AppModel) {
    val host = model.remoteHost ?: return
    val p = host.pairing ?: return
    val focus = remember { FocusRequester() }
    LaunchedEffect(p) { kotlinx.coroutines.delay(50); runCatching { focus.requestFocus() } }
    model.platform.BackHandler(enabled = true) { host.cancelPairing() }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.75f)), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 460.dp).clip(RoundedCornerShape(20.dp)).background(Z.surfaceHigh)
            .focusProperties { onExit = { cancelFocusChange() } }.focusGroup().padding(horizontal = 40.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Connect ${p.phone}", style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(p.code, Modifier.padding(vertical = 16.dp), color = Z.focus, fontSize = 64.sp, fontWeight = FontWeight.Bold, letterSpacing = 14.sp)
            Box(Modifier.focusRequester(focus)) { BannerButton("Cancel", primary = false) { host.cancelPairing() } }
        }
    }
}
