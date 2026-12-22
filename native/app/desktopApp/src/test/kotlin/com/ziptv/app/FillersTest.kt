package com.ziptv.app

import kotlin.test.Test
import kotlin.test.assertEquals

/** animefillerlist.com's markup (trimmed from naruto-shippuden): only the pure "Filler Episodes" line counts. */
class FillersTest {
    @Test fun parsesFillerLine() {
        val html = """<div class="mixed_canon/filler"><span class="Label">Mixed Canon/Filler Episodes:</span><span class="Episodes"><a href="javascript://" onclick="jumpToNum(1);">1-19</a></span></div><div class="filler"><span class="Label">Filler Episodes:</span><span class="Episodes"><a href="javascript://" onclick="jumpToNum(57);">57-59</a>, <a href="javascript://" onclick="jumpToNum(271);">271</a></span></div><div class="anime_canon"><span class="Episodes"><a>28</a></span></div>
            <tr class="filler odd"><td class="Number">57</td>
            <td class="Title"><a href="/shows/naruto-shippuden/robbed-sleep">Robbed of Sleep</a></td>"""
        val show = Fillers.parse(html)
        assertEquals(setOf(57, 58, 59, 271), show.fillers)
        assertEquals(mapOf(57 to "Robbed of Sleep"), show.titles)
    }

    @Test fun slugs() {
        assertEquals("naruto-shippuden", Fillers.slug("Naruto Shippūden (2007)"))
        assertEquals("boruto-naruto-next-generations", Fillers.slug("Boruto: Naruto Next Generations"))
    }

    /** IMDb's list runs ahead of the site's (an extra special): the title, not the place, gives the number. */
    @Test fun linesUpByTitle() {
        val site = Fillers.Show(setOf(3), mapOf(
            1 to "Romance Dawn", 2 to "Enter the Great Swordsman", 3 to "A Filler Day at Sea", 4 to "Captain Kuro's Plot"))
        val app = listOf("Romance Dawn", "Recap Special", "Enter the Great Swordsman", "A Filler Day at Sea!", "Captain Kuro Plots")
        assertEquals(1, Fillers.number(site, app, 0))
        assertEquals(3, Fillers.number(site, app, 3)) // 4th in the app = the site's 3
        assertEquals(4, Fillers.number(site, app, 4))
        assertEquals(null, Fillers.number(site, app, 1)) // a special the site doesn't have
        // Same length: the place, whatever the titles say (a short "Team Jiraiya" 16 back must not win).
        assertEquals(2, Fillers.number(Fillers.Show(setOf(2), mapOf(1 to "a", 2 to "b")), listOf("Episode 1", "Episode 2"), 1))
        assert(Fillers.similar("Erasing the Past", "A Past to Be Erased"))
        assert(!Fillers.similar("The Persistent Trio! The Great Pursuit for the Straw Hats!", "A Hungry Front! Luffy and the Navy Rookies!"))
    }
}
