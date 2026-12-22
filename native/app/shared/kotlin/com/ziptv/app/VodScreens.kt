package com.ziptv.app

import androidx.compose.runtime.remember
import androidx.compose.animation.core.animateFloat

import androidx.compose.foundation.background
import androidx.compose.runtime.key
import com.ziptv.sources.SourceFormat
import com.ziptv.sources.SourceLink
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.ziptv.core.ContentKind
import com.ziptv.core.Episode
import com.ziptv.core.Movie
import com.ziptv.core.SearchResults
import com.ziptv.core.Series
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Poster data shared by movies and series; `item` is the Movie or Series itself. */
private data class Poster(val id: String, val title: String, val image: String?, val rating: Float, val year: String?, val item: Any)

@Composable
fun MoviesScreen(model: AppModel) {
    var category by rememberSaveable(model.active?.id) { mutableStateOf(CAT_ALL) }
    var f by rememberSaveable(stateSaver = Filter.saver) { mutableStateOf(Filter()) } // above the details page: Back finds it as it was
    model.openMovie?.let { m ->
        model.platform.BackHandler(enabled = !model.fullscreen) { model.openMovie = null }
        androidx.compose.runtime.key(m.streamId) { MovieDetail(model, m) { model.openMovie = null } } // new movie = back to the top
        return
    }
    model.openPerson?.let { c ->
        model.platform.BackHandler(enabled = !model.fullscreen) { model.openPerson = null }
        ActorScreen(model, c) { model.openPerson = null }
        return
    }
    model.openList?.let { name ->
        model.platform.BackHandler(enabled = !model.fullscreen) { model.openList = null }
        MovieListScreen(model, name) { model.openList = null }
        return
    }
    CatalogScreen(model, ContentKind.MOVIE, category, { category = it }, key = f, newestFirst = !f.on,
        load = { cat ->
            val lib = model.library ?: return@CatalogScreen emptyList()
            if (f.on && cat == CAT_ALL) {
                val found = Extras.discoverMovies(lib, SHOW[f.show], MOVIE_GENRES.getOrNull(f.genre - 1), f, model::isHiddenCategory)
                // The playlist's own have no genres, so they join in only without one. The catalog's come first: they have ratings.
                val whole = f.show == 0 && f.genre == 0
                return@CatalogScreen (if (whole) lib.distinctMovies(found + lib.movies(null).filter { !model.isHiddenCategory(it.categoryId) }) else found)
                    .map { Poster(it.streamId, it.name, it.poster, it.rating, it.year, it) }.refine(f, { it.title }, { it.rating }, { it.year })
            }
            val list = when (cat) {
                CAT_FAV -> lib.moviesByIds(model.user?.favorites(ContentKind.MOVIE) ?: emptyList())
                CAT_ALL -> lib.distinctMovies(lib.movies(null).filter { !model.isHiddenCategory(it.categoryId) })
                else -> lib.movies(cat)
            }
            list.map { Poster(it.streamId, it.name, it.poster, it.rating, it.year, it) }
        },
        extra = { if (f.on) emptyList() else model.library?.let { lib -> Extras.movies(lib).map { Poster(it.streamId, it.name, it.poster, it.rating, it.year, it) } }.orEmpty() },
        onOpen = { model.openMovie = it.item as Movie },
        header = {
            Column {
                FilterBar(f, MOVIE_GENRES) { f = it }
                if (!f.on) { MovieListsShelf(model); CategoryRows(model, ContentKind.MOVIE); AllTitle("All movies") }
            }
        })
}

@Composable
fun SeriesScreen(model: AppModel) {
    var category by rememberSaveable(model.active?.id) { mutableStateOf(CAT_ALL) }
    var f by rememberSaveable(stateSaver = Filter.saver) { mutableStateOf(Filter()) } // above the details page: Back finds it as it was
    model.openSeries?.let { s ->
        model.platform.BackHandler(enabled = !model.fullscreen) { model.openSeries = null }
        key(s.seriesId) { EpisodesScreen(model, s) { model.openSeries = null } } // an alert can swap one show for another
        return
    }
    CatalogScreen(model, ContentKind.SERIES, category, { category = it }, key = f, newestFirst = !f.on,
        load = { cat ->
            val lib = model.library ?: return@CatalogScreen emptyList()
            if (f.on && cat == CAT_ALL) {
                val found = Extras.discoverSeries(lib, SHOW[f.show], SERIES_GENRES.getOrNull(f.genre - 1), f, model::isHiddenCategory)
                // The playlist's own have no genres, so they join in only without one. The catalog's come first: they have ratings.
                val whole = f.show == 0 && f.genre == 0
                return@CatalogScreen (if (whole) lib.distinctSeries(found + lib.series(null).filter { !model.isHiddenCategory(it.categoryId) }) else found)
                    .map { Poster(it.seriesId, it.name, it.cover, it.rating, it.year, it) }.refine(f, { it.title }, { it.rating }, { it.year })
            }
            val list = when (cat) {
                CAT_FAV -> lib.seriesByIds(model.user?.favorites(ContentKind.SERIES) ?: emptyList())
                CAT_ALL -> lib.distinctSeries(lib.series(null).filter { !model.isHiddenCategory(it.categoryId) })
                else -> lib.series(cat)
            }
            list.map { Poster(it.seriesId, it.name, it.cover, it.rating, it.year, it) }
        },
        extra = { if (f.on) emptyList() else model.library?.let { lib -> Extras.series(lib).map { Poster(it.seriesId, it.name, it.cover, it.rating, it.year, it) } }.orEmpty() },
        onOpen = { model.openSeries = it.item as Series },
        header = {
            Column {
                FilterBar(f, SERIES_GENRES) { f = it }
                if (!f.on) { CategoryRows(model, ContentKind.SERIES); AllTitle("All series") }
            }
        })
}

private fun Series.poster() = Poster(seriesId, name, cover, rating, year, this)

/** Series, anime only: the playlist's anime categories plus Kitsu's catalog (played like any extra series). */
@Composable
fun AnimeScreen(model: AppModel) {
    model.openSeries?.let { s ->
        model.platform.BackHandler(enabled = !model.fullscreen) { model.openSeries = null }
        key(s.seriesId) { EpisodesScreen(model, s) { model.openSeries = null } } // an alert can swap one show for another
        return
    }
    var genre by rememberSaveable { mutableStateOf(0) } // 0 = all, else ANIME_GENRES[genre - 1]
    CatalogScreen(model, ContentKind.SERIES, CAT_ALL, {}, key = "anime" to genre, newestFirst = false,
        load = {
            val lib = model.library ?: return@CatalogScreen emptyList()
            val g = ANIME_GENRES.getOrNull(genre - 1)
            val kitsu = Extras.animeRow(lib, kitsuPages(if (g == null) "kitsu-anime-popular" else "kitsu-anime-popular/genre=$g", 10), model::isHiddenCategory)
            (if (g == null) Extras.playlistAnime(lib, model::isHiddenCategory) + kitsu else kitsu).map { it.poster() }
        },
        onOpen = { model.openSeries = it.item as Series },
        header = {
            Column {
                Row(Modifier.padding(start = 8.dp, top = 4.dp, bottom = 10.dp)) {
                    FilterDropdown(listOf("All genres") + ANIME_GENRES, genre) { genre = it }
                }
                if (genre == 0) { AnimeRows(model); AllTitle("All anime") }
            }
        })
}

/** Kitsu's genres that filter (its multi-word ones, e.g. "Slice of Life", come back unfiltered). */
private val ANIME_GENRES = listOf("Action", "Adventure", "Comedy", "Drama", "Fantasy", "Horror", "Mecha", "Mystery", "Psychological",
    "Romance", "School", "Sci-Fi", "Sports", "Supernatural", "Thriller")

private fun kitsuPages(base: String, n: Int) = (0 until n).map { if (it == 0) base else if ('=' in base) "$base&skip=${it * 20}" else "$base/skip=${it * 20}" }

private val ANIME_ROWS = listOf("Trending" to listOf("kitsu-anime-trending"), "Airing now" to kitsuPages("kitsu-anime-airing", 2),
    "Popular" to kitsuPages("kitsu-anime-popular", 2), "Top rated" to kitsuPages("kitsu-anime-rating", 2)) +
    listOf("Action", "Comedy", "Fantasy", "Romance", "Sci-Fi", "Sports", "Mystery", "Horror").map { it to listOf("kitsu-anime-popular/genre=$it") }

@Composable
private fun AnimeRows(model: AppModel) {
    val lib = model.library ?: return
    Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val mine = rememberPosters(lib, model.catalogVersion, "anime-own", disk = "${model.active?.id}-anime-own") {
            Extras.playlistAnime(lib, model::isHiddenCategory).map { it.poster() }
        }.orEmpty()
        PosterRowOf(model, "In your playlist", mine)
        ANIME_ROWS.forEach { (title, paths) ->
            val items = rememberPosters(lib, model.catalogVersion, "anime", title, disk = "${model.active?.id}-anime-$title") {
                Extras.animeRow(lib, paths, model::isHiddenCategory).map { it.poster() }
            }.orEmpty()
            PosterRowOf(model, title, items)
        }
    }
}

private val YEAR = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)

/** The Movies / Series filter: what to show, a genre (Cinemeta's genre names), then rating, year and order (Filters.kt). */
private val SHOW = listOf("All", "Popular", "New releases", "Recently added")
private val MOVIE_GENRES = listOf("Action", "Adventure", "Animation", "Comedy", "Crime", "Documentary", "Drama", "Family", "Fantasy",
    "History", "Horror", "Music", "Mystery", "Romance", "Sci-Fi", "Sport", "Thriller", "War", "Western")
private val SERIES_GENRES = listOf("Action", "Adventure", "Animation", "Comedy", "Crime", "Documentary", "Drama", "Family", "Fantasy",
    "History", "Horror", "Mystery", "Reality-TV", "Romance", "Sci-Fi", "Talk-Show", "Thriller", "War", "Western")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterBar(f: Filter, genres: List<String>, onChange: (Filter) -> Unit) {
    val first = remember { FocusRequester() }
    FlowRow(Modifier.padding(start = 8.dp, top = 4.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FilterDropdown(SHOW, f.show, Modifier.focusRequester(first)) { onChange(f.copy(show = it, genre = if (SHOW[it] == "Recently added") 0 else f.genre)) }
        if (SHOW[f.show] != "Recently added") FilterDropdown(listOf("All genres") + genres, f.genre) { onChange(f.copy(genre = it)) } // the provider's list has no genres
        FilterDropdown(RATINGS, f.rating) { onChange(f.copy(rating = it)) }
        FilterDropdown(YEARS.map { it.first }, f.year) { onChange(f.copy(year = it)) }
        FilterDropdown(SORTS, f.sort) { onChange(f.copy(sort = it)) }
        if (f.on) Text("Clear", Modifier.focusRing(RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp))
            .clickable { runCatching { first.requestFocus() }; onChange(Filter()) }.padding(horizontal = 16.dp, vertical = 10.dp),
            color = Z.focus, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

/** A pill with a menu, like the season picker (D-pad: OK opens, arrows move, Back closes). */
@Composable
private fun FilterDropdown(options: List<String>, selected: Int, modifier: Modifier = Modifier, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier.focusRing(RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp)).background(Z.surfaceHigh)
                .clickable { open = true }.padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(options[selected], style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Icon(Icons.Rounded.ExpandMore, null, tint = Z.textMuted, modifier = Modifier.padding(start = 6.dp).size(20.dp))
        }
        DropdownMenu(open, { open = false }, containerColor = Z.surfaceHigh, shape = RoundedCornerShape(14.dp),
            modifier = Modifier.heightIn(max = 420.dp)) {
            options.forEachIndexed { i, name ->
                DropdownMenuItem(
                    text = { Text(name, fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Normal, color = if (i == selected) Z.focus else Z.text) },
                    onClick = { open = false; onPick(i) },
                    modifier = Modifier.focusRing(RoundedCornerShape(10.dp)),
                )
            }
        }
    }
}

/** Category rows like CinemaOS: popular and new first, then genres (Cinemeta catalogs, merged with the playlist). */
private val MOVIE_ROWS = listOf("Popular" to listOf("top"), "New releases" to listOf("year/genre=$YEAR", "year/genre=${YEAR - 1}")) +
    listOf("Action", "Comedy", "Drama", "Thriller", "Horror", "Sci-Fi", "Animation", "Family", "Romance", "Crime", "Documentary")
        .map { it to listOf("top/genre=$it") }
private val SERIES_ROWS = listOf("Popular" to listOf("top"), "New releases" to listOf("year/genre=$YEAR", "year/genre=${YEAR - 1}")) +
    listOf("Drama", "Comedy", "Crime", "Action", "Sci-Fi", "Animation", "Mystery", "Reality-TV", "Documentary", "Family")
        .map { it to listOf("top/genre=$it") }

@Composable
private fun CategoryRows(model: AppModel, kind: ContentKind) {
    val lib = model.library ?: return
    val movie = kind == ContentKind.MOVIE
    val rows = if (movie) MOVIE_ROWS else SERIES_ROWS
    Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEachIndexed { i, (title, paths) ->
            CategoryRow(model, lib, movie, title, paths)
            if (i == 1) RecentlyAddedRow(model, lib, movie) // the provider's newest, after Popular + New releases
        }
    }
}

// Movies/Series lists (grid, extra titles, rows) kept across tab switches: reopening a tab shows it at once instead of
// rows popping in one by one. Keyed by playlist + catalog version, so a sync or another playlist starts fresh.
// Rows also go to disk (RowStore), so the first open after launch shows them at once too.
private val posterCache = java.util.concurrent.ConcurrentHashMap<List<Any?>, List<Poster>>()
@Volatile private var posterCacheOwner: List<Any?> = emptyList()

/**
 * Finished rows on disk (rows/<playlist>-<row>.json): a launch shows them straight away instead of rebuilding
 * every row (catalog + playlist matching) first. Older than 12 h: shown, then rebuilt in the background.
 */
private object RowStore {
    const val TTL_MS = 12 * 3_600_000L
    @Volatile var dir: java.io.File? = null

    private fun file(key: String) = dir?.let { java.io.File(it, key.replace(Regex("[^A-Za-z0-9._=-]"), "_") + ".json") }

    /** (items, still fresh) or null. */
    fun read(key: String): Pair<List<Poster>, Boolean>? = runCatching {
        val f = file(key)?.takeIf { it.exists() } ?: return null
        val a = org.json.JSONArray(f.readText())
        val items = (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val id = o.getString("id"); val name = o.getString("name"); val img = o.optString("img").ifEmpty { null }
            val rating = o.optDouble("rating", 0.0).toFloat(); val year = o.optString("year").ifEmpty { null }
            val cat = o.optString("cat"); val added = o.optLong("added")
            val item: Any = if (o.optString("k") == "m") Movie(id, name, cat, img, rating, year, o.optString("ext").ifEmpty { null }, added)
                else Series(id, name, cat, img, rating, year, added)
            Poster(id, name, img, rating, year, item)
        }
        items to (System.currentTimeMillis() - f.lastModified() < TTL_MS)
    }.getOrNull()

    fun write(key: String, items: List<Poster>) {
        val f = file(key) ?: return
        val a = org.json.JSONArray()
        items.forEach { p ->
            val o = org.json.JSONObject().put("id", p.id).put("name", p.title).put("img", p.image ?: "")
                .put("rating", p.rating.toDouble()).put("year", p.year ?: "")
            when (val it = p.item) {
                is Movie -> o.put("k", "m").put("cat", it.categoryId).put("ext", it.extension ?: "").put("added", it.added)
                is Series -> o.put("k", "s").put("cat", it.categoryId).put("added", it.added)
            }
            a.put(o)
        }
        runCatching { f.parentFile?.mkdirs(); f.writeText(a.toString()) }
    }
}

/** Called once at startup with the app's data folder. */
internal fun useRowStore(dir: java.io.File) { RowStore.dir = dir }

/** [keys] start with the library and catalog version. [disk] = also kept on disk under this name. null = loading. */
@Composable
private fun rememberPosters(vararg keys: Any?, disk: String? = null, load: suspend () -> List<Poster>): List<Poster>? {
    val k = keys.toList()
    val saved = remember(disk) { disk?.let(RowStore::read) } // a few KB: fine on the first frame
    fun keep(r: List<Poster>) {
        if (posterCacheOwner != k.take(2)) { posterCache.clear(); posterCacheOwner = k.take(2) }
        if (r.isNotEmpty()) posterCache[k] = r
    }
    return produceState(posterCache[k] ?: saved?.first, k) {
        posterCache[k]?.let { value = it; return@produceState }
        if (saved != null && saved.second) { keep(saved.first); value = saved.first; return@produceState }
        if (saved == null) value = null
        val r = withContext(Dispatchers.IO) { runCatching { load() }.getOrDefault(emptyList()) }
        keep(r)
        if (r.isNotEmpty() && disk != null) withContext(Dispatchers.IO) { RowStore.write(disk, r) }
        if (r.isNotEmpty() || saved == null) value = r // offline: the old row beats an empty one
    }.value
}

@Composable
private fun CategoryRow(model: AppModel, lib: com.ziptv.core.Provider, movie: Boolean, title: String, paths: List<String>) {
    val items = rememberPosters(lib, model.catalogVersion, "row", movie, title, disk = "${model.active?.id}-${if (movie) "movie" else "series"}-$title") {
        if (movie) Extras.movieRow(lib, paths, model::isHiddenCategory).map { Poster(it.streamId, it.name, it.poster, it.rating, it.year, it) }
        else Extras.seriesRow(lib, paths, model::isHiddenCategory).map { Poster(it.seriesId, it.name, it.cover, it.rating, it.year, it) }
    }.orEmpty()
    PosterRowOf(model, title, items)
}

@Composable
private fun RecentlyAddedRow(model: AppModel, lib: com.ziptv.core.Provider, movie: Boolean) {
    val items = rememberPosters(lib, model.catalogVersion, "recent", movie, disk = "${model.active?.id}-${if (movie) "movie" else "series"}-recent") {
        if (movie) lib.recentlyAddedMovies(40u).filter { !model.isHiddenCategory(it.categoryId) }.map { Poster(it.streamId, it.name, it.poster, it.rating, it.year, it) }
        else lib.recentlyAddedSeries(40u).filter { !model.isHiddenCategory(it.categoryId) }.map { Poster(it.seriesId, it.name, it.cover, it.rating, it.year, it) }
    }.orEmpty()
    PosterRowOf(model, "Recently added", items)
}

@Composable
private fun PosterRowOf(model: AppModel, title: String, items: List<Poster>) {
    if (items.isEmpty()) return
    PosterRow(title, items.map { Triple(it.title, it.image, it.item) }, ratings = items.map { it.rating }) { item ->
        when (item) { is Movie -> model.openMovie = item; is Series -> model.openSeries = item }
    }
}

@Composable
private fun AllTitle(title: String) =
    Text(title, Modifier.padding(start = 20.dp, top = 14.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge)

/** One entry per film/show: providers list "Dune" and "Dune 4K" separately (the details page picks the copy).
 *  ponytail: a copy with no year groups with the first same-named one of any year; fine for real catalogs. */
private fun com.ziptv.core.Provider.distinctMovies(list: List<Movie>): List<Movie> {
    val same = matchTitles(ContentKind.MOVIE, list.map { com.ziptv.core.RelatedTitle(it.name, it.year) })
    val seen = HashSet<String>()
    return list.filterIndexed { i, m -> seen.add(same.getOrNull(i) ?: m.streamId) }
}

private fun com.ziptv.core.Provider.distinctSeries(list: List<Series>): List<Series> {
    val same = matchTitles(ContentKind.SERIES, list.map { com.ziptv.core.RelatedTitle(it.name, it.year) })
    val seen = HashSet<String>()
    return list.filterIndexed { i, s -> seen.add(same.getOrNull(i) ?: s.seriesId) }
}

@Composable
private fun CatalogScreen(model: AppModel, kind: ContentKind, selected: String, onCategory: (String) -> Unit,
                          load: suspend (String) -> List<Poster>, onOpen: (Poster) -> Unit,
                          extra: suspend () -> List<Poster> = { emptyList() }, header: (@Composable () -> Unit)? = null,
                          key: Any? = null, newestFirst: Boolean = true) {
    // No category chip row on Movies/Series: the page is always the full catalog (rows + discover filter).
    val topCategories = false
    val categories = if (topCategories) rememberCategories(model, kind) else emptyList()
    val category = selected.takeIf { id -> categories.any { it.id == id } } ?: CAT_ALL
    val own = rememberPosters(model.library, model.catalogVersion, "grid", kind, key, category,
        if (category == CAT_FAV) model.userVersion else 0) { load(category) }
    // Titles the playlist doesn't have (built-in sources), after its own once they arrive.
    val more = rememberPosters(model.library, model.catalogVersion, "extra", kind, key, category) {
        if (category == CAT_ALL) extra() else emptyList()
    }.orEmpty()
    // Newest first (the provider's own order buries this year's releases under old ones); a filter keeps its own order.
    val posters = remember(own, more, newestFirst, category) {
        own?.let { loaded ->
            val combined = (if (category == CAT_ALL) loaded + more else loaded).distinctBy { it.id }
            if (newestFirst) combined.sortedByDescending { it.year?.take(4)?.toIntOrNull() ?: 0 } else combined
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (topCategories) CategoryChips(model, kind, categories, category, onCategory)
        androidx.compose.runtime.key(category) {
            PosterGrid(posters, Modifier.weight(1f).fillMaxWidth().padding(horizontal = if (LocalWide.current) 16.dp else 6.dp),
                onOpen, header.takeIf { category == CAT_ALL })
        }
    }
}

@Composable
private fun PosterGrid(items: List<Poster>?, modifier: Modifier, onOpen: (Poster) -> Unit, header: (@Composable () -> Unit)? = null) {
    val min = if (LocalDevice.current == DeviceClass.Touch && !LocalWide.current) 110.dp else 150.dp
    // With a header (the rows), it shows at once: only the grid under it waits for the full catalog.
    if (header != null) return Box(modifier) { PosterGridLoaded(items, min, onOpen, header) }
    androidx.compose.animation.Crossfade(items == null, modifier, label = "posters") { loading ->
        if (loading) PosterSkeleton(min) else PosterGridLoaded(items.orEmpty(), min, onOpen, header)
    }
}

/** Grey poster shapes with a moving shine while the catalog loads. */
@Composable
private fun PosterSkeleton(min: androidx.compose.ui.unit.Dp) {
    val shine = shimmerBrush()
    LazyVerticalGrid(GridCells.Adaptive(min), Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp),
        userScrollEnabled = false) {
        items(24) {
            Column {
                Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(shine))
                Box(Modifier.padding(top = 10.dp).fillMaxWidth(0.8f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(shine))
                Box(Modifier.padding(top = 6.dp).fillMaxWidth(0.35f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(shine))
            }
        }
    }
}

@Composable
fun shimmerBrush(): androidx.compose.ui.graphics.Brush {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "shimmer")
    val x by t.animateFloat(-600f, 1600f, androidx.compose.animation.core.infiniteRepeatable(
        androidx.compose.animation.core.tween(1300, easing = androidx.compose.animation.core.LinearEasing)), label = "x")
    return androidx.compose.ui.graphics.Brush.linearGradient(
        listOf(Z.surface, Z.surfaceHigh, Color(0xFF232836), Z.surfaceHigh, Z.surface),
        start = androidx.compose.ui.geometry.Offset(x, 0f), end = androidx.compose.ui.geometry.Offset(x + 600f, 300f),
    )
}

@Composable
private fun PosterGridLoaded(items: List<Poster>?, min: androidx.compose.ui.unit.Dp, onOpen: (Poster) -> Unit, header: (@Composable () -> Unit)? = null) {
    if (items != null && items.isEmpty() && header == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Nothing here yet", color = Z.textMuted) }
        return
    }
    LazyVerticalGrid(
        GridCells.Adaptive(min), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // Full-width block above the posters that scrolls away with them (Movies: your playlists).
        if (header != null) item(key = "header", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { header() }
        if (items == null) items(12) { // still loading: shapes under the rows
            val shine = shimmerBrush()
            Column {
                Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(shine))
                Box(Modifier.padding(top = 10.dp).fillMaxWidth(0.8f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(shine))
            }
        } else if (items.isEmpty()) item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
            Text("Nothing matches", Modifier.padding(start = 12.dp, top = 40.dp), color = Z.textMuted)
        } else items(items, key = { it.id }) { p -> PosterCard(p.title, p.image, p.rating, p.year) { onOpen(p) } }
    }
}

@Composable
fun PosterCard(title: String, image: String?, rating: Float, year: String?, onClick: () -> Unit) {
    Column(Modifier.focusRing(RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)) {
        PosterImage(image, title, rating, Modifier.fillMaxWidth())
        Text(title, Modifier.padding(top = 8.dp, start = 2.dp, end = 2.dp), style = MaterialTheme.typography.labelLarge,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        year?.let { Text(it, Modifier.padding(horizontal = 2.dp), color = Z.textMuted, style = MaterialTheme.typography.labelMedium) }
    }
}

@Composable
private fun PosterImage(image: String?, title: String, rating: Float, modifier: Modifier) {
    // Shimmer until the artwork arrives; the movie icon only when there's no (working) artwork.
    var state by remember(image) { mutableStateOf(if (image.isNullOrBlank()) 2 else 0) } // 0 loading, 1 loaded, 2 none
    Box(modifier.aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp))
        .background(if (state == 0) shimmerBrush() else SolidColor(Z.surfaceHigh)), contentAlignment = Alignment.Center) {
        if (state == 2) Icon(Icons.Rounded.Movie, null, tint = Z.textMuted, modifier = Modifier.size(36.dp))
        if (!image.isNullOrBlank()) AsyncImage(image, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            onSuccess = { state = 1 }, onError = { state = 2 })
        if (rating > 0f) {
            Row(
                Modifier.align(Alignment.TopEnd).padding(6.dp).clip(RoundedCornerShape(8.dp))
                    .background(Z.bg.copy(alpha = 0.75f)).padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Star, null, tint = Z.gold, modifier = Modifier.size(12.dp))
                Spacer(Modifier.width(3.dp))
                Text("%.1f".format(rating), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun PillButton(icon: ImageVector, label: String, primary: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.focusRing(RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp))
            .background(if (primary) Z.accentGradient else SolidColor(Z.surfaceHigh))
            .clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, color = Color.White, fontWeight = FontWeight.SemiBold)
    }
}

fun hms(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

@Composable
private fun FormatBadge(label: String) {
    Text(label, Modifier.clip(RoundedCornerShape(6.dp)).background(Z.accentGradient).padding(horizontal = 8.dp, vertical = 2.dp),
        color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailMetaRow(year: String?, rating: Float, badges: List<String>, modifier: Modifier = Modifier) {
    val info = listOfNotNull(year, if (rating > 0) "★ %.1f".format(rating) else null).joinToString(" · ")
    if (info.isEmpty() && badges.isEmpty()) return
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (info.isNotEmpty()) Text(info, color = Z.textMuted)
        badges.forEach { FormatBadge(it) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MovieDetail(model: AppModel, m: Movie, onBack: () -> Unit) {
    val lib = model.library ?: return
    val ext = Extras.isExt(m.streamId)
    // Every copy the playlist has of this film ("Dune", "Dune 4K"): 4K screens play the 4K one, others the regular one.
    val versions by key(lib, m.streamId) {
        produceState(listOf(m), model.catalogVersion) {
            if (!ext) value = withContext(Dispatchers.IO) { runCatching { lib.movieVersions(m.streamId) }.getOrDefault(emptyList()) }.ifEmpty { listOf(m) }
        }
    }
    val is4k = { v: Movie -> qualityBadge(v.name) == "4K" }
    val started = model.userVersion.let { versions.firstOrNull { model.user?.progress("movie:${it.streamId}") != null } }
    val pick = started ?: if (model.platform.screen4k) versions.firstOrNull(is4k) ?: m else versions.firstOrNull { !is4k(it) } ?: m
    // Start searching, probing, and Rust-ranking all sources (provider copies + scrapers) as soon as Details opens.
    val sources by key(lib, m.streamId, versions) {
        produceState(emptyList<SourceLink>()) {
            model.observeDetailLineup(model.moviePlayable(lib, pick, versions)) { value = it }
        }
    }
    val badges = remember(versions, sources) { SourceFormat.detailBadges(versions.map { it.name }, sources) }
    val resume = model.userVersion.let { model.user?.progress("movie:${pick.streamId}") }
    val fav = model.userVersion.let { model.isFavorite(ContentKind.MOVIE, m.streamId) }
    fun play(fromStart: Boolean) {
        if (fromStart) model.user?.removeProgress("movie:${pick.streamId}")
        model.play(model.moviePlayable(lib, pick, versions), true)
    }
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
    DetailBackdrop(model, ContentKind.MOVIE, m.name, m.year, m.poster)
    Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        if (LocalWide.current) PosterImage(tmdbPoster(model, ContentKind.MOVIE, m.name, m.year) ?: m.poster, m.name, m.rating, Modifier.width(260.dp))
        Column(Modifier.weight(1f).widthIn(max = 720.dp)) {
            IconAction(Icons.Rounded.ArrowBack, "Back", onClick = onBack)
            Text(m.name, style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(6.dp))
            DetailMetaRow(m.year, m.rating, badges)
            Spacer(Modifier.height(20.dp))
            // Remote / keyboard: the page opens on Play (the poster that opened it is gone, so focus would fall back to the nav).
            val playFocus = remember { FocusRequester() }
            if (LocalDevice.current != DeviceClass.Touch) LaunchedEffect(Unit) { runCatching { playFocus.requestFocus() } }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                if (resume != null) {
                    PillButton(Icons.Rounded.PlayArrow, "Resume ${hms(resume.positionMs)}", true, Modifier.focusRequester(playFocus)) { play(false) }
                    PillButton(Icons.Rounded.Replay, "Start over", false) { play(true) }
                } else {
                    PillButton(Icons.Rounded.PlayArrow, "Play", true, Modifier.focusRequester(playFocus)) { play(false) }
                }
                PillButton(Icons.Rounded.Groups, "Watch together", false) { model.watch.host(model.moviePlayable(lib, pick, versions)) }
                if (!ext) { // favorites and movie playlists hold the playlist's own movies
                    IconAction(if (fav) Icons.Rounded.Star else Icons.Rounded.StarBorder, if (fav) "Remove favorite" else "Add favorite",
                        if (fav) Z.gold else Z.textMuted) { model.toggleFavorite(ContentKind.MOVIE, m.streamId) }
                    var picking by remember { mutableStateOf(false) }
                    IconAction(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to a playlist") { picking = true }
                    if (picking) AddToListDialog(model, m) { picking = false }
                }
            }
            MetaSection(model, ContentKind.MOVIE, m.name, m.year)
            SimilarMovies(model, m)
        }
    }
    }
}

/** Same collection first (every X-Men film), then TMDB's recommendations; only what this playlist has. */
@Composable
private fun SimilarMovies(model: AppModel, m: Movie) {
    val lib = model.library ?: return
    val similar by produceState(emptyList<Movie>(), m.streamId, model.catalogVersion) {
        value = withContext(Dispatchers.IO) {
            runCatching { model.tmdb.lookup(ContentKind.MOVIE, m.name, m.year) }.getOrNull()
                ?.let { lib.similarMovies(it.related, m.streamId) }.orEmpty()
        }
    }
    if (similar.isEmpty()) return
    Text("SIMILAR MOVIES", Modifier.padding(top = 24.dp, bottom = 10.dp), color = Z.textMuted, style = MaterialTheme.typography.labelLarge)
    ScrollRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(similar.size) { i ->
            val s = similar[i]
            Box(Modifier.width(150.dp)) { PosterCard(s.name, s.poster, s.rating, s.year) { model.openMovie = s } }
        }
    }
}

/** Pick which of your movie playlists this movie is in, or start a new one with it. */
@Composable
private fun AddToListDialog(model: AppModel, m: Movie, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.widthIn(max = 420.dp).clip(RoundedCornerShape(16.dp)).background(Z.surface).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Add to a playlist", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text("Movies in a playlist play back to back, in the order you add them.", color = Z.textMuted,
                style = MaterialTheme.typography.bodyMedium)
            model.movieLists().forEach { (list, ids) ->
                val inIt = m.streamId in ids
                Row(Modifier.fillMaxWidth().focusRing(RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp))
                    .clickable { model.toggleInList(list, m.streamId) }.padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (inIt) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null,
                        tint = if (inIt) Z.focus else Z.textMuted)
                    Text(list, Modifier.weight(1f).padding(start = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${ids.size}", color = Z.textMuted, style = MaterialTheme.typography.labelLarge)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, Modifier.weight(1f).okOpensKeyboard(), singleLine = true, keyboardOptions = tvKeyboard(),
                    placeholder = { Text("New playlist, e.g. Transformers") })
                TextButton(onClick = { model.toggleInList(name, m.streamId); name = "" }, enabled = name.isNotBlank()) { Text("Create") }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Done") }
        }
    }
}

/**
 * Full-bleed artwork behind the title: TMDB backdrop, else a poster, fading into the page.
 * Same TMDB lookup as MetaSection (cached in the core, so no second request once loaded).
 */
/** The TMDB poster: the provider's cover is often a cropped still or a wide banner. */
@Composable
private fun tmdbPoster(model: AppModel, kind: ContentKind, title: String, year: String?): String? =
    produceState<String?>(null, kind, title) {
        value = withContext(Dispatchers.IO) { runCatching { model.tmdb.lookup(kind, title, year)?.poster }.getOrNull() }
    }.value

@Composable
private fun DetailBackdrop(model: AppModel, kind: ContentKind, title: String, year: String?, fallback: String?, modifier: Modifier = Modifier) {
    val meta by produceState<com.ziptv.core.Meta?>(null, kind, title) {
        value = withContext(Dispatchers.IO) { runCatching { model.tmdb.lookup(kind, title, year) }.getOrNull() }
    }
    val image = meta?.backdrop ?: meta?.poster ?: fallback
    if (image.isNullOrBlank()) return
    Box(modifier.fillMaxWidth().height(if (LocalWide.current) 420.dp else 340.dp)) {
        AsyncImage(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
            alignment = Alignment.TopCenter, alpha = 0.5f)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to Z.bg.copy(alpha = 0.55f), 0.45f to Z.bg.copy(alpha = 0.35f), 1f to Z.bg)))
    }
}

@Composable
private fun EpisodesScreen(model: AppModel, series: Series, onBack: () -> Unit) {
    val lib = model.library ?: return
    val ext = Extras.isExt(series.seriesId)
    val episodes by produceState<List<Episode>?>(null, lib, series.seriesId) {
        value = withContext(Dispatchers.IO) { runCatching { model.episodes(lib, series.seriesId, series.name, series.year) }.getOrDefault(emptyList()) }
    }
    val rawNames by key(lib, series.seriesId) {
        produceState(listOf(series.name), model.catalogVersion) {
            if (ext) return@produceState
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val canonical = lib.matchTitles(ContentKind.SERIES, listOf(com.ziptv.core.RelatedTitle(series.name, series.year))).firstOrNull()
                    val copies = lib.search(com.ziptv.core.cleanName(series.name).title, 20u).series.let { hits ->
                        if (canonical == null) hits.filter { it.seriesId == series.seriesId }
                        else {
                            val matched = lib.matchTitles(ContentKind.SERIES, hits.map { com.ziptv.core.RelatedTitle(it.name, it.year) })
                            hits.filterIndexed { i, s -> s.seriesId == series.seriesId || matched.getOrNull(i) == canonical }
                        }
                    } + lib.seriesByIds(listOf(series.seriesId))
                    (listOf(series.name) + copies.map { it.name } + lib.episodes(series.seriesId).map { it.title }).distinct()
                }.getOrDefault(listOf(series.name))
            }
        }
    }
    val fav = model.userVersion.let { model.isFavorite(ContentKind.SERIES, series.seriesId) }
    var season by rememberSaveable(series.seriesId) { mutableStateOf<Int?>(null) }
    LaunchedEffect(episodes) {
        val eps = episodes ?: return@LaunchedEffect
        if (season == null) season = eps.filter { model.user?.progress("episode:${it.id}") != null }
            .maxByOrNull { model.user?.progress("episode:${it.id}")?.updatedAt ?: 0 }?.season?.toInt() ?: eps.minOfOrNull { it.season.toInt() }
    }
    val seasons = remember(episodes) { episodes?.takeIf { it.isNotEmpty() }?.groupBy { it.season.toInt() }?.toSortedMap() }
    // Never look up null: a TreeMap throws on it, and season is null on the first frame.
    val current = seasons?.let { season ?: it.firstKey() }
    val shown = seasons?.let { it[current] ?: it.values.first() }
    val probeEp = model.userVersion.let {
        shown?.let { list ->
            list.filter { model.user?.progress("episode:${it.id}") != null }
                .maxByOrNull { model.user?.progress("episode:${it.id}")?.updatedAt ?: 0 } ?: list.firstOrNull()
        }
    }
    val sources by key(lib, series.seriesId, probeEp?.id ?: current) {
        produceState(emptyList<SourceLink>()) {
            val playable = if (probeEp != null) {
                model.episodePlayable(lib, series.name, series.seriesId, series.year, series.cover, probeEp, episodeTitle(probeEp.title, series.name, probeEp.number.toInt()))
            } else {
                Playable(
                    series.name, series.year.orEmpty(), series.seriesId, PlayKind.Episode, series.seriesId, series.cover,
                    seriesId = series.seriesId,
                    source = SourceQuery(series.name, series.year, series = true, season = 1, episode = 1, imdb = Extras.imdbOf(series.seriesId)),
                )
            }
            model.observeDetailLineup(playable) { value = it }
        }
    }
    val badges = remember(rawNames, sources) { SourceFormat.detailBadges(rawNames, sources) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
          Box {
            // Bleed past the list's 20dp padding so the artwork reaches the screen edges.
            DetailBackdrop(model, ContentKind.SERIES, series.name, series.year, series.cover,
                Modifier.layout { m, c ->
                    val e = 20.dp.roundToPx()
                    val p = m.measure(c.copy(minWidth = c.maxWidth + 2 * e, maxWidth = c.maxWidth + 2 * e))
                    layout(c.maxWidth, p.height - e) { p.place(-e, -e) }
                })
          // Poster on the left like the movie page (wide screens).
          Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
          if (LocalWide.current) PosterImage(tmdbPoster(model, ContentKind.SERIES, series.name, series.year) ?: series.cover, series.name, series.rating, Modifier.padding(top = 4.dp).width(260.dp))
          Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconAction(Icons.Rounded.ArrowBack, "Back", onClick = onBack)
                Text(series.name, Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!ext) IconAction(if (fav) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    if (fav) "Remove favorite" else "Add favorite", if (fav) Z.gold else Z.textMuted) { model.toggleFavorite(ContentKind.SERIES, series.seriesId) }
            }
            DetailMetaRow(series.year, series.rating, badges, Modifier.padding(start = 12.dp, top = 4.dp))
            episodes?.takeIf { it.isNotEmpty() }?.let { eps -> SeriesPlayButton(model, series, eps) }
            MetaSection(model, ContentKind.SERIES, series.name, series.year)
          }
          }
          }
        }
        val eps = episodes
        when {
            eps == null -> items(6) { EpisodeSkeleton() }
            eps.isEmpty() -> item { Text("No episodes found", color = Z.textMuted) }
            else -> {
                // Grouped from `eps`, never the hoisted `seasons`: the list re-reads `episodes` before the
                // composition's copy catches up, and `seasons!!` crashed every series page.
                val seasonMap = eps.groupBy { it.season.toInt() }.toSortedMap()
                val cur = season?.takeIf { it in seasonMap } ?: seasonMap.firstKey()
                val list = seasonMap.getValue(cur)
                item(key = "seasons") {
                    SeasonPicker(seasonMap.keys.toList(), cur, list.size) { season = it }
                }
                items(list, key = { it.id }) { e -> EpisodeRow(model, series, e, Modifier.animateItem()) }
            }
        }
    }
}

/** "Season 2 ▾  ·  10 episodes": one season at a time instead of every season stacked. */
@Composable
private fun SeasonPicker(seasons: List<Int>, current: Int, count: Int, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.padding(top = 16.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
            Row(
                Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).background(Z.surfaceHigh)
                    .clickable(enabled = seasons.size > 1) { open = true }.padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Season $current", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (seasons.size > 1) Icon(Icons.Rounded.ExpandMore, null, tint = Z.textMuted, modifier = Modifier.padding(start = 6.dp).size(20.dp))
            }
            DropdownMenu(open, { open = false }, containerColor = Z.surfaceHigh, shape = RoundedCornerShape(14.dp)) {
                seasons.forEach { n ->
                    DropdownMenuItem(
                        text = { Text("Season $n", fontWeight = if (n == current) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (n == current) Z.focus else Z.text) },
                        onClick = { open = false; onPick(n) },
                        modifier = Modifier.focusRing(RoundedCornerShape(10.dp)),
                    )
                }
            }
        }
        Text("$count episodes", color = Z.textMuted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 14.dp))
    }
}

/** Providers repeat the show and code in every title ("Insecure - S01E03 - Racist as F**k"). Keep the episode's own name. */
private fun episodeTitle(raw: String, show: String, number: Int): String {
    var t = raw.trim()
    if (t.startsWith(show, ignoreCase = true)) t = t.substring(show.length)
    t = t.replace(Regex("""^[\s\-:|.]*S\d{1,3}\s*E\d{1,4}[\s\-:|.]*""", RegexOption.IGNORE_CASE), "").trim(' ', '-', ':', '|', '.')
    return t.ifBlank { "Episode $number" }
}

@Composable
private fun EpisodeSkeleton() {
    val shine = shimmerBrush()
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Z.surface).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.dp, 16.dp).clip(RoundedCornerShape(4.dp)).background(shine))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Box(Modifier.fillMaxWidth(0.55f).height(14.dp).clip(RoundedCornerShape(6.dp)).background(shine))
            Box(Modifier.padding(top = 8.dp).fillMaxWidth(0.85f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(shine))
        }
    }
}

/** Resume the last episode watched (the next one once it's finished), else play the first. Opens focused on TV/PC. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SeriesPlayButton(model: AppModel, series: Series, eps: List<Episode>) {
    val lib = model.library ?: return
    val (e, resume) = model.userVersion.let {
        val last = eps.filter { model.user?.progress("episode:${it.id}") != null }
            .maxByOrNull { model.user?.progress("episode:${it.id}")?.updatedAt ?: 0 }
        val p = last?.let { model.user?.progress("episode:${it.id}") }
        val finished = p != null && p.durationMs > 0 && p.positionMs > p.durationMs * 0.92
        when {
            last == null -> eps.first() to false
            finished -> (eps.getOrNull(eps.indexOf(last) + 1) ?: last) to false
            else -> last to true
        }
    }
    val focus = remember { FocusRequester() }
    if (LocalDevice.current != DeviceClass.Touch) LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val playable = { model.episodePlayable(lib, series.name, series.seriesId, series.year, series.cover, e, episodeTitle(e.title, series.name, e.number.toInt())) }
    val follows = remember(model.userVersion, series.seriesId) { model.newEpisodes.follows(series.seriesId) }
    FlowRow(Modifier.padding(start = 12.dp, top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        PillButton(Icons.Rounded.PlayArrow, "${if (resume) "Resume" else "Play"} S${e.season}E${e.number}", true, Modifier.focusRequester(focus)) {
            model.play(playable(), full = true)
        }
        PillButton(Icons.Rounded.Groups, "Watch together", false) { model.watch.host(playable()) }
        FollowCheckbox(follows) { model.newEpisodes.follow(series, eps, it) }
    }
}

@Composable
private fun EpisodeRow(model: AppModel, series: Series, e: Episode, modifier: Modifier = Modifier) {
    val lib = model.library ?: return
    val prog = model.userVersion.let { model.user?.progress("episode:${e.id}") }
    val title = episodeTitle(e.title, series.name, e.number.toInt())
    val wide = LocalWide.current
    val done = prog != null && prog.durationMs > 0 && prog.positionMs > prog.durationMs * 0.92
    Row(
        modifier.fillMaxWidth().focusRing(RoundedCornerShape(14.dp), lift = 1.01f)
            .clip(RoundedCornerShape(14.dp)).background(Z.surface)
            .clickable {
                model.play(model.episodePlayable(lib, series.name, series.seriesId, series.year, series.cover, e, title), full = true)
            }
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 16:9 still with the watched bar along its bottom edge.
        Box(Modifier.width(if (wide) 220.dp else 132.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Z.surfaceHigh)) {
            (e.image ?: series.cover)?.let {
                // Cinemeta's stills 404 for many shows (metahub): the show's cover instead of an empty box.
                val cover = series.cover?.takeIf { c -> c != it }?.let { c -> coil3.compose.rememberAsyncImagePainter(c) }
                AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, error = cover)
            }
            Box(Modifier.align(Alignment.Center).size(if (wide) 40.dp else 32.dp).clip(RoundedCornerShape(50))
                .background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(if (wide) 24.dp else 20.dp))
            }
            if (prog != null && prog.durationMs > 0) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = 0.5f))) {
                Box(Modifier.fillMaxWidth((prog.positionMs.toFloat() / prog.durationMs).coerceIn(0.03f, 1f)).fillMaxHeight().background(Z.accentGradient))
            }
        }
        Column(Modifier.weight(1f).padding(start = 16.dp, end = 6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val meta = listOfNotNull(
                "E${e.number}",
                e.durationSecs.toInt().takeIf { it > 0 }?.let { "${(it + 30) / 60} min" },
                when {
                    done -> "Watched"
                    prog != null && prog.durationMs > 0 -> "${((prog.durationMs - prog.positionMs) / 60_000).coerceAtLeast(1)} min left"
                    else -> null
                },
            ).joinToString("  ·  ")
            Text(meta, color = if (prog != null && !done) Z.focus else Z.textMuted, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 2.dp))
            if (e.plot.isNotBlank()) Text(e.plot, color = Z.textMuted, style = MaterialTheme.typography.bodyMedium,
                maxLines = if (wide) 2 else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
fun SearchScreen(model: AppModel) {
    val lib = model.library ?: return
    val query = model.searchQuery
    val results by produceState(SearchResults(emptyList(), emptyList(), emptyList()), query, model.catalogVersion) {
        delay(200) // debounce typing
        value = withContext(Dispatchers.IO) { lib.search(query, 40u).let { r -> r.copy(movies = lib.distinctMovies(r.movies), series = lib.distinctSeries(r.series)) } }
    }
    val extra by produceState(emptyList<Movie>() to emptyList<Series>(), query, model.catalogVersion) {
        value = emptyList<Movie>() to emptyList()
        if (query.trim().length < 2) return@produceState
        delay(500) // network: wait for typing to settle
        value = runCatching { Extras.search(lib, query) }.getOrDefault(emptyList<Movie>() to emptyList())
    }
    val anime by produceState(emptyList<Series>(), query, model.catalogVersion) {
        value = emptyList()
        if (query.trim().length < 2 || model.isHiddenTab(Tab.Anime)) return@produceState
        delay(500)
        value = runCatching { Extras.searchAnime(lib, query, model::isHiddenCategory) }.getOrDefault(emptyList())
    }
    val animeCats = remember(lib, model.catalogVersion) { runCatching { Extras.animeCategories(lib) }.getOrDefault(emptySet()) }
    val movies = (results.movies + extra.first).takeUnless { model.isHiddenTab(Tab.Movies) }.orEmpty()
    // A show is listed once: anime (Kitsu's or the playlist's anime categories) under Anime, the rest under Series.
    val allSeries = (results.series + extra.second).takeUnless { model.isHiddenTab(Tab.Series) }.orEmpty()
    val animeIds = anime.mapTo(HashSet()) { it.seriesId }
    val animeRow = anime + allSeries.filter { it.categoryId in animeCats && it.seriesId !in animeIds }
    val series = allSeries.filter { it.seriesId !in animeIds && it.categoryId !in animeCats }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            if (!LocalWide.current || LocalShort.current || LocalDevice.current != DeviceClass.Touch) {
                val fieldFocus = remember { FocusRequester() }
                if (LocalDevice.current == DeviceClass.Desktop) LaunchedEffect(Unit) { fieldFocus.requestFocus() }
                OutlinedTextField(
                    query, { model.searchQuery = it }, singleLine = true, placeholder = { Text("Search live, movies, series & anime…") },
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Z.focus, unfocusedBorderColor = Z.surfaceHigh),
                    keyboardOptions = tvKeyboard(),
                    modifier = Modifier.fillMaxWidth().focusRequester(fieldFocus).okOpensKeyboard(),
                )
                Spacer(Modifier.height(16.dp))
            }
            if (query.isEmpty()) Text("Type to search channels, movies, series and anime", color = Z.textMuted)
            if (query.length >= 2 && results.channels.isEmpty() && movies.isEmpty() && series.isEmpty() && animeRow.isEmpty())
                Text("No results for “$query”", color = Z.textMuted)
        }
        // One row per kind, across: Down goes straight from Movies to Series to Anime.
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (results.channels.isNotEmpty() && !model.isHiddenTab(Tab.Live)) item(key = "channels") { ChannelRow("Channels", results.channels, model) }
            fun row(key: String, title: String, list: List<Poster>, tab: Tab) {
                if (list.isNotEmpty()) item(key = key) {
                    PosterRow(title, list.map { Triple(it.title, it.image, it.item) }, ratings = list.map { it.rating }) { item ->
                        when (item) { is Movie -> model.openMovie = item; is Series -> model.openSeries = item }
                        model.tab = tab
                    }
                }
            }
            row("movies", "Movies", movies.map { Poster(it.streamId, it.name, it.poster, it.rating, it.year, it) }, Tab.Movies)
            row("series", "Series", series.map { it.poster() }, Tab.Series)
            row("anime", "Anime", animeRow.map { it.poster() }, Tab.Anime)
        }
    }
}
