package com.ziptv.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Untagged dual-audio files: English is picked by the track's name when VLC's audio-language can't. */
class AudioTrackTest {
    private fun t(vararg names: String) = names.mapIndexed { i, n -> Track(i + 1, n) }

    @Test fun switchesToTheEnglishTrack() {
        assertEquals(2, preferredAudioTrack(t("Track 1 - [Hindi]", "Track 2 - [English]"), current = 1, lang = "en"))
        assertEquals(2, preferredAudioTrack(t("Hindi 5.1", "ENG AAC Stereo"), current = 1, lang = "en"))
        assertEquals(3, preferredAudioTrack(t("Russian", "Hindi", "en"), current = 1, lang = "en"))
    }

    @Test fun keepsTheTrackWhenItIsAlreadyRightOrNothingSays() {
        assertNull(preferredAudioTrack(t("Track 1 - [English]", "Track 2 - [Hindi]"), current = 1, lang = "en"))
        assertNull(preferredAudioTrack(t("Track 1", "Track 2"), current = 1, lang = "en"))
        assertNull(preferredAudioTrack(t("Track 1 - [Hindi]"), current = 1, lang = "en"))
        // "Hindi" never matches inside another word ("behind", "spoken")
        assertNull(preferredAudioTrack(t("Director commentary - spoken", "Behind the scenes"), current = 1, lang = "en"))
    }

    @Test fun otherPreferredLanguages() {
        assertEquals(1, preferredAudioTrack(t("Track 1 - [French]", "Track 2 - [English]"), current = 2, lang = "fr"))
        assertEquals(2, preferredAudioTrack(t("English", "Spanish 5.1"), current = 1, lang = "es"))
    }
}
