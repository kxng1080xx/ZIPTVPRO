package com.ziptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SpaceBar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.ziptv.core.Channel
import com.ziptv.core.ContentKind
import com.ziptv.core.Movie
import com.ziptv.core.Series
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class SearchKind(val label: String) { All("All"), Movies("Movies"), Series("Series"), Anime("Anime"), Channels("Channels") }

private data class Found(val channels: List<Channel> = emptyList(), val movies: List<Poster> = emptyList(), val series: List<Poster> = emptyList(),
                         val anime: List<Poster> = emptyList(), val done: Boolean = false) {
    val empty get() = channels.isEmpty() && movies.isEmpty() && series.isEmpty() && anime.isEmpty()
    fun count(k: SearchKind) = when (k) { SearchKind.All -> 1; SearchKind.Movies -> movies.size; SearchKind.Series -> series.size
        SearchKind.Anime -> anime.size; SearchKind.Channels -> channels.size }
}

/** The last finished search: back from a result shows it at once. */
private var lastFound: Pair<List<Any?>, Found>? = null

/** How well a title answers [query]: 3 the same, 2 starts with it (whole words 2.5), 1 has it somewhere, 0 not at all. */
internal fun nameScore(name: String, query: String): Double {
    fun fold(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
        .replace(Regex("[^\\p{L}\\p{N}+]+"), " ").trim()
    val n = fold(name.replace(Regex("""\(\d{4}\)\s*$"""), "")); val q = fold(query)
    return when { q.isEmpty() -> 0.0; n == q -> 3.0; n.startsWith("$q ") -> 2.5; n.startsWith(q) -> 2.0; q in n -> 1.0; else -> 0.0 }
}

@Composable
fun SearchScreen(model: AppModel) {
    val lib = model.library ?: return
    val query = model.searchQuery.trim()
    val found by produceState<Found?>(null, lib, query, model.catalogVersion) {
        if (query.length < 2) { value = null; return@produceState }
        val key = listOf(lib, query, model.catalogVersion)
        lastFound?.takeIf { it.first == key }?.let { value = it.second; return@produceState }
        delay(200) // debounce typing; the previous results stay up meanwhile
        val cats = withContext(Dispatchers.IO) { runCatching { Extras.animeCategories(lib) }.getOrDefault(emptySet()) }
        val own = withContext(Dispatchers.IO) { lib.search(query, 40u).let { r -> r.copy(movies = lib.distinctMovies(r.movies), series = lib.distinctSeries(r.series)) } }
        var extra = emptyList<Movie>() to emptyList<Series>(); var kitsu = emptyList<Series>()
        // A show is listed once: anime (Kitsu's or the playlist's anime categories) under Anime, the rest under Series.
        fun show(done: Boolean) {
            val ids = kitsu.mapTo(HashSet()) { it.seriesId }
            val (anime, series) = (own.series + extra.second).takeUnless { model.isHiddenTab(Tab.Series) }.orEmpty().filter { it.seriesId !in ids }.partition { it.categoryId in cats }
            value = Found(own.channels.takeUnless { model.isHiddenTab(Tab.Live) }.orEmpty(),
                (own.movies + extra.first).takeUnless { model.isHiddenTab(Tab.Movies) }.orEmpty().map { it.poster() },
                series.map { it.poster() }, (kitsu + anime).map { it.poster() }, done)
        }
        show(false)
        delay(300) // network: wait for typing to settle
        coroutineScope {
            launch { extra = runCatching { Extras.search(lib, query) }.getOrDefault(extra); show(false) }
            if (!model.isHiddenTab(Tab.Anime)) launch { kitsu = runCatching { Extras.searchAnime(lib, query, model::isHiddenCategory) }.getOrDefault(kitsu); show(false) }
        }
        show(true)
        lastFound = key to value!!
    }
    model.platform.BackHandler(enabled = !model.fullscreen && model.searchQuery.isNotEmpty()) {
        if (model.searchKind != SearchKind.All) model.searchKind = SearchKind.All else model.searchQuery = ""
    }
    val tv = LocalDevice.current == DeviceClass.Tv
    Column(Modifier.fillMaxSize()) {
        // Wide touch screens have the box in the header.
        if (!LocalWide.current || LocalShort.current || LocalDevice.current != DeviceClass.Touch) {
            val focus = remember { FocusRequester() }
            if (LocalDevice.current == DeviceClass.Desktop || (!tv && model.searchQuery.isEmpty())) LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            SearchField(model, Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 8.dp).widthIn(max = 760.dp).fillMaxWidth().focusRequester(focus))
        }
        Row(Modifier.fillMaxSize()) {
            if (tv) Keypad(model)
            Box(Modifier.weight(1f).fillMaxHeight()) {
                val f = found
                when {
                    query.length < 2 -> Browse(model)
                    f == null || (f.empty && !f.done) -> Column(Modifier.padding(20.dp)) { SearchSkeleton() }
                    f.empty -> Browse(model, notFound = query)
                    else -> Results(model, query, f)
                }
            }
        }
    }
}

/** The search pill, here and in the header of wide touch screens. On TV it only shows the text: a text field there opens the TV's own keyboard over [Keypad]. */
@Composable
internal fun SearchField(model: AppModel, modifier: Modifier, onType: () -> Unit = {}) {
    val pill: @Composable (@Composable () -> Unit) -> Unit = { inner ->
        Row(Modifier.clip(RoundedCornerShape(50)).background(Z.surfaceHigh).padding(start = 18.dp, end = 8.dp).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Search, null, tint = Z.textMuted)
            Box(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                if (model.searchQuery.isEmpty()) Text("Movies, series, anime, channels…", color = Z.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                inner()
            }
            if (model.searchQuery.isNotEmpty() && LocalDevice.current != DeviceClass.Tv) Icon(Icons.Rounded.Close, "Clear search",
                Modifier.clip(RoundedCornerShape(50)).clickable { model.searchQuery = "" }.padding(8.dp).size(20.dp), tint = Z.textMuted)
        }
    }
    if (LocalDevice.current == DeviceClass.Tv) {
        Box(modifier) { pill { Text(model.searchQuery, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.StartEllipsis) } }
        return
    }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    // Text set from outside (a recent search): the caret goes after it.
    var field by remember { mutableStateOf(TextFieldValue()) }
    if (field.text != model.searchQuery) field = TextFieldValue(model.searchQuery, TextRange(model.searchQuery.length))
    BasicTextField(
        value = field,
        onValueChange = {
            val typed = it.text != field.text
            field = it
            if (typed) { model.searchQuery = it.text; model.searchKind = SearchKind.All; onType() }
        },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Z.text),
        cursorBrush = SolidColor(Z.focus),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { model.rememberSearch(); keyboard?.hide() }),
        modifier = modifier.focusRing(RoundedCornerShape(50), lift = 1f),
        decorationBox = { pill(it) },
    )
}

/** TV: letters beside the results, which follow every press. */
@Composable
private fun Keypad(model: AppModel) {
    fun type(q: String) { model.searchQuery = q; model.searchKind = SearchKind.All }
    Column(Modifier.width(276.dp).padding(start = 20.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        (('a'..'z') + ('0'..'9')).chunked(6).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { c -> PadKey(Modifier.weight(1f), { type(model.searchQuery + c) }) { Text(c.uppercase(), style = MaterialTheme.typography.titleMedium) } }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PadKey(Modifier.weight(1f), { if (model.searchQuery.isNotEmpty()) type(model.searchQuery + " ") }) { Icon(Icons.Rounded.SpaceBar, "Space", Modifier.size(20.dp)) }
            PadKey(Modifier.weight(1f), { type(model.searchQuery.dropLast(1)) }) { Icon(Icons.AutoMirrored.Rounded.Backspace, "Delete", Modifier.size(20.dp)) }
            PadKey(Modifier.weight(1f), { type("") }) { Text("Clear", style = MaterialTheme.typography.labelLarge) }
        }
    }
}

@Composable
private fun PadKey(modifier: Modifier, onClick: () -> Unit, content: @Composable () -> Unit) =
    Box(modifier.height(38.dp).focusRing(RoundedCornerShape(10.dp), lift = 1.1f).clip(RoundedCornerShape(10.dp)).background(Z.surfaceHigh).clickable(onClick = onClick),
        contentAlignment = Alignment.Center) { content() }

@Composable
private fun Pill(text: String, selected: Boolean = false, icon: ImageVector? = null, onClick: () -> Unit) =
    Row(Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).background(if (selected) Z.accentGradient else SolidColor(Z.surfaceHigh))
        .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, null, Modifier.padding(end = 8.dp).size(16.dp), tint = Z.textMuted)
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 260.dp), style = MaterialTheme.typography.labelLarge)
    }

/** Movie genres with a tile, and its hue. */
private val TILES = listOf("Action" to 12f, "Comedy" to 40f, "Horror" to 350f, "Sci-Fi" to 200f, "Romance" to 325f, "Thriller" to 260f,
    "Animation" to 165f, "Family" to 95f, "Crime" to 225f, "Documentary" to 185f)

/** Nothing typed yet, or nothing found: recent searches, genres and what's popular. */
@Composable
private fun Browse(model: AppModel, notFound: String? = null) {
    val lib = model.library ?: return
    val recent = remember(model.userVersion, model.user) { model.recentSearches() }
    LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (notFound != null) item {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text("No results for “$notFound”", style = MaterialTheme.typography.titleLarge)
                Text("Check the spelling, or try fewer words.", Modifier.padding(top = 4.dp), color = Z.textMuted)
            }
        }
        else if (recent.isNotEmpty()) item {
            Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { RowTitle("Recent searches") }
                Text("Clear", Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).clickable { model.clearSearches() }
                    .padding(horizontal = 14.dp, vertical = 8.dp), color = Z.focus, style = MaterialTheme.typography.titleMedium)
            }
            LazyRow(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(recent) { q -> Pill(q, icon = Icons.Rounded.History) { model.searchQuery = q } }
            }
        }
        if (!model.isHiddenTab(Tab.Movies)) {
            if (notFound == null) item {
                RowTitle("Browse movies by genre")
                BoxWithConstraints(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                    val cols = (maxWidth / 130.dp).toInt().let { if (it >= 5) 5 else 2 }
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        TILES.chunked(cols).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                row.forEach { (name, hue) ->
                                    Box(Modifier.weight(1f).height(68.dp).focusRing(RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp))
                                        .background(Brush.linearGradient(listOf(Color.hsv(hue, 0.62f, 0.58f), Color.hsv((hue + 25) % 360, 0.65f, 0.26f))))
                                        .clickable { model.browseGenre(name) }.padding(14.dp), contentAlignment = Alignment.BottomStart) {
                                        Text(name, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { CategoryRow(model, lib, true, "Popular", listOf("top"), "Popular movies") { model.openFromSearch(it) } }
        }
        if (!model.isHiddenTab(Tab.Series)) item { CategoryRow(model, lib, false, "Popular", listOf("top"), "Popular series") { model.openFromSearch(it) } }
    }
}

@Composable
private fun Results(model: AppModel, query: String, f: Found) {
    val kind = model.searchKind.takeIf { f.count(it) > 0 } ?: SearchKind.All
    fun open(p: Poster, anime: Boolean = false) { model.rememberSearch(); model.openFromSearch(p.item, anime) }
    fun play(ch: Channel) { model.rememberSearch(); model.playChannel(ch, f.channels, full = true) }
    Column(Modifier.fillMaxSize()) {
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(SearchKind.entries.filter { f.count(it) > 0 }) { k ->
                Pill(if (k == SearchKind.All) k.label else "${k.label}  ${f.count(k)}", k == kind) { model.searchKind = k }
            }
        }
        val grid = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp)
        when (kind) {
            SearchKind.Movies -> PosterGrid(f.movies, grid, { open(it) })
            SearchKind.Series -> PosterGrid(f.series, grid, { open(it) })
            SearchKind.Anime -> PosterGrid(f.anime, grid, { open(it, true) })
            SearchKind.Channels -> LazyVerticalGrid(GridCells.Adaptive(170.dp), grid, contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                items(f.channels, key = { it.streamId }) { ch -> ChannelCard(ch, Modifier) { play(ch) } }
            }
            SearchKind.All -> {
                // The best title by name, the better rated of two alike; a channel only when it answers better ("cnn").
                val top = (f.movies + f.series + f.anime).maxByOrNull { nameScore(it.title, query) * 100 + knownRating(it.rating) }?.takeIf { nameScore(it.title, query) > 0 }
                val channelFirst = (f.channels.maxOfOrNull { nameScore(it.name, query) } ?: 0.0) > (top?.let { nameScore(it.title, query) } ?: 0.0)
                // No keys: results come in parts, and a keyed list would stay on the part that came first, above it the top result.
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    fun channels() { if (f.channels.isNotEmpty()) item { ChannelRow("Channels", f.channels, model, ::play) } }
                    fun row(title: String, list: List<Poster>, anime: Boolean = false) {
                        if (list.isNotEmpty()) item {
                            PosterRow(title, list.map { Triple(it.title, it.image, it) }, ratings = list.map { it.rating }) { open(it as Poster, anime) }
                        }
                    }
                    if (channelFirst) channels()
                    else if (top != null) item { TopResult(model, top, top in f.anime) { open(top, top in f.anime) } }
                    row("Movies", f.movies); row("Series", f.series); row("Anime", f.anime, true)
                    if (!channelFirst) channels()
                    if (!f.done) item { Box(Modifier.padding(20.dp)) { SearchSkeleton() } }
                }
            }
        }
    }
}

@Composable
private fun TopResult(model: AppModel, p: Poster, anime: Boolean, onOpen: () -> Unit) {
    val movie = p.item is Movie
    val meta by produceState<com.ziptv.core.Meta?>(null, p.id) {
        value = withContext(Dispatchers.IO) { runCatching { model.tmdb.lookup(if (movie) ContentKind.MOVIE else ContentKind.SERIES, p.title, p.year) }.getOrNull() }
    }
    val wide = LocalWide.current
    Box(Modifier.padding(horizontal = 20.dp, vertical = 8.dp).widthIn(max = 860.dp).fillMaxWidth().height(if (wide) 220.dp else 180.dp)
        .focusRing(RoundedCornerShape(18.dp), lift = 1.02f).clip(RoundedCornerShape(18.dp)).background(Z.surfaceHigh).clickable(onClick = onOpen)) {
        (meta?.backdrop ?: p.image)?.let { AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Z.bg.copy(alpha = 0.94f), Z.bg.copy(alpha = 0.75f), Z.bg.copy(alpha = 0.15f)))))
        Row(Modifier.fillMaxHeight().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.fillMaxHeight().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).background(Z.surface)) {
                p.image?.let { AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
            Column(Modifier.padding(start = 18.dp).widthIn(max = 460.dp)) {
                Text("TOP RESULT", color = Z.focus, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Text(p.title, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(if (anime) "Anime" else if (movie) "Movie" else "Series", p.year?.take(4), knownRating(p.rating).takeIf { it > 0 }?.let { "★ %.1f".format(it) }).joinToString(" · "),
                    Modifier.padding(top = 4.dp), color = Z.textMuted, style = MaterialTheme.typography.bodyMedium)
                meta?.overview?.takeIf { it.isNotBlank() }?.let { Text(it, Modifier.padding(top = 8.dp), maxLines = if (wide) 3 else 2, overflow = TextOverflow.Ellipsis,
                    color = Z.text.copy(alpha = 0.85f), style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}

@Composable
private fun SearchSkeleton() {
    val shine = shimmerBrush()
    Row(Modifier.clip(RoundedCornerShape(0.dp)), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        repeat(if (LocalWide.current) 5 else 2) { Box(Modifier.width(140.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(shine)) }
    }
}
