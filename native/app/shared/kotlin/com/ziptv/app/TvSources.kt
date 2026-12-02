package com.ziptv.app

import com.ziptv.core.TvSource
import com.ziptv.core.TvSourceFinder
import com.ziptv.sources.DeviceCaps
import com.ziptv.sources.Sources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Auto for the TV page (`/api/tv/sources`): the same built-in source search the app's player uses,
 * ranked for a TV *browser*, which plays H.264/SDR reliably and little else (no HEVC 10-bit, AV1, Hi10P,
 * HDR). The TV page tries the provider's copy first and walks this list when that won't play.
 */
class TvSources(private val model: AppModel) : TvSourceFinder {
    private val cache = ConcurrentHashMap<String, Pair<Long, List<TvSource>>>()

    override fun find(title: String, year: String, series: Boolean, season: UInt, episode: UInt, id: String): List<TvSource> {
        val q = SourceQuery(
            title, year.ifBlank { null }, series,
            season.toInt().takeIf { series && it > 0 }, episode.toInt().takeIf { series && it > 0 },
            imdb = Extras.imdbOf(id),
        )
        val key = "$q:${model.audioLanguage}"
        cache[key]?.let { (at, list) -> if (System.currentTimeMillis() - at < TTL_MS) return list }
        val links = runBlocking(Dispatchers.IO) { withTimeoutOrNull(50_000) { runCatching { model.sourceLinks(q) }.getOrNull() } }.orEmpty()
        val out = Sources.ranked(links, screen4k = false, lang = model.audioLanguage, caps = BROWSER)
            .sortedByDescending { BROWSER.decodes(it.formats) } // stable: keeps Auto's order within each group
            .take(15)
            .map { l ->
                TvSource(
                    url = l.url,
                    headers = l.headers.entries.joinToString("\n") { "${it.key}: ${it.value}" },
                    label = listOfNotNull(l.height.takeIf { it > 0 }?.let { "${it}p" }, l.source, l.fileSize).joinToString(" · "),
                    height = l.height.coerceAtLeast(0).toUInt(),
                    hls = "m3u8" in l.url.lowercase(), // ponytail: extensionless HLS plays natively on Tizen/webOS anyway
                )
            }
        if (out.isNotEmpty()) cache[key] = System.currentTimeMillis() to out
        return out
    }

    private companion object {
        val BROWSER = DeviceCaps(screen4k = false, hevc10 = false, av1 = false, hi10p = false)
        const val TTL_MS = 20L * 60_000L
    }
}
