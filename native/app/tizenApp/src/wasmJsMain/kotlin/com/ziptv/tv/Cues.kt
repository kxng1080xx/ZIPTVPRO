package com.ziptv.tv

/** One subtitle line, in milliseconds. */
internal class Cue(val start: Long, val end: Long, val text: String)

private val TIMES = Regex("""(?:(\d+):)?(\d{1,2}):(\d{2})[.,](\d{1,3})\s*-->\s*(?:(\d+):)?(\d{1,2}):(\d{2})[.,](\d{1,3})""")
private val TAGS = Regex("""<[^>]*>|\{\\[^}]*\}""")

/** SRT and WebVTT: a times line, then text up to the next blank line. */
internal fun parseCues(file: String): List<Cue> {
    val out = mutableListOf<Cue>()
    val lines = file.removePrefix("\uFEFF").lines()
    var i = 0
    while (i < lines.size) {
        val m = TIMES.find(lines[i++]) ?: continue
        val g = m.groupValues
        fun ms(at: Int) = ((g[at].toLongOrNull() ?: 0) * 3600 + g[at + 1].toLong() * 60 + g[at + 2].toLong()) * 1000 + g[at + 3].padEnd(3, '0').toLong()
        val text = buildList { while (i < lines.size && lines[i].isNotBlank()) add(lines[i++]) }.joinToString("\n")
            .replace(TAGS, "").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&amp;", "&").trim()
        if (text.isNotEmpty()) out += Cue(ms(1), ms(5), text)
    }
    return out.sortedBy { it.start }
}

/** What to show at [ms]; "" between lines. Overlapping lines stack. */
internal fun cueAt(cues: List<Cue>, ms: Long): String {
    var end = cues.binarySearch { if (it.start <= ms) -1 else 1 }.let { if (it < 0) -it - 1 else it }
    val on = mutableListOf<String>()
    // ponytail: looks back 8 lines, more than ever overlap
    repeat(8) { if (--end < 0) return@repeat; if (cues[end].end > ms) on.add(0, cues[end].text) }
    return on.joinToString("\n")
}
