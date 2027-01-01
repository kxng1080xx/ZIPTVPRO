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
 * Auto for the TV page (`/api/tv/sources`): the same built-in source search the app's player uses, ranked for
 * what that TV's browser reported it decodes (`caps`: 4K screen, HEVC 10-bit, HDR, AV1). An old browser reports
 * nothing and gets H.264/SDR first. The TV page tries the provider's copy first and walks this list when that won't play.
 */
class TvSources(private val model: AppModel) : TvSourceFinder {
    private val cache = ConcurrentHashMap<String, Pair<Long, List<TvSource>>>()

    override fun find(title: String, year: String, series: Boolean, season: UInt, episode: UInt, id: String, caps: String): List<TvSource> {
        val q = SourceQuery(
            title, year.ifBlank { null }, series,
            season.toInt().takeIf { series && it > 0 }, episode.toInt().takeIf { series && it > 0 },
            imdb = Extras.imdbOf(id),
        )
        val c = caps.split(',').map { it.trim() }.toSet()
        val tv = DeviceCaps(screen4k = "4k" in c, hdr10 = "hdr10" in c, hdr10Plus = "hdr10plus" in c, hlg = "hlg" in c,
            dolbyVision = "dv" in c, hevc10 = "hevc10" in c, av1 = "av1" in c, hi10p = false)
        val key = "$q:${model.audioLanguage}:$tv"
        cache[key]?.let { (at, list) -> if (System.currentTimeMillis() - at < TTL_MS) return list }
        val links = runBlocking(Dispatchers.IO) { withTimeoutOrNull(50_000) { runCatching { model.sourceLinks(q) }.getOrNull() } }.orEmpty()
        val out = Sources.ranked(links, screen4k = tv.screen4k, lang = model.audioLanguage, caps = tv)
            .sortedByDescending { tv.decodes(it.formats) } // stable: keeps Auto's order within each group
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
        const val TTL_MS = 20L * 60_000L
    }
}
