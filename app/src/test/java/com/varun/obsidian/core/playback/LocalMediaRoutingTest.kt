package com.varun.obsidian.core.playback

import com.varun.obsidian.core.data.repository.AudioStreamRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMediaRoutingTest {

    @Test
    fun isLocalMediaId_recognizesContentFileAndAbsolutePaths() {
        assertTrue(AudioStreamRepository.isLocalMediaId("content://media/external/audio/media/1000013122"))
        assertTrue(AudioStreamRepository.isLocalMediaId("CONTENT://com.android.externalstorage.documents/tree/primary%3AMusic/document/1"))
        assertTrue(AudioStreamRepository.isLocalMediaId("file:///storage/emulated/0/Music/track.flac"))
        assertTrue(AudioStreamRepository.isLocalMediaId("/storage/emulated/0/Music/track.mp3"))
        assertFalse(AudioStreamRepository.isLocalMediaId("dQw4w9WgXcQ"))
        assertFalse(AudioStreamRepository.isLocalMediaId(""))
        assertFalse(AudioStreamRepository.isLocalMediaId(null))
    }

    @Test
    fun isNonYouTubeMediaId_rejectsLocalUrisAndStrippedTokens() {
        assertTrue(AudioStreamRepository.isNonYouTubeMediaId("content://media/external/audio/media/7882"))
        assertTrue(AudioStreamRepository.isNonYouTubeMediaId("content"))
        assertTrue(AudioStreamRepository.isNonYouTubeMediaId("CONTENT"))
        assertTrue(AudioStreamRepository.isNonYouTubeMediaId("file"))
        assertTrue(AudioStreamRepository.isNonYouTubeMediaId("file:///storage/song.flac"))
        assertTrue(AudioStreamRepository.isNonYouTubeMediaId("https://example.com/stream.flac"))
        assertTrue(AudioStreamRepository.isNonYouTubeMediaId("   "))
        assertFalse(AudioStreamRepository.isNonYouTubeMediaId("dQw4w9WgXcQ"))
        assertFalse(AudioStreamRepository.isNonYouTubeMediaId("kr0fr6RCLDo"))
    }

    @Test
    fun unwrapLocalUriStringFromYouTubeScheme_stripsObsidianMetadataQueries() {
        assertEquals(
            "content://media/external/audio/media/1000013122",
            AudioStreamRepository.unwrapLocalUriStringFromYouTubeScheme(
                "youtube://content://media/external/audio/media/1000013122?n=Song&a=Artist&q=reload-123"
            )
        )
        assertEquals(
            "content://com.android.externalstorage.documents/document/primary%3Asong.flac",
            AudioStreamRepository.unwrapLocalUriStringFromYouTubeScheme(
                "youtube://content://com.android.externalstorage.documents/document/primary%3Asong.flac?manifest_reopen=1"
            )
        )
        assertEquals(
            "file:///storage/emulated/0/Music/song.flac",
            AudioStreamRepository.unwrapLocalUriStringFromYouTubeScheme(
                "youtube://file:///storage/emulated/0/Music/song.flac?direct=1"
            )
        )
        assertNull(
            AudioStreamRepository.unwrapLocalUriStringFromYouTubeScheme("youtube://dQw4w9WgXcQ?n=Never")
        )
    }

    @Test
    fun playbackFallback_neverTreatsLocalOrContentUrisAsAlternativeStreams() {
        assertTrue(
            PlaybackFallback.shouldSkipFallback(
                mediaId = "content://media/external/audio/media/7882",
                uriString = "content://media/external/audio/media/7882"
            )
        )
        assertTrue(
            PlaybackFallback.shouldSkipFallback(
                mediaId = "track_local",
                uriString = "file:///storage/emulated/0/Download/track.flac"
            )
        )
        assertFalse(
            PlaybackFallback.isAlternative(
                uri = "content://media/external/audio/media/7882.flac",
                mediaId = "content://media/external/audio/media/7882"
            )
        )
        assertFalse(
            PlaybackFallback.shouldSkipFallback(
                mediaId = "kr0fr6RCLDo",
                uriString = "https://cdn.example.com/audio.flac?q=hifi"
            )
        )
        assertTrue(
            PlaybackFallback.isAlternative(
                uri = "https://cdn.example.com/audio.flac?q=hifi",
                mediaId = "kr0fr6RCLDo"
            )
        )
    }

    @Test
    fun mediaStoreNumericIdsAndEncodedPercent3ASafUrisNeverLeakToYouTube() {
        // Pure numeric MediaStore IDs
        listOf("1000146357", "1000146360", "1000146367", "1000009685", "10000000000").forEach { id ->
            assertTrue("MediaStore ID $id must be rejected as non-YouTube", AudioStreamRepository.isNonYouTubeMediaId(id))
            assertFalse("MediaStore ID $id must fail YouTube video ID check", AudioStreamRepository.isValidYouTubeVideoId(id))
        }

        // URL-encoded %3A SAF path remains completely intact instead of splitting at primary%3A
        val encodedSaf = "youtube://content://com.android.externalstorage.documents/tree/primary%3AMusic%2FAudio%20Media%20Converter/document/primary%3AMusic%2FAudio%20Media%20Converter%2FWay%20Too%20Many.mp3?n=Way%20Too%20Many"
        assertEquals(
            "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FAudio%20Media%20Converter/document/primary%3AMusic%2FAudio%20Media%20Converter%2FWay%20Too%20Many.mp3",
            AudioStreamRepository.unwrapLocalUriStringFromYouTubeScheme(encodedSaf)
        )
        assertTrue(AudioStreamRepository.isNonYouTubeMediaId("content://com.android.externalstorage.documents/tree/primary%3AMusic"))
        assertTrue(AudioStreamRepository.isNonYouTubeMediaId("primary%3AMusic"))
    }
}
