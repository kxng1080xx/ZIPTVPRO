package com.ziptv.sources

/**
 * Port of yoruix/nuvio-providers vidlink.js (same as /play's): enc-dec.app turns the TMDB id into Vidlink's coded id,
 * vidlink.pro/api/b answers with an HLS playlist and/or per-quality links. Playback needs Vidlink's Referer/Origin.
 */
class VidlinkScraper(private val http: CinemaHttp) : CinemaScraper {
    override val id = "nuvio-vidlink"
    override val name = "Vidlink"
    override val description = "Vidlink HLS / MP4 streams (English)"
    override val budgetMs = 15_000L

    override suspend fun getStreams(req: CinemaScrapeRequest): List<PluginRuntimeResult> {
        if (!Regex("^\\d+$").matches(req.tmdbId)) return emptyList()
        val coded = http.json("https://enc-dec.app/api/enc-vidlink?text=${req.tmdbId}", mapOf("User-Agent" to UA), 6_000)?.str("result")
            ?: return emptyList()
        val path = if (req.isMovie) "movie/$coded" else "tv/$coded/${req.season}/${req.episode}"
        val st = http.json("https://vidlink.pro/api/b/$path", HEADERS, 8_000)?.optJSONObject("stream") ?: return emptyList()
        val out = ArrayList<Pair<String, Int>>()
        st.str("playlist")?.let { out += it to 0 }
        st.optJSONObject("qualities")?.let { q ->
            for (k in q.keys()) q.optJSONObject(k)?.str("url")?.let { out += it to (Regex("\\d{3,4}").find(k)?.value?.toIntOrNull() ?: 0) }
        }
        return out.filter { it.first.startsWith("http") }.distinctBy { it.first }.sortedByDescending { it.second }.map { (url, h) ->
            val q = if (h > 0) "${h}p" else "Auto"
            PluginRuntimeResult(
                name = q, title = "Vidlink · $q", url = url, quality = q, language = "English", provider = "Vidlink",
                type = if (Regex("\\.mp4(\\?|$)", RegexOption.IGNORE_CASE).containsMatchIn(url)) "mp4" else "hls",
                headers = HEADERS,
            )
        }
    }

    private companion object {
        const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36"
        val HEADERS = mapOf("User-Agent" to UA, "Referer" to "https://vidlink.pro/", "Origin" to "https://vidlink.pro")
    }
}
