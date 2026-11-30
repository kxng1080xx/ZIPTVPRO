package com.ziptv.app

import com.ziptv.sources.SourceLink
import com.ziptv.sources.Sources
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Audio language first (Settings > Playback), then screen-capped quality, then host sustainability. */
class SourcesRankTest {
    private fun l(name: String, h: Int, vararg langs: String) = SourceLink("http://x/$name", emptyMap(), h, name, langs = langs.toSet())

    @Test fun languageBeatsQualityAndUnknownSitsBetween() {
        val links = listOf(l("hindi4k", 2160, "hi"), l("unknown1080", 1080), l("english720", 720, "en"), l("english4k", 2160, "en"))
        assertEquals(listOf("english4k", "english720", "unknown1080", "hindi4k"), Sources.ranked(links, screen4k = true, lang = "en").map { it.source })
        assertEquals(listOf("english720", "english4k", "unknown1080", "hindi4k"), Sources.ranked(links, screen4k = false, lang = "en").map { it.source })
        assertEquals("hindi4k", Sources.ranked(links, screen4k = true, lang = "hi").first().source)
    }

    @Test fun knownSizeBeatsComparableUnsizedSourcesAcrossResolutions() {
        for (height in listOf(1080, 2160)) {
            val movy = l("Movy", height, "en").copy(declaredBps = 2_000_000, probeState = 1)
            val sized = l("Sized", height, "en").copy(sizeBytes = 9_000_000_000)
            fun pick(bandwidth: Long): SourceLink? {
                val ranked = Sources.ranked(listOf(movy, sized), true, durationSecs = 7200, bandwidthBps = bandwidth)
                assertEquals(ranked.first(), Sources.preferredAutoSource(ranked, "en"))
                return ranked.first()
            }
            assertEquals("Sized", pick(30_000_000)?.source)
            assertEquals("Movy", pick(4_000_000)?.source)
        }
    }

    @Test fun autoChoosesLighter4kBeforeDroppingResolution() {
        val heavy = l("heavy", 2160, "en").copy(declaredBps = 80_000_000)
        val light = l("light", 2160, "en").copy(declaredBps = 25_000_000)
        val hd = l("hd", 1080, "en").copy(declaredBps = 10_000_000)
        fun pick(speed: Long): String? {
            val ranked = Sources.ranked(listOf(heavy, light, hd), true, bandwidthBps = speed)
            return Sources.preferredAutoSource(ranked, "en")?.source
        }
        assertEquals("light", pick(120_000_000))
        assertEquals("light", pick(40_000_000))
        assertEquals("hd", pick(16_000_000))
    }

    @Test fun providerTreatedAsRegularSourceInUnifiedPool() {
        val providerHd = Sources.providerLink("http://panel/movie/1.mkv", "Dune (2021)")
        val scraper4k = l("4KHDHub", 2160, "en").copy(formats = listOf("HEVC", "HDR10"))
        val scraper720 = l("Movy", 720, "en")
        val foreignProvider4k = Sources.providerLink("http://panel/movie/2.mkv", "FR: Dune (2021) 4K", label = "Provider FR")

        // 4K screen: 4K scraper beats 1080p provider; 1080p provider beats 720p scraper; foreign 4K last.
        assertEquals(
            listOf("4KHDHub", "Your provider", "Movy", "Provider FR"),
            Sources.ranked(listOf(providerHd, scraper720, scraper4k, foreignProvider4k), screen4k = true, lang = "en").map { it.source },
        )
        // HD screen: 1080p provider beats 720p and 4K scrapers.
        assertEquals(
            listOf("Your provider", "Movy", "4KHDHub", "Provider FR"),
            Sources.ranked(listOf(scraper4k, scraper720, providerHd, foreignProvider4k), screen4k = false, lang = "en").map { it.source },
        )
        // Plain movie title "IT (2017)" is NOT misclassified as Italian ("IT: ..." is).
        assertEquals(2, Sources.providerLink("http://panel/movie/3.mkv", "IT (2017)").langTier("en"))
        assertEquals(0, Sources.providerLink("http://panel/movie/4.mkv", "IT: Dune (2021)").langTier("en"))
    }

    @Test fun rustLineupPrefersSustainableProbedHostWithinTierAndSinksDeadLinks() {
        val slowRemux = l("Remux4K", 2160, "en").copy(
            sizeBytes = 36_000_000_000L, // ~40 Mbps raw -> 50 Mbps required over 2h
            probedBps = 16_000_000L,
            probeState = 1,
        )
        val fastWebDl = l("WebDl4K", 2160, "en").copy(
            sizeBytes = 9_000_000_000L, // ~10 Mbps raw -> 12.5 Mbps required over 2h
            probedBps = 28_000_000L,
            probeState = 1,
        )
        val dead4k = l("Dead4K", 2160, "en").copy(probeState = -1)

        val ranked = Sources.ranked(listOf(slowRemux, fastWebDl, dead4k), screen4k = true, lang = "en", durationSecs = 7200)
        assertEquals(listOf("WebDl4K", "Remux4K", "Dead4K"), ranked.map { it.source })
        assertTrue(ranked[0].sustainable)
        assertFalse(ranked[1].sustainable)
        assertFalse(ranked[2].sustainable)
    }
}
