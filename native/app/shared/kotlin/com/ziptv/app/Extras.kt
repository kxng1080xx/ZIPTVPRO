package com.ziptv.app

import com.ziptv.core.ContentKind
import com.ziptv.core.Episode
import com.ziptv.core.Movie
import com.ziptv.core.Provider
import com.ziptv.core.RelatedTitle
import com.ziptv.core.Series
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Movies and series the playlist doesn't have, from Cinemeta (Stremio's free catalog), played through the
 * built-in sources. Their ids are "ext:<imdb id>" (episodes "ext:<imdb>:<season>:<episode>") so the app can
 * tell them apart. Anything the playlist already has is left out: it shows once, and plays from the provider.
 */
object Extras {
    private const val PREFIX = "ext:"
    private const val BASE = "https://v3-cinemeta.strem.io"
    /** 50 a page: the 1000 most popular of each kind. Search finds the rest. */
    private const val PAGES = 20

    fun isExt(id: String?) = id?.startsWith(PREFIX) == true
    fun extId(imdb: String) = PREFIX + imdb
    /** "ext:tt0903747:1:2" -> "tt0903747"; null for the provider's own ids. */
    fun imdbOf(id: String?) = id?.takeIf(::isExt)?.removePrefix(PREFIX)?.substringBefore(':')

    private data class Item(val imdb: String, val name: String, val year: String?, val poster: String?, val rating: Float)

    private val tmdbIds = ConcurrentHashMap<String, String>() // imdb -> tmdb (the sources search by TMDB id)
    private val top = ConcurrentHashMap<String, List<Item>>()  // "movie" / "series", once per run

    /** Cinemeta answers are kept on disk for 12 h: the Movies / Series rows open from there instead of the network. */
    private const val CACHE_MS = 12 * 3_600_000L
    @Volatile private var cacheDir: File? = null

    /** Called once at startup; clears answers more than two days old (searches pile up otherwise). */
    fun useCacheDir(dir: File) {
        cacheDir = dir.apply { mkdirs() }
        Thread {
            val old = System.currentTimeMillis() - 4 * CACHE_MS
            dir.listFiles()?.filter { it.lastModified() < old }?.forEach { it.delete() }
        }.apply { isDaemon = true }.start()
    }

    private fun get(path: String): JSONObject? {
        val f = cacheDir?.let { dir ->
            val name = path.replace(Regex("[^A-Za-z0-9._=-]"), "_")
            File(dir, if (name.length > 120) name.take(100) + name.hashCode().toUInt() else name)
        }
        fun cached() = f?.takeIf { it.exists() }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        if (f != null && System.currentTimeMillis() - f.lastModified() < CACHE_MS) cached()?.let { return it }
        val text = runCatching {
            val c = URL(if (path.startsWith("https://")) path else "$BASE/$path").openConnection().apply { connectTimeout = 10_000; readTimeout = 15_000 }
            c.getInputStream().bufferedReader().use { it.readText() }
        }.getOrNull()
        val json = text?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return cached() // offline: stale beats empty rows
        f?.let { runCatching { it.writeText(text) } }
        return json
    }

    private fun items(json: JSONObject?): List<Item> {
        val metas = json?.optJSONArray("metas") ?: return emptyList()
        return (0 until metas.length()).mapNotNull { i ->
            val m = metas.optJSONObject(i) ?: return@mapNotNull null
            val imdb = m.optString("imdb_id").ifBlank { m.optString("id") }.takeIf { it.startsWith("tt") } ?: return@mapNotNull null
            m.optString("moviedb_id").takeIf { it.isNotBlank() && it != "0" }?.let { tmdbIds[imdb] = it }
            Item(imdb, m.optString("name").ifBlank { return@mapNotNull null },
                Regex("""\d{4}""").find(m.optString("releaseInfo"))?.value,
                m.optString("poster").ifBlank { null }?.replace("/poster/small/", "/poster/medium/"),
                m.optString("imdbRating").toFloatOrNull() ?: 0f)
        }
    }

    private suspend fun topOf(type: String): List<Item> = top[type] ?: coroutineScope {
        (0 until PAGES).map { p -> async(Dispatchers.IO) { items(get("catalog/$type/top${if (p == 0) "" else "/skip=${p * 50}"}.json")) } }
            .awaitAll().flatten().distinctBy { it.imdb }
    }.also { if (it.isNotEmpty()) top[type] = it }

    /** Drops what this playlist already has (same cleaned title and year, matched in the core). */
    private fun missing(lib: Provider, kind: ContentKind, items: List<Item>): List<Item> {
        val have = lib.matchTitles(kind, items.map { RelatedTitle(it.name, it.year) })
        return items.filterIndexed { i, _ -> have.getOrNull(i) == null }
    }

    private fun Item.movie() = Movie(PREFIX + imdb, name, "", poster, rating, year, null, 0)
    private fun Item.series() = Series(PREFIX + imdb, name, "", poster, rating, year, 0)

    suspend fun movies(lib: Provider): List<Movie> = withContext(Dispatchers.IO) { missing(lib, ContentKind.MOVIE, topOf("movie")).map { it.movie() } }
    suspend fun series(lib: Provider): List<Series> = withContext(Dispatchers.IO) { missing(lib, ContentKind.SERIES, topOf("series")).map { it.series() } }

    // ------------------------------------------------------------ category rows (Movies / Series tabs)

    private val catalogs = ConcurrentHashMap<String, List<Item>>() // "movie/top/genre=Action" -> items, once per run

    private suspend fun catalog(type: String, paths: List<String>): List<Item> = coroutineScope {
        paths.map { p ->
            async(Dispatchers.IO) {
                catalogs["$type/$p"] ?: items(get("catalog/$type/$p.json")).also { if (it.isNotEmpty()) catalogs["$type/$p"] = it }
            }
        }.awaitAll().flatten().distinctBy { it.imdb }
    }

    /**
     * A category row (Cinemeta's "popular", "new this year", a genre…), newest/most popular first. Titles the playlist
     * has come as its own copy (so they play from the provider), shown with Cinemeta's clean name and poster; the
     * rest are extras. [hidden] = categories the playlist hides (those titles are left out).
     */
    suspend fun movieRow(lib: Provider, paths: List<String>, hidden: (String) -> Boolean): List<Movie> = withContext(Dispatchers.IO) {
        val items = catalog("movie", paths)
        val have = lib.matchTitles(ContentKind.MOVIE, items.map { RelatedTitle(it.name, it.year) })
        val own = lib.moviesByIds(have.filterNotNull()).associateBy { it.streamId }
        items.mapIndexedNotNull { i, it ->
            val m = have.getOrNull(i)?.let(own::get) ?: return@mapIndexedNotNull it.movie()
            if (hidden(m.categoryId)) null else m.copy(name = it.name, poster = it.poster ?: m.poster, year = it.year ?: m.year,
                rating = knownRating(m.rating).takeIf { r -> r > 0 } ?: it.rating)
        }.distinctBy { it.streamId }
    }

    suspend fun seriesRow(lib: Provider, paths: List<String>, hidden: (String) -> Boolean): List<Series> =
        withContext(Dispatchers.IO) { seriesOf(lib, catalog("series", paths), hidden) }

    private fun seriesOf(lib: Provider, items: List<Item>, hidden: (String) -> Boolean): List<Series> {
        val have = lib.matchTitles(ContentKind.SERIES, items.map { RelatedTitle(it.name, it.year) })
        val own = lib.seriesByIds(have.filterNotNull()).associateBy { it.seriesId }
        return items.mapIndexedNotNull { i, it ->
            val s = have.getOrNull(i)?.let(own::get) ?: return@mapIndexedNotNull it.series()
            if (hidden(s.categoryId)) null else s.copy(name = it.name, cover = it.poster ?: s.cover, year = it.year ?: s.year,
                rating = knownRating(s.rating).takeIf { r -> r > 0 } ?: it.rating)
        }.distinctBy { it.seriesId }
    }

    // ------------------------------------------------------------ Anime tab (Kitsu's Stremio catalog: its shows carry IMDb ids)

    private const val KITSU = "https://anime-kitsu.strem.fun/catalog/anime"

    /** One Kitsu page (20 a page), shows only, under their English name ("My Hero Academia", not "Boku no Hero Academia"). */
    private fun kitsu(path: String): List<Item> {
        val metas = get("$KITSU/$path.json")?.optJSONArray("metas") ?: return emptyList()
        return (0 until metas.length()).mapNotNull { i ->
            val m = metas.optJSONObject(i)?.takeIf { it.optString("type") == "series" } ?: return@mapNotNull null
            val imdb = m.optString("imdb_id").takeIf { it.startsWith("tt") } ?: return@mapNotNull null
            val name = m.optJSONArray("aliases")?.optString(0)?.ifBlank { null } ?: m.optString("name").ifBlank { return@mapNotNull null }
            Item(imdb, name, Regex("""\d{4}""").find(m.optString("releaseInfo"))?.value, m.optString("poster").ifBlank { null },
                m.optString("imdbRating").toFloatOrNull() ?: 0f)
        }
    }

    /** Kitsu catalog paths ("kitsu-anime-popular/genre=Action"…) as one row. Kitsu lists each season on its own,
     *  IMDb has one show: the seasons fold into the show, under its first season's name and poster. */
    suspend fun animeRow(lib: Provider, paths: List<String>, hidden: (String) -> Boolean): List<Series> = withContext(Dispatchers.IO) {
        val items = paths.map { p -> async { catalogs["anime/$p"] ?: kitsu(p).also { if (it.isNotEmpty()) catalogs["anime/$p"] = it } } }
            .awaitAll().flatten().groupBy { it.imdb }.values.map { seasons -> seasons.minBy { it.year ?: "9999" } }
        seriesOf(lib, items, hidden)
    }

    /** Anime matching a search, one entry per show. */
    suspend fun searchAnime(lib: Provider, query: String, hidden: (String) -> Boolean): List<Series> =
        animeRow(lib, listOf("kitsu-anime-list/search=" + URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")), hidden).take(20)

    private val animeWord = Regex("""\banime\b""", RegexOption.IGNORE_CASE)

    /** The playlist's own anime: series in categories named "Anime …". */
    suspend fun playlistAnime(lib: Provider, hidden: (String) -> Boolean): List<Series> = withContext(Dispatchers.IO) {
        animeCategories(lib).filter { !hidden(it) }.flatMap { lib.series(it) }
    }

    fun animeCategories(lib: Provider): Set<String> =
        lib.categories(ContentKind.SERIES).filter { animeWord.containsMatchIn(it.name) }.mapTo(HashSet()) { it.id }

    // ------------------------------------------------------------ Discover filter (Movies / Series tabs)

    private val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)

    /** Cinemeta catalog paths for a filter, a few pages deep (50 a page). New releases with a genre = that genre, this year and last.
     *  A rating, year or order [f] goes deeper, as most of a page is dropped; a year or decade has its own catalogs. */
    private fun discoverPaths(show: String, genre: String?, f: Filter): Pair<List<String>, Boolean> {
        val g = genre?.let { URLEncoder.encode(it, "UTF-8") }
        fun pages(base: String, n: Int) = (0 until n).map { if (it == 0) base else if (base.contains('=')) "$base&skip=${it * 50}" else "$base/skip=${it * 50}" }
        val deep = f.refined
        val years = f.years?.takeIf { show == "All" && g == null && it.first > 1 }
        return when {
            years != null -> (if (years.first == years.last) pages("year/genre=${years.first}", 10)
                else years.reversed().map { pages("year/genre=$it", 3) }.let { ys -> (0..2).flatMap { p -> ys.map { it[p] } } }) to false // a decade: every year's most popular first
            show == "New releases" && g == null -> (if (deep) 10 else 3).let { pages("year/genre=$year", it) + pages("year/genre=${year - 1}", it) } to false
            show == "New releases" -> pages("top/genre=$g", if (deep) 20 else 8) to true // keep this year's and last year's
            g != null -> pages("top/genre=$g", if (deep) 20 else if (show == "Popular") 3 else 6) to false
            else -> pages("top", if (deep) (if (show == "Popular") 20 else 40) else if (show == "Popular") 3 else 6) to false
        }
    }

    private fun recentOnly(y: String?) = (y?.take(4)?.toIntOrNull() ?: 0) >= year - 1

    /** Movies for the filter (popularity order), merged with the playlist like the rows. "Recently added" = the provider's newest. */
    suspend fun discoverMovies(lib: Provider, show: String, genre: String?, f: Filter, hidden: (String) -> Boolean): List<Movie> {
        if (show == "Recently added") return withContext(Dispatchers.IO) { lib.recentlyAddedMovies(200u).filter { !hidden(it.categoryId) } }
        val (paths, recent) = discoverPaths(show, genre, f)
        return movieRow(lib, paths, hidden).let { l -> if (recent) l.filter { recentOnly(it.year) } else l }
    }

    suspend fun discoverSeries(lib: Provider, show: String, genre: String?, f: Filter, hidden: (String) -> Boolean): List<Series> {
        if (show == "Recently added") return withContext(Dispatchers.IO) { lib.recentlyAddedSeries(200u).filter { !hidden(it.categoryId) } }
        val (paths, recent) = discoverPaths(show, genre, f)
        return seriesRow(lib, paths, hidden).let { l -> if (recent) l.filter { recentOnly(it.year) } else l }
    }

    /** Search results the playlist doesn't have. */
    suspend fun search(lib: Provider, query: String): Pair<List<Movie>, List<Series>> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
        val m = async { missing(lib, ContentKind.MOVIE, items(get("catalog/movie/top/search=$q.json"))).take(20).map { it.movie() } }
        val s = async { missing(lib, ContentKind.SERIES, items(get("catalog/series/top/search=$q.json"))).take(20).map { it.series() } }
        m.await() to s.await()
    }

    private val metas = ConcurrentHashMap<String, JSONObject>()
    private fun meta(imdb: String, series: Boolean): JSONObject? = metas["$series:$imdb"]
        ?: get("meta/${if (series) "series" else "movie"}/$imdb.json")?.optJSONObject("meta")?.also { metas["$series:$imdb"] = it }

    /** So a long-running app asks again (get() still answers from disk for 12 h). */
    fun forgetEpisodes() = metas.clear()

    /** An extra series' episodes (aired ones; specials left out). */
    fun episodes(seriesId: String): List<Episode> {
        val imdb = imdbOf(seriesId) ?: return emptyList()
        val m = meta(imdb, series = true) ?: return emptyList()
        m.optString("moviedb_id").takeIf { it.isNotBlank() && it != "0" }?.let { tmdbIds[imdb] = it }
        val v = m.optJSONArray("videos") ?: return emptyList()
        // "2008-01-28T05:00:00.000Z" sorts as text; java.time needs Android 8 (Fire TV sticks run 7.1).
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date())
        return (0 until v.length()).mapNotNull { i ->
            val e = v.optJSONObject(i) ?: return@mapNotNull null
            val season = e.optInt("season"); val number = e.optInt("episode", e.optInt("number"))
            if (season <= 0 || number <= 0) return@mapNotNull null
            val aired = e.optString("released").take(10).let { it.length < 10 || it <= today }
            if (!aired) return@mapNotNull null
            Episode("$PREFIX$imdb:$season:$number", season.toUInt(), number.toUInt(), e.optString("name").ifBlank { e.optString("title") },
                e.optString("overview").ifBlank { e.optString("description") }, e.optString("thumbnail").ifBlank { null }, null, 0u)
        }.sortedWith(compareBy({ it.season }, { it.number }))
    }

    /** Season/episode -> overall episode number (episodes of the earlier seasons + this one), for anime ids. */
    fun overallEpisode(imdb: String, season: Int, episode: Int): Int {
        if (season <= 1) return episode
        val v = meta(imdb, series = true)?.optJSONArray("videos") ?: return episode
        return (0 until v.length()).count { i -> v.optJSONObject(i)?.optInt("season")?.let { it in 1 until season } == true } + episode
    }

    /** TMDB id for an IMDb id (Cinemeta carries it). */
    fun tmdbId(imdb: String, series: Boolean): String? = tmdbIds[imdb]
        ?: meta(imdb, series)?.optString("moviedb_id")?.takeIf { it.isNotBlank() && it != "0" }?.also { tmdbIds[imdb] = it }

    /** TMDB id by name, for provider titles when the TMDB lookup has nothing (no token in this build). */
    fun tmdbIdByTitle(title: String, year: String?, series: Boolean): String? = imdbByTitle(title, year, series)?.let { tmdbId(it, series) }

    private val imdbByName = ConcurrentHashMap<String, String>()

    /** The IMDb id of a provider title, by its cleaned name (and year when known). */
    fun imdbByTitle(title: String, year: String?, series: Boolean): String? {
        val clean = com.ziptv.core.cleanName(title) // "EN - Dune (2021) 4K" -> "Dune", 2021
        val y = year?.take(4)?.takeIf { it.length == 4 } ?: clean.year
        val key = "$series:${clean.title.lowercase()}:$y"
        imdbByName[key]?.let { return it }
        val q = URLEncoder.encode(clean.title, "UTF-8").replace("+", "%20")
        val hits = items(get("catalog/${if (series) "series" else "movie"}/top/search=$q.json"))
        // An exact title beats a year match: providers date shows by a later season, and "NCIS" dated 2021
        // must not become NCIS: Hawai'i (2021). Year still decides between exact titles (remakes).
        val exact = hits.filter { it.name.equals(clean.title, ignoreCase = true) }
        val hit = exact.firstOrNull { y == null || it.year == y } ?: exact.firstOrNull()
            ?: hits.firstOrNull { y == null || it.year == y } ?: return null
        return hit.imdb.also { imdbByName[key] = it }
    }

    /**
     * A provider series with IMDb/TMDB's season and episode labels (providers mislabel, e.g. "Season 403"),
     * plus the episodes the provider is missing (those play through the built-in sources). Provider episodes
     * keep their ids, so playback and watch progress are unchanged. Each provider episode is matched by:
     *  1. its own season/episode, when most of them exist on IMDb (the provider labels are fine), else
     *  2. "Season 403, Episode 1" = episode 403 overall, when every provider season is past IMDb's last, else
     *  3. its place in order (1st = 1st).
     * Provider episodes IMDb doesn't list (specials, not aired there yet) stay at the end as labelled.
     */
    fun relabel(provider: List<Episode>, imdb: List<Episode>): List<Episode> {
        if (imdb.isEmpty() || provider.isEmpty()) return provider.ifEmpty { imdb }
        val p = provider.sortedWith(compareBy({ it.season }, { it.number }))
        val at = imdb.withIndex().associate { (i, e) -> (e.season to e.number) to i }
        val lastSeason = imdb.maxOf { it.season }
        val which: List<Int?> = when {
            p.count { (it.season to it.number) in at } >= p.size * 0.8 -> p.map { at[it.season to it.number] }
            p.all { it.season > lastSeason } -> p.map { (it.season.toInt() + it.number.toInt() - 2).takeIf { i -> i in imdb.indices } }
            else -> p.indices.map { it.takeIf { i -> i in imdb.indices } }
        }
        val mine = HashMap<Int, Episode>()
        val rest = mutableListOf<Episode>()
        p.forEachIndexed { i, e -> val k = which[i]; if (k != null && k !in mine) mine[k] = e else rest += e }
        return imdb.mapIndexed { i, im ->
            mine[i]?.let { e -> e.copy(season = im.season, number = im.number, title = im.title.ifBlank { e.title },
                plot = im.plot.ifBlank { e.plot }, image = im.image ?: e.image) } ?: im
        } + rest
    }
}
