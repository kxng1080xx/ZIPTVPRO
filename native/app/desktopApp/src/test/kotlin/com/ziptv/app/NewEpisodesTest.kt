package com.ziptv.app

import com.ziptv.core.Episode
import kotlin.test.Test
import kotlin.test.assertEquals

class NewEpisodesTest {
    private fun eps(vararg seasons: Pair<Int, IntRange>) = seasons.flatMap { (s, r) -> r.map { Episode("$s-$it", s.toUInt(), it.toUInt(), "", "", null, null, 0u) } }
    private val none = Followed("1", "Show", null, null, 0, 0, 0)

    @Test fun onlyLaterEpisodesAreNew() {
        val base = newSince(none, eps(0 to 1..2, 1 to 1..8, 2 to 1..3)).first // ticking the box
        assertEquals(Triple(2, 3, 11), Triple(base.season, base.number, base.count))
        fun ids(list: List<Episode>) = newSince(base, list).second.map { it.id }
        assertEquals(emptyList(), ids(eps(1 to 1..8, 2 to 1..3)))
        assertEquals(listOf("2-4", "2-5"), ids(eps(1 to 1..8, 2 to 1..5)))
        assertEquals(listOf("3-1"), ids(eps(1 to 1..8, 2 to 1..3, 3 to 1..1)))
        assertEquals(emptyList(), ids(eps(0 to 1..9, 1 to 1..8, 2 to 1..3))) // specials
        assertEquals(emptyList(), ids(eps(1 to 1..11)))                      // same episodes, one long season
        assertEquals(emptyList(), ids(eps(5 to 1..11)))                      // same episodes, renumbered upwards
        assertEquals(base, newSince(base, emptyList()).first)                // no answer
        assertEquals(base, newSince(base, eps(1 to 1..8)).first)             // half an answer
        assertEquals(emptyList(), newSince(newSince(base, eps(1 to 1..8, 2 to 1..5)).first, eps(1 to 1..8, 2 to 1..5)).second) // told once
    }
}
