package com.ziptv.app

import com.ziptv.core.ContentKind
import com.ziptv.core.WatchProgress
import kotlin.test.Test
import kotlin.test.assertEquals

class ContinueRemovedTest {
    @Test fun removedUntilWatchedAgain() {
        fun p(key: String, series: String?, at: Long) = WatchProgress(key, if (series == null) ContentKind.MOVIE else ContentKind.SERIES, key, "", null, "1", null, series, 1, 100, at)
        val removed = mapOf("movie:1" to 50L, "series:9" to 50L)
        fun left(vararg l: WatchProgress) = notRemoved(l.toList(), removed).map { it.key }
        assertEquals(listOf("movie:2"), left(p("movie:1", null, 50), p("movie:2", null, 10)))
        assertEquals(emptyList(), left(p("episode:7", "9", 40)))                    // any episode of the show, any device
        assertEquals(listOf("episode:8", "movie:1"), left(p("episode:8", "9", 60), p("movie:1", null, 51))) // watched since
    }
}
