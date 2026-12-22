package com.ziptv.app

import java.net.URL
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/**
 * Filler episodes (overall numbering, 1 = the show's first episode) from animefillerlist.com, by show name.
 * Only its "Filler Episodes" line: "mixed canon/filler" episodes carry story, so they aren't offered as skippable.
 */
object Fillers {
    /** A show's page: filler numbers, and every episode's title by number (to line the app's list up with it). */
    class Show(val fillers: Set<Int>, val titles: Map<Int, String>)

    private val cache = ConcurrentHashMap<String, Show?>()

    /** Null: not on the site, or no filler episodes. */
    fun of(show: String): Show? {
        val slug = slug(show)
        if (slug.isEmpty()) return null
        if (cache.containsKey(slug)) return cache[slug]
        val html = runCatching {
            URL("https://www.animefillerlist.com/shows/$slug").openConnection()
                .apply { connectTimeout = 8_000; readTimeout = 10_000; setRequestProperty("User-Agent", "Mozilla/5.0") }
                .getInputStream().bufferedReader().use { it.readText() }
        }.getOrElse { if (it is java.io.FileNotFoundException) "" else return null } // 404 = not listed (cached); offline: next time
        return parse(html).takeIf { it.fillers.isNotEmpty() }.also { cache[slug] = it }
    }

    /** "Naruto Shippūden (2007)" -> "naruto-shippuden", the site's page name.
     *  ponytail: a show the site names differently ("Case Closed" is detective-conan) finds nothing; its /shows index maps names if that matters. */
    fun slug(show: String): String =
        Normalizer.normalize(show.replace(Regex("""\(.*?\)|\[.*?]"""), ""), Normalizer.Form.NFD)
            .replace(Regex("""\p{M}"""), "").lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    /** The page's `<div class="filler">` list (links like `>57-71<`, `>271<`) and its episode table. */
    fun parse(html: String): Show {
        val list = Regex("""<div class="filler">.*?<span class="Episodes">(.*?)</span>""", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1).orEmpty()
        val fillers = Regex(""">(\d+)(?:-(\d+))?<""").findAll(list).flatMap { m ->
            val a = m.groupValues[1].toInt()
            (a..(m.groupValues[2].toIntOrNull() ?: a)).asSequence()
        }.toSet()
        val titles = Regex("""<td class="Number">(\d+)</td>\s*<td class="Title"><a[^>]*>([^<]*)</a>""").findAll(html)
            .associate { it.groupValues[1].toInt() to it.groupValues[2] }
        return Show(fillers, titles)
    }

    /**
     * The site's number for the app's episode [i] (0-based in [titles], specials left out): its place when both lists
     * are the same length. Otherwise IMDb folded in specials the site hasn't got (One Piece runs ~11 ahead by the end),
     * so the nearest number within 20 whose title agrees; none agrees: unknown (no card beats a wrong one).
     */
    fun number(show: Show, titles: List<String>, i: Int): Int? {
        if (titles.size == show.titles.size) return i + 1
        return (0..20).flatMap { listOf(i + 1 + it, i + 1 - it) }.firstOrNull { similar(titles[i], show.titles[it]) }
    }

    /** Half the words of the shorter title in common: IMDb and the site word titles differently
     *  ("Erasing the Past" / "A Past to Be Erased"). */
    fun similar(a: String, b: String?): Boolean {
        val x = words(a); val y = words(b ?: return false)
        return x.isNotEmpty() && y.isNotEmpty() && x.intersect(y).size * 2 >= minOf(x.size, y.size)
    }

    private val STOP = setOf("the", "and", "for", "with", "from", "part")
    private fun words(s: String) = s.lowercase().replace(Regex("&#?\\w+;"), " ").split(Regex("[^a-z0-9]+"))
        .filter { it.length >= 3 && it !in STOP }.toSet()
}
