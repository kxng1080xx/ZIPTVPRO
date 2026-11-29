package com.ziptv.app

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackTimeoutTest {
    @Test fun bufferingEventsCannotMaskAFrozenMovieClock() {
        val timeout = PlaybackTimeout(true, 0)
        assertFalse(timeout.expired(PlayerState.Playing, 4500, 500, 12000))
        assertFalse(timeout.expired(PlayerState.Buffering(95), 4500, 11000, 12000))
        assertTrue(timeout.expired(PlayerState.Playing, 4500, 13000, 12000))
    }

    @Test fun pausedMovieAndLiveStreamCanKeepTheSamePosition() {
        val movie = PlaybackTimeout(true, 0)
        assertFalse(movie.expired(PlayerState.Paused, 300, 60000, 12000))
        assertFalse(movie.expired(PlayerState.Playing, 300, 60500, 12000))
        assertFalse(movie.expired(PlayerState.Playing, 400, 71000, 12000))
        assertFalse(movie.expired(PlayerState.Playing, 400, 78000, 12000))
        val live = PlaybackTimeout(false, 0)
        assertFalse(live.expired(PlayerState.Playing, 0, 100, 12000))
        assertFalse(live.expired(PlayerState.Playing, 0, 60000, 12000))
    }
}
