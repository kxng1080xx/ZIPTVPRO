package com.ziptv.app

import kotlin.test.Test
import kotlin.test.assertEquals

class SearchTest {
    @Test fun bestNameWins() {
        val names = listOf("Children of Dune", "Dune: Part Two", "Dunes", "Dune (2021)")
        assertEquals(listOf("Dune (2021)", "Dune: Part Two", "Dunes", "Children of Dune"), names.sortedByDescending { nameScore(it, " dune ") })
        assertEquals(3.0, nameScore("Amélie", "amelie"))
        assertEquals(0.0, nameScore("Alien", "dune"))
    }
}
