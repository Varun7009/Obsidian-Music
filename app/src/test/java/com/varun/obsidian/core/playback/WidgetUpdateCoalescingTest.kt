package com.varun.obsidian.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class WidgetUpdateCoalescingTest {

    @Test
    fun widgetRenderKey_ignoresNonWidgetStateMutations() {
        val base = PlaybackState(
            nowPlaying = NowPlayingState(
                mediaId = "track-1",
                title = "Night Drive",
                artist = "Obsidian",
                artworkUri = "https://art.example/1.jpg"
            ),
            isPlaying = true,
            isBuffering = false,
            duration = 180_000L,
            currentCanvasUrl = null
        )

        val afterDurationAndBufferAndCanvas = base.copy(
            isBuffering = true,
            duration = 181_500L,
            currentCanvasUrl = "https://canvas.example/1.mp4",
            nextCanvasUrl = "https://canvas.example/2.mp4",
            shuffleModeEnabled = true,
            playbackSpeed = 1.25f
        )

        assertEquals(base.toWidgetRenderKey(), afterDurationAndBufferAndCanvas.toWidgetRenderKey())
    }

    @Test
    fun widgetRenderKey_changesWhenTrackMetadataArtworkOrPlayingChanges() {
        val base = PlaybackState(
            nowPlaying = NowPlayingState(
                mediaId = "track-1",
                title = "Night Drive",
                artist = "Obsidian",
                artworkUri = "https://art.example/1.jpg"
            ),
            isPlaying = true
        ).toWidgetRenderKey()

        assertNotEquals(
            base,
            PlaybackState(
                nowPlaying = NowPlayingState("track-1", "Night Drive", "Obsidian", "https://art.example/1.jpg"),
                isPlaying = false
            ).toWidgetRenderKey()
        )
        assertNotEquals(
            base,
            PlaybackState(
                nowPlaying = NowPlayingState("track-2", "Night Drive", "Obsidian", "https://art.example/1.jpg"),
                isPlaying = true
            ).toWidgetRenderKey()
        )
        assertNotEquals(
            base,
            PlaybackState(
                nowPlaying = NowPlayingState("track-1", "Night Drive", "Obsidian", "https://art.example/2.jpg"),
                isPlaying = true
            ).toWidgetRenderKey()
        )
    }

    @Test
    fun hasMediaItemMetadataChanged_detectsCrossfadeSwapEvenIfMediaItemTransitionMissed() {
        val itemA = androidx.media3.common.MediaItem.Builder()
            .setMediaId("track-A")
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle("Song A")
                    .setArtist("Artist A")
                    .build()
            )
            .build()
        val itemB = androidx.media3.common.MediaItem.Builder()
            .setMediaId("track-B")
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle("Song B")
                    .setArtist("Artist B")
                    .build()
            )
            .build()
        val itemAUpdatedTitle = androidx.media3.common.MediaItem.Builder()
            .setMediaId("track-A")
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle("Song A (Deluxe)")
                    .setArtist("Artist A")
                    .build()
            )
            .build()

        val npA = NowPlayingState(mediaId = "track-A", title = "Song A", artist = "Artist A", artworkUri = null)

        org.junit.Assert.assertFalse(PlaybackController.hasMediaItemMetadataChanged(npA, itemA, itemA))
        org.junit.Assert.assertTrue(PlaybackController.hasMediaItemMetadataChanged(npA, itemA, itemB))
        org.junit.Assert.assertTrue(PlaybackController.hasMediaItemMetadataChanged(npA, itemA, itemAUpdatedTitle))
        org.junit.Assert.assertFalse(PlaybackController.hasMediaItemMetadataChanged(npA, itemA, null))
    }
}
