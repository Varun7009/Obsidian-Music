package com.varun.obsidian.features.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasMemoryConfigTest {

    @Test
    fun canvasVideoConfig_boundsBuffersAndResolutionBelowOomThresholds() {
        assertTrue(CanvasVideoConfig.MAX_WIDTH_PX <= 1080)
        assertTrue(CanvasVideoConfig.MAX_HEIGHT_PX <= 1440)
        assertTrue(CanvasVideoConfig.MAX_BITRATE_BPS <= 4_500_000)
        assertTrue(CanvasVideoConfig.TARGET_BUFFER_BYTES <= 6 * 1024 * 1024)
        assertTrue(CanvasVideoConfig.MAX_BUFFER_MS <= 5_000)
        assertTrue(CanvasVideoConfig.MAX_CAPTURE_HEIGHT_PX <= 240)
        assertTrue(CanvasVideoConfig.MAX_CAPTURE_WIDTH_PX <= 320)
    }

    @Test
    fun resolveCaptureIntervalMs_defaultsToThrottledIntervalAndClampsFloor() {
        assertEquals(66L, CanvasVideoConfig.resolveCaptureIntervalMs(null))
        assertEquals(120L, CanvasVideoConfig.resolveCaptureIntervalMs(120L))
        assertEquals(33L, CanvasVideoConfig.resolveCaptureIntervalMs(10L))
    }

    @Test
    fun shouldCaptureFrame_gatesHiddenPausedOrLyricsStates() {
        assertTrue(
            CanvasVideoConfig.shouldCaptureFrame(
                rendered = true,
                isPlaying = true,
                isLyricsOpen = false,
                presentationAlpha = 1.0f,
            )
        )
        assertFalse(
            CanvasVideoConfig.shouldCaptureFrame(
                rendered = false,
                isPlaying = true,
                isLyricsOpen = false,
                presentationAlpha = 1.0f,
            )
        )
        assertFalse(
            CanvasVideoConfig.shouldCaptureFrame(
                rendered = true,
                isPlaying = false,
                isLyricsOpen = false,
                presentationAlpha = 1.0f,
            )
        )
        assertFalse(
            CanvasVideoConfig.shouldCaptureFrame(
                rendered = true,
                isPlaying = true,
                isLyricsOpen = true,
                presentationAlpha = 1.0f,
            )
        )
        assertFalse(
            CanvasVideoConfig.shouldCaptureFrame(
                rendered = true,
                isPlaying = true,
                isLyricsOpen = false,
                presentationAlpha = 0.01f,
            )
        )
    }

    @Test
    fun canvasArtworkPlayer_preservesSurfaceOnlyWhileActiveNotDisposed() {
        assertTrue(shouldPreserveSurfaceTextureOnDestroy(isDisposed = false))
        assertFalse(shouldPreserveSurfaceTextureOnDestroy(isDisposed = true))
    }
}
