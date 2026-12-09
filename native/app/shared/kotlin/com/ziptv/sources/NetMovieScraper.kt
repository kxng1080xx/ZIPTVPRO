package com.ziptv.sources

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject

/**
 * NetMovie (Kinopoisk catalog at mapi.elochkaigolochla.com + the rotating "allmovieland" embed CDN).
 * Two doors to the same CDN: the catalog search / details (direct HLS players and iframe embeds) and the embed
 * keyed by IMDb id (/play/tt...). An embed gives one CSRF key + a playlist path; POSTing the playlist returns a
 * tree (movie: one entry per audio language; series: season -> episode -> one entry per language) and POSTing
 * each leaf returns a direct HLS URL. Direct URLs only (no proxy): the stream needs the embed Referer / Origin.
 * Many catalog players are Russian dubs, so those are labelled Russian and rank below English for English users.
 */
class NetMovieScraper(private val http: CinemaHttp) : CinemaScraper {
    override val id = "cinemaos-netmovie"
    override val name = "CinemaOS · NetMovie"
    override val description = "NetMovie multi-language HLS (Hindi / English / Russian dubs)"
    override val budgetMs = 24_000L

    private class Details(val title: String, val originalTitle: String, val year: String, val imdbId: String)

    private class Session(val key: String, val html: String, val embedUrl: String, val origin: String)

    /** A resolved leaf: the final HLS URL plus the label it was listed under. */
    private class Hit(val label: String, val url: String, val session: Session)

    override suspend fun getStreams(req: CinemaScrapeRequest): List<PluginRuntimeResult> {
        if (!Regex("^\\d+$").matches(req.tmdbId)) return emptyList()
        return try {
            val type = if (req.isMovie) "movie" else "tv"
            val raw = http.tmdbDetails(type, req.tmdbId) ?: return emptyList()
            val title = (if (req.isMovie) raw.str("title") ?: raw.str("original_title") else raw.str("name") ?: raw.str("original_name")) ?: ""
            if (title.isBlank()) return emptyList()
            val original = raw.str("original_title") ?: raw.str("original_name") ?: title
            val date = raw.str("release_date") ?: raw.str("first_air_date") ?: ""
            val imdb = raw.optJSONObject("external_ids")?.str("imdb_id") ?: raw.str("imdb_id") ?: ""
            val details = Details(title, original, date.take(4), imdb)

            val (catalog, direct) = coroutineScope {
                val a = async { runCatching { fromCatalog(details, req) }.getOrDefault(emptyList()) }
                val b = async { runCatching { fromImdbEmbed(details, req) }.getOrDefault(emptyList()) }
                a.await() to b.await()
            }
            // Same CDN behind both doors: the same language + quality is listed once (catalog first).
            (catalog + direct).distinctBy { it.name + "|" + it.quality }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    // ---- catalog ------------------------------------------------------------------------------

    private suspend fun fromCatalog(d: Details, req: CinemaScrapeRequest): List<PluginRuntimeResult> {
        var match = bestMatch(search(d.title), d.title, d.year)
        if (match == null && d.originalTitle != d.title) match = bestMatch(search(d.originalTitle), d.originalTitle, d.year)
        if (match == null) return emptyList()
        val kp = match.optLong("kinopoisk_id", 0L).takeIf { it > 0 } ?: match.optLong("id", 0L).takeIf { it > 0 } ?: return emptyList()

        val detail = http.json("$API_BASE" + "movies/$kp", API_HEADERS, timeoutMs = 7_000)?.optJSONObject("result") ?: return emptyList()
        val players = detail.optJSONArray("player") ?: return emptyList()
        val mediaTitle = bestTitle(detail).ifBlank { bestTitle(match) }.ifBlank { d.title }

        return coroutineScope {
            (0 until players.length()).mapNotNull { players.optJSONObject(it) }.map { p ->
                async {
                    runCatching { fromPlayer(p, mediaTitle, req) }.getOrDefault(emptyList())
                }
            }.awaitAll().flatten()
        }
    }

    private suspend fun fromPlayer(p: JSONObject, mediaTitle: String, req: CinemaScrapeRequest): List<PluginRuntimeResult> {
        val url = p.str("url") ?: return emptyList()
        val source = p.str("source").orEmpty().lowercase()
        val translator = p.str("translator")?.trim() ?: ("Player " + p.optInt("server", 0)).trim()

        if (source == "m3u8" || url.contains(".m3u8")) {
            // Direct HLS as the catalog returns it. Catalog dubs are mostly Russian: anything not clearly another
            // language is labelled Russian so English users are not auto-picked into it.
            val headers = mapOf("User-Agent" to UA, "Referer" to "$SITE_BASE/", "Origin" to SITE_BASE)
            val inParens = Regex("\\(([^)]+)\\)").find(translator)?.groupValues?.get(1)
            val lang = languageOf(inParens ?: translator) ?: "Russian"
            val q = probeQuality(url, headers, 0)
            if (q == PROBE_DEAD) return emptyList()
            return listOf(result(mediaTitle, translator, lang, q, url, headers, req))
        }
        if (source != "iframe" && !url.contains("rasta428jem.com")) return emptyList()
        return iframeStreams(url, mediaTitle, req)
    }

    private suspend fun search(title: String): List<JSONObject> {
        val j = http.json(
            "$API_BASE" + "new-search/movies?title=${CinemaKit.enc(title)}&page=1&limit=20", API_HEADERS, timeoutMs = 7_000
        ) ?: return emptyList()
        val arr = j.optJSONArray("results") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    private fun bestTitle(o: JSONObject): String =
        (o.str("title_en") ?: o.str("title_ru") ?: o.str("title") ?: o.str("name") ?: "").trim()

    private fun normTitle(s: String): String =
        s.lowercase().replace(Regex("[^\\w\\s]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun bestMatch(items: List<JSONObject>, title: String, year: String): JSONObject? {
        val target = normTitle(title)
        var best: JSONObject? = null
        var bestScore = Int.MIN_VALUE
        for (item in items) {
            val norm = normTitle(bestTitle(item))
            if (norm.isEmpty()) continue
            var score = 0
            if (norm == target) score += 50
            else if (norm.contains(target) || target.contains(norm)) score += 25
            else continue
            val y = item.optInt("year", 0)
            val ty = year.toIntOrNull()
            if (ty != null && y != 0) {
                val diff = kotlin.math.abs(y - ty)
                score += if (diff == 0) 30 else if (diff <= 1) 10 else -20
            }
            if (score > bestScore) {
                bestScore = score
                best = item
            }
        }
        return if (bestScore >= 25) best else null
    }

    // ---- direct IMDb embed (same CDN, independent of the catalog index) -----------------------

    private suspend fun fromImdbEmbed(d: Details, req: CinemaScrapeRequest): List<PluginRuntimeResult> {
        if (!Regex("^tt\\d+$").matches(d.imdbId)) return emptyList()
        // Mirrors are interchangeable: race them and take the first that yields streams.
        val groups = parallelUntil<String, List<PluginRuntimeResult>>(EMBED_HOSTS, 14_000L, enough = { it.isNotEmpty() }) { host ->
            iframeStreams("$host/play/${d.imdbId}?d=allmovielandapp.app", d.title, req).takeIf { it.isNotEmpty() }
        }
        return groups.firstOrNull() ?: emptyList()
    }

    // ---- embed flow ---------------------------------------------------------------------------

    private suspend fun openSession(embedUrl: String): Session? {
        val r = http.fetch(embedUrl, BASE_HEADERS, timeoutMs = 6_000, maxBytes = 512 * 1024) ?: return null
        if (!r.ok) return null
        val html = r.text
        val key = KEY_RX.find(html)?.groupValues?.get(1) ?: return null
        val origin = Regex("^https?://[^/]+", RegexOption.IGNORE_CASE).find(embedUrl)?.value ?: return null
        return Session(key, html, embedUrl, origin)
    }

    private fun postHeaders(s: Session): Map<String, String> = BASE_HEADERS + mapOf(
        "Referer" to s.embedUrl,
        "X-CSRF-TOKEN" to s.key,
        "X-Requested-With" to "XMLHttpRequest",
        "Content-Type" to "application/x-www-form-urlencoded"
    )

    private suspend fun playlistTree(s: Session): JSONArray? {
        val raw = FILE_RX.find(s.html)?.groupValues?.get(1) ?: return null
        val cleaned = raw.replace("\\/", "/")
        val url = if (cleaned.startsWith("http")) cleaned else s.origin + cleaned
        val r = http.fetch(url, postHeaders(s), method = "POST", body = "", timeoutMs = 7_000, maxBytes = 4 * 1024 * 1024) ?: return null
        if (!r.ok) return null
        return runCatching { JSONArray(r.text.trim()) }.getOrNull()
    }

    private suspend fun resolveSubfile(s: Session, subfile: String): String? {
        if (subfile.isBlank()) return null
        val url = s.origin + "/playlist/" + subfile.removePrefix("~") + ".txt"
        val r = http.fetch(url, postHeaders(s), method = "POST", body = "", timeoutMs = 6_000, maxBytes = 64 * 1024) ?: return null
        if (!r.ok) return null
        val out = r.text.trim()
        return if (out.startsWith("http")) out else null
    }

    /** Leaf entries ({title, file}) to resolve: the movie tree itself, or the chosen episode's language entries. */
    private fun leafEntries(tree: JSONArray, req: CinemaScrapeRequest): List<JSONObject> {
        val objs = (0 until tree.length()).mapNotNull { tree.optJSONObject(it) }
        if (req.isMovie) return objs.filter { it.str("file") != null }

        val seasonRx = Regex("\\bSeason\\s*0*${req.season}\\b", RegexOption.IGNORE_CASE)
        val seasonNode = objs.firstOrNull { seasonRx.containsMatchIn(it.optString("title")) }
            ?: tree.optJSONObject(req.season - 1) ?: objs.firstOrNull() ?: return emptyList()
        val eps = seasonNode.optJSONArray("folder") ?: return emptyList()
        var epNode: JSONObject? = null
        for (i in 0 until eps.length()) {
            val e = eps.optJSONObject(i) ?: continue
            if (e.optString("episode").toDoubleOrNull() == req.episode.toDouble()) { epNode = e; break }
        }
        epNode = epNode ?: eps.optJSONObject(req.episode - 1) ?: return emptyList()
        val langs = epNode.optJSONArray("folder") ?: return emptyList()
        // Empty arrays appear among the language entries: optJSONObject skips them.
        return (0 until langs.length()).mapNotNull { langs.optJSONObject(it) }.filter { it.str("file") != null }
    }

    private suspend fun iframeStreams(embedUrl: String, mediaTitle: String, req: CinemaScrapeRequest): List<PluginRuntimeResult> {
        val session = openSession(embedUrl) ?: return emptyList()
        val tree = playlistTree(session) ?: return emptyList()
        val entries = leafEntries(tree, req)
        if (entries.isEmpty()) return emptyList()
        return coroutineScope {
            entries.map { e ->
                async {
                    runCatching {
                        val label = e.optString("title").trim()
                        val url = resolveSubfile(session, e.optString("file")) ?: return@runCatching null
                        val headers = mapOf("User-Agent" to UA, "Referer" to session.embedUrl, "Origin" to session.origin)
                        val q = probeQuality(url, headers, CinemaKit.qualityNum(label))
                        if (q == PROBE_DEAD) return@runCatching null
                        result(mediaTitle, label, languageOf(label), q, url, headers, req)
                    }.getOrNull()
                }
            }.awaitAll().filterNotNull()
        }
    }

    // ---- result building ----------------------------------------------------------------------

    /**
     * Fetches the master playlist (redirects followed): the quality comes from the label when known, else from the
     * highest RESOLUTION. Returns [PROBE_DEAD] when the server clearly answers something other than an HLS playlist;
     * a timeout keeps the link (quality 0 = unknown).
     */
    private suspend fun probeQuality(url: String, headers: Map<String, String>, hint: Int): Int {
        val r = http.fetch(url, headers, timeoutMs = 5_000, maxBytes = 64 * 1024) ?: return hint
        if (!r.ok || !r.text.trimStart().startsWith("#EXTM3U")) return PROBE_DEAD
        if (hint > 0) return hint
        val width = Regex("RESOLUTION=(\\d+)x\\d+", RegexOption.IGNORE_CASE).findAll(r.text)
            .mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: return 0
        return when {
            width >= 3600 -> 2160
            width >= 1800 -> 1080
            width >= 1200 -> 720
            width >= 800 -> 480
            else -> 360
        }
    }

    /** Language label from a translator / track label; Cyrillic or "rus" means Russian. Null when unknown. */
    private fun languageOf(text: String): String? {
        if (text.isBlank()) return null
        if (Regex("[\\u0400-\\u04FF]").containsMatchIn(text) || Regex("\\brus(sian)?\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) return "Russian"
        val codes = SourceLanguage.parse(text).codes
        return codes.joinToString(", ") { SourceLanguage.labelOf(it) }.ifEmpty { null }
    }

    private fun result(
        mediaTitle: String, label: String, language: String?, q: Int, url: String,
        headers: Map<String, String>, req: CinemaScrapeRequest
    ): PluginRuntimeResult {
        val quality = CinemaKit.qualityLabel(q)
        val who = language ?: label.ifBlank { "Auto" }
        val ep = if (req.isMovie) "" else " S%02dE%02d".format(req.season, req.episode)
        return PluginRuntimeResult(
            name = "NetMovie · $who · $quality",
            title = mediaTitle + ep,
            language = language,
            url = url,
            quality = quality,
            provider = "NetMovie",
            type = "hls",
            headers = headers
        )
    }

    private companion object {
        const val API_BASE = "https://mapi.elochkaigolochla.com/api/v1/"
        const val SITE_BASE = "https://pc.netmovie.site"
        const val PROBE_DEAD = -1
        const val UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        val EMBED_HOSTS = listOf("https://irada438esc.com", "https://mendx437sim.com", "https://laika422mon.com")
        val KEY_RX = Regex("\"key\"\\s*:\\s*\"([^\"]+)\"")
        val FILE_RX = Regex("\"file\"\\s*:\\s*\"([^\"]+)\"")
        val BASE_HEADERS = mapOf(
            "User-Agent" to UA,
            "Accept" to "application/json, text/plain, */*",
            "Referer" to "$SITE_BASE/"
        )
        val API_HEADERS = BASE_HEADERS
    }
}
