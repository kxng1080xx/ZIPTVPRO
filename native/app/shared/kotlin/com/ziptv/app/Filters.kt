package com.ziptv.app

import androidx.compose.runtime.saveable.listSaver

/** The Movies / Series filter bar. Every field is an index into its list below; 0 = off. */
data class Filter(val show: Int = 0, val genre: Int = 0, val rating: Int = 0, val year: Int = 0, val sort: Int = 0) {
    val on get() = this != Filter()
    /** Narrowed or sorted: the lists are fetched deeper, as most of a page is dropped. */
    val refined get() = rating != 0 || year != 0 || sort != 0
    val minRating get() = if (rating == 0) 0f else rating + 4f
    val years get() = YEARS[year].second

    companion object {
        val saver = listSaver<Filter, Int>({ listOf(it.show, it.genre, it.rating, it.year, it.sort) }, { Filter(it[0], it[1], it[2], it[3], it[4]) })
    }
}

private val YEAR = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
internal val RATINGS = listOf("Any rating") + (5..9).map { "★ $it+" }
internal val YEARS: List<Pair<String, IntRange?>> = listOf("Any year" to null) + (YEAR downTo 2020).map { "$it" to it..it } +
    listOf(2010, 2000, 1990, 1980).map { "${it}s" to it..it + 9 } + ("Before 1980" to 1..1979)
internal val SORTS = listOf("Default order", "Top rated", "Newest first", "Oldest first", "A–Z")

/** Providers fill in 10 (or 0) when they have no rating. */
internal fun knownRating(r: Float) = if (r > 9.7f) 0f else r

internal fun <T> List<T>.refine(f: Filter, title: (T) -> String, rating: (T) -> Float, year: (T) -> String?): List<T> {
    fun y(t: T) = (year(t)?.take(4)?.toIntOrNull() ?: Regex("""\((\d{4})\)""").find(title(t))?.groupValues?.get(1)?.toInt()) ?: 0
    val kept = filter { knownRating(rating(it)) >= f.minRating && f.years?.contains(y(it)) != false }
    return when (f.sort) {
        1 -> kept.sortedByDescending { knownRating(rating(it)) }
        2 -> kept.sortedByDescending { y(it) }
        3 -> kept.sortedBy { y(it).takeIf { n -> n > 0 } ?: 9999 } // unknown years last
        4 -> kept.sortedBy { title(it).lowercase() }
        else -> kept
    }
}
