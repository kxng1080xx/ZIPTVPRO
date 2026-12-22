package com.ziptv.app

import java.net.URL
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/**
 * Filler episodes (overall numbering, 1 = the show's first episode) from animefillerlist.com, by show name.
 * Only its "Filler Episodes" line: "mixed canon/filler" episodes carry story, so they aren't offered as skippable.
 */
object Fillers {
    private val cache = ConcurrentHashMap<String, Set<Int>>()

    fun of(show: String): Set<Int> {
        val slug = slug(show)
        if (slug.isEmpty()) return emptySet()
        cache[slug]?.let { return it }
        val html = runCatching {
            URL("https://www.animefillerlist.com/shows/$slug").openConnection()
                .apply { connectTimeout = 8_000; readTimeout = 10_000; setRequestProperty("User-Agent", "Mozilla/5.0") }
                .getInputStream().bufferedReader().use { it.readText() }
        }.getOrNull() ?: return emptySet() // offline / not listed: try again next episode
        return parse(html).also { cache[slug] = it }
    }

    /** "Naruto Shippūden (2007)" -> "naruto-shippuden", the site's page name.
     *  ponytail: a show the site names differently (e.g. "Bleach Films") finds nothing; its /shows index maps names if that matters. */
    fun slug(show: String): String =
        Normalizer.normalize(show.replace(Regex("""\(.*?\)|\[.*?]"""), ""), Normalizer.Form.NFD)
            .replace(Regex("""\p{M}"""), "").lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    /** The numbers in the page's `<div class="filler">` list: links like `>57-71<`, `>271<`. */
    fun parse(html: String): Set<Int> {
        val list = Regex("""<div class="filler">.*?<span class="Episodes">(.*?)</span>""", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1) ?: return emptySet()
        return Regex(""">(\d+)(?:-(\d+))?<""").findAll(list).flatMap { m ->
            val a = m.groupValues[1].toInt()
            (a..(m.groupValues[2].toIntOrNull() ?: a)).asSequence()
        }.toSet()
    }
}
