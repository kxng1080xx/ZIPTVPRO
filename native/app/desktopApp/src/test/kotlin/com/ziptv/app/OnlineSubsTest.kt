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
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        fun serve(path: String, text: String) = server.createContext(path) { x -> x.sendResponseHeaders(200, text.length.toLong()); x.responseBody.use { it.write(text.toByteArray()) } }
        serve("/a.srt", srt); serve("/b", "<html>Too many requests</html>"); server.start()
        val at = "http://127.0.0.1:${server.address.port}"
        val uri = kotlinx.coroutines.runBlocking { OnlineSubs.download("$at/a.srt") }
        kotlin.test.assertTrue(uri.startsWith("file:///"), uri)
        assertEquals(srt, java.io.File(java.net.URI(uri)).readText())
        kotlin.test.assertFailsWith<IllegalArgumentException> { kotlinx.coroutines.runBlocking { OnlineSubs.download("$at/b") } }
        server.stop(0)
    }

    @Test fun languageNames() {
        assertEquals("English", OnlineSubs.languageName("eng"))
        assertEquals("Portuguese (Brazil)", OnlineSubs.languageName("pob"))
    }
}
