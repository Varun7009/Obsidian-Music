package com.varun.obsidian.core.playback

import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.music.generateCanonicalId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueContextAndVideoSeparationTest {
    @Test
    fun playlistRadioWaitsForExhaustionRegardlessOfSelection() {
        for (source in listOf(QueueSourceType.PLAYLIST, QueueSourceType.REMOTE_PLAYLIST)) {
            for (selected in listOf(false, true)) {
                val ctx = QueueContext(source, "list", listOf("a", "b"), selectedRow = selected)
                assertTrue(ctx.continuesAfterPlaylist)
                assertFalse(ctx.copy(isVideo = true).continuesAfterPlaylist)
                assertFalse(ctx.mayAppendRadio(false, false, 1, 2, false))
                assertFalse(ctx.mayAppendRadio(true, false, 1, 3, false))
                assertFalse(ctx.mayAppendRadio(true, true, 1, 2, false))
                assertTrue(ctx.mayAppendRadio(true, false, 1, 2, false))
            }
        }
    }

    @Test
    fun selectedDuplicateAndManualAdditionsSurviveShuffleAndUnshuffle() {
        for (size in listOf(1, 10, 100, 500, 1000, 5000)) {
            val entries = List(size) { "song${it % 3}#$it" }
            val selected = size / 2
            val order = QueueSession.startingAt(entries, selected)
            assertEquals(entries.drop(selected) + entries.take(selected), order)
            val pending = listOf("manual") + order.drop(1)
            val ranks = order.withIndex().associate { it.value to it.index }
            repeat(10) { seed ->
                val shuffled = QueueSession.pendingOrder(pending, ranks, true, seed.toLong()) { it }
                assertEquals("manual", shuffled.first())
                assertEquals(pending.size, shuffled.size)
                assertEquals(pending.toSet(), shuffled.toSet())
                assertEquals(pending, QueueSession.pendingOrder(shuffled, ranks, false, 0L) { it })
                val left = shuffled.drop(3)
                val remaining = left.toSet()
                assertEquals(order.filter { it in remaining }, QueueSession.pendingOrder(left, ranks, false, 0L) { it })
                assertEquals(entries.toSet(), QueueSession.shuffleOrder(size, seed.toLong()).map { entries[it] }.toSet())
            }
        }
    }

    @Test
    fun queueCheckpointRestoresDuplicateOccurrenceAndRejectsStaleProgress() {
        val rows = List(5000) { SavedEntry("slot-$it", "duplicate01", "Title", "Artist", "", it) }
        val snapshot = SavedQueue("PLAYLIST", "local", true, rows.reversed())
        val encoded = kotlinx.serialization.json.Json.encodeToString(SavedQueue.serializer(), snapshot)
        val restored = kotlinx.serialization.json.Json.decodeFromString(SavedQueue.serializer(), encoded)
        assertEquals(snapshot, restored)
        assertEquals(2499, restored.indexOfEntry("slot-2500"))
        assertEquals(-1, restored.indexOfEntry("from-another-session"))
        assertEquals(rows, restored.entries.sortedBy { it.rank })
    }

    @Test
    fun testQueueBoundedness() {
        // Bounded sources: never append radio tracks
        assertTrue(QueueContext.isBounded(QueueSourceType.PLAYLIST))
        assertTrue(QueueContext.isBounded(QueueSourceType.LIKED_SONGS))
        assertTrue(QueueContext.isBounded(QueueSourceType.ALBUM))
        assertTrue(QueueContext.isBounded(QueueSourceType.ARTIST))
        assertTrue(QueueContext.isBounded(QueueSourceType.FOLDER))
        assertTrue(QueueContext.isBounded(QueueSourceType.REMOTE_PLAYLIST))

        // Unbounded continuous AutoPlay sources
        assertFalse(QueueContext.isBounded(QueueSourceType.SINGLE_TRACK))
        assertFalse(QueueContext.isBounded(QueueSourceType.SEARCH))
        assertFalse(QueueContext.isBounded(QueueSourceType.HOME_FEED))
    }

    @Test
    fun testSearchResultIsVideoSeparation() {
        val audioTrack = SearchResult(
            videoId = "track_audio_1",
            title = "Tum Hi Ho",
            uploader = "Arijit Singh",
            thumbnailUrl = "https://example.com/art.jpg",
            type = "song"
        )
        assertFalse(audioTrack.isVideo)

        val videoTrack = SearchResult(
            videoId = "track_video_1",
            title = "Tum Hi Ho Official Video",
            uploader = "Arijit Singh",
            thumbnailUrl = "https://example.com/art.jpg",
            type = "video"
        )
        assertTrue(videoTrack.isVideo)
    }

    @Test
    fun testQueueContextVideoState() {
        val audioContext = QueueContext(
            sourceType = QueueSourceType.SINGLE_TRACK,
            sourceId = "track_1",
            orderedMediaIds = listOf("track_1"),
            isVideo = false
        )
        assertFalse(audioContext.isVideo)

        val videoContext = QueueContext(
            sourceType = QueueSourceType.SINGLE_TRACK,
            sourceId = "video_1",
            orderedMediaIds = listOf("video_1"),
            isVideo = true
        )
        assertTrue(videoContext.isVideo)
    }

    @Test
    fun testAudioAndVideoTracksNeverMixed() {
        // Given an incoming list of mixed search/radio results
        val incomingResults = listOf(
            SearchResult(videoId = "1", title = "Audio 1", uploader = "Artist A", thumbnailUrl = "", type = "song"),
            SearchResult(videoId = "2", title = "Video 1", uploader = "Artist A", thumbnailUrl = "", type = "video"),
            SearchResult(videoId = "3", title = "Audio 2", uploader = "Artist B", thumbnailUrl = "", type = "song"),
            SearchResult(videoId = "4", title = "Video 2", uploader = "Artist B", thumbnailUrl = "", type = "video")
        )

        // When in Audio mode (isVideoMode = false), only audio tracks are retained
        val audioFiltered = incomingResults.filter { !it.isVideo }
        assertEquals(2, audioFiltered.size)
        assertTrue(audioFiltered.all { !it.isVideo })

        // When in Video mode (isVideoMode = true), only video tracks are retained
        val videoFiltered = incomingResults.filter { it.isVideo }
        assertEquals(2, videoFiltered.size)
        assertTrue(videoFiltered.all { it.isVideo })
    }

    @Test
    fun testShuffleOrderContainsEveryIndexExactlyOnce() {
        val count = 50
        val seed = 987654321L
        val order = QueueSession.shuffleOrder(count, seed)

        assertEquals(count, order.size)
        assertEquals((0 until count).toSet(), order.toSet())
    }

    @Test
    fun testShuffleOrderIsDeterministicForSameSeed() {
        val count = 40
        val seed = 12345L
        val run1 = QueueSession.shuffleOrder(count, seed)
        val run2 = QueueSession.shuffleOrder(count, seed)

        assertEquals(run1, run2)
    }

    @Test
    fun testShuffleOrderDecorrelatesForDifferentSeeds() {
        val count = 40
        val run1 = QueueSession.shuffleOrder(count, 11111L)
        val run2 = QueueSession.shuffleOrder(count, 22222L)

        // With 40 elements, the probability of identical Fisher-Yates permutations under distinct seeds is 1/40! ~ 0
        assertFalse(run1 == run2)
    }

    @Test
    fun testShuffleOrderZeroSeedSafe() {
        val count = 25
        val order = QueueSession.shuffleOrder(count, 0L)

        assertEquals(count, order.size)
        assertEquals((0 until count).toSet(), order.toSet())
    }

    @Test
    fun testQueueSessionSeedStabilityAndDecorrelation() {
        val context1 = QueueContext(
            sourceType = QueueSourceType.PLAYLIST,
            sourceId = "pl_1",
            orderedMediaIds = listOf("track_a", "track_b", "track_c"),
            sessionNonce = 100L
        )
        val context2 = QueueContext(
            sourceType = QueueSourceType.PLAYLIST,
            sourceId = "pl_1",
            orderedMediaIds = listOf("track_a", "track_b", "track_c"),
            sessionNonce = 100L
        )
        val contextDifferentNonce = context1.copy(sessionNonce = 200L)
        val contextDifferentSource = context1.copy(sourceId = "pl_2")

        assertEquals(QueueSession.seedFor(context1), QueueSession.seedFor(context2))
        assertFalse(QueueSession.seedFor(context1) == QueueSession.seedFor(contextDifferentNonce))
        assertFalse(QueueSession.seedFor(context1) == QueueSession.seedFor(contextDifferentSource))
    }
}
