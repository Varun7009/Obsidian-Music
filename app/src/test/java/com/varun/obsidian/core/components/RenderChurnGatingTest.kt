package com.varun.obsidian.core.components

import com.varun.obsidian.core.music.lyrics.shouldRunPlaybackFramePump
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderChurnGatingTest {
    @Test
    fun thermalLoadOnlyReducesDecorativeRendering() {
        assertEquals(33L, meshFrameIntervalMs(android.os.PowerManager.THERMAL_STATUS_NONE))
        assertEquals(66L, meshFrameIntervalMs(android.os.PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals(100L, meshFrameIntervalMs(android.os.PowerManager.THERMAL_STATUS_SEVERE))
        assertEquals(100L, meshFrameIntervalMs(android.os.PowerManager.THERMAL_STATUS_CRITICAL))
    }


    @Test
    fun shouldAnimateMeshBackground_stopsWhenPausedAndNotMorphing() {
        assertFalse(
            shouldAnimateMeshBackground(
                isLiveBackgroundEnabled = true,
                isPlaying = false,
                isReducedMotion = false,
                isPlayerVisible = true,
                isMorphingOrDragging = false,
                isOccludedByOpaqueCanvas = false
            )
        )
    }

    @Test
    fun shouldAnimateMeshBackground_stopsWhenDockedReducedMotionDisabledOrOccluded() {
        assertFalse(
            shouldAnimateMeshBackground(
                isLiveBackgroundEnabled = true,
                isPlaying = true,
                isReducedMotion = false,
                isPlayerVisible = false
            )
        )
        assertFalse(
            shouldAnimateMeshBackground(
                isLiveBackgroundEnabled = true,
                isPlaying = true,
                isReducedMotion = true,
                isPlayerVisible = true
            )
        )
        assertFalse(
            shouldAnimateMeshBackground(
                isLiveBackgroundEnabled = false,
                isPlaying = true,
                isReducedMotion = false,
                isPlayerVisible = true
            )
        )
        assertFalse(
            shouldAnimateMeshBackground(
                isLiveBackgroundEnabled = true,
                isPlaying = true,
                isReducedMotion = false,
                isPlayerVisible = true,
                isOccludedByOpaqueCanvas = true
            )
        )
    }

    @Test
    fun shouldAnimateMeshBackground_runsWhenVisiblePlayingOrActivelyMorphing() {
        assertTrue(
            shouldAnimateMeshBackground(
                isLiveBackgroundEnabled = true,
                isPlaying = true,
                isReducedMotion = false,
                isPlayerVisible = true,
                isMorphingOrDragging = false,
                isOccludedByOpaqueCanvas = false
            )
        )
        assertTrue(
            shouldAnimateMeshBackground(
                isLiveBackgroundEnabled = true,
                isPlaying = false,
                isReducedMotion = false,
                isPlayerVisible = true,
                isMorphingOrDragging = true,
                isOccludedByOpaqueCanvas = false
            )
        )
    }

    @Test
    fun shouldAnimateSquigglySlider_stopsWhenPausedBufferingReducedMotionOrDocked() {
        assertTrue(
            shouldAnimateSquigglySlider(
                isPlaying = true,
                isBuffering = false,
                isReducedMotion = false,
                isPlayerVisible = true
            )
        )
        assertFalse(
            shouldAnimateSquigglySlider(
                isPlaying = false,
                isBuffering = false,
                isReducedMotion = false,
                isPlayerVisible = true
            )
        )
        assertFalse(
            shouldAnimateSquigglySlider(
                isPlaying = true,
                isBuffering = true,
                isReducedMotion = false,
                isPlayerVisible = true
            )
        )
        assertFalse(
            shouldAnimateSquigglySlider(
                isPlaying = true,
                isBuffering = false,
                isReducedMotion = true,
                isPlayerVisible = true
            )
        )
        assertFalse(
            shouldAnimateSquigglySlider(
                isPlaying = true,
                isBuffering = false,
                isReducedMotion = false,
                isPlayerVisible = false
            )
        )
    }

    @Test
    fun shouldRunPlaybackFramePump_matchesPlayingState() {
        assertFalse(shouldRunPlaybackFramePump(isPlaying = false))
        assertTrue(shouldRunPlaybackFramePump(isPlaying = true))
    }

    @Test
    fun quantizeMiniPlayerRingStep_coalescesSubStepTicksAndClampsBounds() {
        // 3m20s track (200_000ms): each 1/240 step (~1.5 deg) spans ~833ms.
        // Adjacent 100ms updates at 1000ms and 1400ms must collapse to the same step (step = 1).
        val stepA = quantizeMiniPlayerRingStep(positionMs = 1_000L, durationMs = 200_000L)
        val stepB = quantizeMiniPlayerRingStep(positionMs = 1_400L, durationMs = 200_000L)
        assertEquals(stepA, stepB)
        assertEquals(1, stepA)

        // Crossing a step boundary advances smoothly.
        val stepC = quantizeMiniPlayerRingStep(positionMs = 2_000L, durationMs = 200_000L)
        assertEquals(2, stepC)

        // Zero/negative/overflow edge cases.
        assertEquals(0, quantizeMiniPlayerRingStep(positionMs = 5_000L, durationMs = 0L))
        assertEquals(0, quantizeMiniPlayerRingStep(positionMs = -100L, durationMs = 200_000L))
        assertEquals(MINI_PLAYER_RING_STEPS, quantizeMiniPlayerRingStep(positionMs = 250_000L, durationMs = 200_000L))
    }
}
