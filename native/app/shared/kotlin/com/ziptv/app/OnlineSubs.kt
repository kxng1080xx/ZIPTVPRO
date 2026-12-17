package com.ziptv.app

import org.json.JSONObject
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** A subtitle file found online. [lang] ISO 639-2 ("eng"), [release] the release it was timed for. */
data class OnlineSub(val lang: String, val label: String, val url: String, val release: String)

/**
 * Online subtitles: OpenSubtitles through Stremio's keyless add-on, by IMDb id (episodes by IMDb season/episode).
 * Files come as UTF-8 SRT whatever the original encoding was.
 * ponytail: one site; add SubDL / Wyzie here if OpenSubtitles comes up empty too often.
 */
object OnlineSubs {
    private const val API = "https://opensubtitles-v3.strem.io/subtitles"
    private val cache = ConcurrentHashMap<String, List<OnlineSub>>()

    /** Blocking (call on IO). Empty when nothing was found or the site didn't answer. */
    fun find(imdb: String, season: Int?, episode: Int?): List<OnlineSub> {
        val path = if (season != null && episode != null) "series/$imdb:$season:$episode" else "movie/$imdb"
        cache[path]?.let { return it }
        val text = runCatching {
            URL("$API/$path.json").openConnection().apply { connectTimeout = 8_000; readTimeout = 10_000 }
                .getInputStream().bufferedReader().use { it.readText() }
        }.getOrNull() ?: return emptyList()
        val arr = runCatching { JSONObject(text).optJSONArray("subtitles") }.getOrNull() ?: return emptyList()
        val found = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val url = o.optString("url").takeIf { it.startsWith("https://") } ?: return@mapNotNull null
            val lang = o.optString("lang").lowercase().let { BIB[it] ?: it }.ifBlank { return@mapNotNull null }
            OnlineSub(lang, languageName(lang), url, o.optString("movieReleaseName").ifBlank { o.optString("subtitleFileName") })
        }.distinctBy { it.url }
        if (found.isNotEmpty()) cache[path] = found
        return found
    }

    /**
     * Blocking (call on IO): saves the subtitle at [url] to the temp folder and returns its file URI for the player.
     * Throws unless it reads as SRT/VTT (an error page isn't one). One file per subtitle: picking it again overwrites it.
     */
    fun download(url: String): String {
        val text = URL(url).openConnection().apply { connectTimeout = 8_000; readTimeout = 15_000 }
            .getInputStream().use { it.readBytes() }.toString(Charsets.UTF_8)
        require("-->" in text) { "not a subtitle file: ${text.take(60)}" }
        val f = java.io.File(System.getProperty("java.io.tmpdir"), "ziptv-sub-${url.hashCode().toUInt()}.srt")
        f.writeText(text)
        return f.toURI().toString().replaceFirst("file:/", "file:///") // VLC wants file:///…
    }

    /**
     * For the Subtitles menu: up to [mine] in the viewer's language ([lang], ISO 639-1 "en"), closest to the release
     * playing first, then the best one of every other language (A to Z).
     */
    fun ranked(subs: List<OnlineSub>, lang: String, release: String?, mine: Int = 6): List<OnlineSub> {
        val want = runCatching { Locale(lang).isO3Language }.getOrDefault(lang)
        val playing = words(release)
        val best = subs.sortedByDescending { (words(it.release) intersect playing).size } // stable: site order on ties
        val (own, other) = best.partition { it.lang == want }
        return own.take(mine) + other.distinctBy { it.lang }.sortedBy { it.label }
    }

    private fun words(s: String?) = s.orEmpty().lowercase().split(Regex("[^a-z0-9]+")).filter { it.length > 1 }.toSet()

    /** OpenSubtitles uses ISO 639-2/B ("fre"); Java and Locale.isO3Language use 639-2/T ("fra"). */
    private val BIB = mapOf(
        "alb" to "sqi", "arm" to "hye", "baq" to "eus", "bur" to "mya", "chi" to "zho", "cze" to "ces", "dut" to "nld",
        "fre" to "fra", "geo" to "kat", "ger" to "deu", "gre" to "ell", "ice" to "isl", "mac" to "mkd", "may" to "msa",
        "per" to "fas", "rum" to "ron", "slo" to "slk", "tib" to "bod", "wel" to "cym",
    )

    /** "eng" -> "English"; codes Java doesn't know stay as they are, upper-cased. */
    fun languageName(code: String): String = when (val c = BIB[code] ?: code) {
        "pob" -> "Portuguese (Brazil)"
        "spn" -> "Spanish (Europe)"
        "zht" -> "Chinese (Traditional)"
        "zhe" -> "Chinese (Bilingual)"
        else -> Locale(c).getDisplayLanguage(Locale.ENGLISH).takeIf { it.isNotBlank() && !it.equals(c, true) } ?: c.uppercase()
    }
}
