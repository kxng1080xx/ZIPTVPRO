package com.ziptv.app

import coil3.request.crossfade

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.OndemandVideo
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Public
import androidx.compose.runtime.collectAsState
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Wide = side rail + multi-pane screens. Compact = bottom bar + single pane. */
val LocalWide = compositionLocalOf { true }

/** Landscape phone: wide but too short for the header, so the rail carries search and Watch Together. */
val LocalShort = compositionLocalOf { false }

/** Height of the floating navigation pill drawn over the page (PC/TV). Hero art extends up under it. */
val LocalTopInset = compositionLocalOf { 0.dp }

private data class TabItem(val tab: Tab, val label: String, val icon: ImageVector)

private val allTabs = listOf(
    TabItem(Tab.Home, "Home", Icons.Rounded.Home),
    TabItem(Tab.Live, "Live TV", Icons.Rounded.LiveTv),
    TabItem(Tab.Movies, "Movies", Icons.Rounded.Movie),
    TabItem(Tab.Series, "Series", Icons.Rounded.OndemandVideo),
    TabItem(Tab.Anime, "Anime", Icons.Rounded.AutoAwesome),
    TabItem(Tab.Search, "Search", Icons.Rounded.Search),
    TabItem(Tab.Settings, "Settings", Icons.Rounded.Settings),
)

/** Logo/poster hosts (Wikimedia, imgur) refuse anonymous "okhttp" clients, so identify the app. */
private const val IMAGE_UA = "ZIPTVPro/10 (+https://github.com/kxng1080xx/ZIPTVPRO)"

@Composable
fun App(model: AppModel) {
    coil3.compose.setSingletonImageLoaderFactory { ctx ->
        coil3.ImageLoader.Builder(ctx).crossfade(true)
            // Posters kept in the app's own folder (Coil's default on PC is %TEMP%, which Windows cleanup empties).
            .diskCache {
                coil3.disk.DiskCache.Builder().directory(okio.Path.Companion.run { java.io.File(model.platform.dataDir, "images").toOkioPath() })
                    .maxSizeBytes(512L * 1024 * 1024).build()
            }
            .components { // images fade in
            add(coil3.network.okhttp.OkHttpNetworkFetcherFactory(callFactory = {
                okhttp3.OkHttpClient.Builder()
                    .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", IMAGE_UA).build()) }
                    .build()
            }))
        }.build()
    }
    ZipTheme(model.platform.device) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Z.bg).padding(model.platform.cutoutPadding())) {
            // TV and desktop always get the wide layout; touch decides by width (tablets/landscape).
            val wide = model.platform.device != DeviceClass.Touch || maxWidth >= 720.dp
            val short = wide && model.platform.device == DeviceClass.Touch && maxHeight < 480.dp
            val logoTransform = androidx.compose.runtime.remember { model.platform.logoTransformation() }
            CompositionLocalProvider(LocalWide provides wide, LocalShort provides short, LocalLogoTransform provides logoTransform) {
                // The pages stay composed under the fullscreen player. Keep the D-pad out of them while it's up:
                // otherwise focus can slip behind the video onto e.g. the header's search box (keyboard pops up).
                Box(Modifier.fillMaxSize()
                    .focusProperties { onEnter = { if ((model.fullscreen && model.nowPlaying != null) || model.update != null || model.newEpisodes.open || model.sports.open != null ||
                        model.remote.open || model.profiles.picking || model.remoteHost?.pairing != null) cancelFocusChange() } }
                    .focusGroup()) {
                AnimatedContent(model.screen, contentKey = { it::class }, // sync progress text doesn't re-animate
                    transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(160)) }) { s ->
                    when (s) {
                        Screen.Welcome -> WelcomeScreen(model)
                        Screen.Loading -> LoadingScreen()
                        is Screen.Syncing -> SyncingScreen(s.message)
                        Screen.Main -> MainScaffold(model, wide)
                    }
                }
                }
                // A saved playlist loads faster than the opening animation: Home gets ready behind it.
                AnimatedVisibility(!introDone && model.screen == Screen.Main, enter = androidx.compose.animation.EnterTransition.None, exit = fadeOut(tween(260))) {
                    Box(Modifier.fillMaxSize().background(Z.bg)) { LoadingScreen() }
                }
                // Exits stay short: the video surface can only be in one place at a time.
                AnimatedVisibility(miniPlayerVisible(model, wide),
                    Modifier.align(Alignment.BottomEnd).padding(bottom = if (wide) 0.dp else 80.dp), // portrait: above the tab bar
                    enter = slideInVertically(tween(260)) { it / 3 } + fadeIn(tween(260)), exit = fadeOut(tween(90))) {
                    MiniPlayer(model, Modifier)
                }
                AnimatedVisibility(model.fullscreen && model.nowPlaying != null,
                    enter = fadeIn(tween(220)) + scaleIn(tween(260), initialScale = 0.94f), exit = fadeOut(tween(90))) {
                    PlayerScreen(model)
                }
                val screenFull = (model.fullscreen && model.nowPlaying != null) || (model.webFullscreen && model.tab == Tab.Web)
                androidx.compose.runtime.LaunchedEffect(screenFull) { model.platform.setScreenFullscreen(screenFull) }
                ReminderBanner(model, Modifier.align(Alignment.TopCenter))
                WatchBanner(model, Modifier.align(Alignment.TopCenter)) // over the player too
                RemoteBar(model, Modifier.align(Alignment.BottomCenter).padding(bottom = if (wide) 0.dp else 80.dp))
                CastBanner(model, Modifier.align(Alignment.BottomCenter).padding(bottom = if (LocalWide.current) 0.dp else 80.dp))
                AlertsPanel(model)
                GamePanel(model)
                if (introDone) ProfilePicker(model)
                RemotePanel(model)
                PairingDialog(model) // over the player too
                model.error?.let { msg ->
                    LaunchedEffect(msg) { delay(5000); model.error = null }
                    Snackbar(Modifier.align(Alignment.BottomCenter).padding(24.dp).padding(bottom = if (wide || model.fullscreen) 0.dp else 80.dp).widthIn(max = 560.dp),
                        shape = RoundedCornerShape(12.dp), containerColor = Z.surfaceHigh, contentColor = Z.text) { Text(msg) }
                }
                UpdateBanner(model, Modifier) // a centred dialog over everything (topmost)
            }
        }
    }
}

@Composable
fun Wordmark(size: Int = 22) {
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = Z.text)) { append("ZIPTV ") }
            withStyle(SpanStyle(color = Z.focus)) { append("PRO") }
        },
        fontSize = size.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.5.sp,
    )
}

/** PC: the window opens with this while the app model is still being built in the background. */
@Composable
fun StartupScreen(device: DeviceClass) = ZipTheme(device) {
    Box(Modifier.fillMaxSize().background(Z.bg)) { LoadingScreen() }
}

@Composable
private fun LoadingScreen() {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        LogoIntro()
        Spacer(Modifier.height(36.dp))
        androidx.compose.material3.LinearProgressIndicator(
            Modifier.widthIn(max = 420.dp).fillMaxWidth(0.8f).height(6.dp).clip(RoundedCornerShape(3.dp)),
            color = Z.focus, trackColor = Z.surfaceHigh)
        Spacer(Modifier.height(12.dp))
        Text("Loading your playlist…", color = Z.textMuted, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SyncingScreen(message: String) {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LogoIntro()
        Spacer(Modifier.height(36.dp))
        // Step-based progress: the core reports each list it downloads. Big lists get a bigger
        // share, and the bar creeps toward the step's end while one downloads (never sits still).
        val label = message.removePrefix("Retrying ").substringBefore(" (")
        val i = SYNC_STEPS.indexOfFirst { it.first == label }.coerceAtLeast(0)
        val from = SYNC_STEPS[i].second
        val to = SYNC_STEPS.getOrNull(i + 1)?.second ?: 1f
        var target by androidx.compose.runtime.remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
        androidx.compose.runtime.LaunchedEffect(i) {
            target = maxOf(target, from)
            while (true) { kotlinx.coroutines.delay(250); target += (to - 0.01f - target) * 0.06f }
        }
        val shown by androidx.compose.animation.core.animateFloatAsState(target, androidx.compose.animation.core.tween(400), label = "sync")
        Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(0.8f)) {
            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Z.surfaceHigh)) {
                Box(Modifier.fillMaxWidth(shown).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(Z.accentGradient))
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth()) {
                val steps = if (label == "Playlist" || SYNC_STEPS[i].third) 2 else 8
                val n = if (steps == 2) (if (label == "Saving") 2 else 1) else i + 1
                Text("Step $n of $steps · $message", Modifier.weight(1f), color = Z.textMuted,
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text("${(shown * 100).toInt()}%", color = Z.text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** (core progress label, where it starts on the bar, M3U-only step). Lists weigh more than categories. */
private val SYNC_STEPS = listOf(
    Triple("Connecting", 0.0f, false),
    Triple("Live categories", 0.04f, false),
    Triple("Live channels", 0.08f, false),
    Triple("Movie categories", 0.34f, false),
    Triple("Movies", 0.38f, false),
    Triple("Series categories", 0.68f, false),
    Triple("Series", 0.72f, false),
    Triple("Saving", 0.95f, false),
    Triple("Playlist", 0.05f, true),
)

@Composable
private fun MainScaffold(model: AppModel, wide: Boolean) {
    model.platform.BackHandler(enabled = model.tab != Tab.Home && !model.fullscreen) { model.tab = Tab.Home }
    // Admin can hide whole tabs for a playlist (v9 "pre-add visibility").
    val short = LocalShort.current
    // Search lives in the header; landscape phones have no header, so it goes in the rail.
    val tabs = allTabs.filter { !model.isHiddenTab(it.tab) && (short || it.tab != Tab.Search) }
    // Leaving Live TV keeps playing: wide layouts show the mini player; compact (phones) stop.
    androidx.compose.runtime.LaunchedEffect(model.tab) {
        if (!wide && model.tab != Tab.Live && !model.fullscreen && model.nowPlaying != null) model.stop()
    }
    // TV: playback never drops into the corner mini player by itself — only when the user picks picture-in-picture.
    // Leaving fullscreen (Back) stops it unless the page has its own preview (the Live channel list).
    val tv = model.platform.device == DeviceClass.Tv
    androidx.compose.runtime.LaunchedEffect(tv, model.tab, model.showGuide, model.fullscreen, model.pip, model.nowPlaying) {
        if (tv && model.nowPlaying != null && !model.fullscreen && !model.pip && !(model.tab == Tab.Live && !model.showGuide)) model.stop()
    }
    // Only hidden, never moved: a web tab's page must stay in place in the tree or it reloads.
    val webFull = model.webFullscreen && model.tab == Tab.Web
    if (model.platform.device != DeviceClass.Touch) {
        // The pill floats over the page. Home lets its hero art run up under it (the hero adds the inset to its
        // own height); every other tab starts below it, so nothing is covered.
        val density = androidx.compose.ui.platform.LocalDensity.current
        var navHeight by remember { mutableStateOf(0.dp) }
        val overHero = model.tab == Tab.Home
        val pageFocus = remember { androidx.compose.ui.focus.FocusRequester() }
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().padding(top = if (webFull || overHero) 0.dp else navHeight).focusRequester(pageFocus).focusGroup()) {
                CompositionLocalProvider(LocalTopInset provides if (webFull) 0.dp else navHeight) { TabContent(model) }
            }
            if (!webFull) {
                // Soft shade so the wordmark and icons stay readable on bright art / rows scrolling underneath.
                if (overHero) Box(Modifier.fillMaxWidth().height(navHeight + 24.dp).background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Z.bg.copy(alpha = 0.75f), Color.Transparent))))
                // Home's page starts under the pill, so the D-pad's geometric search never finds it "below": Down
                // from anything in the bar enters the page by hand.
                Box(Modifier.fillMaxWidth().onSizeChanged { navHeight = with(density) { it.height.toDp() } }
                    .onPreviewKeyEvent { e ->
                        e.key == Key.DirectionDown && e.type == KeyEventType.KeyDown && pageFocus.requestFocus()
                    }) {
                    FloatingNavigation(model)
                }
            }
        }
    } else if (wide) {
        // Rail: icons only, widens with labels on mouse hover / D-pad focus. It floats over the page
        // (content keeps the narrow width as padding), so opening it never reflows the screen.
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(start = if (webFull) 0.dp else if (short) RAIL_SHORT else RAIL_NARROW)) {
                if (!short && !webFull) Header(model, wide = true) // landscape phone: the status bar already has the time
                Box(Modifier.weight(1f)) { TabContent(model) }
            }
            if (!webFull) SideRail(model, tabs, short)
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            if (!webFull) Header(model, wide = false)
            Box(Modifier.weight(1f)) { TabContent(model) }
            if (!webFull) NavigationBar(containerColor = Z.surface) {
                tabs.filter { it.tab != Tab.Settings }.forEach { BottomItem(model, it) }
                model.webTabs.forEach { t ->
                    NavigationBarItem(
                        selected = model.tab == Tab.Web && model.webTabId == t.id,
                        onClick = { model.openWebTab(t.id) },
                        icon = { WebTabIcon(t) },
                        label = { Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        colors = NavigationBarItemDefaults.colors(indicatorColor = Color.Transparent, selectedTextColor = Z.text, unselectedTextColor = Z.textMuted),
                    )
                }
                tabs.filter { it.tab == Tab.Settings }.forEach { BottomItem(model, it) }
            }
        }
    }
}

@Composable
private fun unreadAlerts(model: AppModel) = remember(model.userVersion, model.user) { model.newEpisodes.unread() }

@Composable
private fun FloatingNavigation(model: AppModel) {
    var joining by remember { mutableStateOf(false) }
    NavigationToolbar(model.platform.device == DeviceClass.Desktop, model.tab, model.webTabId, model.webTabs,
        allTabs.map { it.tab }.filterNot(model::isHiddenTab), { model.tab = it }, model::openWebTab, { joining = true },
        unreadAlerts(model), model.newEpisodes::show, if (model.profiles.several) ({ ProfileButton(model) }) else null)
    if (joining) WatchJoinDialog(model) { joining = false }
}

@Composable
internal fun NavigationToolbar(desktop: Boolean, current: Tab, webTabId: String?, webTabs: List<com.ziptv.core.WebTab>,
                               visible: List<Tab>, onTab: (Tab) -> Unit, onWebTab: (String) -> Unit, onJoin: () -> Unit,
                               unread: Int = 0, onBell: () -> Unit = {}, profile: (@Composable () -> Unit)? = null) {
    val capsule = RoundedCornerShape(50)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp)) {
        val showBrand = desktop && maxWidth >= 760.dp // narrower: the tabs need its room
        val gutter = (if (desktop) 142.dp else 56.dp) + if (profile != null) 46.dp else 0.dp // room for the icons on the right
        if (showBrand) Box(Modifier.align(Alignment.CenterStart)) { Row(verticalAlignment = Alignment.CenterVertically) { LogoMark(28.dp); Spacer(Modifier.width(7.dp)); Wordmark(17) } }
        Row(Modifier.align(Alignment.Center).padding(start = if (desktop && !showBrand) 0.dp else gutter, end = gutter)
            .shadow(6.dp, capsule).clip(capsule).background(Color(0xFF20232B))
            .border(1.dp, Color.White.copy(alpha = 0.10f), capsule)
            // Up from the page lands back on the tab you came from, not whichever pill is nearest.
            .horizontalScroll(rememberScrollState()).focusRestorer().focusGroup().padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            allTabs.filter { it.tab != Tab.Settings && !(desktop && it.tab == Tab.Search) && it.tab in visible }.forEach { tab ->
                NavigationPillItem(tab.label, current == tab.tab) { onTab(tab.tab) }
            }
            webTabs.forEach { tab ->
                NavigationPillItem(tab.name, current == Tab.Web && webTabId == tab.id) { onWebTab(tab.id) }
            }
            if (!desktop) {
                if (Tab.Settings in visible) NavigationPillItem("Settings", current == Tab.Settings) { onTab(Tab.Settings) }
                Icon(Icons.Rounded.Groups, "Watch Together", tint = Z.text,
                    modifier = Modifier.focusRing(capsule).clip(capsule).clickable(onClick = onJoin).padding(9.dp))
            }
        }
        // Same capsule as the tabs: posters scroll underneath.
        Row(Modifier.align(Alignment.CenterEnd).background(Color(0xFF20232B), capsule).border(1.dp, Color.White.copy(alpha = 0.10f), capsule), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            if (desktop && Tab.Search in visible) IconAction(Icons.Rounded.Search, "Search",
                tint = if (current == Tab.Search) Z.focus else Z.textMuted) { onTab(Tab.Search) }
            BellButton(unread, onClick = onBell)
            if (desktop && Tab.Settings in visible) IconAction(Icons.Rounded.Settings, "Settings",
                tint = if (current == Tab.Settings) Z.focus else Z.textMuted) { onTab(Tab.Settings) }
            profile?.invoke()
        }
    }
}

@Composable
private fun NavigationPillItem(label: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val fill by androidx.compose.animation.animateColorAsState(
        when { focused -> Color.White; selected -> Color(0xFFDFE4ED); else -> Color.Transparent },
        tween(140), label = "Navigation focus")
    Box(Modifier.onFocusChanged { focused = it.isFocused }.clip(RoundedCornerShape(50)).background(fill)
        .border(3.dp, if (focused) Z.focus else Color.Transparent, RoundedCornerShape(50)) // the current tab is white too
        .selectable(selected = selected, role = Role.Tab, onClick = onClick)
        .padding(horizontal = 16.dp, vertical = 9.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (focused || selected) Color(0xFF15171D) else Color(0xFFCED0D6),
            maxLines = 1, softWrap = false, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
    }
}

private val RAIL_NARROW = 84.dp
private val RAIL_WIDE = 220.dp
private val RAIL_SHORT = 64.dp

@Composable
private fun SideRail(model: AppModel, tabs: List<TabItem>, short: Boolean) {
    if (short) return ShortRail(model, tabs)
    var hover by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    // Focus opens it only on TV (D-pad). On PC a click leaves focus on the item, which kept it stuck open.
    // PC web tabs: Chromium is a native window that would cover the widened rail, so it stays narrow.
    val open = (hover && !(model.tab == Tab.Web && LocalDevice.current == DeviceClass.Desktop)) ||
        (focused && LocalDevice.current == DeviceClass.Tv)
    val w by androidx.compose.animation.core.animateDpAsState(if (open) RAIL_WIDE else RAIL_NARROW,
        tween(220, easing = androidx.compose.animation.core.FastOutSlowInEasing), label = "rail")
    Column(
        Modifier.fillMaxHeight().width(w)
            .shadow(if (open) 24.dp else 0.dp)
            .background(Z.surface)
            .onFocusChanged { focused = it.hasFocus }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent()
                        if (e.type == PointerEventType.Enter) hover = true else if (e.type == PointerEventType.Exit) hover = false
                    }
                }
            }
            .padding(horizontal = 14.dp, vertical = 18.dp),
    ) {
        Box(Modifier.height(36.dp).padding(start = 6.dp), contentAlignment = Alignment.CenterStart) {
            if (open) Wordmark(15)
            else Box(Modifier.padding(start = 4.dp)) { LogoMark(28.dp) }
        }
        Spacer(Modifier.height(16.dp))
        // Scrolls when the screen is too short for every tab (TV, landscape tablets).
        Column(Modifier.weight(1f).verticalScroll(androidx.compose.foundation.rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            tabs.filter { it.tab != Tab.Settings }.forEach { RailItem(model, it, open) }
            model.webTabs.forEach { WebRailItem(model, it, open) }
        }
        tabs.firstOrNull { it.tab == Tab.Settings }?.let { RailItem(model, it, open) } // pinned to the bottom
    }
}

/** Landscape phone rail: icons only (no hover on touch), no logo, Watch Together above Settings. */
@Composable
private fun ShortRail(model: AppModel, tabs: List<TabItem>) {
    var joining by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxHeight().width(RAIL_SHORT).background(Z.surface).padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.weight(1f).verticalScroll(androidx.compose.foundation.rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            tabs.filter { it.tab != Tab.Settings }.forEach { RailItem(model, it, open = false) }
            model.webTabs.forEach { WebRailItem(model, it, open = false) }
        }
        ProfileButton(model)
        RemoteButton(model, Z.textMuted)
        BellButton(unreadAlerts(model), onClick = model.newEpisodes::show)
        Icon(Icons.Rounded.Groups, "Watch Together", tint = Z.textMuted,
            modifier = Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).clickable { joining = true }.padding(12.dp))
        tabs.firstOrNull { it.tab == Tab.Settings }?.let { RailItem(model, it, open = false) }
    }
    if (joining) WatchJoinDialog(model) { joining = false }
}

@Composable
private fun WatchJoinDialog(model: AppModel, onDismiss: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.widthIn(max = 420.dp).clip(RoundedCornerShape(16.dp)).background(Z.surface)) {
            Text("Watch Together", Modifier.padding(start = 16.dp, top = 16.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text("Enter your friend's room code. To start a room, press Watch together on a movie or series.", color = Z.textMuted,
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))
            WatchJoinField(model, onDismiss)
        }
    }
}

@Composable
private fun RailItem(model: AppModel, t: TabItem, open: Boolean) {
    val selected = model.tab == t.tab
    Row(
        Modifier.fillMaxWidth().height(48.dp).focusRing(RoundedCornerShape(50), lift = 1f).clip(RoundedCornerShape(50))
            .background(if (selected) Z.accent else Color.Transparent)
            .clickable { model.tab = t.tab }.padding(horizontal = if (LocalShort.current) 12.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(t.icon, t.label, tint = if (selected) Z.text else Z.textMuted)
        AnimatedVisibility(open, enter = fadeIn(tween(180, delayMillis = 60)), exit = fadeOut(tween(80))) {
            Text(t.label, Modifier.padding(start = 16.dp), color = if (selected) Z.text else Z.textMuted,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun WebRailItem(model: AppModel, t: com.ziptv.core.WebTab, open: Boolean) {
    val selected = model.tab == Tab.Web && model.webTabId == t.id
    Row(
        Modifier.fillMaxWidth().height(48.dp).focusRing(RoundedCornerShape(50), lift = 1f).clip(RoundedCornerShape(50))
            .background(if (selected) Z.accent else Color.Transparent)
            .clickable { model.openWebTab(t.id) }.padding(horizontal = if (LocalShort.current) 12.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WebTabIcon(t)
        AnimatedVisibility(open, enter = fadeIn(tween(180, delayMillis = 60)), exit = fadeOut(tween(80))) {
            Text(t.name, Modifier.padding(start = 16.dp), color = if (selected) Z.text else Z.textMuted,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, softWrap = false)
        }
    }
}

/** v9's header: playlist on the left, search + clock on the right. */
@Composable
private fun Header(model: AppModel, wide: Boolean) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(15_000); now = System.currentTimeMillis() } }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!wide) { if (model.profiles.several) ProfileButton(model) else LogoMark(30.dp); Spacer(Modifier.width(12.dp)) }
        Text(model.active?.name ?: "", Modifier.weight(1f), color = Z.textMuted, maxLines = 1,
            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
        // v9's header icon: the guest's way into a friend's Watch Together room.
        var joining by remember { mutableStateOf(false) }
        Icon(Icons.Rounded.Groups, "Watch Together", Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50))
            .clickable { joining = true }.padding(8.dp))
        if (joining) WatchJoinDialog(model) { joining = false }
        if (wide) {
            SearchField(model, Modifier.width(380.dp)) { if (model.searchQuery.isNotEmpty()) model.tab = Tab.Search }
            Spacer(Modifier.width(20.dp))
        } else {
            Icon(Icons.Rounded.Search, "Search", Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50))
                .clickable { model.tab = Tab.Search }.padding(8.dp))
        }
        RemoteButton(model)
        BellButton(unreadAlerts(model), Z.text, model.newEpisodes::show)
        if (wide) ProfileButton(model)
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(now)), fontWeight = FontWeight.Bold)
            if (wide) Text(SimpleDateFormat("MMMM d, yyyy", Locale.getDefault()).format(Date(now)),
                color = Z.textMuted, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun RowScope.BottomItem(model: AppModel, t: TabItem) {
    NavigationBarItem(
        selected = model.tab == t.tab,
        onClick = { model.tab = t.tab },
        icon = { Icon(t.icon, contentDescription = null) },
        label = { Text(t.label) },
        colors = NavigationBarItemDefaults.colors(
            // No pill behind the icon: with six tabs the outer ones ran off a phone's edges.
            selectedIconColor = Z.focus, selectedTextColor = Z.text, indicatorColor = Color.Transparent,
            unselectedIconColor = Z.textMuted, unselectedTextColor = Z.textMuted,
        ),
    )
}

@Composable
private fun TabContent(model: AppModel) {
    AnimatedContent(model.tab, transitionSpec = {
        (fadeIn(tween(240)) + slideInVertically(tween(240)) { it / 40 }) togetherWith fadeOut(tween(70))
    }) { tab -> when (tab) {
        Tab.Home -> HomeScreen(model)
        Tab.Live -> LiveScreen(model)
        Tab.Movies -> MoviesScreen(model)
        Tab.Series -> SeriesScreen(model)
        Tab.Anime -> AnimeScreen(model)
        Tab.Search -> SearchScreen(model)
        Tab.Settings -> SettingsScreen(model)
        Tab.Web -> WebScreen(model)
    } }
}

/**
 * "Update available" as a centred dialog over a dimmed screen. The remote lands on Update right away and can't
 * wander off it onto the page behind; Back = Later. Waits while a video is fullscreen (never interrupts playback).
 */
@Composable
private fun UpdateBanner(model: AppModel, modifier: Modifier) {
    val u = model.update ?: return
    if (model.fullscreen && model.nowPlaying != null) return
    val updateFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(u.version) { delay(50); runCatching { updateFocus.requestFocus() } }
    model.platform.BackHandler(enabled = true) { model.dismissUpdate() }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f))
            // Being the top layer with a pointer handler already keeps taps off the page behind. Never consume here:
            // a finger always moves a little, and a parent consuming that cancels the buttons' clicks (phones only).
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
        contentAlignment = Alignment.Center,
    ) {
    var progress by remember { mutableStateOf<Float?>(null) }
    fun update() {
        if (progress != null) return
        if (!model.platform.inAppUpdate) { if (!model.platform.openUrl(u.url)) model.error = "Couldn't open the download"; return }
        // v9's built-in downloader: no browser needed (Fire TV has none that installs APKs).
        progress = 0f
        model.scope.launch {
            val err = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                model.platform.downloadAndInstall(u.url) { f -> progress = f }
            }
            progress = null
            err?.let { model.error = it }
        }
    }
    LaunchedEffect(u.version) { if (model.platform.takeUpdateResume()) update() }
    Column(
        Modifier.padding(24.dp).widthIn(max = 480.dp).fillMaxWidth().shadow(24.dp, RoundedCornerShape(20.dp))
            .clip(RoundedCornerShape(20.dp)).background(Z.surfaceHigh)
            // Focus stays in the dialog: the arrows only move between its buttons.
            .focusProperties { onExit = { cancelFocusChange() } }.focusGroup()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("ZIPTV Pro ${u.version} is available", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
        val p = progress
        if (p == null) Text("You have ${model.platform.appVersion}", color = Z.textMuted, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 6.dp))
        else {
            Text("Downloading… ${(p * 100).toInt()}%", color = Z.textMuted, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 6.dp))
            androidx.compose.material3.LinearProgressIndicator(progress = { p }, color = Z.focus, trackColor = Z.surface,
                modifier = Modifier.padding(top = 10.dp).fillMaxWidth())
        }
        Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = { model.dismissUpdate() }, modifier = Modifier.focusRing()) { Text("Later", color = Z.textMuted) }
            TextButton(onClick = ::update, modifier = Modifier.focusRequester(updateFocus).focusRing().clip(RoundedCornerShape(50)).background(Z.accentGradient)) {
                Text(if (progress == null) "Update now" else "Downloading…", color = Color.White, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 8.dp))
            }
        }
    }
    }
}

@Composable
private fun ReminderBanner(model: AppModel, modifier: Modifier) {
    val r = model.dueReminder ?: return
    val lib = model.library
    Row(
        modifier.padding(16.dp).widthIn(max = 620.dp).clip(RoundedCornerShape(14.dp)).background(Z.surfaceHigh).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.NotificationsActive, null, tint = Z.focus)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(r.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Starting now on ${r.channelName}", color = Z.textMuted, style = MaterialTheme.typography.bodyMedium)
        }
        TextButton(onClick = {
            lib?.channelsByIds(listOf(r.streamId))?.firstOrNull()?.let { model.playChannel(it, listOf(it), full = true) }
            model.dueReminder = null
        }, modifier = Modifier.focusRing()) { Text("Watch", color = Z.focus) }
        TextButton(onClick = { model.dueReminder = null }, modifier = Modifier.focusRing()) { Text("Dismiss", color = Z.textMuted) }
    }
}
