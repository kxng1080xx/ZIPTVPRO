package com.ziptv.app

import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.TransformOrigin

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.border
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private enum class Pop { None, More, Audio, Subs, Sleep, Volume, Cast, Sources, Info, Upscale }

/** "4K", "1080p"…; null when the source didn't say. */
private fun heightLabel(h: Int) = when { h >= 2160 -> "4K"; h > 0 -> "${h}p"; else -> null }

/** Sources menu groups: 2160 / 1080 (incl. 1440) / 720 / 480 (anything lower) / 0 = resolution unknown. */
private val QUALITY_TIERS = listOf(2160, 1080, 720, 480, 0)
private fun qualityTier(h: Int) = when { h >= 2160 -> 2160; h >= 1080 -> 1080; h >= 720 -> 720; h > 0 -> 480; else -> 0 }
private fun tierLabel(t: Int) = when (t) { 2160 -> "2160p · 4K"; 0 -> "Other"; else -> "${t}p" }

/**
 * v9's player control row + its popovers, shared by fullscreen and the Live
 * preview: the seek bar on its own line above with the buttons on the left under it
 * (movies, episodes, catch-up); live: NOW/NEXT on the left, the buttons on the right.
 * Fullscreen row, in the owner's order: Stop, Previous, Next, Quality, Subtitles, Audio, Volume (inline slider), then
 * Go live, and Picture size / Upscaler (Off · Upscaler · Anime4K menu) / Cast / Info / PiP when the row has room (else in More), More, Fullscreen.
 * The Live preview keeps a slim row (Stop, Subtitles and Audio in More). Menus open above the button that opened them.
 * Call inside the player's Box. [onActive] reports when a popover is open (keeps controls up).
 */
@Composable
fun BoxScope.PlayerChrome(model: AppModel, item: Playable, inFullscreen: Boolean, onActive: (Boolean) -> Unit = {}, onInteract: () -> Unit = {},
                           scrub: SeekScrub = remember { SeekScrub() }, seekFocus: androidx.compose.ui.focus.FocusRequester? = null) {
    // Where the chrome and each menu's button are on screen (button centres): a menu opens right above its button.
    var boxX by remember { mutableFloatStateOf(0f) }
    val anchors = remember { mutableStateMapOf<Pop, Float>() }
    fun at(p: Pop) = Modifier.onGloballyPositioned { anchors[p] = it.positionInRoot().x + it.size.width / 2f }
    // A movie -> live switch in place (Live page preview) crashed reshaping the row: a ControlIcon's remembered slot held
    // another composable's state (12.0.2, ClassCastException). ponytail: not reproduced; a new kind builds the chrome fresh.
    androidx.compose.runtime.key(item.kind) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.matchParentSize()
        .onGloballyPositioned { boxX = it.positionInRoot().x }) {
    var pop by remember { mutableStateOf(Pop.None) }
    val wide = LocalWide.current
    LaunchedEffect(pop) { onActive(pop != Pop.None) }
    val size = if (inFullscreen) 48.dp else 38.dp
    val sidePad = if (inFullscreen) 24.dp else 10.dp
    fun open(p: Pop) { pop = if (pop == p) Pop.None else p; onInteract() }
    fun pip() {
        pop = Pop.None; onInteract()
        // No system PiP (desktop, TVs, older phones): the app's own mini player is the PiP.
        if (!model.platform.enterPip()) { model.fullscreen = false; model.pip = true }
    }
    val upscaleOn = model.userVersion.let { model.upscaleSetting }
    val anime4kOn = model.userVersion.let { model.anime4kSetting }
    // Anime tab: the Upscaler runs as Anime4K.
    val upscaleLabel = when { anime4kOn || model.upscaleAsAnime4k -> "Upscaler · Anime4K"; upscaleOn -> "Upscaler · On"; else -> "Upscaler" }
    val a4k = model.player.anime4kSupported
    // Phone page player is too short for a popover: menus come up as a bottom sheet instead (and Volume is a button).
    val sheet = !inFullscreen && !wide
    // Live preview: Stop, Subtitles and Audio sit in More.
    val slim = !inFullscreen
    val skips = (item.live && model.zapList.size > 1) || (item.kind == PlayKind.Episode && item.seriesId != null)
    val goLive = item.live || item.kind == PlayKind.Catchup
    val volWidth = if (inFullscreen) 96.dp else 72.dp
    // Room for the extra buttons: every button (+ its gap), the volume slider and the NOW/NEXT card on live; else they stay in More.
    val buttons = 3 + (if (skips) 2 else 0) + (if (item.source != null) 1 else 0) + (if (goLive) 1 else 0) + 3 // + Volume, More, Fullscreen
    val canCast = LocalDevice.current != DeviceClass.Tv // a TV is where you cast to
    val extras = if (canCast) 5 else 4
    val roomy = !slim && maxWidth >= (size + 10.dp) * (buttons + extras) + volWidth + sidePad * 2 + (if (item.live) 260.dp else 0.dp)
    // Movies/episodes/catch-up: the buttons sit on the left under the seek bar (live keeps NOW/NEXT left, buttons right).
    val left = item.seekable
    // The seek line's height: popovers open above it.
    val seekH = if (item.seekable) 34.dp else 0.dp // 10 top padding + the 24 slider

    Column(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f)))),
    ) {
        // Movies/episodes/catch-up: the seek bar gets the whole width, on its own line above the buttons.
        if (item.seekable) SeekInline(model, item, Modifier.fillMaxWidth().padding(start = sidePad, end = sidePad, top = 10.dp), onInteract, scrub, seekFocus)
    Row(
        Modifier.fillMaxWidth()
            // NNL box (live): flush with the left and bottom edges, solid behind the programmes,
            // fading out to clear before the buttons on the right.
            .drawBehind {
                if (!item.live) return@drawBehind
                val end = (this.size.width - (if (inFullscreen) 340.dp else 250.dp).toPx()).coerceAtLeast(this.size.width * 0.4f)
                drawRect(Brush.horizontalGradient(0f to Color.Black.copy(alpha = 0.6f), 0.7f to Color.Black.copy(alpha = 0.6f),
                    1f to Color.Transparent, startX = 0f, endX = end))
            }
            .padding(horizontal = sidePad, vertical = if (inFullscreen) 14.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Phone page player: no room for NOW/NEXT next to the buttons (the guide is a tap away).
        // Landscape phone: the NOW card sits right under the video, and the bar is too narrow for both.
        if (item.live && (inFullscreen || (LocalWide.current && !LocalShort.current))) NowNext(model, item, Modifier.weight(1f), compact = !inFullscreen)
        else if (!left) Spacer(Modifier.weight(1f))
        if (!slim) ControlIcon(Icons.Rounded.Stop, "Stop", size) { pop = Pop.None; model.stop() }
        if (skips) {
            ControlIcon(Icons.Rounded.SkipPrevious, if (item.live) "Previous channel" else "Previous episode", size) { model.skipTo(-1); onInteract() }
            ControlIcon(Icons.Rounded.SkipNext, if (item.live) "Next channel" else "Next episode", size) { model.skipTo(1); onInteract() }
        }
        if (item.source != null) {
            // The Sources button shows the quality playing (4K / FHD / HD / SD, HDR under it when the source's release
            // says HDR10 / HDR10+ / Dolby Vision / HLG); the cloud until the picture size is known.
            val size0 by produceState<String?>(null, model.player) {
                while (true) { value = qualityTier(model.player.videoSize()); kotlinx.coroutines.delay(1000) }
            }
            val hdr = model.link?.let { com.ziptv.sources.SourceFormat.hasHdr(it.formats) } == true
            val tier = size0?.let { if (hdr) "$it\nHDR" else it }
            ControlIcon(Icons.Rounded.Cloud, if (tier != null) "Quality · ${tier.replace('\n', ' ')}" else "Quality", size, selected = pop == Pop.Sources, badge = tier,
                modifier = at(Pop.Sources)) { open(Pop.Sources) }
        }
        if (!slim) {
            ControlIcon(Icons.Rounded.Subtitles, "Subtitles", size, selected = pop == Pop.Subs, modifier = at(Pop.Subs)) { open(Pop.Subs) }
            ControlIcon(Icons.Rounded.Translate, "Audio track", size, selected = pop == Pop.Audio, modifier = at(Pop.Audio)) { open(Pop.Audio) }
        }
        if (sheet) ControlIcon(if (model.player.muted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp, "Volume", size) { open(Pop.Volume) }
        else VolumeInline(model, size, volWidth, onInteract)
        if (goLive) ControlIcon(Icons.Rounded.Sensors, if (item.live) "Go to live" else "Back to live", size) { model.goLive(); onInteract() }
        if (roomy) {
            ControlIcon(Icons.Rounded.AspectRatio, "Picture size: ${model.player.pictureSize.name}", size) { model.nextPictureSize(); onInteract() }
            if (model.player.filters) ControlIcon(Icons.Rounded.HighQuality, upscaleLabel, size, selected = pop == Pop.Upscale || upscaleOn || anime4kOn,
                modifier = at(Pop.Upscale)) { open(Pop.Upscale) }
            if (canCast) ControlIcon(Icons.Rounded.Cast, "Cast to TV", size, selected = pop == Pop.Cast, modifier = at(Pop.Cast)) { open(Pop.Cast) }
            ControlIcon(Icons.Rounded.Info, "Stream info", size, selected = pop == Pop.Info, modifier = at(Pop.Info)) { open(Pop.Info) }
            ControlIcon(Icons.Rounded.PictureInPictureAlt, "Picture in picture", size) { pip() }
        }
        ControlIcon(Icons.Rounded.MoreHoriz, "More options", size, selected = pop == Pop.More, modifier = at(Pop.More)) { open(Pop.More) }
        ControlIcon(if (inFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
            if (inFullscreen) "Exit fullscreen" else "Fullscreen", size) { model.fullscreen = !inFullscreen; onInteract() }
    }
    }

    // Menus open above the button that opened them (one opened from More: above More).
    val inRow = setOf(Pop.Sources, Pop.More) + (if (slim) emptySet() else setOf(Pop.Subs, Pop.Audio)) + (if (roomy) setOf(Pop.Cast, Pop.Info, Pop.Upscale) else emptySet())
    val anchor = anchors[if (pop in inRow) pop else Pop.More]?.minus(boxX)
    val popMod = Modifier.align(Alignment.BottomStart).padding(bottom = size + seekH + if (inFullscreen) 36.dp else 18.dp)
    // Sources: which quality's links are open (null = the quality list).
    var sourceTier by remember(pop) { mutableStateOf<Int?>(null) }
    // Esc (PC) / Back (remote) / outside tap: up from a quality's links to the quality list, else close the menu.
    fun dismiss() { if (pop == Pop.Sources && sourceTier != null) sourceTier = null else pop = Pop.None }
    @Composable fun Menu(content: @Composable () -> Unit) =
        if (sheet) Sheet(::dismiss, content) else Popover(popMod, anchor, sidePad, ::dismiss, content)
    model.platform.BackHandler(enabled = pop != Pop.None) { dismiss() }
    when (pop) {
        Pop.More -> Menu {
            if (slim) {
                MenuItem(Icons.Rounded.Subtitles, "Subtitles") { pop = Pop.Subs }
                MenuItem(Icons.Rounded.Translate, "Audio track") { pop = Pop.Audio }
            }
            if (item.live && model.platform.canRecord) {
                val recording = model.liveRecordings.let { model.recordingOf(item.streamId) } != null
                if (recording) MenuItem(Icons.Rounded.Stop, "Stop recording", tint = Z.live) { model.stopRecording(item.streamId); pop = Pop.None }
                else MenuItem(Icons.Rounded.FiberManualRecord, "Record this channel") { model.recordNow(); pop = Pop.None }
            }
            if ((item.kind == PlayKind.Movie || item.kind == PlayKind.Episode) && !model.watch.active) {
                MenuItem(Icons.Rounded.Groups, "Watch together") { model.watch.host(); pop = Pop.None }
            }
            if (!roomy && canCast) MenuItem(Icons.Rounded.Cast, "Cast to TV") { pop = Pop.Cast }
            if (model.player.filters) MenuItem(Icons.Rounded.Bolt, if (model.player.deinterlace) "Deinterlace (60fps) · On" else "Deinterlace (60fps)") {
                model.toggleDeinterlace(); pop = Pop.None
            }
            if (!roomy) {
                if (model.player.filters) MenuItem(Icons.Rounded.HighQuality, upscaleLabel, trailingLabel = "›") { pop = Pop.Upscale }
                MenuItem(Icons.Rounded.AspectRatio, "Picture size · ${model.player.pictureSize.name}") { model.nextPictureSize(); pop = Pop.None }
                MenuItem(Icons.Rounded.Info, "Stream info") { pop = Pop.Info }
                MenuItem(Icons.Rounded.PictureInPictureAlt, "Picture in picture") { pip() }
            }
            MenuItem(Icons.Rounded.Bedtime, model.sleepAt?.let { "Sleep timer · ${((it - System.currentTimeMillis()) / 60_000).coerceAtLeast(0)} min" }
                ?: "Sleep timer") { pop = Pop.Sleep }
            if (slim) MenuItem(Icons.Rounded.Stop, "Stop") { pop = Pop.None; model.stop() }
        }
        Pop.Audio, Pop.Subs -> Menu {
            @Composable fun Choice(label: String, on: Boolean, detail: String = "", pick: () -> Unit) =
                MenuItem(if (on) Icons.Rounded.Check else null, label, tint = if (on) Z.focus else Z.text, detail = detail) { pick(); pop = Pop.None }
            // Back to More only when that's where it was opened from (not a button in the row).
            if (slim) MenuItem(Icons.Rounded.ArrowBack, "Back") { pop = Pop.More }
            if (pop == Pop.Audio) {
                LaunchedEffect(item) { model.findSources() } // the anime audio choices come from the links found
                val audio = remember { model.player.audioTracks() }
                val onAudio = remember { model.player.audioTrack() }
                val choices = model.sourceOptions.let { model.audioChoices() }
                Label("AUDIO")
                // Anime: Japanese (Sub) / English (Dub)… each is another source, picked up at the same moment.
                choices.forEach { (label, l) -> Choice(label, l == model.link) { if (l != model.link) model.selectAnimeAudio(l) } }
                if (choices.isEmpty() || audio.size > 1) {
                    if (audio.size <= 1 && choices.isEmpty()) Text("Only one track", color = Z.textMuted, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                    else audio.forEach { t -> Choice(t.name, t.id == onAudio) { model.player.selectAudio(t.id) } }
                }
            } else {
                val subs = remember { model.player.subtitleTracks() }
                val onSub = remember { model.player.subtitleTrack() }
                Label("SUBTITLES")
                Choice("Off", onSub < 0) { model.player.selectSubtitle(-1); model.onlineSubOn = null }
                subs.filter { it.id >= 0 }.forEach { t -> Choice(t.name, t.id == onSub && model.onlineSubOn == null) { model.player.selectSubtitle(t.id); model.onlineSubOn = null } }
                // Movies and episodes: subtitles found online (OpenSubtitles), the viewer's language first.
                if (item.source != null) {
                    LaunchedEffect(item) { model.findOnlineSubs() }
                    Label("ONLINE")
                    val online = model.onlineSubs
                    when {
                        online == null -> Text("Searching…", color = Z.textMuted, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                        online.isEmpty() -> Text("None found", color = Z.textMuted, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                        // The menu stays open while the file downloads and closes once it's showing.
                        else -> online.forEach { s ->
                            val on = s.url == model.onlineSubOn
                            val detail = when (s.url) {
                                model.onlineSubBusy -> "Downloading…"
                                model.onlineSubFailed -> "Couldn't download this one, try another"
                                else -> s.release
                            }
                            MenuItem(if (on) Icons.Rounded.Check else null, s.label, tint = if (on) Z.focus else Z.text, detail = detail) {
                                model.useOnlineSub(s) { pop = Pop.None }
                            }
                        }
                    }
                }
            }
        }
        Pop.Cast -> Menu { CastPicker(model, item) { pop = Pop.None } }
        // Unified source pool: Auto (adaptive) on top, followed by every ranked source (provider + scrapers).
        // Quality first, then source: 2160p / 1080p / 720p / 480p, and a quality opens its links.
        Pop.Sources -> androidx.compose.runtime.key(sourceTier) { Menu {
            LaunchedEffect(item) { model.findSources() }
            val now = model.link
            val opts = model.sourceOptions
            val tiers = opts.orEmpty().groupBy { qualityTier(it.height) }
            val open = sourceTier
            if (open == null) {
                val autoLabel = "Auto" + (now?.let { " · " + listOfNotNull(heightLabel(it.height).takeIf { _ -> it.heightAdvertised }, it.source).joinToString(" · ") } ?: "")
                MenuItem(
                    if (model.autoQuality) Icons.Rounded.Check else null,
                    autoLabel,
                    detail = "Adjusts quality to your connection",
                    tint = if (model.autoQuality) Z.focus else Z.text,
                ) { model.enableAutoQuality(); pop = Pop.None }
                when {
                    opts == null && model.searchingSources -> Text("Searching…", color = Z.textMuted, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp))
                    opts.isNullOrEmpty() -> Text("No sources found", color = Z.textMuted, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp))
                    else -> QUALITY_TIERS.filter { it in tiers }.forEach { t ->
                        val links = tiers.getValue(t)
                        val playing = now != null && links.any { it.url == now.url }
                        MenuItem(
                            if (playing && !model.autoQuality) Icons.Rounded.Check else null,
                            tierLabel(t),
                            detail = listOfNotNull("Playing now".takeIf { playing }, if (links.size == 1) "1 link" else "${links.size} links").joinToString(" · "),
                            trailingLabel = "›",
                            tint = if (playing) Z.focus else Z.text,
                        ) { sourceTier = t }
                    }
                }
            } else {
                MenuItem(Icons.Rounded.ArrowBack, tierLabel(open)) { sourceTier = null }
                tiers[open].orEmpty().forEach { l ->
                    val pinned = !model.autoQuality && l.url == now?.url
                    val activeInAuto = model.autoQuality && l.url == now?.url
                    val detailParts = buildList {
                        if (activeInAuto) add("Playing now")
                        if (l.formats.isNotEmpty()) add(l.formats.joinToString(" · "))
                        if (!model.platform.caps.decodes(l.formats)) add("May not play well here")
                    }.joinToString(" · ")
                    MenuItem(
                        if (pinned) Icons.Rounded.Check else null,
                        l.source,
                        detail = detailParts,
                        trailingLabel = l.fileSize,
                        tint = if (pinned || activeInAuto) Z.focus else Z.text,
                    ) { model.useSource(l); pop = Pop.None }
                }
            }
        } }
        Pop.Info -> Menu {
            val stats by androidx.compose.runtime.produceState<Triple<Pair<Int, Int>?, Double?, PlaybackDiagnostics?>?>(
                null, item,
            ) {
                while (true) {
                    value = Triple(model.player.videoSize(), model.throughputMbps(), model.player.diagnostics())
                    kotlinx.coroutines.delay(1000)
                }
            }
            val picture = stats?.first
            val mbps = stats?.second
            val l = model.link
            if (item.source != null) InfoRow("Quality", if (model.autoQuality) "Auto (Adaptive)" else "Manual")
            InfoRow("Playing from", l?.source ?: "Your provider")
            l?.takeIf { it.heightAdvertised }?.let { heightLabel(it.height) }?.let { InfoRow("Listed as", it) }
            InfoRow("Picture", picture?.let { (w, h) -> "$w × $h" + (heightLabel(if (w >= 3800) 2160 else h)?.let { " ($it)" } ?: "") } ?: "Loading…")
            mbps?.let { InfoRow("Connection", String.format(java.util.Locale.US, "%.1f Mbps", it)) }
            stats?.third?.let { diagnostics ->
                InfoRow("Buffering this source", String.format(java.util.Locale.US, "%.1f s", diagnostics.bufferingMs / 1000.0))
                diagnostics.droppedFrames?.let { InfoRow("Dropped frames", it.toString()) }
            }
            InfoRow("Your screen", model.platform.caps.label())
            model.player.engine.takeIf { it.isNotEmpty() }?.let { InfoRow("Player", it) }
        }
        // One menu for both picture boosts: off, VLC's sharpen (Anime4K on the Anime tab), or Anime4K everywhere.
        Pop.Upscale -> Menu {
            if (!roomy) MenuItem(Icons.Rounded.ArrowBack, "Back") { pop = Pop.More }
            Label("UPSCALER")
            @Composable fun Mode(label: String, detail: String, on: Boolean, up: Boolean, a4kOn: Boolean) =
                MenuItem(if (on) Icons.Rounded.Check else null, label, tint = if (on) Z.focus else Z.text, detail = detail) {
                    if (!on) model.setUpscaler(up, a4kOn); pop = Pop.None
                }
            Mode("Off", "", !upscaleOn && !anime4kOn, up = false, a4kOn = false)
            Mode("Upscaler", if (a4k) "Sharper picture · Anime4K on the Anime tab" else "Sharper picture on SD and 720p",
                upscaleOn && !anime4kOn, up = true, a4kOn = false)
            if (a4k) Mode("Anime4K", "Crisper line art on anime and cartoons", anime4kOn, up = false, a4kOn = true)
        }
        Pop.Sleep -> Menu {
            MenuItem(Icons.Rounded.ArrowBack, "Back") { pop = Pop.More }
            listOf(15, 30, 45, 60, 90, 120).forEach { m -> MenuItem(null, "$m minutes") { model.setSleepTimer(m); pop = Pop.None } }
            if (model.sleepAt != null) MenuItem(null, "Turn off") { model.setSleepTimer(null); pop = Pop.None }
        }
        Pop.Volume -> Sheet({ pop = Pop.None }) {
            var v by remember { mutableFloatStateOf(model.player.volume / 100f) }
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                ControlIcon(if (model.player.muted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                    if (model.player.muted) "Unmute" else "Mute", 40.dp) { model.player.muted = !model.player.muted }
                Slider(value = v, onValueChange = { v = it; model.player.volume = (it * 100).toInt(); model.player.muted = false },
                    colors = SliderDefaults.colors(thumbColor = Z.focus, activeTrackColor = Z.accent, inactiveTrackColor = Color.White.copy(alpha = 0.25f)),
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                Text("${(v * 100).toInt()}", color = Z.textMuted, modifier = Modifier.width(32.dp))
            }
        }
        Pop.None -> {}
    }
}
}
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun Sheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    androidx.compose.material3.ModalBottomSheet(onDismiss, containerColor = Z.surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, bottom = 28.dp)) { content() }
    }
}

/** A menu over the player, centred over its button at [anchorX] (px from the player's left; kept [edge] inside it), growing out of it. */
@Composable
private fun Popover(modifier: Modifier, anchorX: Float?, edge: Dp, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    // D-pad: focus moves onto the menu's first item when it opens (it stayed on the button below);
    // Back / Escape closes the menu instead of leaving the player.
    val enter = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { enter.requestFocus() } }
    val grow = remember { Animatable(0f) }
    LaunchedEffect(Unit) { grow.animateTo(1f, tween(150)) }
    val pivot = remember { floatArrayOf(0.5f) } // where the button is across the menu, for the grow
    Column(
        modifier
            .layout { m, c ->
                val p = m.measure(c.copy(minWidth = 0))
                val pad = edge.roundToPx()
                val x = if (anchorX == null) pad else (anchorX - p.width / 2f).toInt().coerceIn(pad, (c.maxWidth - p.width - pad).coerceAtLeast(pad))
                pivot[0] = if (anchorX == null) 0.5f else ((anchorX - x) / p.width).coerceIn(0f, 1f)
                layout(c.maxWidth, p.height) { p.place(x, 0) }
            }
            .graphicsLayer {
                val s = 0.85f + 0.15f * grow.value
                scaleX = s; scaleY = s; alpha = grow.value
                transformOrigin = TransformOrigin(pivot[0], 1f)
            }
            // Focus stays inside an open menu: the arrows can't wander onto the buttons behind it.
            .focusRequester(enter).focusProperties { onExit = { cancelFocusChange() } }.focusGroup()
            .onPreviewKeyEvent { e ->
                // Acts on key-up and swallows both halves: acting on key-down rebuilds the menu (Sources levels), the
                // key-up then lands outside it and Android turns it into a second Back that closes the whole menu.
                if (e.key == Key.Back || e.key == Key.Escape) { if (e.type == KeyEventType.KeyUp) onDismiss(); true } else false
            }
            .widthIn(min = 220.dp, max = 280.dp).heightIn(max = 360.dp).clip(RoundedCornerShape(14.dp))
            .background(Z.bg.copy(alpha = 0.96f)).verticalScroll(rememberScrollState()).padding(6.dp),
    ) { content() }
}

@Composable
private fun MenuItem(icon: ImageVector?, label: String, tint: Color = Z.text, detail: String = "", trailingLabel: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().focusRing(RoundedCornerShape(10.dp), lift = 1f).clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f)) {
            Text(label, color = tint, fontWeight = FontWeight.Medium)
            if (detail.isNotEmpty()) Text(detail, color = Z.textMuted, fontSize = 13.sp)
        }
        if (trailingLabel != null) {
            Spacer(Modifier.width(8.dp))
            Text(trailingLabel, color = Z.textMuted, fontSize = 13.sp, maxLines = 1)
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(label, color = Z.textMuted, modifier = Modifier.width(104.dp))
        Text(value, color = Z.text, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Label(text: String) =
    Text(text, color = Z.textMuted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 2.dp))

/** 4K / FHD / HD / SD from the decoded picture. Width counts too: a 1920x800 widescreen film is still FHD. */
internal fun qualityTier(size: Pair<Int, Int>?): String? {
    val (w, h) = size ?: return null
    return when {
        w >= 3200 || h >= 1800 -> "4K"
        w >= 1800 || h >= 1000 -> "FHD"
        w >= 1200 || h >= 700 -> "HD"
        else -> "SD"
    }
}

@Composable
private fun ControlIcon(icon: ImageVector, label: String, size: Dp, selected: Boolean = false, badge: String? = null,
                        modifier: Modifier = Modifier, onClick: () -> Unit) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier.size(size).onFocusChanged { focused = it.isFocused }.focusRing(RoundedCornerShape(10.dp), lift = 1.06f).clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color.White.copy(alpha = 0.18f) else Color.Transparent)
            .hoverable(source).clickable(source, androidx.compose.material3.ripple(), onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (badge == null) Icon(icon, label, tint = Color.White, modifier = Modifier.size(size * 0.55f))
        else {
            val two = '\n' in badge // "4K\nHDR": the tier over HDR
            val fs = with(androidx.compose.ui.platform.LocalDensity.current) { (size * if (two) 0.2f else if (badge.length > 2) 0.27f else 0.33f).toSp() }
            Text(badge, color = Color.White, fontWeight = FontWeight.ExtraBold, maxLines = 2, fontSize = fs, lineHeight = fs * 1.05f,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.border(1.5.dp, Color.White, RoundedCornerShape(4.dp)).padding(horizontal = 3.dp, vertical = 1.dp))
        }
        // What the button does, above it: on mouse hover, and on D-pad focus (TV). Hidden while its menu is open.
        if ((hovered || focused) && !selected) {
            androidx.compose.ui.window.Popup(popupPositionProvider = AboveAnchor,
                properties = androidx.compose.ui.window.PopupProperties(focusable = false)) {
                Text(label, color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Z.bg.copy(alpha = 0.92f))
                        .padding(horizontal = 10.dp, vertical = 5.dp))
            }
        }
    }
}

/**
 * Volume in the control row: the speaker (mute) and a short slider. Mouse / touch: drag it. D-pad: one stop in the row;
 * moving along the row never changes the volume. OK picks the slider up (it lights up), then Left/Right (or Up/Down)
 * turn it; OK or Back puts it down.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun VolumeInline(model: AppModel, size: Dp, width: Dp, poke: () -> Unit) {
    var v by remember { mutableFloatStateOf(model.player.volume / 100f) }
    var editing by remember { mutableStateOf(false) }
    val muted = model.player.muted
    fun set(x: Float) { v = x.coerceIn(0f, 1f); model.player.volume = (v * 100).toInt(); model.player.muted = false; poke() }
    val colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = if (editing) Z.focus else Color.White,
        inactiveTrackColor = Color.White.copy(alpha = 0.22f))
    val noFocus = Modifier.focusProperties { canFocus = false } // the whole control is the one D-pad stop
    Row(
        Modifier.height(size)
            .onFocusChanged { if (!it.isFocused) editing = false }
            .onPreviewKeyEvent { e ->
                val down = e.type == KeyEventType.KeyDown
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { if (down) { editing = !editing; poke() }; true }
                    // Back puts the slider down, not the player away (both halves swallowed, like the menus).
                    Key.Back, Key.Escape -> if (editing) { if (!down) editing = false; true } else false
                    Key.DirectionLeft, Key.DirectionDown -> if (editing) { if (down) set(v - 0.05f); true } else false
                    Key.DirectionRight, Key.DirectionUp -> if (editing) { if (down) set(v + 0.05f); true } else false
                    else -> false
                }
            }
            .focusRing(RoundedCornerShape(10.dp), lift = 1.04f).clip(RoundedCornerShape(10.dp))
            .background(if (editing) Color.White.copy(alpha = 0.18f) else Color.Transparent)
            .focusable(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(noFocus.size(size).clip(RoundedCornerShape(10.dp)).clickable { model.player.muted = !muted; poke() }, contentAlignment = Alignment.Center) {
            Icon(if (muted || v == 0f) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp, if (muted) "Unmute" else "Mute",
                tint = Color.White, modifier = Modifier.size(size * 0.55f))
        }
        Slider(
            value = if (muted) 0f else v, onValueChange = ::set, colors = colors,
            thumb = { Box(Modifier.size(if (editing) 14.dp else 10.dp).clip(RoundedCornerShape(50)).background(Color.White)) },
            track = { st ->
                SliderDefaults.Track(sliderState = st, modifier = Modifier.height(3.dp), colors = colors, thumbTrackGapSize = 0.dp, drawStopIndicator = null)
            },
            modifier = noFocus.width(width).padding(end = 10.dp),
        )
    }
}

/** Centred above the button, 8 px clear of it, kept on screen. */
private object AboveAnchor : androidx.compose.ui.window.PopupPositionProvider {
    override fun calculatePosition(anchorBounds: androidx.compose.ui.unit.IntRect, windowSize: androidx.compose.ui.unit.IntSize,
                                   layoutDirection: androidx.compose.ui.unit.LayoutDirection, popupContentSize: androidx.compose.ui.unit.IntSize) =
        androidx.compose.ui.unit.IntOffset(
            (anchorBounds.left + (anchorBounds.width - popupContentSize.width) / 2).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            (anchorBounds.top - popupContentSize.height - 8).coerceAtLeast(0),
        )
}

/**
 * D-pad / arrow-key scrubbing: each Left/Right press moves [target] (10 s, bigger steps while held), and the
 * player seeks once, shortly after the last press — no stutter from a seek per press. Shared by the player
 * screen (a press while the controls are hidden starts scrubbing) and the seek bar (which carries it on).
 */
class SeekScrub {
    var target by mutableStateOf<Long?>(null)
    private var held = 0
    fun nudge(model: AppModel, forward: Boolean) {
        val dur = model.player.durationMs()
        if (dur <= 0) { model.player.seekTo(model.player.positionMs() + if (forward) 10_000 else -10_000); return }
        held++
        val step = when { held > 20 -> 60_000L; held > 8 -> 30_000L; else -> 10_000L }
        target = ((target ?: model.player.positionMs()) + if (forward) step else -step).coerceIn(0, dur)
    }
    fun release() { held = 0 }
    fun commit(model: AppModel) { target?.let { model.player.seekTo(it) }; target = null; held = 0 }
}

/** Minimal seek: small times either side of a thin line with a small dot; sits in the control row. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun SeekInline(model: AppModel, item: Playable, modifier: Modifier, poke: () -> Unit,
                       scrub: SeekScrub = remember { SeekScrub() }, focus: androidx.compose.ui.focus.FocusRequester? = null) {
    // Start from the player's numbers so the bar exists (and can take D-pad focus) the moment it's shown.
    var pos by remember { mutableStateOf(model.player.positionMs()) }
    var dur by remember { mutableStateOf(model.player.durationMs()) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    var focused by remember { mutableStateOf(false) }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val target = scrub.target
    LaunchedEffect(item.url) {
        while (true) { if (!dragging && scrub.target == null) { pos = model.player.positionMs(); dur = model.player.durationMs() }; kotlinx.coroutines.delay(500) }
    }
    // One seek, 700 ms after the last press (each press restarts the wait).
    LaunchedEffect(target) { if (target != null) { kotlinx.coroutines.delay(700); pos = target; scrub.commit(model) } }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { scrub.commit(model) } } // controls faded mid-scrub
    val colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Z.focus, inactiveTrackColor = Color.White.copy(alpha = 0.22f))
    val shown = when { dragging -> (dragValue * dur).toLong(); target != null -> target; else -> pos }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        val time = MaterialTheme.typography.labelMedium
        Text(hms(shown), color = if (target != null) Z.focus else Color.White, style = time, fontWeight = if (target != null) FontWeight.Bold else null)
        Slider(
            enabled = dur > 0,
            value = if (dur > 0) (shown.toFloat() / dur).coerceIn(0f, 1f) else 0f,
            onValueChange = { dragging = true; dragValue = it; poke() },
            onValueChangeFinished = { model.player.seekTo((dragValue * dur).toLong()); pos = (dragValue * dur).toLong(); dragging = false },
            colors = colors,
            thumb = { Box(Modifier.size(if (dragging || focused) 14.dp else 10.dp).clip(RoundedCornerShape(50)).background(Color.White)) },
            track = { st ->
                SliderDefaults.Track(sliderState = st, modifier = Modifier.height(if (focused) 5.dp else 3.dp), colors = colors,
                    thumbTrackGapSize = 0.dp, drawStopIndicator = null)
            },
            modifier = Modifier.weight(1f).padding(horizontal = 10.dp).height(24.dp)
                .let { if (focus != null) it.focusRequester(focus) else it }
                .onFocusChanged { focused = it.isFocused || it.hasFocus }
                // TV remote / arrows: the Slider's own key handling moves 1% per press (~1 min on a movie) and
                // also eats Up/Down, trapping focus on the bar. Take the keys first: Left/Right scrub, Up leaves,
                // OK seeks now (or plays/pauses).
                .onPreviewKeyEvent { e ->
                    val down = e.type == KeyEventType.KeyDown
                    when (e.key) {
                        Key.DirectionLeft, Key.DirectionRight -> {
                            if (down) { scrub.nudge(model, e.key == Key.DirectionRight); poke() } else scrub.release()
                            true
                        }
                        Key.DirectionUp -> { if (down) focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Up); true }
                        // The buttons are below the bar now.
                        Key.DirectionDown -> { if (down) focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Down); true }
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                            if (down) { if (scrub.target != null) { pos = scrub.target!!; scrub.commit(model) } else model.player.togglePause(); poke() }
                            true
                        }
                        else -> false
                    }
                }
                .focusRing(RoundedCornerShape(12.dp), lift = 1f),
        )
        Text(if (dur > 0) "-" + hms((dur - shown).coerceAtLeast(0)) else "--:--", color = Z.textMuted, style = time)
    }
}
