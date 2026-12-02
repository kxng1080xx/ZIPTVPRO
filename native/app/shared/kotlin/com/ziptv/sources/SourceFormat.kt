package com.ziptv.sources

/** Labels explicitly advertised by release names or an HLS variant. */
internal object SourceFormat {
    private val hdrLabels = setOf("HDR", "HDR10", "HDR10+", "HLG", "Dolby Vision")
    fun hasHdr(formats: List<String>) = formats.any { it in hdrLabels }

    private val labels = listOf(
        "HEVC" to """hevc|[hx][ .-]?265|hvc1|hev1""",
        "H.264" to """avc|[hx][ .-]?264|avc[13]""",
        "AV1" to """av1|av01""",
        "VP9" to """vp9|vp09""",
        "VP8" to """vp8|vp08""",
        "VVC" to """vvc|[hx][ .-]?266|vvc1|vvi1""",
        "MPEG-2" to """mpeg[ .-]?2(?:video)?|mp2v""",
        "VC-1" to """vc[ .-]?1|wvc1""",
        "MPEG-4 Part 2" to """xvid|divx|mp4v""",
        "10-bit" to """10[ -]?bit|hi10p?""",
        "Dolby Vision" to """dolby[ .-]?vision|dovi|dv|dvhe|dvh1|dvav|dva1|dav1""",
        "HDR10+" to """hdr10[ .-]?plus|hdr10\+""",
        "HDR10" to """hdr10(?!\s*\+|[ .-]?plus)""",
        "HDR" to """hdr|video-range=pq""",
        "HLG" to """hlg""",
        "SDR" to """sdr""",
        "DD+" to """dd\+|ddp|e[ .-]?ac[ .-]?3|ec-3|dolby[ .-]?digital[ .-]?plus""",
        "DD" to """dd(?!\+)|(?<!e[ .-])ac[ .-]?3|dolby[ .-]?digital(?![ .-]?plus)""",
        "TrueHD" to """true[ .-]?hd|mlpa""",
        "Atmos" to """atmos""",
        "AC-4" to """ac[ .-]?4""",
        "DTS-HD MA" to """dts[ .-]?hd[ .-]?ma|dtsl""",
        "DTS-HD" to """dts[ .-]?hd(?![ .-]?ma)|dtsh""",
        "DTS:X" to """dts[: .-]?x""",
        "DTS" to """dts(?![ .-]?hd|[: .-]?x)|dtsc""",
        "LPCM" to """lpcm|pcm""",
        "FLAC" to """flac""",
        "ALAC" to """alac""",
        "AAC" to """aac|mp4a\.40""",
        "Opus" to """opus""",
        "5.1" to """5\.1""",
        "7.1" to """7\.1""",
    ).map { (label, pattern) ->
        label to Regex("""(?<![a-z0-9])(?:$pattern)(?![a-z0-9])""", RegexOption.IGNORE_CASE)
    }

    fun parse(text: String): List<String> {
        val normalized = text.replace(Regex("""(?i)(ddp|dd\+|dd|e?[ .-]?ac[ .-]?3|aac|truehd|dts|flac|opus)(?=[257]\.[01])"""), "$1 ")
        return labels.filter { (_, regex) -> regex.containsMatchIn(normalized) }.map { it.first }
    }

    /** Union across releases, in display order regardless of which provider answered first. */
    fun detailLabels(formats: Collection<String>): List<String> {
        val available = formats.toMutableSet()
        if (available.any { it in hdrLabels }) available.add("HDR")
        return labels.map { it.first }.filter { it in available }.map {
            when (it) {
                "DD" -> "Dolby Digital"
                "DD+" -> "Dolby Digital Plus"
                "Atmos" -> "Dolby Atmos"
                "TrueHD" -> "Dolby TrueHD"
                "AC-4" -> "Dolby AC-4"
                else -> it
            }
        }
    }

    fun nameHeight(name: String): Int = when {
        Regex("""\b(4K|UHD|2160P?)\b""", RegexOption.IGNORE_CASE).containsMatchIn(name) -> 2160
        Regex("""\b(QHD|1440P)\b""", RegexOption.IGNORE_CASE).containsMatchIn(name) -> 1440
        Regex("""\b(FHD|1080[PI]?)\b""", RegexOption.IGNORE_CASE).containsMatchIn(name) -> 1080
        Regex("""\b(HD|720P?)\b""", RegexOption.IGNORE_CASE).containsMatchIn(name) -> 720
        Regex("""\b(SD|480P?|576P?|CAM|HDTS)\b""", RegexOption.IGNORE_CASE).containsMatchIn(name) -> 480
        else -> CinemaKit.qualityNum(name)
    }

    /**
     * Richness score for tie-breaking two candidates of the same resolution rung in Rust's `lineup_sources`.
     * HDR counts only on a screen that shows it; on an SDR screen it scores below SDR (tone-mapped, washed out).
     */
    fun score(formats: Collection<String>, caps: DeviceCaps = DeviceCaps()): Int = formats.sumOf {
        when (it) {
            "Dolby Vision" -> if (caps.dolbyVision) 12 else 0
            "HDR10+" -> if (caps.hdr10Plus) 10 else 0
            "HDR10", "HDR" -> if (caps.hdr10 || caps.dolbyVision || caps.hdr10Plus) 8 else if (caps.hdr) 0 else -10
            "HLG" -> if (caps.hlg) 8 else if (caps.hdr) 0 else -10
            "HEVC", "AV1", "VVC" -> 5
            "Atmos", "DTS:X" -> 4
            "TrueHD", "DTS-HD MA" -> 3
            "10-bit", "DD+", "DD", "DTS-HD", "DTS" -> 2
            "7.1", "5.1" -> 1
            else -> 0
        }
    }

    /**
     * Resolution + video/HDR/audio badges of everything available across provider copies and built-in sources: a 4K or
     * HDR copy is worth picking by hand in Sources even where Auto (which fits the device) won't start on it.
     */
    fun detailBadges(names: Collection<String>, sources: Collection<SourceLink>): List<String> {
        val maxHeight = maxOf(
            sources.filter { it.heightAdvertised }.maxOfOrNull { it.height } ?: 0,
            names.maxOfOrNull(::nameHeight) ?: 0,
        )
        val res = when {
            maxHeight >= 2160 -> "4K"
            maxHeight >= 1440 -> "1440p"
            maxHeight >= 1080 -> "1080p"
            maxHeight >= 720 -> "720p"
            maxHeight > 0 -> "${maxHeight}p"
            else -> null
        }
        val formats = buildSet {
            sources.forEach { addAll(it.formats) }
            names.forEach { addAll(parse(it)) }
        }
        return listOfNotNull(res) + detailLabels(formats)
    }
}
