package com.ziptv.app

import com.ziptv.sources.FilenameEpisodeMatcher
import com.ziptv.sources.SourceLink
import com.ziptv.sources.SubFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Remembered links (CinemaOS's link cache + binge group, ported):
 *  - the link a title last played on, so reopening it starts at once instead of searching again;
 *  - a series' last link, so the next episode comes from the same release / source.
 * Kept in links.json in the data folder.
 */
internal class LinkMemory(dir: String) {
    private val file = File(dir, "links.json")
    private val data: JSONObject = runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }

    /** The link [key] played on, if it was saved less than [maxAgeMs] ago. */
    @Synchronized
    fun get(key: String, maxAgeMs: Long = LINK_TTL_MS): SourceLink? {
        val e = data.optJSONObject(key) ?: return null
        if (System.currentTimeMillis() - e.optLong("at") > maxAgeMs) return null
        return runCatching { e.getJSONObject("link").toLink() }.getOrNull()
    }

    @Synchronized
    fun put(key: String, link: SourceLink, season: Int? = null, episode: Int? = null) {
        data.put(key, JSONObject().put("at", System.currentTimeMillis()).put("link", link.toJson())
            .putOpt("s", season).putOpt("e", episode))
        save()
    }

    @Synchronized
    fun remove(key: String) { if (data.remove(key) != null) save() }

    /** Where the series' last episode played: the link and its season / episode. */
    @Synchronized
    fun binge(seriesKey: String): Triple<SourceLink, Int?, Int>? {
        val e = data.optJSONObject("binge|$seriesKey") ?: return null
        if (System.currentTimeMillis() - e.optLong("at") > BINGE_TTL_MS) return null
        val link = runCatching { e.getJSONObject("link").toLink() }.getOrNull() ?: return null
        return Triple(link, e.optInt("s").takeIf { e.has("s") }, e.optInt("e"))
    }

    fun putBinge(seriesKey: String, link: SourceLink, season: Int?, episode: Int) = put("binge|$seriesKey", link, season, episode)

    // ponytail: rewrites the whole file per save; it holds a few hundred small entries at most.
    private fun save() {
        val now = System.currentTimeMillis()
        val expired = data.keys().asSequence().toList().filter { k ->
            now - (data.optJSONObject(k)?.optLong("at") ?: 0) > (if (k.startsWith("binge|")) BINGE_TTL_MS else LINK_TTL_MS)
        }
        expired.forEach { data.remove(it) }
        runCatching { file.writeText(data.toString()) }
    }

    companion object {
        /** Long, so Continue watching picks up weeks later: a link that has expired fails at once and the search takes over. */
        const val LINK_TTL_MS = 30 * 24 * 3_600_000L
        const val BINGE_TTL_MS = 30 * 24 * 3_600_000L

        /**
         * The next episode's link from [pool], given where the previous one played: its sibling file from the same
         * release first, else the same source at the same quality and audio. null = nothing matches.
         */
        fun bingeMatch(pool: List<SourceLink>, prev: SourceLink, prevSeason: Int?, prevEpisode: Int, season: Int?, episode: Int): SourceLink? {
            val expected = prev.release?.let { r ->
                val se = FilenameEpisodeMatcher.extractSeasonEpisode(r)
                FilenameEpisodeMatcher.buildNextFilename(r, se?.first ?: prevSeason, se?.second ?: prevEpisode, season, episode)
            }
            return pool.firstOrNull { it.family == prev.family && FilenameEpisodeMatcher.matches(it.release, expected) }
                ?: pool.firstOrNull { it.family == prev.family && it.height == prev.height && it.audio == prev.audio }
        }

        internal fun SourceLink.toJson() = JSONObject()
            .put("url", url).put("headers", JSONObject(headers)).put("height", height).put("source", source)
            .putOpt("audio", audio).putOpt("fileSize", fileSize).putOpt("release", release)
            .put("langs", JSONArray(langs.toList())).put("formats", JSONArray(formats))
            .put("isProvider", isProvider).put("heightAdvertised", heightAdvertised).put("sizeBytes", sizeBytes)
            .put("subtitles", JSONArray(subtitles.map { s ->
                JSONObject().put("label", s.label).putOpt("lang", s.lang).put("url", s.url).put("headers", JSONObject(s.headers))
            }))

        private fun JSONObject.strings(name: String) = optJSONArray(name)?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
        private fun JSONObject.map(name: String) = optJSONObject(name)?.let { o -> o.keys().asSequence().associateWith { o.getString(it) } }.orEmpty()
        private fun JSONObject.str(name: String) = if (has(name) && !isNull(name)) getString(name) else null

        internal fun JSONObject.toLink() = SourceLink(
            url = getString("url"), headers = map("headers"), height = optInt("height"), source = getString("source"),
            audio = str("audio"), fileSize = str("fileSize"), release = str("release"),
            langs = strings("langs").toSet(), formats = strings("formats"),
            isProvider = optBoolean("isProvider"), heightAdvertised = optBoolean("heightAdvertised", true), sizeBytes = optLong("sizeBytes"),
            subtitles = optJSONArray("subtitles")?.let { a ->
                List(a.length()) { i -> a.getJSONObject(i).let { s -> SubFile(s.getString("label"), s.str("lang"), s.getString("url"), s.map("headers")) } }
            }.orEmpty(),
        )
    }
}
