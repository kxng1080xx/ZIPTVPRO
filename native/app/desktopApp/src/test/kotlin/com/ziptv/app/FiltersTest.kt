package com.ziptv.app

import kotlin.test.Test
import kotlin.test.assertEquals

class FiltersTest {
    private data class T(val t: String, val r: Float, val y: String?)
    private val all = listOf(T("Old", 8f, "1994-05-01"), T("Low", 4.9f, "2021"), T("Placeholder", 10f, "2021"), T("Named (2021)", 7f, null), T("Unknown", 0f, null))
    private fun left(f: Filter) = all.refine(f, { it.t }, { it.r }, { it.y }).map { it.t }

    @Test fun narrowsAndSorts() {
        assertEquals(all.map { it.t }, left(Filter()))
        assertEquals(listOf("Old", "Named (2021)"), left(Filter(rating = 3)))                                       // 7+; a 10 is no rating
        assertEquals(listOf("Low", "Placeholder", "Named (2021)"), left(Filter(year = YEARS.indexOfFirst { it.first == "2021" })))
        assertEquals(listOf("Old"), left(Filter(year = YEARS.indexOfFirst { it.first == "1990s" })))
        assertEquals("Old", left(Filter(sort = 1)).first())
        assertEquals("Old", left(Filter(sort = 3)).first())
        assertEquals("Unknown", left(Filter(sort = 3)).last())
    }
}
