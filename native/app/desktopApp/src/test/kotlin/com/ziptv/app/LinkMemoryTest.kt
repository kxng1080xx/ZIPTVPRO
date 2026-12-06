package com.ziptv.app

import com.ziptv.sources.SourceLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Next episode from the same release; remembered links survive a restart. */
class LinkMemoryTest {
    private fun l(url: String, source: String, h: Int, release: String? = null) = SourceLink(url, emptyMap(), h, source, release = release)

    @Test fun siblingFileFromTheSameReleaseWins() {
        val prev = l("old", "HDHub", 1080, "Show.S01E03.1080p.WEB-DL.x264-GRP.mkv")
        val pool = listOf(
            l("other", "Movy", 1080, "Show.S01E04.1080p.WEB-DL.x264-GRP.mkv"),
            l("sameSource", "HDHub", 1080, "Show.S01E04.1080p.AMZN.WEB-DL-OTHER.mkv"),
            l("sibling", "HDHub", 720, "show.s01e04.1080p.web-dl.x264-grp.mkv"),
        )
        assertEquals("sibling", LinkMemory.bingeMatch(pool, prev, 1, 3, 1, 4)?.url)
    }

    @Test fun elseSameSourceAndQuality() {
        val prev = l("old", "Movy", 1080)
        val pool = listOf(l("a", "Movy", 720), l("b", "Movy", 1080), l("c", "HDHub", 1080))
        assertEquals("b", LinkMemory.bingeMatch(pool, prev, 1, 3, 1, 4)?.url)
        assertNull(LinkMemory.bingeMatch(listOf(l("c", "HDHub", 1080)), prev, 1, 3, 1, 4))
    }

    @Test fun savedLinksReadBackAfterRestart() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val link = SourceLink("http://x/a.m3u8", mapOf("Referer" to "http://x/"), 2160, "Movy", langs = setOf("en"),
            formats = listOf("HDR10"), release = "Film.2024.2160p", subtitles = listOf(com.ziptv.sources.SubFile("English", "en", "http://x/s.vtt", emptyMap())))
        LinkMemory(dir.path).put("k", link)
        LinkMemory(dir.path).putBinge("show", link, 1, 3)
        assertEquals(link, LinkMemory(dir.path).get("k"))
        assertEquals(Triple(link, 1, 3), LinkMemory(dir.path).binge("show"))
        assertNull(LinkMemory(dir.path).get("k", maxAgeMs = -1))
    }
}
