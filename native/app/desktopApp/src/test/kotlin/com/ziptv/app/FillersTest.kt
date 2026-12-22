package com.ziptv.app

import kotlin.test.Test
import kotlin.test.assertEquals

/** animefillerlist.com's markup (trimmed from naruto-shippuden): only the pure "Filler Episodes" line counts. */
class FillersTest {
    @Test fun parsesFillerLine() {
        val html = """<div class="mixed_canon/filler"><span class="Label">Mixed Canon/Filler Episodes:</span><span class="Episodes"><a href="javascript://" onclick="jumpToNum(1);">1-19</a></span></div><div class="filler"><span class="Label">Filler Episodes:</span><span class="Episodes"><a href="javascript://" onclick="jumpToNum(57);">57-59</a>, <a href="javascript://" onclick="jumpToNum(271);">271</a></span></div><div class="anime_canon"><span class="Episodes"><a>28</a></span></div>"""
        assertEquals(setOf(57, 58, 59, 271), Fillers.parse(html))
    }

    @Test fun slugs() {
        assertEquals("naruto-shippuden", Fillers.slug("Naruto Shippūden (2007)"))
        assertEquals("boruto-naruto-next-generations", Fillers.slug("Boruto: Naruto Next Generations"))
    }
}
