package com.varun.obsidian.core.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasToggleThreadSafetyTest {

    @Test
    fun `shouldApplyCanvasResult accepts matching active track only when canvas enabled`() {
        assertTrue(PlaybackController.shouldApplyCanvasResult(showCanvas = true, expectedTrackId = "track_1", activeTrackId = "track_1"))
        assertFalse(PlaybackController.shouldApplyCanvasResult(showCanvas = false, expectedTrackId = "track_1", activeTrackId = "track_1"))
        assertFalse(PlaybackController.shouldApplyCanvasResult(showCanvas = true, expectedTrackId = "track_1", activeTrackId = "track_2"))
        assertFalse(PlaybackController.shouldApplyCanvasResult(showCanvas = true, expectedTrackId = null, activeTrackId = "track_1"))
        assertFalse(PlaybackController.shouldApplyCanvasResult(showCanvas = true, expectedTrackId = "track_1", activeTrackId = ""))
    }
}
