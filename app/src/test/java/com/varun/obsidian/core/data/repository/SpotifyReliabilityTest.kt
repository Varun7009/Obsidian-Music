package com.varun.obsidian.core.data.repository

import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.workers.SpotifyImportSummary
import com.varun.obsidian.core.data.canvas.shouldRefreshCanvas
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SpotifyReliabilityTest {
    @Test fun confirmedUnavailableRowsDoNotBlockTheOtherVerifiedUpdates() {
        val partial = SpotifyImportSummary(4, 0, 1, 0, 0, 0, 0, true)
        assertFalse(partial.complete)
        assertTrue(partial.safeToReconcile)
        assertFalse(partial.copy(imported = 0).safeToReconcile)
        assertTrue(partial.copy(imported = 0, unavailable = 0).safeToReconcile)
        assertFalse(partial.copy(unresolved = 1).safeToReconcile)
        assertFalse(partial.copy(failed = 1).safeToReconcile)
        assertFalse(partial.copy(pending = 1).safeToReconcile)
        assertFalse(partial.copy(verifiedEnd = false).safeToReconcile)
    }

    @Test fun missedRowsAreSkippedOnlyForTheCurrentWorker() {
        val rows = com.varun.obsidian.core.workers.SpotifyMatchJournal("this-run")
        rows.read("one ?this-run")
        rows.read("two ?previous-run")
        rows.read("three abc12345678")
        rows.read("four abc")
        assertEquals(setOf("one"), rows.missed)
        assertEquals(mapOf("three" to "abc12345678"), rows.matches)
    }

    @Test fun onlySyncSupportedProviderSources() {
        fun accepts(tag: String?) = com.varun.obsidian.core.data.local.PlaylistEntity(
            name = "Tracks", spotifyPlaylistId = tag).canSyncSource()
        assertTrue(accepts("yt:PL012345678901234"))
        assertTrue(accepts("0123456789012345678901"))
        assertTrue(accepts("spotify:album:0123456789012345678901"))
        assertFalse(accepts("album:MPRE123"))
        assertFalse(accepts("artist:UC123"))
        assertFalse(accepts(null))
    }


    private val track = ScrapedTrack("गीत", "Artist", "Artist, Guest", "Album", 180,
        false, null, "spotify:track:1111111111111111111111", 0, isrc = "USRC17607839", language = "hi")
    private val exact = SearchResult("aaa111bbb22", "गीत", "Artist & Guest", "", durationSeconds = 181,
        albumName = "Album", isrc = "USRC17607839", recordingLanguage = "hi", isExplicit = false)

    @Test fun rejectsContainersWrongMetadataAndAlteredVersionsWhileBreakingValidTies() {
        fun select(vararg candidates: SearchResult) = SpotifyRepository.selectBestYouTubeMatch(track, candidates.toList())
        assertEquals(exact, select(exact, exact))
        val uncertain = exact.copy(isrc = null)
        // Valid tied candidates pick deterministically instead of discarding the track
        assertEquals("aaa111bbb22", select(uncertain, uncertain.copy(videoId = "bbb111ccc22"))?.videoId)
        assertEquals(exact, select(uncertain.copy(videoId = "bbb111ccc22"), exact))
        // Clean explicit preference outranks mismatched explicitness when both exist
        assertEquals(exact, select(exact.copy(videoId = "bbb111ccc22", isExplicit = true), exact))
        for (bad in listOf(exact.copy(durationSeconds = 220),
            exact.copy(isrc = "USRC17607830"), exact.copy(recordingLanguage = "en"),
            exact.copy(uploader = "Unrelated Artist"), exact.copy(title = "गति"), exact.copy(type = "artist"),
            exact.copy(type = "album"), exact.copy(type = "playlist"), exact.copy(videoId = "PL123456789123456"))) {
            assertNull(select(bad))
        }
        for (v in listOf("Remix", "Live", "Cover", "Acoustic", "Instrumental", "Slowed", "Reverb")) {
            val version = track.title + " (" + v + ")"
            assertNull(select(exact.copy(title = version)))
            assertNull(SpotifyRepository.selectBestYouTubeMatch(track.copy(title = version), listOf(exact)))
        }
    }

    @Test fun matchesMultiCreditMovieSongsUnderscoreStylesAndAdaptiveDurations() {
        // Multi-credit Bollywood/movie track where Spotify credits composer + lyricist + singers
        val bollywood = ScrapedTrack(
            title = "Tu Mil Jaaye (From \"KING\")",
            artist = "Sachin-Jigar",
            allArtists = "Sachin-Jigar, Ed Sheeran, Arijit Singh, Kumaar, Madhubanti Bagchi",
            album = "Tu Mil Jaaye (From \"KING\")",
            durationSec = 315,
            isExplicit = false,
            coverArtUrl = null,
            spotifyUri = "spotify:track:2222222222222222222222",
            orderIndex = 0,
        )
        val ytSong = SearchResult(
            videoId = "vid12345678",
            title = "Tu_Mil_Jaaye_(Official_Audio)",
            uploader = "Arijit Singh",
            thumbnailUrl = "",
            durationSeconds = 320, // 5s drift + underscore style + single performer + different album
            albumName = "KING (Original Motion Picture Soundtrack)",
            type = "song",
        )
        assertEquals(ytSong, SpotifyRepository.selectBestYouTubeMatch(bollywood, listOf(ytSong)))

        // Label upload with "Artist - Title" format and underscore naming
        val labelUpload = SearchResult(
            videoId = "vid87654321",
            title = "Sachin-Jigar_-_Tu_Mil_Jaaye | KING",
            uploader = "Sony Music India",
            thumbnailUrl = "",
            durationSeconds = 322,
            type = "video",
        )
        assertEquals(labelUpload, SpotifyRepository.selectBestYouTubeMatch(bollywood, listOf(labelUpload)))
        // Official song must outrank video when both match
        assertEquals(ytSong, SpotifyRepository.selectBestYouTubeMatch(bollywood, listOf(labelUpload, ytSong)))
    }

    @Test fun rejectsMalformedSpotifyLinks() {
        assertNull(SpotifyScraper.parseTarget("https://invalidopen.spotify.com/playlist/1111111111111111111111"))
        assertNull(SpotifyScraper.parseTarget("spotify:playlist:1111111111111111111111oops"))
        assertNull(SpotifyScraper.parseTarget("https://open.spotify.com/album/1111111111111111111111/track/abc"))
    }

    @Test fun pagesCountRawRowsIncludingDuplicatesAndUnavailable() = runBlocking {
        val row = JSONObject("""{"itemV2":{"data":{"__typename":"Track","uri":"spotify:track:1111111111111111111111","name":"Song","artists":{"items":[{"profile":{"name":"A"}}]}}}}""")
        val offsets = mutableListOf<Int>()
        val parsed = SpotifyScraper.readPages { offset ->
            offsets += offset
            val items = when (offset) {
                0 -> JSONArray().put(row).put(row)
                2 -> JSONArray().put(JSONObject.NULL)
                3 -> JSONArray().put(row)
                else -> error("Extra request")
            }
            JSONObject().put("totalCount", 4).put("offset", offset).put("items", items)
        }
        assertEquals(listOf(0, 2, 3), offsets)
        assertEquals(listOf(0, 1, 2, 3), parsed.map { it.orderIndex })
        assertEquals(3, parsed.count { !it.unavailable })
        assertTrue(parsed[2].unavailable)
        assertNull(parsed[0].isExplicit)
    }

    @Test fun refusesTruncationAndReplayedOffsets() = runBlocking {
        for (bad in listOf("""{"totalCount":10,"items":[]}""", """{"totalCount":2,"offset":0,"items":[null]}""",
            """{"totalCount":-1,"items":[]}""")) {
            assertTrue(runCatching { SpotifyScraper.readPages { JSONObject(bad) } }.isFailure)
        }
        assertEquals(0, SpotifyScraper.readPages { JSONObject("""{"totalCount":0,"items":[]}""") }.size)
    }

    @Test fun cannotDeclareMissingOrUnverifiedRowsSuccessful() {
        val good = SpotifyImportSummary(8, 2, 0, 0, 0, 0, 0, true)
        assertTrue(good.complete)
        assertEquals(10, good.total)
        for (partial in listOf(good.copy(unavailable = 1), good.copy(unresolved = 1),
            good.copy(failed = 1), good.copy(pending = 1), good.copy(staged = 1), good.copy(verifiedEnd = false))) {
            assertFalse(partial.complete)
            assertTrue(partial.message().contains("incomplete"))
        }
    }

    @Test fun refreshOnlyOnceForExpiredCanvasSession() {
        assertTrue(shouldRefreshCanvas(401, 0))
        assertFalse(shouldRefreshCanvas(401, 1))
        for (code in listOf(400, 403, 429, 500)) assertFalse(shouldRefreshCanvas(code, 0))
    }

    @Test fun checkpointsRetainCreditsAndDuplicates() {
        val rows = listOf(track, track.copy(orderIndex = 1, isExplicit = null), track.copy(orderIndex = 2))
        assertEquals(rows, Json.decodeFromString<List<ScrapedTrack>>(Json.encodeToString(rows)))
    }

    @Test fun largerPlaylistsUseActualOffsets() = runBlocking {
        for (size in listOf(1, 10, 100, 500, 1000, 5000)) {
            val result = SpotifyScraper.readPages { offset ->
                val items = JSONArray()
                repeat(minOf(39, size - offset)) { items.put(JSONObject.NULL) }
                JSONObject().put("totalCount", size).put("items", items)
            }
            assertEquals((0 until size).toList(), result.map { it.orderIndex })
            assertTrue(result.all { it.unavailable })
        }
    }

    @Test fun unknownEndOrWrongEntityCannotReplacePlaylist() = runBlocking {
        val target = SpotifyTarget(SpotifyEntityType.PLAYLIST, "1111111111111111111111", "")
        val entity = JSONObject("""{"trackList":[{"title":"Song","subtitle":"Artist","duration":200000}]}""")
        val root = JSONObject().put("props", JSONObject().put("pageProps", JSONObject()
            .put("state", JSONObject().put("data", JSONObject().put("entity", entity)))))
        assertFalse(SpotifyScraper.parseNextData(target, root).verifiedEnd)
        entity.put("totalCount", 1)
        assertTrue(SpotifyScraper.parseNextData(target, root).verifiedEnd)
        entity.put("uri", "spotify:album:1111111111111111111111")
        assertTrue(runCatching { SpotifyScraper.parseNextData(target, root) }.isFailure)
    }

    @Test fun transientNonIoExceptionsAndErroredBatchesNeverPersistMissedTombstone() {
        assertTrue(com.varun.obsidian.core.workers.isTransientMatchException(java.io.IOException("net")))
        assertTrue(com.varun.obsidian.core.workers.isTransientMatchException(org.json.JSONException("truncated html")))
        assertTrue(com.varun.obsidian.core.workers.isTransientMatchException(java.util.concurrent.TimeoutException("timeout")))

        assertFalse(
            com.varun.obsidian.core.workers.shouldPersistMissedTombstone(
                notYetMissed = true,
                queriedNetwork = true,
                batchHadTransientError = true,
            )
        )
        assertTrue(
            com.varun.obsidian.core.workers.shouldPersistMissedTombstone(
                notYetMissed = true,
                queriedNetwork = true,
                batchHadTransientError = false,
            )
        )
    }
}
