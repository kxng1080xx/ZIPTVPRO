package com.ziptv.sources

import kotlin.test.Test
import kotlin.test.assertEquals

class SourceFormatTest {
    @Test fun hdrAvailabilityUsesDynamicRangeTags() {
        for (tag in listOf("HDR", "HDR10", "HDR10+", "HDR10 Plus", "DoVi", "dvav.09.06", "dav1.05.06", "HLG", "VIDEO-RANGE=PQ")) {
            assertEquals(true, SourceFormat.hasHdr(SourceFormat.parse(tag)), tag)
        }
        assertEquals(false, SourceFormat.hasHdr(SourceFormat.parse("2160p HEVC SDR DD+")))
        assertEquals(false, SourceFormat.hasHdr(emptyList()))
    }

    @Test fun releaseNameKeepsSpecificFormats() {
        assertEquals(listOf("HEVC", "HDR10+", "DD+", "Atmos", "5.1"),
            SourceFormat.parse("Movie.2160p.x265.HDR10+.DDP5.1.Atmos.mkv"))
    }

    @Test fun hlsUsesDeclaredCodecsAndRange() {
        assertEquals(listOf("HEVC", "HDR", "DD+"),
            SourceFormat.parse("hvc1.2.4.L153.B0,ec-3 VIDEO-RANGE=PQ"))
        assertEquals(listOf("DD+"), SourceFormat.parse("E-AC-3"))
    }

    @Test fun resolutionAndContainerAloneImplyNoFormat() {
        assertEquals(emptyList(), SourceFormat.parse("2160p · HLS"))
    }

    @Test fun parsesAllVideoAndAudioCodecs() {
        assertEquals(listOf("H.264", "DD", "5.1"), SourceFormat.parse("Show.S01E01.1080p.WEB-DL.AC35.1.x264"))
        assertEquals(listOf("AV1", "10-bit", "Opus"), SourceFormat.parse("Movie.2160p.AV1.10bit.Opus"))
        assertEquals(listOf("VP9"), SourceFormat.parse("vp09.00.50.08"))
        assertEquals(listOf("VP8"), SourceFormat.parse("vp08.00.41.08"))
        assertEquals(listOf("VVC"), SourceFormat.parse("Movie.2160p.H.266.vvc1"))
        assertEquals(listOf("MPEG-2", "DD"), SourceFormat.parse("Broadcast.1080i.MPEG-2.Dolby.Digital"))
        assertEquals(listOf("VC-1", "TrueHD", "7.1"), SourceFormat.parse("Film.1080p.BluRay.VC-1.TrueHD7.1"))
        assertEquals(listOf("MPEG-4 Part 2"), SourceFormat.parse("Classic.DVDRip.XviD.avi"))
        assertEquals(listOf("DTS-HD MA", "DTS:X"), SourceFormat.parse("Remux.DTS-HD.MA.DTS:X"))
        assertEquals(listOf("HEVC", "AC-4"), SourceFormat.parse("hvc1.2.4.L150,ac-4"))
    }

    @Test fun detailBadgesCombinesResolutionVideoHdrAndDolbyLabels() {
        val sources = listOf(
            SourceLink("https://a.test/1.m3u8", emptyMap(), 1080, "Movy", formats = listOf("H.264", "DD", "5.1")),
            SourceLink("https://b.test/2.mkv", emptyMap(), 2160, "HDHub", formats = listOf("HEVC", "Dolby Vision", "DD+", "Atmos", "7.1")),
        )
        assertEquals(
            listOf("4K", "HEVC", "H.264", "Dolby Vision", "HDR", "Dolby Digital Plus", "Dolby Digital", "Dolby Atmos", "5.1", "7.1"),
            SourceFormat.detailBadges(listOf("Dune (2021)"), sources),
        )
        assertEquals(
            listOf("1080p", "HEVC", "Dolby Digital"),
            SourceFormat.detailBadges(listOf("Show S01E01 FHD HEVC AC3"), emptyList()),
        )
    }
}
