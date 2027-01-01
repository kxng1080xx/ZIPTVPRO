package com.ziptv.app

import androidx.compose.foundation.background
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.togetherWith
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.ziptv.core.Channel
import com.ziptv.core.ContentKind
import com.ziptv.core.Movie
import com.ziptv.core.Series
import com.ziptv.core.WatchProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

private data class HomeData(
    val cont: List<WatchProgress> = emptyList(),
    val recent: List<Channel> = emptyList(),
    val favChannels: List<Channel> = emptyList(),
    val newMovies: List<Movie> = emptyList(),
    val newSeries: List<Series> = emptyList(),
    val favMovies: List<Movie> = emptyList(),
    val favSeries: List<Series> = emptyList(),
    val topMovies: List<Movie> = emptyList(),
    val topSeries: List<Series> = emptyList(),
    val lists: List<Pair<String, List<Movie>>> = emptyList(),
    /** Continue watching is in: the rest may follow. */
    val started: Boolean = false,
    /** Every row has been looked up (an empty page is really empty). */
    val loaded: Boolean = false,
)

/** Home as last shown, so coming back to the tab doesn't build it up again. */
private var lastHome: Triple<Any, Any, HomeData>? = null
private fun lastHome(lib: Any, user: Any) = lastHome?.takeIf { it.first === lib && it.second === user }?.third ?: HomeData()

/** v9 home: pick up where you left off, recent + favorite channels, recently added. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class) // BringIntoViewSpec
@Composable
fun HomeScreen(model: AppModel) {
    val lib = model.library ?: return
    val user = model.user ?: return
    val d by produceState(lastHome(lib, user), lib, user, model.catalogVersion, model.userVersion) {
        value = lastHome(lib, user)
        val first = !value.loaded
        val listIds = model.movieLists()
        // Each row shows as soon as it's read, in the order of the page (keep it that of the list below), so nothing
        // turns up above what's already there.
        suspend fun show(row: suspend (HomeData) -> HomeData) {
            value = withContext(Dispatchers.IO) { row(value) }
            lastHome = Triple(lib, user, value)
        }
        val movies = !model.isHiddenTab(Tab.Movies)
        val series = !model.isHiddenTab(Tab.Series)
        val builtIn = model.active?.noProvider == true
        // Saved on this device, so it's there at once; the last channel (also on the hero) right after.
        if (first) show { it.copy(cont = model.unfinished(user.continueWatching()), started = true) }
        if (first && !builtIn) show { it.copy(recent = lib.channelsByIds(user.recent())) }
        // Today's games come from the internet and go above the rest: a moment for them, not more.
        if (first && model.sports.on && !builtIn) kotlinx.coroutines.withTimeoutOrNull(1_500) {
            androidx.compose.runtime.snapshotFlow { model.sports.games.isNotEmpty() }.first { it }
        }
        if (builtIn) {
            show { it.copy(topMovies = runCatching { Extras.movies(lib) }.getOrDefault(emptyList()).take(30)) }
            show { it.copy(topSeries = runCatching { Extras.series(lib) }.getOrDefault(emptyList()).take(30)) }
        } else {
            show { it.copy(lists = listIds.map { (name, ids) -> name to lib.moviesByIds(ids).associateBy { m -> m.streamId }.let { by -> ids.mapNotNull { id -> by[id] } } }
                .filter { l -> l.second.isNotEmpty() }) }
            show { it.copy(recent = lib.channelsByIds(user.recent()), favChannels = lib.channelsByIds(user.favorites(ContentKind.LIVE))) }
            // Movies/Series have no categories any more, so favorites ("My list") live here.
            show { it.copy(favMovies = lib.moviesByIds(user.favorites(ContentKind.MOVIE)), favSeries = lib.seriesByIds(user.favorites(ContentKind.SERIES))) }
            show { it.copy(newMovies = if (movies) lib.recentlyAddedMovies(30u) else emptyList()) }
            show { it.copy(newSeries = if (series) lib.recentlyAddedSeries(30u) else emptyList()) }
            // ponytail: provider ratings, 10.0 is usually a placeholder so it's cut; TMDB-backed ranking if this proves noisy.
            show { it.copy(topMovies = if (!movies) emptyList() else lib.movies(null).filter { m -> m.rating in 7f..9.7f }
                .sortedWith(compareByDescending<Movie> { m -> m.rating }.thenByDescending { m -> m.added }).take(30)) }
            show { it.copy(topSeries = if (!series) emptyList() else lib.series(null).filter { s -> s.rating in 7f..9.7f }
                .sortedWith(compareByDescending<Series> { s -> s.rating }.thenByDescending { s -> s.added }).take(30)) }
        }
        // A finished episode's next one is looked up online: the row doesn't wait for it.
        show { it.copy(cont = model.withNextEpisodes(user.continueWatching()), loaded = true) }
        // The paired device's history (PC <-> phone hand-off) arrives later; never blocks the page.
        // Paired: one Continue Watching for both devices; the same title keeps whichever was watched last.
        // Re-checked every minute while Home is open, so the other device's viewing shows up.
        val local = value.cont
        while (model.profiles.main) {
            val companion = withContext(Dispatchers.IO) { runCatching { model.cloud.companionHistory(100u) }.getOrDefault(emptyList()) }
            if (companion.isNotEmpty()) value = value.copy(cont = withContext(Dispatchers.IO) { model.withNextEpisodes((local + companion)
                .groupBy { it.key }.values.map { same -> same.maxBy { it.updatedAt } }
                .sortedByDescending { it.updatedAt }
                // As UserStore.continue_watching: one card per show (its newest episode); a finished one becomes the next episode.
                .distinctBy { it.seriesId ?: it.key }
                .filter { it.seriesId != null || it.durationMs <= 0 || it.positionMs * 100 < it.durationMs * 95 }) })
            kotlinx.coroutines.delay(60_000)
        }
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    var all by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (all && d.cont.isNotEmpty()) {
        model.platform.BackHandler(enabled = !model.fullscreen) { all = false }
        StartedScreen(d.cont, model) { all = false }
        return
    }
    val sports = model.sports
    androidx.compose.runtime.LaunchedEffect(lib, sports.on, model.catalogVersion, d.started) { while (sports.on && d.started) { runCatching { sports.refresh() }; kotlinx.coroutines.delay(45_000) } }
    val gameDay = d.started && sports.on && sports.games.isNotEmpty()
    var allGames by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (allGames && gameDay) {
        model.platform.BackHandler(enabled = !model.fullscreen) { allGames = false }
        GameDayScreen(model) { allGames = false }
        return
    }
    val recordings = androidx.compose.runtime.remember(model.recordingsVersion) { model.recorder.list().isNotEmpty() }
    val empty = d.cont.isEmpty() && d.recent.isEmpty() && d.favChannels.isEmpty() && d.newMovies.isEmpty() && d.newSeries.isEmpty() &&
        d.topMovies.isEmpty() && d.topSeries.isEmpty() && model.downloads.list.isEmpty() && !gameDay
    if (empty && d.loaded) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Start watching and your channels and shows will show up here", color = Z.textMuted)
        }
        return
    }
    // TV scrolls a focused item to ~30% down the screen, which would tuck the hero under the floating pill:
    // with focus in the hero the page scrolls to the top instead; everything else keeps the platform's scrolling.
    var heroFocused by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val platformSpec = androidx.compose.foundation.gestures.LocalBringIntoViewSpec.current
    val spec = androidx.compose.runtime.remember(platformSpec, listState) {
        object : androidx.compose.foundation.gestures.BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
                if (heroFocused && listState.firstVisibleItemIndex == 0) -listState.firstVisibleItemScrollOffset.toFloat()
                else platformSpec.calculateScrollDistance(offset, size, containerSize)
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides spec) {
    LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        // Keys: a row that comes in later must not take the focus from the ones under it.
        item(key = "hero") { Box(Modifier.onFocusChanged { heroFocused = it.hasFocus }) { Hero(model, d) } }
        if (d.cont.isNotEmpty()) item(key = "continue") { ProgressRow("Continue watching", d.cont, model) { all = true } }
        if (gameDay) item(key = "gameday") { GameDayRow(model) { allGames = true } }
        if (model.downloads.list.isNotEmpty()) item(key = "downloads") { DownloadsRow(model) }
        // Your playlists: tap a movie = play the list from there; Play all = from the top.
        d.lists.forEach { (name, movies) ->
            item(key = "list:$name") {
                PosterRow(name, movies.indices.map { Triple(movies[it].name, movies[it].poster, it) }, ratings = movies.map { it.rating },
                    actions = {
                        HeroButton(Icons.Rounded.PlayArrow, "Play all", primary = true) { model.playList(name) }
                        // Second tap confirms; resets after 3 s.
                        var sure by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
                        androidx.compose.runtime.LaunchedEffect(sure) { if (sure) { kotlinx.coroutines.delay(3_000); sure = false } }
                        HeroButton(Icons.Rounded.Delete, if (sure) "Tap again to delete" else "Delete", primary = false, ghost = !sure) {
                            if (sure) model.deleteList(name) else sure = true
                        }
                    }) { i -> model.playList(name, i as Int) }
            }
        }
        if (recordings) item(key = "recordings") { RecordingsRow(model) } // an empty item would still take the row spacing
        if (d.recent.isNotEmpty()) item(key = "recent") { ChannelRow("Recently watched channels", d.recent, model) }
        if (d.favChannels.isNotEmpty()) item(key = "favorites") { ChannelRow("Favorite channels", d.favChannels, model) }
        if (d.favMovies.isNotEmpty()) item(key = "favMovies") {
            PosterRow("My list · Movies", d.favMovies.map { Triple(it.name, it.poster, it) }, ratings = d.favMovies.map { it.rating }) { m ->
                model.tab = Tab.Movies; model.openMovie = m as Movie
            }
        }
        if (d.favSeries.isNotEmpty()) item(key = "favSeries") {
            PosterRow("My list · Series", d.favSeries.map { Triple(it.name, it.cover, it) }, ratings = d.favSeries.map { it.rating }) { s ->
                model.tab = Tab.Series; model.openSeries = s as Series
            }
        }
        if (d.newMovies.isNotEmpty()) item(key = "newMovies") {
            PosterRow("Recently added · Movies", d.newMovies.map { Triple(it.name, it.poster, it) }, ratings = d.newMovies.map { it.rating }) { m ->
                model.tab = Tab.Movies; model.openMovie = m as Movie
            }
        }
        if (d.newSeries.isNotEmpty()) item(key = "newSeries") {
            PosterRow("Recently added · Series", d.newSeries.map { Triple(it.name, it.cover, it) }, ratings = d.newSeries.map { it.rating }) { s ->
                model.tab = Tab.Series; model.openSeries = s as Series
            }
        }
        if (d.topMovies.isNotEmpty()) item(key = "topMovies") {
            PosterRow(if (model.active?.noProvider == true) "Popular · Movies" else "Top rated · Movies", d.topMovies.map { Triple(it.name, it.poster, it) }, ratings = d.topMovies.map { it.rating }) { m ->
                model.tab = Tab.Movies; model.openMovie = m as Movie
            }
        }
        if (d.topSeries.isNotEmpty()) item(key = "topSeries") {
            PosterRow(if (model.active?.noProvider == true) "Popular · Series" else "Top rated · Series", d.topSeries.map { Triple(it.name, it.cover, it) }, ratings = d.topSeries.map { it.rating }) { s ->
                model.tab = Tab.Series; model.openSeries = s as Series
            }
        }
    }
    }
}

/** Backdrop art for a movie/episode from TMDB (cached by the core); falls back to the poster. */
@Composable
private fun rememberBackdrop(model: AppModel, p: WatchProgress): String? {
    val art by produceState(p.image, p.key) {
        val kind = if (p.kind == ContentKind.MOVIE) ContentKind.MOVIE else ContentKind.SERIES
        val title = p.title.substringBefore(" · ")
        value = withContext(Dispatchers.IO) { runCatching { model.tmdb.lookup(kind, title, null) }.getOrNull() }?.backdrop ?: p.image
    }
    return art
}

private sealed interface Slide {
    data class Vod(val p: WatchProgress) : Slide
    data class Live(val ch: Channel) : Slide
}

/**
 * Streaming-style spotlight: the last few things you were watching (backdrop, time left, Resume / Details /
 * My list) plus your last channel, crossfading every 5 s. Stops rotating while it has focus (D-pad / mouse).
 */
@Composable
private fun Hero(model: AppModel, d: HomeData) {
    val slides = androidx.compose.runtime.remember(d.cont, d.recent) {
        val live = d.recent.firstOrNull()?.let { Slide.Live(it) }
        val cont = d.cont.firstOrNull()
        val liveFirst = live != null && (cont == null || System.currentTimeMillis() / 1000 - cont.updatedAt > 6 * 3600)
        listOfNotNull(live.takeIf { liveFirst }) + d.cont.take(5).map { Slide.Vod(it) } + listOfNotNull(live.takeIf { !liveFirst })
    }
    // No hero: keep the first row out from under the floating navigation.
    if (slides.isEmpty()) return androidx.compose.foundation.layout.Spacer(Modifier.height(LocalTopInset.current))
    var i by androidx.compose.runtime.remember(slides) { androidx.compose.runtime.mutableIntStateOf(0) }
    var held by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(slides, held, i) {
        if (!held && slides.size > 1) { kotlinx.coroutines.delay(5_000); i = (i + 1) % slides.size }
    }
    // Every slide's backdrop resolved and downloaded up front: a slide never changes art mid-transition (was the "jump").
    val arts = slides.map { s -> androidx.compose.runtime.key(s) { if (s is Slide.Vod) rememberBackdrop(model, s.p) else null } }
    val ctx = coil3.compose.LocalPlatformContext.current
    androidx.compose.runtime.LaunchedEffect(arts) {
        val loader = coil3.SingletonImageLoader.get(ctx)
        arts.filterNotNull().forEach { loader.enqueue(coil3.request.ImageRequest.Builder(ctx).data(it).build()) }
    }
    val wide = LocalWide.current
    // The art runs up under the floating navigation; the inset is added so the visible hero keeps its size.
    Box(Modifier.fillMaxWidth().height((if (wide) 440.dp else 360.dp) + LocalTopInset.current).clipToBounds() // zoom + slide stay inside
        .onFocusChanged { held = it.hasFocus }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent()
                    if (e.type == PointerEventType.Enter) held = true else if (e.type == PointerEventType.Exit) held = false
                }
            }
        }) {
        // Outgoing drifts left and fades while the next comes in from the right.
        androidx.compose.animation.AnimatedContent(i.coerceIn(slides.indices), label = "hero", transitionSpec = {
            val ease = tween<Float>(650, easing = androidx.compose.animation.core.FastOutSlowInEasing)
            val move = tween<androidx.compose.ui.unit.IntOffset>(650, easing = androidx.compose.animation.core.FastOutSlowInEasing)
            (androidx.compose.animation.fadeIn(ease) + androidx.compose.animation.slideInHorizontally(move) { it / 12 }) togetherWith
                (androidx.compose.animation.fadeOut(ease) + androidx.compose.animation.slideOutHorizontally(move) { -it / 12 })
        }) { k ->
            when (val s = slides.getOrNull(k)) {
                is Slide.Vod -> VodSlide(model, s.p, arts[k])
                is Slide.Live -> LiveSlide(model, s.ch, d.recent)
                null -> {} // the slide fading out, when the new list is shorter (profile switched, title removed)
            }
        }
        if (slides.size > 1) Row(Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = if (wide) 34.dp else 20.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            slides.indices.forEach { k ->
                val w by androidx.compose.animation.core.animateDpAsState(if (k == i) 22.dp else 8.dp, tween(300), label = "dot")
                Box(Modifier.width(w).height(8.dp).clip(RoundedCornerShape(50))
                    .background(if (k == i) Z.focus else Color.White.copy(alpha = 0.3f)).clickable { i = k })
            }
        }
    }
}

/** Fade the art into the page: left for the text, bottom into the rows. */
@Composable
private fun HeroScrims() {
    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Z.bg.copy(alpha = 0.95f), Z.bg.copy(alpha = 0.55f), Color.Transparent))))
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Z.bg)))
}

@Composable
private fun HeroText(content: @Composable () -> Unit) {
    val wide = LocalWide.current
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.BottomStart).padding(start = 20.dp, end = if (wide) 120.dp else 20.dp,
            bottom = if (wide) 28.dp else 40.dp).widthIn(max = 620.dp)) { content() }
    }
}

/** Live has no artwork: an accent glow and the channel logo fill the space instead of a black box. */
@Composable
private fun LiveSlide(model: AppModel, ch: Channel, recent: List<Channel>) {
    val wide = LocalWide.current
    val now = rememberNow(model, ch)
    Box(Modifier.fillMaxSize().drawBehind {
        drawRect(Brush.radialGradient(listOf(Z.accent.copy(alpha = 0.38f), Color(0xFF06B6D4).copy(alpha = 0.10f), Color.Transparent),
            center = Offset(size.width * 0.78f, size.height * 0.42f), radius = size.height * 1.1f))
    }) {
        Box(Modifier.align(if (wide) Alignment.CenterEnd else Alignment.TopEnd)
            .padding(end = if (wide) 72.dp else 20.dp, top = if (wide) 0.dp else 24.dp)
            .size(if (wide) 220.dp else 110.dp).clip(RoundedCornerShape(28.dp)).background(Color.White.copy(alpha = 0.06f)),
            contentAlignment = Alignment.Center) {
            ChannelLogo(ch.logo, Modifier.fillMaxSize(0.7f), ch.altLogo)
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.6f to Color.Transparent, 1f to Z.bg)))
        HeroText {
            LiveBadge()
            Spacer(Modifier.height(10.dp))
            val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            val greeting = when (hour) { in 5..11 -> "GOOD MORNING"; in 12..16 -> "GOOD AFTERNOON"; else -> "GOOD EVENING" }
            Text("$greeting · BACK TO YOUR CHANNEL", color = Z.focus, style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(8.dp))
            Text(ch.name, style = MaterialTheme.typography.headlineMedium.copy(fontSize = if (wide) 44.sp else 30.sp),
                fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            now?.let { p ->
                val t = System.currentTimeMillis() / 1000
                Spacer(Modifier.height(6.dp))
                Text(p.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${clock(p.start)} – ${clock(p.end)} · ${((p.end - t) / 60).coerceAtLeast(1)} min left",
                    color = Z.textMuted, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(10.dp))
                ProgressBar((t - p.start).toFloat() / (p.end - p.start).coerceAtLeast(1))
            }
            Spacer(Modifier.height(18.dp))
            HeroButton(Icons.Rounded.PlayArrow, "Watch Live", primary = true) { model.playChannel(ch, recent, full = true) }
        }
    }
}

@Composable
private fun ProgressBar(frac: Float) =
    Box(Modifier.width(220.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Z.surfaceHigh)) {
        Box(Modifier.fillMaxWidth(frac.coerceIn(0f, 1f)).fillMaxHeight().background(Z.accentGradient))
    }

@Composable
private fun VodSlide(model: AppModel, c: WatchProgress, backdrop: String?) {
    val wide = LocalWide.current
    // Slow push-in on the art while the slide is up (Ken Burns), so the hero never sits still.
    val zoom = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(1f) }
    androidx.compose.runtime.LaunchedEffect(Unit) { zoom.animateTo(1.06f, tween(4_000, easing = androidx.compose.animation.core.LinearEasing)) }
    Box(Modifier.fillMaxSize()) {
        if (!backdrop.isNullOrBlank()) AsyncImage(backdrop, null, Modifier.fillMaxSize()
            .graphicsLayer { scaleX = zoom.value; scaleY = zoom.value }, contentScale = ContentScale.Crop)
        HeroScrims()
        HeroText {
            run {
                val kindLabel = if (c.kind == ContentKind.MOVIE) "Movie" else "Series"
                Text("CONTINUE WATCHING · $kindLabel", color = Z.focus, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(8.dp))
                Text(c.title.substringBefore(" · "), style = MaterialTheme.typography.headlineMedium.copy(fontSize = if (wide) 44.sp else 30.sp),
                    fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                val left = ((c.durationMs - c.positionMs) / 60_000).coerceAtLeast(1)
                val ep = c.title.substringAfter(" · ", "")
                Text(listOf(if (c.positionMs == 0L) "Next episode" else "$left min left", ep, cleanEpisodeTitle(c.subtitle, c.title.substringBefore(" · ")))
                    .filter { it.isNotBlank() && it != "Movie" }.distinct().joinToString(" · "),
                    color = Z.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(10.dp))
                ProgressBar(c.positionMs.toFloat() / c.durationMs.coerceAtLeast(1))
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(if (wide) 12.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    HeroButton(Icons.Rounded.PlayArrow, if (c.positionMs == 0L) "Play" else "Resume", primary = true) { model.resume(c) }
                    HeroButton(null, "Details", primary = false) { model.openDetails(c) }
                    val favKind = if (c.kind == ContentKind.MOVIE) ContentKind.MOVIE else ContentKind.SERIES
                    val favId = if (c.kind == ContentKind.MOVIE) c.streamId else c.seriesId
                    if (favId != null) {
                        val inList = model.userVersion.let { model.isFavorite(favKind, favId) }
                        HeroButton(if (inList) Icons.Rounded.Check else Icons.Rounded.Add, "My list", primary = false, ghost = true) {
                            model.toggleFavorite(favKind, favId)
                        }
                    }
                }
            }
        }
    }
}

@Composable
/** "Euphoria - S01E06 - The Next Episode" -> "The Next Episode" (providers repeat the show + code). */
fun cleanEpisodeTitle(raw: String, series: String): String {
    var t = raw.trim()
    if (series.isNotBlank() && t.startsWith(series, ignoreCase = true)) t = t.substring(series.length)
    t = t.replace(Regex("""^[\s\-–—:|]*S\d{1,2}\s*E\d{1,3}[\s\-–—:|]*""", RegexOption.IGNORE_CASE), "")
    return t.trim().trimStart('-', '–', '—', ':', '|').trim()
}

@Composable
private fun HeroButton(icon: ImageVector?, label: String, primary: Boolean, ghost: Boolean = false, onClick: () -> Unit) {
    val compact = !LocalWide.current
    Row(
        Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50))
            .background(when {
                primary -> Z.accentGradient
                ghost -> SolidColor(Color.Transparent)
                else -> SolidColor(Color.White.copy(alpha = 0.12f))
            })
            .clickable(onClick = onClick).padding(horizontal = if (compact) 14.dp else 22.dp, vertical = if (compact) 9.dp else 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
        Text(label, color = Color.White, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun LiveBadge() = Text("LIVE", color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelMedium,
    fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Z.live).padding(horizontal = 8.dp, vertical = 2.dp))

/** v9's Recordings: DVR captures, newest first. Tap = play, long-press = stop/delete. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun RecordingsRow(model: AppModel) {
    var tick by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val list = androidx.compose.runtime.remember(model.recordingsVersion, tick) { model.recorder.list() }
    val active = list.any { it.status == com.ziptv.core.RecordingStatus.RECORDING || it.status == com.ziptv.core.RecordingStatus.SCHEDULED }
    androidx.compose.runtime.LaunchedEffect(active, tick) { if (active) { kotlinx.coroutines.delay(5000); tick++ } }
    if (list.isEmpty()) return
    Column {
        RowTitle("Recordings")
        ScrollRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(list, key = { it.id }) { r ->
                val status = when (r.status) {
                    com.ziptv.core.RecordingStatus.RECORDING -> "● REC · ${r.bytes.toLong() / (1 shl 20)} MB"
                    com.ziptv.core.RecordingStatus.SCHEDULED -> "Scheduled · ${clock(r.start)}"
                    com.ziptv.core.RecordingStatus.DONE -> "${r.bytes.toLong() / (1 shl 20)} MB"
                    com.ziptv.core.RecordingStatus.FAILED -> r.error?.let { "Failed · $it" } ?: "Failed"
                }
                Column(
                    Modifier.animateItem().width(240.dp).focusRing(RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp)).background(Z.surface)
                        .combinedClickable(
                            onClick = { if (r.status == com.ziptv.core.RecordingStatus.DONE || r.status == com.ziptv.core.RecordingStatus.RECORDING) model.playRecording(r) },
                            onLongClick = { model.deleteRecording(r) },
                        ).padding(14.dp),
                ) {
                    Text(r.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(r.channel, color = Z.textMuted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(status, color = if (r.status == com.ziptv.core.RecordingStatus.RECORDING) Z.live else Z.textMuted,
                        style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    }
}

@Composable
internal fun RowTitle(title: String) =
    Text(title, Modifier.padding(horizontal = 20.dp, vertical = 6.dp), style = MaterialTheme.typography.titleLarge)

@Composable
private fun ProgressRow(title: String, items: List<WatchProgress>, model: AppModel, onAll: () -> Unit) {
    val seeAll = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
    Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { RowTitle(title) }
        Text("See all", Modifier.focusRequester(seeAll).focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).clickable(onClick = onAll)
            .padding(horizontal = 14.dp, vertical = 8.dp), color = Z.focus, style = MaterialTheme.typography.titleMedium)
    }
    ScrollRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(items, key = { it.key }) { p -> ProgressCard(p, model, Modifier.animateItem().width(270.dp), seeAll) }
    }
}

/** "See all": everything started and not finished, newest first. */
@Composable
private fun StartedScreen(items: List<WatchProgress>, model: AppModel, onBack: () -> Unit) {
    val first = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
    if (LocalDevice.current == DeviceClass.Tv) androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    val wide = LocalWide.current
    LazyVerticalGrid(GridCells.Adaptive(if (wide) 250.dp else 160.dp), Modifier.fillMaxSize().padding(top = LocalTopInset.current),
        contentPadding = PaddingValues(if (wide) 20.dp else 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.focusRequester(first)) { IconAction(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onClick = onBack) }
                RowTitle("Continue watching")
            }
        }
        items(items, key = { it.key }) { p -> ProgressCard(p, model, Modifier.animateItem()) }
    }
}

@Composable
private fun ProgressCard(p: WatchProgress, model: AppModel, modifier: Modifier, above: androidx.compose.ui.focus.FocusRequester? = null) {
    val tv = LocalDevice.current == DeviceClass.Tv
    val art = rememberBackdrop(model, p)
    // The X sits inside the card, where the D-pad's geometric search can't find it: Up from the card goes to it.
    val (card, x) = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester.createRefs() }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    Box(modifier) {
        ArtCard(Modifier.focusRequester(card).focusProperties { up = x }, 16f / 9f, onClick = { model.resume(p) }, art = {
            Icon(Icons.Rounded.Movie, null, tint = Z.textMuted)
            if (!art.isNullOrBlank()) AsyncImage(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            val frac = if (p.durationMs > 0) (p.positionMs.toFloat() / p.durationMs).coerceIn(0f, 1f) else 0f
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Z.bg.copy(alpha = 0.6f))) {
                Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(Z.accentGradient))
            }
        }) {
            Text(p.title.substringBefore(" · "), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val left = ((p.durationMs - p.positionMs) / 60_000).coerceAtLeast(1)
            Text(listOf(p.title.substringAfter(" · ", ""), if (p.positionMs == 0L) "Next episode" else "$left min left").filter { it.isNotBlank() }.joinToString(" · "),
                color = Z.textMuted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.Close, "Remove ${p.title.substringBefore(" · ")} from Continue watching", tint = Color.White,
            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).focusRequester(x).focusProperties { down = card; if (above != null) up = above }.focusRing(RoundedCornerShape(50))
                .clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.65f)).clickable {
                    // A remote's focus moves on before its card goes.
                    if (tv) focus.moveFocus(FocusDirection.Right) || focus.moveFocus(FocusDirection.Left) || focus.moveFocus(FocusDirection.Up)
                    model.removeFromContinue(p)
                }.padding(7.dp).size(18.dp))
    }
}

@Composable
internal fun ChannelRow(title: String, channels: List<Channel>, model: AppModel, onPlay: (Channel) -> Unit = { model.playChannel(it, channels, full = true) }) {
    RowTitle(title)
    ScrollRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(channels, key = { it.streamId }) { ch -> ChannelCard(ch, Modifier.width(210.dp)) { onPlay(ch) } }
    }
}

@Composable
internal fun ChannelCard(ch: Channel, modifier: Modifier, onClick: () -> Unit) {
    ArtCard(modifier, 16f / 9f, onClick = onClick, art = {
        ChannelLogo(ch.logo, Modifier.fillMaxSize(0.62f), ch.altLogo)
        Box(Modifier.align(Alignment.TopStart).padding(8.dp)) { LiveBadge() }
    }) {
        Text(ch.name, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun PosterRow(title: String, items: List<Triple<String, String?, Any>>, ratings: List<Float>, width: Dp = 140.dp,
                      actions: (@Composable () -> Unit)? = null, onOpen: (Any) -> Unit) {
    if (actions == null) RowTitle(title)
    else Row(Modifier.padding(end = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.weight(1f, fill = false)) { RowTitle(title) }
        actions()
    }
    ScrollRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(items.size) { i ->
            val (name, image, item) = items[i]
            ArtCard(Modifier.width(width), onClick = { onOpen(item) }, art = {
                Icon(Icons.Rounded.Movie, null, tint = Z.textMuted)
                if (!image.isNullOrBlank()) AsyncImage(image, name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }) {
                Text(name, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                if (ratings[i] > 0f) Text("★ %.1f".format(ratings[i]), color = Z.textMuted, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
