package com.varun.obsidian.core.playback

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HotSwapWatchdogTest {
    @Test
    fun requiresReadyPlayingAndAdvancingClock() {
        assertFalse(
            CrossfadeEngine.isHotSwapHealthyAfterHandoff(
                playbackState = Player.STATE_READY,
                isPlaying = true,
                posDeltaMs = 0L,
            ),
        )
        assertFalse(
            CrossfadeEngine.isHotSwapHealthyAfterHandoff(
                playbackState = Player.STATE_READY,
                isPlaying = true,
                posDeltaMs = 120L,
            ),
        )
        assertFalse(
            CrossfadeEngine.isHotSwapHealthyAfterHandoff(
                playbackState = Player.STATE_BUFFERING,
                isPlaying = true,
                posDeltaMs = 300L,
            ),
        )
        assertFalse(
            CrossfadeEngine.isHotSwapHealthyAfterHandoff(
                playbackState = Player.STATE_READY,
                isPlaying = false,
                posDeltaMs = 300L,
            ),
        )
        assertTrue(
            CrossfadeEngine.isHotSwapHealthyAfterHandoff(
                playbackState = Player.STATE_READY,
                isPlaying = true,
                posDeltaMs = 150L,
            ),
        )
    }
}
