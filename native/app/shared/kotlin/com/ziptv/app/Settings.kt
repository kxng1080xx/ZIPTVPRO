package com.ziptv.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.runtime.collectAsState
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.SortByAlpha
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.SportsBasketball
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.rounded.Stream
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Minimize
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Link
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Section(val title: String, val icon: ImageVector) {
    Account("Account & Playlists", Icons.Rounded.Person),
    Playback("Playback", Icons.Rounded.PlayCircle),
    Downloads("Downloads", Icons.Rounded.Download),
    Network("Network", Icons.Rounded.Wifi),
    Application("Application", Icons.Rounded.Apps),
    About("About", Icons.Rounded.Info),
}

private fun sections(model: AppModel) = Section.entries.filter { it != Section.Downloads || model.downloads.supported }

/** v9 layout: sections on the left, cards on the right. Phones: section list, tap to open. TV: [TvSettings]. */
@Composable
fun SettingsScreen(model: AppModel) {
    if (LocalDevice.current == DeviceClass.Tv) return TvSettings(model)
    val wide = LocalWide.current
    var section by remember { mutableStateOf<Section?>(if (model.downloadsFor != null) Section.Downloads else if (wide) Section.Account else null) }
    if (wide && section == null) section = Section.Account
    model.platform.BackHandler(enabled = !wide && section != null) { section = null }

    if (wide) {
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.width(240.dp).fillMaxHeight().padding(horizontal = 12.dp)) {
                Text("Settings", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 16.dp))
                sections(model).forEach { s ->
                    val on = s == section
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 2.dp).focusRing(RoundedCornerShape(12.dp), lift = 1.01f)
                            .clip(RoundedCornerShape(12.dp)).background(if (on) Z.activeTint else SolidColor(Color.Transparent))
                            .clickable { section = s }.padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(s.icon, null, tint = if (on) Z.focus else Z.textMuted, modifier = Modifier.size(20.dp))
                        Text(s.title, Modifier.padding(start = 12.dp), fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (on) Z.text else Z.textMuted)
                    }
                }
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(Z.outline))
            AnimatedContent(section, transitionSpec = {
                (fadeIn() + slideInHorizontally { it / 12 }) togetherWith fadeOut()
            }, modifier = Modifier.weight(1f)) { s -> s?.let { SectionPage(model, it, back = null) } }
        }
    } else {
        AnimatedContent(section, transitionSpec = {
            if (targetState != null) (fadeIn() + slideInHorizontally { it / 4 }) togetherWith fadeOut()
            else fadeIn() togetherWith (fadeOut() + slideOutHorizontally { it / 4 })
        }) { s ->
            if (s == null) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp)) {
                    Text("Settings", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(top = 8.dp, bottom = 12.dp))
                    Card {
                        sections(model).forEachIndexed { i, sec ->
                            if (i > 0) Divider()
                            SettingRow(sec.icon, sec.title, null, onClick = { section = sec }) {
                                Icon(Icons.Rounded.ChevronRight, null, tint = Z.textMuted)
                            }
                        }
                    }
                }
            } else SectionPage(model, s, back = { section = null })
        }
    }
}

/** Inside a TV's overscan-safe area (5% of the 960dp-wide 10-foot canvas). */
private val TV_SAFE = 48.dp

/**
 * TV: the sections are pills under the app's own pill bar, so the remote only ever goes up / down between bar,
 * sections and page, and left / right along a row. Landing on a section opens it (no OK); coming back up from
 * the page returns to the section it shows (focusRestorer), never a neighbour that would switch the page.
 */
@Composable
private fun TvSettings(model: AppModel) {
    var section by remember { mutableStateOf(Section.Account) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = TV_SAFE, end = TV_SAFE, top = 6.dp, bottom = 4.dp).focusRestorer().focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            sections(model).forEach { s ->
                val on = s == section
                Row(
                    Modifier.focusRing(RoundedCornerShape(50)).onFocusChanged { if (it.isFocused) section = s }
                        .clip(RoundedCornerShape(50)).background(if (on) Z.accentGradient else SolidColor(Z.surfaceHigh))
                        .clickable { section = s }.padding(start = 16.dp, end = 20.dp, top = 11.dp, bottom = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(s.icon, null, tint = if (on) Color.White else Z.textMuted, modifier = Modifier.size(20.dp))
                    Text(s.title, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleMedium,
                        color = if (on) Color.White else Z.textMuted)
                }
            }
        }
        AnimatedContent(section, transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(90)) },
            modifier = Modifier.weight(1f)) { s -> SectionPage(model, s, back = null, tv = true) }
    }
}

@Composable
private fun SectionPage(model: AppModel, s: Section, back: (() -> Unit)?, tv: Boolean = false) {
    val scroll = rememberScrollState()
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val scope = rememberCoroutineScope()
    Column(
        Modifier.fillMaxSize()
            // TV: text after the last button (notes, the QR code) can't take focus, so Down past it scrolls instead.
            .then(if (!tv) Modifier else Modifier.onKeyEvent { e ->
                val down = when (e.key) { Key.DirectionDown -> true; Key.DirectionUp -> false; else -> return@onKeyEvent false }
                if (e.type == KeyEventType.KeyDown &&
                    !focusManager.moveFocus(if (down) FocusDirection.Down else FocusDirection.Up))
                    scope.launch { scroll.animateScrollBy(if (down) 260f else -260f) }
                true
            })
            .verticalScroll(scroll)
            .padding(horizontal = if (tv) TV_SAFE else if (back == null) 28.dp else 14.dp).padding(bottom = 32.dp)
            .widthIn(max = if (tv) 860.dp else 760.dp),
    ) {
        // TV: the selected pill already names the page.
        if (!tv) Row(Modifier.padding(top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            back?.let { IconAction(Icons.Rounded.ArrowBack, "Back", onClick = it) }
            Text(s.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
        when (s) {
            Section.Account -> AccountSection(model)
            Section.Playback -> PlaybackSection(model)
            Section.Downloads -> DownloadsSection(model)
            Section.Network -> NetworkSection(model)
            Section.Application -> ApplicationSection(model)
            Section.About -> AboutSection(model)
        }
    }
}

/** Playlists, profiles, and what this device is linked to. Rows are only names; tapping one unfolds what can be done with it, one at a time. */
@Composable
private fun AccountSection(model: AppModel) {
    var open by remember { mutableStateOf<String?>(null) }
    var step by remember { mutableStateOf<String?>(null) } // inside the open one: "edit" or "remove"
    fun toggle(key: String?) { open = if (open == key) null else key; step = null }
    LaunchedEffect(model.playlists) { model.loadAccounts() }
    LaunchedEffect(Unit) { model.refreshCloud() } // paired from the other device? show it now

    Group("Playlists") {
        model.playlists.forEachIndexed { i, p ->
            if (i > 0) Divider(16.dp)
            val on = model.active?.id == p.id
            // The provider's own expiry, checked when this page opens; else the one set on /connect.
            val exp = model.accounts[p.id]?.expiresAt?.let { shortDate(it) } ?: model.device?.expiresAt?.let { shortDate(it) }
            PlainRow(p.name, exp?.let { "Expires $it" }, open == p.id, open == null, checked = on && model.playlists.size > 1) { toggle(p.id) }
            Fold(open == p.id) {
                when (step) {
                    "edit" -> TakesFocus { PlaylistEditor(model, p) { toggle(null) } }
                    "remove" -> Confirm("Only your provider can add it back.", "Remove", { step = null }) { toggle(null); model.remove(p) }
                    else -> Chips {
                        if (on) { if (!p.noProvider) Chip("Refresh", false) { toggle(null); model.sync(background = false) } }
                        else Chip("Switch", true) { toggle(null); model.open(p) }
                        if (!p.noProvider) Chip("Edit", false) { step = "edit" }
                        Chip("Remove", false) { step = "remove" }
                    }
                }
            }
        }
        if (model.playlists.size > 1) {
            Divider(16.dp)
            PlainRow("Remove all", null, open == "all", open == null, tint = Z.live) { toggle("all") }
            Fold(open == "all") {
                Confirm("Only your provider can add them back.", "Remove all", { toggle(null) }) {
                    toggle(null)
                    model.removeAll { err -> model.error = err?.let { "Could not reach the server: $it" } ?: "All playlists removed" }
                }
            }
        }
    }

    // Everyone in the household has their own Continue watching, favorites and lists.
    val profiles = model.profiles
    GroupTitle("Profiles")
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        profiles.list.forEach { who ->
            ProfileTile(who.name, open == who.id + PROFILE, open == null, checked = who.id == profiles.active && profiles.several, { toggle(who.id + PROFILE) }) { ProfileBadge(who, 56.dp) }
        }
        if (profiles.list.size < Profiles.MAX) ProfileTile("Add", open == PROFILE + PROFILE, open == null, false, { toggle(PROFILE + PROFILE) }) {
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(Z.surfaceHigh), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Add, null, tint = Z.textMuted) }
        }
    }
    if (open == PROFILE + PROFILE) Card { Box(Modifier.padding(16.dp)) { NameField("", "Add") { if (profiles.add(it)) toggle(null) else model.error = "That name is taken" } } }
    profiles.list.firstOrNull { it.id + PROFILE == open }?.let { who ->
        Card {
            Box(Modifier.padding(16.dp)) {
                when {
                    step == "remove" -> Confirm("Their history and favorites go too.", "Delete", { step = null }) { toggle(null); model.removeProfile(who.id) }
                    step == "edit" || !profiles.several -> NameField(who.name, "Save") { profiles.rename(who.id, it); toggle(null) }
                    else -> Chips {
                        if (who.id != profiles.active) Chip("Switch", true) { toggle(null); model.switchProfile(who.id) }
                        Chip("Rename", false) { step = "edit" }
                        if (who.id.isNotEmpty()) Chip("Delete", false) { step = "remove" }
                    }
                }
            }
        }
    }

    val scope = rememberCoroutineScope()
    Group("Connect") {
        val companion = model.device?.companion
        PlainRow(if (companion != null) "Paired with ${companion.label ?: companion.deviceId}" else "Share Continue watching", null, open == "pair", open == null) { toggle("pair") }
        Fold(open == "pair") {
            if (companion != null) Chips {
                Chip("Unpair", false) {
                    toggle(null)
                    scope.launch {
                        val err = withContext(Dispatchers.IO) { runCatching { model.cloud.unpair() }.exceptionOrNull()?.message }
                        model.error = err ?: "Unpaired"
                    }
                }
            } else CodeField("Other device's code", "Pair", 8, 4) { code ->
                scope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { model.cloud.pair(code) } }
                    model.error = r.fold({ toggle(null); "Paired with ${it.label ?: it.deviceId}" }, { it.message ?: "Pairing failed" })
                }
            }
        }
        Divider(16.dp)
        PlainRow("Join a Watch Together room", null, open == "room", open == null) { toggle("room") }
        if (open == "room") Box(Modifier.padding(top = 12.dp)) { WatchJoinField(model) { toggle(null) } }
    }
}

/** Marks a profile's key in the page's open row (its id may be empty); doubled = adding one. */
private const val PROFILE = "@profile"

/** Remote / keyboard: folding this up gives it the focus back, unless another one was opened instead ([idle] = none is). */
@Composable
private fun Modifier.regainsFocus(open: Boolean, idle: Boolean): Modifier {
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    var was by remember { mutableStateOf(false) }
    val touch = LocalDevice.current == DeviceClass.Touch
    LaunchedEffect(open) { if (was && idle && !touch) { kotlinx.coroutines.delay(50); runCatching { focus.requestFocus() } }; was = open }
    return focusRequester(focus)
}

@Composable
private fun PlainRow(title: String, line: String?, open: Boolean, idle: Boolean, checked: Boolean = false, tint: Color = Z.text, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().regainsFocus(open, idle).focusRing(RoundedCornerShape(12.dp), lift = 1f).clickable(onClick = onClick).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            line?.let { Text(it, Modifier.padding(top = 2.dp), color = Z.textMuted, style = MaterialTheme.typography.bodyMedium) }
        }
        if (checked) Icon(Icons.Rounded.CheckCircle, "In use", Modifier.padding(horizontal = 12.dp).size(20.dp), tint = Z.focus)
        Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (open) "Collapse" else "Expand", tint = Z.textMuted)
    }

@Composable
private fun Fold(open: Boolean, content: @Composable () -> Unit) =
    AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp)) { content() }
    }

@Composable
private fun Chips(content: @Composable () -> Unit) = TakesFocus { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() } }

/** Remote / keyboard: what just unfolded or replaced the pressed button gets focus (the button is gone, and focus with it). */
@Composable
private fun TakesFocus(content: @Composable () -> Unit) {
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    if (LocalDevice.current != DeviceClass.Touch) LaunchedEffect(Unit) { kotlinx.coroutines.delay(50); runCatching { focus.requestFocus() } }
    Box(Modifier.focusRequester(focus).focusGroup()) { content() }
}

/** "Are you sure": what's lost, then Cancel and the action in red. */
@Composable
private fun Confirm(text: String, action: String, onCancel: () -> Unit, onYes: () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(text, color = Z.textMuted)
    Chips {
        Chip("Cancel", false, onCancel)
        Text(action, color = Color.White, style = MaterialTheme.typography.labelLarge, modifier = Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50))
            .background(DANGER).clickable(onClick = onYes).padding(horizontal = 16.dp, vertical = 10.dp))
    }
}

/** [Z.live], dark enough for white text. */
private val DANGER = Color(0xFFB91C1C)

@Composable
private fun ProfileTile(name: String, open: Boolean, idle: Boolean, checked: Boolean, onClick: () -> Unit, badge: @Composable () -> Unit) =
    Column(Modifier.regainsFocus(open, idle).focusRing(RoundedCornerShape(14.dp), lift = 1f).clip(RoundedCornerShape(14.dp)).background(if (open) Z.surfaceHigh else Color.Transparent)
        .clickable(onClick = onClick).padding(8.dp).width(64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        badge()
        Text(name, Modifier.padding(top = 8.dp), color = if (checked) Z.focus else Z.text, fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
            style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }

@Composable
private fun NameField(initial: String, action: String, onDone: (String) -> Unit) = InputRow("Name", initial, action, { it.take(20) }, { it.isNotBlank() }, onDone)

@Composable
private fun CodeField(label: String, action: String, max: Int, min: Int, onDone: (String) -> Unit) = InputRow(label, "", action, { it.uppercase().take(max) }, { it.length >= min }, onDone)

@Composable
private fun InputRow(label: String, initial: String, action: String, clean: (String) -> String, ok: (String) -> Boolean, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    TakesFocus { Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(text, { text = clean(it) }, singleLine = true, label = { Text(label) }, keyboardOptions = tvKeyboard(),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Z.focus, unfocusedBorderColor = Z.surfaceHigh),
            modifier = Modifier.weight(1f).okOpensKeyboard())
        Spacer(Modifier.width(10.dp))
        Chip(action, ok(text)) { if (ok(text)) onDone(text) }
    } }
}

@Composable
private fun PlaybackSection(model: AppModel) {
    Group("Live channels") {
        val hls = model.userVersion.let { model.user?.setting("stream_format") == "m3u8" }
        SettingRow(Icons.Rounded.Stream, "Stream format", if (hls) "HLS (.m3u8)" else "MPEG-TS (.ts) · recommended") {
            Chip("TS", !hls) { model.setSetting("stream_format", null) }
            Spacer(Modifier.width(6.dp))
            Chip("HLS", hls) { model.setSetting("stream_format", "m3u8") }
        }
    }
    Text("Switch to HLS if channels won't start on your provider. Applies to the next channel you open.",
        color = Z.textMuted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp))
    Group("Movies & series") {
        val lang = model.userVersion.let { model.audioLanguage }
        SettingRow(Icons.Rounded.Translate, "Audio language", com.ziptv.sources.SourceLanguage.labelOf(lang))
        Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            com.ziptv.sources.SourceLanguage.OPTIONS.forEach { (code, name) -> Chip(name, code == lang) { model.setAudioLanguage(code) } }
        }
    }
    Group("Sleep timer") {
        val left = model.sleepAt?.let { ((it - System.currentTimeMillis()) / 60_000).coerceAtLeast(0) }
        SettingRow(Icons.Rounded.Bedtime, "Stop playback after", left?.let { "$it min left" } ?: "Off")
        Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip("Off", left == null) { model.setSleepTimer(null) }
            listOf(15, 30, 60, 90, 120).forEach { m -> Chip("$m min", false) { model.setSleepTimer(m) } }
        }
    }
    if (model.player.filters) Group(null) {
        val deint = model.userVersion.let { model.user?.setting("deinterlace") == "1" }
        SettingRow(Icons.Rounded.Bolt, "Deinterlace (60fps)", "Smoother sports and news on interlaced channels",
            onClick = { model.toggleDeinterlace() }) {
            Switch(checked = deint, onCheckedChange = null,
                colors = SwitchDefaults.colors(checkedTrackColor = Z.accent, checkedThumbColor = Color.White))
        }
        Divider()
        val up = model.userVersion.let { model.user?.setting("upscale") == "1" }
        SettingRow(Icons.Rounded.HighQuality, "Upscaler", if (model.player.anime4kSupported) "Sharper picture on SD and 720p; Anime4K on the Anime tab. Uses more processing power"
            else "Sharper picture on SD and 720p channels. Uses more processing power",
            onClick = { model.toggleUpscale() }) {
            Switch(checked = up, onCheckedChange = null,
                colors = SwitchDefaults.colors(checkedTrackColor = Z.accent, checkedThumbColor = Color.White))
        }
        if (model.player.anime4kSupported) {
            Divider()
            val a4k = model.userVersion.let { model.user?.setting("anime4k") == "1" }
            SettingRow(Icons.Rounded.AutoAwesome, "Anime4K", "Crisper line art on anime and cartoons. Uses more processing power",
                onClick = { model.toggleAnime4k() }) {
                Switch(checked = a4k, onCheckedChange = null,
                    colors = SwitchDefaults.colors(checkedTrackColor = Z.accent, checkedThumbColor = Color.White))
            }
        }
        if (model.webTabs.isNotEmpty()) {
            Divider()
            SettingRow(Icons.Rounded.Block, "Ad blocker", "Web tabs", onClick = { model.toggleAdblock() }) {
                Switch(checked = model.adblockOn, onCheckedChange = null,
                    colors = SwitchDefaults.colors(checkedTrackColor = Z.accent, checkedThumbColor = Color.White))
            }
        }
    }
}

/** Everything saved on this phone (all playlists): the room it takes, what's on its way, then what's here, episodes under their show. */
@Composable
internal fun DownloadsSection(model: AppModel) {
    val dl = model.downloads
    val used = dl.list.sumOf { it.bytes }
    val (saved, coming) = dl.list.partition { it.state == Download.State.Done }
    var asking by remember { mutableStateOf<Download?>(null) }
    var clearing by remember { mutableStateOf<Boolean?>(null) } // true = watched only, false = all
    var open by remember { mutableStateOf(model.downloadsFor) } // the show unfolded
    LaunchedEffect(Unit) { model.downloadsFor = null }

    Group(null) {
        if (dl.list.isEmpty()) Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.Download, null, tint = Z.textMuted, modifier = Modifier.size(40.dp))
            Text("No downloads", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Download a movie or episode from its page", Modifier.padding(top = 4.dp), color = Z.textMuted,
                style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        } else Column(Modifier.padding(16.dp)) {
            val free by androidx.compose.runtime.produceState(0L, used shr 26) { value = withContext(Dispatchers.IO) { dl.free() } } // looked up again every 64 MB
            Row(Modifier.fillMaxWidth()) {
                Text(gb(used), Modifier.weight(1f).alignByBaseline(), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                if (free > 0) Text("${gb(free)} free", Modifier.alignByBaseline(), color = Z.textMuted)
            }
            if (free > 0) DownloadBar(used.toFloat() / (used + free), Modifier.padding(top = 12.dp))
            Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (dl.list.any { it.watched }) Chip("Remove watched", false) { clearing = true }
                Chip("Remove all", false) { clearing = false }
            }
        }
    }

    for ((title, part) in listOf("Downloading" to coming, "Saved" to saved.asReversed())) if (part.isNotEmpty()) Group(title) {
        part.groupBy(Downloads::groupOf).entries.forEachIndexed { i, (key, all) ->
            if (i > 0) Divider(DOWNLOAD_TEXT)
            val d = all.first()
            if (d.item.kind != PlayKind.Episode) DownloadRow(dl, d, d.item.title, d.item.image) { asking = d }
            else {
                val id = "$title $key"
                val on = open == key || open == id
                val now = all.firstOrNull { it.state == Download.State.Running }
                ShowRow(d.item.image, Downloads.showOf(d), if (now != null) "${number(now)} · ${status(now)}" else showLine(all), now?.fraction, all.any { it.state == Download.State.Failed }, on) { open = if (on) null else id }
                if (on) all.groupBy { it.item.source?.season }.toList().sortedBy { it.first ?: 0 }.forEach { (season, eps) ->
                    Text(if (season == 0) "Specials" else "Season ${season ?: 1}", Modifier.padding(start = DOWNLOAD_TEXT, top = 10.dp, bottom = 2.dp),
                        color = Z.focus, style = MaterialTheme.typography.labelLarge)
                    eps.sortedBy { it.item.source?.episode ?: 0 }.forEach { e ->
                        DownloadRow(dl, e, listOfNotNull(e.item.source?.episode?.toString(), e.item.subtitle.ifBlank { null }).joinToString(". "), null) { asking = e }
                    }
                }
            }
        }
    }

    Group("Options") {
        SettingRow(Icons.Rounded.HighQuality, "Quality", "For new downloads")
        Row(Modifier.padding(start = 66.dp, end = 16.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(1080 to "Best", 720 to "720p", 480 to "480p").forEach { (h, label) -> Chip(label, dl.maxHeight == h) { dl.setQuality(h) } }
        }
        Divider()
        SettingRow(Icons.Rounded.AutoMode, "Smart downloads", "Swaps an episode you've finished for the next one", onClick = { dl.toggleSmart() }) {
            Switch(checked = dl.smart, onCheckedChange = null,
                colors = SwitchDefaults.colors(checkedTrackColor = Z.accent, checkedThumbColor = Color.White))
        }
        Divider()
        SettingRow(Icons.Rounded.SignalCellularAlt, "Use mobile data", null, onClick = { dl.toggleMobileData() }) {
            Switch(checked = dl.onMobileData, onCheckedChange = null,
                colors = SwitchDefaults.colors(checkedTrackColor = Z.accent, checkedThumbColor = Color.White))
        }
    }

    asking?.let { RemoveDownload(model, it) { asking = null } }
    clearing?.let { watchedOnly ->
        val going = dl.list.filter { !watchedOnly || it.watched }
        androidx.compose.material3.AlertDialog(onDismissRequest = { clearing = null }, containerColor = Z.surfaceHigh,
            title = { Text(if (watchedOnly) "Remove watched downloads?" else "Remove all downloads?", style = MaterialTheme.typography.titleLarge) },
            text = { Text("This frees ${gb(going.sumOf { it.bytes })}.", color = Z.textMuted) },
            confirmButton = { androidx.compose.material3.TextButton({ dl.removeAll(watchedOnly); clearing = null }) { Text("Remove", color = Z.live) } },
            dismissButton = { androidx.compose.material3.TextButton({ clearing = null }) { Text("Keep", color = Z.text) } })
    }
}

/** Where a download's text starts: past the 56dp picture. */
private val DOWNLOAD_TEXT = 82.dp

private fun number(d: Download) = d.item.source?.let { "S${it.season}E${it.episode}" } ?: d.item.title.substringAfterLast(" · ")

/** A movie ([image]) or an episode under its show (none). Tap plays it, or tries a failed one again. */
@Composable
private fun DownloadRow(dl: Downloads, d: Download, title: String, image: String?, onRemove: () -> Unit) {
    val done = d.state == Download.State.Done
    val failed = d.state == Download.State.Failed
    DownloadLine(image, d.item.kind != PlayKind.Episode, title, status(d), failed, d.fraction.takeIf { it > 0f && !done && !failed },
        onClick = if (done) ({ dl.play(d) }) else if (failed) ({ dl.retry(d) }) else null) {
        IconAction(if (done) Icons.Rounded.Delete else Icons.Rounded.Close, (if (done) "Remove " else "Cancel ") + d.item.title, Z.textMuted, onRemove)
    }
}

@Composable
private fun ShowRow(image: String?, title: String, line: String, fraction: Float?, failed: Boolean, open: Boolean, onClick: () -> Unit) =
    DownloadLine(image, true, title, line, failed, fraction?.takeIf { it > 0f }, onClick) {
        Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (open) "Collapse" else "Expand", tint = Z.textMuted, modifier = Modifier.padding(10.dp))
    }

@Composable
private fun DownloadLine(image: String?, picture: Boolean, title: String, line: String, failed: Boolean, fraction: Float?, onClick: (() -> Unit)?, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.focusRing(RoundedCornerShape(12.dp), lift = 1f).clickable(onClick = onClick) else Modifier)
        .padding(start = if (picture) 12.dp else DOWNLOAD_TEXT, end = 6.dp, top = if (picture) 10.dp else 6.dp, bottom = if (picture) 10.dp else 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (picture) Box(Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)).background(Z.surfaceHigh), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Movie, null, tint = Z.textMuted, modifier = Modifier.size(22.dp))
            if (!image.isNullOrBlank()) coil3.compose.AsyncImage(image, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        }
        Column(Modifier.weight(1f).padding(start = if (picture) 14.dp else 0.dp, end = 6.dp)) {
            Text(title, fontWeight = if (picture) FontWeight.SemiBold else FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(line, Modifier.padding(top = 2.dp), color = if (failed) Z.live else Z.textMuted, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            fraction?.let { DownloadBar(it, Modifier.padding(top = 8.dp)) }
        }
        trailing()
    }
}

@Composable
private fun DownloadBar(fraction: Float, modifier: Modifier) =
    Box(modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)).background(Z.surfaceHigh)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(Z.accentGradient))
    }

@Composable
private fun NetworkSection(model: AppModel) {
    val d = model.device
    Group("Cloud") {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Rounded.Cloud)
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text("Device code", color = Z.textMuted, style = MaterialTheme.typography.labelMedium)
                Text(model.cloud.deviceCode(), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
                    fontSize = 22.sp, color = Z.focus, letterSpacing = 3.sp)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(d?.status?.replaceFirstChar { it.uppercase() } ?: "Offline", fontWeight = FontWeight.SemiBold,
                    color = if (d == null) Z.live else Z.text)
                d?.expiresAt?.let { Text("Expires ${shortDate(it)}", color = Z.textMuted, style = MaterialTheme.typography.labelMedium) }
            }
        }
    }
    Text("Enter this code on the ZIPTV Pro website to send playlists to this device.", color = Z.textMuted,
        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp))
    model.remoteHost?.let { host ->
        Group("Phones") {
            SettingRow(Icons.Rounded.Smartphone, if (host.paired == 0) "No phones connected" else if (host.paired == 1) "1 phone can connect" else "${host.paired} phones can connect",
                "In ZIPTV Pro on your phone, tap the cast icon") {
                if (host.paired > 0) Chip("Forget", false) { host.forgetPhones() }
            }
        }
    }
    // v9's Smart TV Access: any TV browser on this Wi-Fi (Samsung, LG...) opens the app served from here.
    // PC and phones/tablets; not on a TV box (it is the TV).
    if (model.platform.device != DeviceClass.Tv) {
        Group("Smart TV access") {
            val url = remember { model.lan.tvUrl() }
            val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
            var copied by remember(url) { mutableStateOf(false) }
            androidx.compose.runtime.LaunchedEffect(copied) { if (copied) { kotlinx.coroutines.delay(1500); copied = false } }
            SettingRow(Icons.Rounded.Tv, url ?: "Unavailable",
                if (url == null) "Couldn't start the TV server" else if (copied) "Copied" else "Copy the address to open in your TV's browser",
                onClick = url?.let { address -> { clipboard.setText(androidx.compose.ui.text.AnnotatedString(address)); copied = true } })
        }
        Text(if (model.platform.device == DeviceClass.Desktop) "Works while ZIPTV Pro is open on this device. Recordings started on the TV are saved here."
            else "Open the address in your TV's web browser. Movies stream straight to the TV; once the TV is in use you can lock this phone or use other apps.", color = Z.textMuted,
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp))
    }
    model.platform.tunnel?.let { AwayFromHome(model, it) }
}

/** v9's share tunnel: the Smart TV page on a private internet link, for watching off this Wi-Fi. */
@Composable
private fun AwayFromHome(model: AppModel, t: ShareTunnel) {
    val url by t.url.collectAsState()
    val note by t.note.collectAsState()
    val on = url != null
    val link = url?.takeIf { it.isNotEmpty() }?.let { model.lan.shareLink(it) }
    Group("Watch away from home") {
        SettingRow(Icons.Rounded.Public, "Private internet link",
            note ?: when { link != null -> "On"; on -> "Connecting…"; else -> "Watch this library from anywhere, in any browser" },
            onClick = { if (on) t.stop() else t.start(model.lan.port().toInt()) }) {
            Switch(checked = on, onCheckedChange = null,
                colors = SwitchDefaults.colors(checkedTrackColor = Z.accent, checkedThumbColor = Color.White))
        }
        if (link != null) {
            Divider()
            val clip = androidx.compose.ui.platform.LocalClipboardManager.current
            var copied by remember(link) { mutableStateOf(false) }
            SettingRow(Icons.Rounded.Link, link, "Open it on your phone or any browser. A new link each time the app starts",
                onClick = { clip.setText(androidx.compose.ui.text.AnnotatedString(link)); copied = true }) {
                Text(if (copied) "Copied" else "Copy", color = Z.focus, style = MaterialTheme.typography.labelLarge)
            }
            Divider()
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                QrImage(link, Modifier.size(168.dp))
                Text("Or scan this with your phone's camera", Modifier.padding(start = 20.dp), color = Z.textMuted,
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    Text("Streams use this PC's internet upload and work while ZIPTV Pro is open here. Anyone with the link can watch, so only share it with people you trust.",
        color = Z.textMuted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp))
}

@Composable
private fun ApplicationSection(model: AppModel) {
    Group("Categories") {
        val az = model.userVersion.let { model.user?.setting("cat_sort") == "az" }
        SettingRow(Icons.Rounded.SortByAlpha, "Category order", if (az) "A – Z" else "Provider order") {
            Chip("Provider", !az) { model.setSetting("cat_sort", null) }
            Spacer(Modifier.width(6.dp))
            Chip("A – Z", az) { model.setSetting("cat_sort", "az") }
        }
    }
    Text("Long-press a category to pin it, a channel to favorite it${if (model.platform.canRecord) ", a show in the guide to record it" else ""}.",
        color = Z.textMuted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp))
    if (!model.isHiddenTab(Tab.Live)) Group("Home") {
        SettingRow(Icons.Rounded.SportsBasketball, "Game Day", "Today's games and the channels showing them", onClick = { model.setSetting("game_day", if (model.sports.on) "0" else null) }) {
            Switch(checked = model.sports.on, onCheckedChange = null,
                colors = SwitchDefaults.colors(checkedTrackColor = Z.accent, checkedThumbColor = Color.White))
        }
    }
    model.platform.autostart()?.let { initial ->
        var auto by remember { mutableStateOf(initial) }
        fun set(on: Boolean, min: Boolean) { model.platform.setAutostart(on, min); auto = model.platform.autostart() ?: auto }
        Group("Startup") {
            SettingRow(Icons.Rounded.PowerSettingsNew, "Run at startup", "Open ZIPTV Pro when Windows starts",
                onClick = { set(!auto.first, auto.second) }) {
                Switch(checked = auto.first, onCheckedChange = null,
                    colors = SwitchDefaults.colors(checkedTrackColor = Z.accent, checkedThumbColor = Color.White))
            }
            Divider()
            SettingRow(Icons.Rounded.Minimize, "Start minimized", "When opened at startup",
                onClick = { if (auto.first) set(true, !auto.second) }) {
                Switch(checked = auto.second, enabled = auto.first, onCheckedChange = null,
                    colors = SwitchDefaults.colors(checkedTrackColor = Z.accent, checkedThumbColor = Color.White))
            }
        }
    }
}

/** v9's About: version, platform, interface, device code (what support looks an install up by) and who to contact. */
@Composable
private fun AboutSection(model: AppModel) {
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val device = LocalDevice.current
    Group("ZIPTV Pro") {
        val os = System.getProperty("os.name").orEmpty()
        listOf(
            "Version" to model.platform.appVersion,
            "Platform" to when { os == "Tizen" -> "Samsung TV (Tizen)"; model.platform.cloudPlatform == "apk" -> "Android"; os.startsWith("Mac") -> "macOS (Desktop)"; else -> "Windows (Desktop)" },
            "Interface" to when (device) { DeviceClass.Tv -> "TV"; DeviceClass.Touch -> "Mobile"; DeviceClass.Desktop -> "Desktop" },
            "Device code" to remember { model.cloud.deviceCode() },
        ).forEach { (k, v) ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp)) {
                Text(k, Modifier.weight(1f), color = Z.textMuted)
                Text(v, fontWeight = FontWeight.SemiBold, fontFamily = if (k == "Device code") FontFamily.Monospace else null)
            }
        }
    }
    Group("Developer & support") {
        // A TV has no mail or phone app: there it's only to read.
        fun open(url: String): (() -> Unit)? = if (device == DeviceClass.Tv) null else ({ if (!model.platform.openUrl(url)) model.error = "No app here opens that" })
        SettingRow(Icons.Rounded.Person, "Leon Goulbourne", "Developer")
        Divider()
        SettingRow(Icons.Rounded.Email, "legoulbourne@gmail.com", "Email", onClick = open("mailto:legoulbourne@gmail.com"))
        Divider()
        SettingRow(Icons.Rounded.Phone, "876 467 9006", "Phone", onClick = open("tel:8764679006"))
    }
    if (model.platform.updatePlatform != "tizen") Group("Updates") {
        SettingRow(Icons.Rounded.SystemUpdate, if (checking) "Checking…" else "Check for updates",
            model.update?.let { "Version ${it.version} is available" } ?: "You're on ${model.platform.appVersion}",
            onClick = {
                if (!checking) {
                    checking = true
                    scope.launch {
                        val u = withContext(Dispatchers.IO) {
                            runCatching { com.ziptv.core.checkUpdate(model.platform.appVersion, model.platform.updatePlatform) }.getOrNull()
                        }
                        checking = false
                        model.update = u
                        if (u == null) model.error = "ZIPTV Pro is up to date"
                    }
                }
            })
        var crash by remember { mutableStateOf(CrashLog.read()) }
        crash?.let { report ->
            val clip = androidx.compose.ui.platform.LocalClipboardManager.current
            var copied by remember { mutableStateOf(false) }
            Divider()
            SettingRow(Icons.Rounded.BugReport, "Crash report", report.lineSequence().drop(1).firstOrNull { it.isNotBlank() },
                tint = Z.live, onClick = { clip.setText(androidx.compose.ui.text.AnnotatedString(report)); copied = true }) {
                Text(if (copied) "Copied" else "Copy", color = Z.focus, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.width(6.dp))
                androidx.compose.material3.TextButton(onClick = { CrashLog.clear(); crash = null }) { Text("Clear", color = Z.textMuted) }
            }
        }
    }
}

@Composable
private fun Group(title: String?, content: @Composable () -> Unit) {
    if (title != null) GroupTitle(title) else Spacer(Modifier.height(14.dp))
    Card(content)
}

@Composable
private fun GroupTitle(title: String) = Text(title.uppercase(), color = Z.textMuted, style = MaterialTheme.typography.labelMedium,
    modifier = Modifier.padding(start = 6.dp, top = 18.dp, bottom = 8.dp))

@Composable
private fun Card(content: @Composable () -> Unit) =
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Z.surface).animateContentSize()) { content() }

@Composable
private fun Divider(start: androidx.compose.ui.unit.Dp = 64.dp) = Box(Modifier.fillMaxWidth().padding(start = start).height(1.dp).background(Z.outline))

@Composable
private fun IconBadge(icon: ImageVector, tint: Color = Z.focus) {
    Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(tint.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun SettingRow(
    icon: ImageVector, title: String, subtitle: String?, tint: Color = Z.focus,
    onClick: (() -> Unit)? = null, trailing: @Composable () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.focusRing(RoundedCornerShape(12.dp), lift = 1f).clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBadge(icon, tint)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = if (tint == Z.live) Z.live else Z.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            subtitle?.let { Text(it, color = Z.textMuted, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) { trailing() }
    }
}

/** QR code of [text], dark on a white card with the quiet zone scanners need. */
@Composable
fun QrImage(text: String, modifier: Modifier) {
    val qr = remember(text) { runCatching { com.ziptv.core.qrCode(text) }.getOrNull() } ?: return
    androidx.compose.foundation.Canvas(modifier.clip(RoundedCornerShape(12.dp)).background(Color.White)) {
        val n = qr.size.toInt()
        val cell = size.minDimension / (n + 4) // 2-module quiet zone each side
        for (y in 0 until n) for (x in 0 until n) if (qr.modules[y * n + x])
            drawRect(Color.Black, androidx.compose.ui.geometry.Offset((x + 2) * cell, (y + 2) * cell),
                androidx.compose.ui.geometry.Size(cell + 0.5f, cell + 0.5f)) // +0.5: no hairline gaps
    }
}

/** Header shortcut for "Watch away from home": turns the link on and shows it with its QR. */
@Composable
fun ShareDialog(model: AppModel, t: ShareTunnel, onDismiss: () -> Unit) {
    val url by t.url.collectAsState()
    val note by t.note.collectAsState()
    val link = url?.takeIf { it.isNotEmpty() }?.let { model.lan.shareLink(it) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.widthIn(max = 440.dp).clip(RoundedCornerShape(16.dp)).background(Z.surface).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Watch away from home", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text("Scan on your phone, or open the link in any browser.", Modifier.padding(top = 4.dp, bottom = 16.dp),
                color = Z.textMuted, style = MaterialTheme.typography.bodyMedium)
            if (link != null) {
                QrImage(link, Modifier.size(220.dp))
                val clip = androidx.compose.ui.platform.LocalClipboardManager.current
                var copied by remember(link) { mutableStateOf(false) }
                Text(link, Modifier.padding(top = 14.dp), style = MaterialTheme.typography.bodySmall, color = Z.textMuted,
                    maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    androidx.compose.material3.TextButton(onClick = { clip.setText(androidx.compose.ui.text.AnnotatedString(link)); copied = true }) {
                        Text(if (copied) "Copied" else "Copy link")
                    }
                    androidx.compose.material3.TextButton(onClick = { t.stop(); onDismiss() }) { Text("Turn off", color = Z.live) }
                    androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Done") }
                }
            } else {
                Box(Modifier.size(220.dp).clip(RoundedCornerShape(12.dp)).background(Z.surfaceHigh), contentAlignment = Alignment.Center) {
                    Text(note ?: "Connecting…", Modifier.padding(16.dp), color = Z.textMuted,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
                androidx.compose.material3.TextButton(onClick = onDismiss, modifier = Modifier.padding(top = 10.dp)) { Text("Close") }
            }
        }
    }
}

/** "2027-01-12…" -> "12 Jan 2027" (unparseable: as given). java.text: Android 7 has no java.time. */
internal fun shortDate(iso: String): String = runCatching {
    val d = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ENGLISH).parse(iso.take(10))!!
    java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.ENGLISH).format(d)
}.getOrElse { iso.take(10) }

internal fun shortDate(epochSeconds: Long): String =
    java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.ENGLISH).format(java.util.Date(epochSeconds * 1000))
