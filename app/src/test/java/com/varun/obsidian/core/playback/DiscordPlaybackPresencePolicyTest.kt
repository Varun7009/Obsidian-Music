package com.varun.obsidian.core.playback

import androidx.media3.common.Player
import org.junit.Assert.*
import org.junit.Test

class DiscordPlaybackPresencePolicyTest {
    @Test fun onlyTransientBufferingForSamePreviouslyPlayingTrackMayHoldPresence() {
        assertTrue(shouldHoldDiscordPresenceDuringBuffering("song", true, "song", false,
            true, Player.STATE_BUFFERING, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
    }

    @Test fun explicitPauseAndRealAudioFocusSuppressionMustNotHoldPresence() {
        assertFalse(shouldHoldDiscordPresenceDuringBuffering("song", true, "song", false,
            false, Player.STATE_BUFFERING, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
        assertFalse(shouldHoldDiscordPresenceDuringBuffering("song", true, "song", false,
            true, Player.STATE_BUFFERING, Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS))
    }

    @Test fun trackChangesNoExistingPlayingTrackAndStopCannotKeepStalePresence() {
        assertFalse(shouldHoldDiscordPresenceDuringBuffering("old", true, "new", false,
            true, Player.STATE_BUFFERING, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
        assertFalse(shouldHoldDiscordPresenceDuringBuffering("song", false, "song", false,
            true, Player.STATE_BUFFERING, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
        assertFalse(shouldHoldDiscordPresenceDuringBuffering("song", true, "song", false,
            true, Player.STATE_ENDED, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
    }
}