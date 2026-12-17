package com.ziptv.app

import kotlin.test.Test
import kotlin.test.assertEquals

/** Subtitles menu: the viewer's language first, the copy matching the release playing on top, then one per other language. */
class OnlineSubsTest {
    private fun s(lang: String, release: String) = OnlineSub(lang, OnlineSubs.languageName(lang), "https://x/$lang/$release", release)

    @Test fun ownLanguageMatchingReleaseFirstThenOnePerLanguage() {
        val subs = listOf(
            s("spa", "Show.S01E01.WEB"), s("eng", "Show.S01E01.DVDRip.XviD-ORPHEUS"), s("eng", "Show.S01E01.1080p.WEB-DL-NTb"),
            s("fre", "Show.S01E01.WEB"), s("spa", "Show.S01E01.BluRay"),
        )
        val r = OnlineSubs.ranked(subs, lang = "en", release = "Show.S01E01.1080p.WEB-DL-NTb")
        assertEquals(listOf("eng" to "Show.S01E01.1080p.WEB-DL-NTb", "eng" to "Show.S01E01.DVDRip.XviD-ORPHEUS", "fre" to "Show.S01E01.WEB", "spa" to "Show.S01E01.WEB"),
            r.map { it.lang to it.release })
    }

    /** The file the player gets: a file:/// URI holding the subtitle; an error page instead of one is refused. */
    @Test fun downloadSavesSubtitleAndRefusesNonSubtitles() {
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nHello\n"
        val src = java.io.File.createTempFile("src", ".srt").apply { writeText(srt); deleteOnExit() }
        val uri = OnlineSubs.download(src.toURI().toString())
        kotlin.test.assertTrue(uri.startsWith("file:///"), uri)
        assertEquals(srt, java.io.File(java.net.URI(uri)).readText())
        val html = java.io.File.createTempFile("src", ".html").apply { writeText("<html>Too many requests</html>"); deleteOnExit() }
        kotlin.test.assertFailsWith<IllegalArgumentException> { OnlineSubs.download(html.toURI().toString()) }
    }

    @Test fun languageNames() {
        assertEquals("English", OnlineSubs.languageName("eng"))
        assertEquals("Portuguese (Brazil)", OnlineSubs.languageName("pob"))
    }
}
