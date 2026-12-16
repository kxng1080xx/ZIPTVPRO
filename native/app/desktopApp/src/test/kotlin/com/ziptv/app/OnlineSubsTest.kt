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

    @Test fun languageNames() {
        assertEquals("English", OnlineSubs.languageName("eng"))
        assertEquals("Portuguese (Brazil)", OnlineSubs.languageName("pob"))
    }
}
