package com.ziptv.app

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackTimeoutTest {
    @Test fun sourceSwitchWaitsForPlaybackAfterTheResumeSeek() {
        val switch = SwitchProgress(60_000)
        assertFalse(switch.advanced(true, 0))
        assertFalse(switch.advanced(true, 60_000))
        assertFalse(switch.advanced(true, 60_000))
        assertFalse(switch.advanced(false, 60_100))
        assertFalse(switch.advanced(true, 60_100))
        assertTrue(switch.advanced(true, 60_350))
    }

    @Test fun bufferingEventsCannotMaskAFrozenMovieClock() {
        val timeout = PlaybackTimeout(true, 0)
        assertFalse(timeout.expired(PlayerState.Playing, 4500, 500, 12000))
        assertFalse(timeout.expired(PlayerState.Buffering(95), 4500, 11000, 12000))
        assertFalse(timeout.expired(PlayerState.Playing, 4500, 22000, 12000))
        assertFalse(timeout.expired(PlayerState.Buffering(95), 4500, 22500, 12000)) // no new high: not progress
        assertTrue(timeout.expired(PlayerState.Playing, 4500, 23500, 12000))
    }

    /** A slow link that keeps loading is left alone (up to a minute); one that stops loading isn't. */
    @Test fun aFillingBufferIsNotADeadLink() {
        val slow = PlaybackTimeout(true, 0)
        for (i in 1..5) assertFalse(slow.expired(PlayerState.Buffering(i * 15), 0, i * 11_000L, 20_000))
        assertTrue(slow.expired(PlayerState.Buffering(75), 0, 76_000, 20_000))
    }

    @Test fun aSeekIsNotAStall() {
        val timeout = PlaybackTimeout(true, 0)
        assertFalse(timeout.expired(PlayerState.Playing, 60_000, 500, 12_000))
        assertFalse(timeout.expired(PlayerState.Buffering(0), 900_000, 1_000, 12_000)) // seek forward
        assertTrue(timeout.afterSeek(1_000))
        assertFalse(timeout.expired(PlayerState.Buffering(0), 900_000, 18_000, 12_000)) // 17 s refill: still the seek's
        assertTrue(timeout.expired(PlayerState.Buffering(0), 900_000, 21_500, 12_000))
        assertFalse(timeout.afterSeek(21_500))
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
