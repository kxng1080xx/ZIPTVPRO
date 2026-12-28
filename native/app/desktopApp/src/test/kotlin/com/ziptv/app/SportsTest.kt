package com.ziptv.app

import com.ziptv.core.Channel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SportsTest {
    private val nba = Sports.LEAGUES.first { it.slug == "nba" }
    private val epl = Sports.LEAGUES.first { it.slug == "eng.1" }
    private val start = 1_798_504_200L // 2026-12-29 00:30 UTC, the evening of the 28th in the US
    private fun team(place: String, name: String, id: String = name) = Team(id, name, "$place $name".trim(), place, null, "", false)
    private fun game(id: String, l: League, a: Team, b: Team, vararg nets: String, state: Game.State = Game.State.Pre, at: Long = start) = Game(id, l, at, state, "", nets.toList(), a, b)
    private val lakers = game("lal", nba, team("Houston", "Rockets"), team("Los Angeles", "Lakers"), "ESPN", "USA Network", "Peacock")

    private fun find(g: Game, vararg names: String): List<Pair<String, Showing.How>> {
        val all = names.mapIndexed { i, n -> n.split(" # ").let { Channel("$i", it.last(), it.last(), if (it.size > 1) it[0] else "", null, null, null, 0u) } }
        return Matcher(listOf(g)).match(all) { it.categoryId }[g.id].orEmpty().map { it.channel.rawName to it.how }
    }

    @Test fun eventChannels() {
        val yes = listOf("Peacock 094 | Rockets vs. Lakers (2026-12-29 21:30:00)", "NBA 05:Rockets @ Lakers", "NBA 03: Houston Rockets VS Los Angeles Lakers(28-12 7:30PM ET)", "NEXT | HOU - ROCKETS VS LAL - LAKERS | Mon 28 Dec 19:30 EST (US)")
        assertEquals(yes.toSet(), find(lakers, *yes.toTypedArray()).map { it.first }.toSet())
        assertEquals("Peacock 094 | Rockets vs. Lakers (2026-12-29 21:30:00)", find(lakers, "NBA 05:Rockets @ Lakers", yes[0]).first().first) // the dated one is surer
        assertEquals(emptyList(), find(lakers, "Rockets vs. Lakers (2026-12-12 21:30:00)", "NBA 03: Rockets VS Lakers(22-11 7:30PM ET)", "End | Rockets vs. Lakers | all", "ENDED | Rockets vs. Lakers | x",
            "NBA G League 03: Rockets vs. South Bay Lakers", "NBA 04: Rockets @ Jazz", "WNBA # Rockets vs Lakers", "24/7 Summer of Rockets"))
    }

    @Test fun soccerNames() {
        val g = game("mu", epl, team("Manchester United", "", "mu").copy(name = "Man Utd"), team("Brighton & Hove Albion", "", "b").copy(name = "Brighton"))
        assertEquals(3, find(g, "17:30 - Man United v Brighton H.A. - EN", "Manchester United vs Brighton & Hove Albion", "Brighton vs. Man Utd", "Man City v Brighton", "Manchester United Women vs Brighton Women").size)
    }

    @Test fun networksAndTeamChannels() {
        val got = find(lakers, "US: ESPN HD", "USA USA Network (SD)", "BR: ESPN", "ESPN 2", "ESPN MEXICO HD", "Peacock", "NBA: HOUSTON ROCKETS", "UK: USA NETWORK", "ESPN NEWS", "US: ESPN U HD", "MX ESPN HD", "#### ESPN ####", "ESPN HD | CA", "ESPN")
        assertEquals(listOf("US: ESPN HD", "USA USA Network (SD)"), got.filter { it.second == Showing.How.Network }.map { it.first })
        assertEquals(listOf("NBA: HOUSTON ROCKETS"), got.filter { it.second == Showing.How.Team }.map { it.first })
        assertEquals(3, got.size)
    }

    @Test fun followedFirstResultsLast() {
        val live = game("live", nba, team("A", "Aaa"), team("B", "Bbb"), state = Game.State.Live, at = start - 3600)
        val done = game("done", nba, team("C", "Ccc"), team("D", "Ddd"), state = Game.State.Post, at = start - 9000)
        val old = done.copy(id = "old", start = start - 86_400)
        assertEquals(listOf("lal", "live", "done"), Sports.order(listOf(old, done, live, lakers), setOf("Lakers"), start - 60).map { it.id })
        assertEquals(listOf("live", "lal", "done"), Sports.order(listOf(done, live, lakers), emptySet(), start - 60).map { it.id })
    }

    @Test fun readsTheScoreboard() {
        val g = Sports.parse(nba, """{"sports":[{"leagues":[{"events":[{"id":"1","date":"2026-12-29T00:30:00Z","status":"in","summary":"x","fullStatus":{"type":{"shortDetail":"4:12 - 3rd"}},
            "broadcasts":[{"name":"ESPN"}],"competitors":[{"id":"10","homeAway":"home","displayName":"Houston Rockets","name":"Rockets","location":"Houston","score":"71","logo":"l"},
            {"id":"13","homeAway":"away","displayName":"Los Angeles Lakers","name":"Lakers","location":"Los Angeles","score":"68"}]},{"id":"2","date":"bad"}]}]}]}""").single()
        assertEquals("Lakers at Rockets", g.title); assertEquals(start, g.start); assertEquals("4:12 - 3rd", g.note); assertEquals("71", g.second.score)
        assertTrue(Sports.parse(nba, """{"sports":[{"leagues":[{"slug":"nba"}]}]}""").isEmpty()) // out of season
    }

    @Test fun cricket() {
        val c = Sports.parse(Sports.CRICKET, """{"sports":[{"leagues":[{"slug":"24270","name":"New Zealand tour of Australia 2026/27","events":[{"id":"1","date":"2026-12-29T00:30:00Z","status":"in","summary":"Stumps",
            "competitors":[{"id":"2","homeAway":"home","displayName":"Australia","name":"AUS","abbreviation":"AUS","location":"Australia","score":"228"},
            {"id":"5","homeAway":"away","displayName":"New Zealand","name":"NZ","abbreviation":"NZ","location":"New Zealand","score":"346/7 (136 ov)"}]}]},
            {"name":"BCB D3 Trophy","events":[{"id":"3","date":"2026-12-29T00:30:00Z","status":"in","competitors":[{"id":"8","homeAway":"home","displayName":"Walton","location":"Bangladesh"},{"id":"9","homeAway":"away","displayName":"Fortune","location":"Bangladesh"}]}]}]}]}""").single()
        assertEquals("Australia vs New Zealand", c.title); assertTrue(c.stumps)
        val got = find(c.copy(state = Game.State.Pre), "US: Willow Cricket Xtra HD", "UK: Sky Sports Cricket FHD", "US: WILLOW CRICKET HD", "(FLSP 001) | live: Australia vs New Zealand _ Cricket @ 12:00", "SPORTS - CRICKET # AUS v NZ",
            "Rugby: Australia vs New Zealand", "24/7 Pig Goat Banana Cricket", "WCPT 820 AM Willow Springs", "live: Australia U19 vs New Zealand U19 _ Cricket")
        assertEquals(listOf("(FLSP 001) | live: Australia vs New Zealand _ Cricket @ 12:00", "AUS v NZ", "US: WILLOW CRICKET HD", "US: Willow Cricket Xtra HD", "UK: Sky Sports Cricket FHD"), got.map { it.first })
    }

    @Test fun footballIsFootball() {
        assertEquals(listOf("Football", "Cricket", "American Football", "Basketball", "Ice Hockey", "Baseball"), Sports.LEAGUES.map { it.sportName }.distinct())
    }
}
