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

    // 11.9.3 ranked Reanime last on an AT&T user's logs, where every anime host failed; it plays (Dec 13), so it ranks on quality again.
    @Test fun reanime1080pRanksFirst() {
        val links = listOf(l("MegaPlay · DUB", 0, "en"), l("Anikoto · DUB", 720, "en"), l("Reanime · DUAL", 1080, "en"))
        assertEquals("Reanime · DUAL", Sources.ranked(links, screen4k = false, lang = "en").first().source)
    }

    @Test fun every1080pBefore720pAndOtherLanguagesLast() {
        val links = listOf(l("hindi4k", 2160, "hi"), l("unknown1080", 1080), l("english720", 720, "en"), l("english4k", 2160, "en"))
        assertEquals(listOf("english4k", "unknown1080", "english720", "hindi4k"), Sources.ranked(links, screen4k = true, lang = "en").map { it.source })
        assertEquals(listOf("unknown1080", "english720", "english4k", "hindi4k"), Sources.ranked(links, screen4k = false, lang = "en").map { it.source })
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
        assertEquals("light", pick(16_000_000)) // every 4K link is tried before 1080p
    }

    /** Slow-looking 1080p still comes before 720p; cropped heights count as the quality they are. */
    @Test fun goesDownOneQualityAtATime() {
        val links = listOf(l("p720", 720, "en").copy(declaredBps = 2_000_000), l("crop1080", 804, "en"), l("slow1080", 1080, "en").copy(declaredBps = 9_000_000), l("crop4k", 1600, "en"))
        for (k in listOf(true, false)) {
            val left = Sources.ranked(links, k, bandwidthBps = 4_000_000).toMutableList()
            val order = generateSequence { Sources.preferredAutoSource(left, "en")?.also { left.remove(it) } }.map { it.source }.toList()
            assertEquals(if (k) "crop4k" else "p720", if (k) order.first() else order[2])
            assertTrue(order.indexOf("p720") > maxOf(order.indexOf("crop1080"), order.indexOf("slow1080")), "$order")
        }
    }

    @Test fun saysWhyALinkIsRefused() {
        assertEquals("it reached its download limit for today", linkTrouble(403, """{"error":{"message":"The download quota for this file has been exceeded."}}"""))
        assertEquals("the file was removed", linkTrouble(404, ""))
        assertEquals(null, linkTrouble(206, "binary"))
    }

    @Test fun providerTreatedAsRegularSourceInUnifiedPool() {
        val providerHd = Sources.providerLink("http://panel/movie/1.mkv", "Dune (2021)")
        val scraper4k = l("4KHDHub", 2160, "en").copy(formats = listOf("HEVC", "HDR10"))
        val scraper720 = l("Movy", 720, "en")
        val foreignProvider4k = Sources.providerLink("http://panel/movie/2.mkv", "FR: Dune (2021) 4K", label = "Provider FR")

        // Quality first: the provider's 1080p beats a 720p scraper; foreign 4K last.
        assertEquals(
            listOf("4KHDHub", "Your provider", "Movy", "Provider FR"),
            Sources.ranked(listOf(providerHd, scraper720, scraper4k, foreignProvider4k), screen4k = true, lang = "en").map { it.source },
        )
        // HD screen: same, the provider doesn't jump the queue.
        assertEquals(
            listOf("Your provider", "Movy", "4KHDHub", "Provider FR"),
            Sources.ranked(listOf(scraper4k, scraper720, providerHd, foreignProvider4k), screen4k = false, lang = "en").map { it.source },
        )
        // Plain movie title "IT (2017)" is NOT misclassified as Italian ("IT: ..." is).
        assertEquals(1, Sources.providerLink("http://panel/movie/3.mkv", "IT (2017)").langTier("en"))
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

    /** Auto plays the richest stream the device can show and decode in hardware; the rest only as a last resort. */
    @Test fun deviceCapsPickWhatTheScreenAndDecodersHandle() {
        fun f(name: String, h: Int, vararg formats: String) = l(name, h, "en").copy(formats = formats.toList())
        val links = listOf(
            f("av1Hdr4k", 2160, "AV1", "HDR10"), f("dvOnly4k", 2160, "Dolby Vision", "HEVC"), f("sdr1080", 1080, "H.264"),
            f("sdr4k", 2160, "H.264"), f("hdr4k", 2160, "HEVC", "10-bit", "HDR10"), f("dvHdr4k", 2160, "Dolby Vision", "HDR10", "HEVC"),
        )
        fun order(caps: com.ziptv.sources.DeviceCaps) = Sources.ranked(links, caps.screen4k, "en", caps = caps).map { it.source }
        // 4K HDR10 box without AV1 or Dolby Vision: HDR first; AV1 and DV-only (green/purple) drop below plain 1080p.
        val box = com.ziptv.sources.DeviceCaps(screen4k = true, hdr10 = true, hevc10 = true, av1 = false)
        assertEquals(setOf("dvOnly4k", "av1Hdr4k"), order(box).takeLast(2).toSet())
        assertTrue(order(box).indexOf("sdr1080") < order(box).indexOf("av1Hdr4k"))
        assertTrue(order(box).first() in setOf("hdr4k", "dvHdr4k"))
        // Dolby Vision TV: DV first.
        assertTrue(order(box.copy(dolbyVision = true)).first() in setOf("dvOnly4k", "dvHdr4k"))
        // 4K SDR screen: the SDR copy beats the tone-mapped HDR one.
        assertEquals("sdr4k", order(com.ziptv.sources.DeviceCaps(screen4k = true)).first())
        // No 10-bit HEVC decoder: every HDR/DV copy is out, the 8-bit ones lead.
        assertEquals("sdr4k", order(box.copy(hevc10 = false)).first())
    }
}
