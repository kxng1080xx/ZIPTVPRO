package com.ziptv.app

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A download plays instead of the internet copy wherever the title is started: matched across catalogs, never to a remake. */
class DownloadMatchTest {
    private fun ep(t: String, s: Int, e: Int, year: String? = null, imdb: String? = null) = SourceQuery(t, year, true, s, e, imdb)
    private fun film(t: String, year: String?, imdb: String? = null) = SourceQuery(t, year, false, imdb = imdb)

    @Test fun sameTitle() {
        assertTrue(Downloads.sameTitle(ep("The Office", 2, 3), ep("The Office (2005)", 2, 3, "2005")))
        assertTrue(Downloads.sameTitle(film("Dune 4K", "2021"), film("Dune", "2021", "tt1160419")))
        assertTrue(Downloads.sameTitle(ep("Money Heist", 1, 1, imdb = "tt1"), ep("La Casa de Papel", 1, 1, imdb = "tt1")))
    }

    @Test fun different() {
        assertFalse(Downloads.sameTitle(ep("The Office", 2, 3), ep("The Office", 2, 4)))
        assertFalse(Downloads.sameTitle(ep("Shameless", 1, 1, "2004"), ep("Shameless", 1, 1, "2011")))
        assertFalse(Downloads.sameTitle(film("Dune", "1984"), film("Dune", "2021")))
        assertFalse(Downloads.sameTitle(film("Dune", null), film("Dune", "2021")))
        assertFalse(Downloads.sameTitle(film("Dune", "2021", "tt1"), film("Dune", "2021", "tt2")))
        assertFalse(Downloads.sameTitle(film("国宝", "2025"), film("鬼滅", "2025")))
    }
}
