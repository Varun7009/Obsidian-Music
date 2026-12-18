package com.varun.obsidian.core.data.repository

import com.varun.obsidian.core.music.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.varun.obsidian.core.data.local.likeChanges

/**
 * Verifies the YouTube playlist synchronization and deduplication logic
 * across FElibrary_playlists and FEmusic_liked_playlists.
 */
class YouTubePlaylistSyncLogicTest {
    @Test fun onlyOwnedPlaylistCoversCanBeCleanedUp() {
        val dir = java.io.File("app-files").absoluteFile
        val valid = java.io.File(dir, "playlist_covers/cover_123_456.jpg")
        assertEquals(valid.canonicalFile, ownedCover(dir, 123L, valid.path))
        assertEquals(null, ownedCover(dir, 124L, valid.path))
        assertEquals(null, ownedCover(dir, 123L, java.io.File(dir, "cover_123_456.jpg").path))
        assertEquals(null, ownedCover(dir, 123L, "content://media/original"))
        assertEquals(null, ownedCover(dir, 123L, valid.path + "/../../unrelated"))
    }

    @Test fun syncProtectsLocalLikesAndHonorsLocalRemoval() {
        val remote = setOf("keep", "manuallyRemoved", "new")
        val previous = mapOf("keep" to 1L, "manuallyRemoved" to 2L, "gone" to 3L, "reliked" to 4L)
        val current = mapOf("keep" to 1L, "local" to 9L, "gone" to 3L, "reliked" to 8L)
        val (add, remove) = likeChanges(remote, previous, current)
        assertEquals(setOf("new"), add)
        assertEquals(setOf("gone"), remove)
        assertTrue(likeChanges(emptySet(), previous, current).second.isEmpty())
    }

    @Test fun firstRefreshPreservesLegacyLocalAdditionsAndRemoteRowIdentity() {
        fun legacy(id: Long, video: String) = com.varun.obsidian.core.data.local.PlaylistTrackEntity(
            id, 1, video, "track", "artist", "", occurrence = -1)
        val before = listOf(legacy(12, "online"), legacy(19, "manual"))
        val fromSource = listOf(legacy(0, "online"), legacy(0, "online"))
        val rows = com.varun.obsidian.core.data.local.orderedSnapshot(1L, before, fromSource)
        assertEquals(listOf(12L, 0L, 19L), rows.map { it.id })
        assertEquals(listOf(1, 2, 0), rows.map { it.occurrence })
        assertEquals("manual", rows.last().videoId)
        assertEquals(listOf("manual", "online"), com.varun.obsidian.core.data.local
            .orderedSnapshot(1L, before, emptyList()).map { it.videoId }.sorted())
    }


    @Test
    fun removalKeyNormalizesRemoteIdsAndSeparatesAccounts() {
        val removed = YouTubePlaylistRepository.removalKey("account1", "VLPL123")
        assertEquals(removed, YouTubePlaylistRepository.removalKey("account1", "PL123"))
        assertFalse(removed == YouTubePlaylistRepository.removalKey("account2", "PL123"))
        assertFalse(removed == YouTubePlaylistRepository.removalKey("account1", "PL456"))
    }


    @Test
    fun `id sanitization strips VL prefix cleanly`() {
        val rawIds = listOf("VLPL1234567890", "PLabcdef", "VLrdampl999")
        val cleanIds = rawIds.map { it.removePrefix("VL") }

        assertEquals("PL1234567890", cleanIds[0])
        assertEquals("PLabcdef", cleanIds[1])
        assertEquals("rdampl999", cleanIds[2])
    }

    @Test
    fun `deduplication preserves unique playlists across library and liked pages`() {
        val libraryItems = listOf(
            SearchResult(videoId = "VLPL111", title = "Favorites", uploader = "User", thumbnailUrl = "", type = "playlist"),
            SearchResult(videoId = "PL222", title = "Workout", uploader = "User", thumbnailUrl = "", type = "playlist")
        )
        val likedItems = listOf(
            SearchResult(videoId = "VLPL111", title = "Favorites", uploader = "User", thumbnailUrl = "", type = "playlist"), // Duplicate
            SearchResult(videoId = "PL333", title = "Road Trip", uploader = "User", thumbnailUrl = "", type = "playlist")
        )

        val seenIds = mutableSetOf<String>()
        val collected = mutableListOf<SearchResult>()

        fun collect(items: List<SearchResult>) {
            for (item in items) {
                val cleanId = item.videoId.removePrefix("VL")
                val isPlaylist = item.type == "playlist" || item.videoId.startsWith("VL") || item.videoId.startsWith("PL")
                if (isPlaylist && cleanId.isNotBlank() && seenIds.add(cleanId)) {
                    collected.add(item)
                }
            }
        }

        collect(libraryItems)
        collect(likedItems)

        assertEquals(3, collected.size)
        assertEquals(listOf("PL111", "PL222", "PL333"), collected.map { it.videoId.removePrefix("VL") })
    }

    @Test
    fun `ignores non-playlist tracks during playlist sync filtering`() {
        val mixedItems = listOf(
            SearchResult(videoId = "VLPL111", title = "My Playlist", uploader = "User", thumbnailUrl = "", type = "playlist"),
            SearchResult(videoId = "dQw4w9WgXcQ", title = "Never Gonna Give You Up", uploader = "Rick Astley", thumbnailUrl = "", type = "song"),
            SearchResult(videoId = "PL444", title = "Study Session", uploader = "User", thumbnailUrl = "", type = "playlist")
        )

        val seenIds = mutableSetOf<String>()
        val playlistsOnly = mutableListOf<SearchResult>()

        for (item in mixedItems) {
            val cleanId = item.videoId.removePrefix("VL")
            val isPlaylist = item.type == "playlist" ||
                    item.videoId.startsWith("VL") ||
                    item.videoId.startsWith("PL") ||
                    item.videoId.startsWith("RDAMPL")
            if (isPlaylist && cleanId.isNotBlank() && seenIds.add(cleanId)) {
                playlistsOnly.add(item)
            }
        }

        assertEquals(2, playlistsOnly.size)
        assertTrue(playlistsOnly.any { it.title == "My Playlist" })
        assertTrue(playlistsOnly.any { it.title == "Study Session" })
        assertFalse(playlistsOnly.any { it.title == "Never Gonna Give You Up" })
    }

    @Test
    fun `system non-music filter blocks SE SS and titled Episodes or Shorts playlists`() {
        assertTrue(YouTubePlaylistRepository.isSystemNonMusicPlaylist("SE", "Episodes for Later"))
        assertTrue(YouTubePlaylistRepository.isSystemNonMusicPlaylist("VLSE", null))
        assertTrue(YouTubePlaylistRepository.isSystemNonMusicPlaylist("SS", "Sounds from Shorts"))
        assertTrue(YouTubePlaylistRepository.isSystemNonMusicPlaylist("VLcustomId", "Episodes for Later"))
        assertTrue(YouTubePlaylistRepository.isSystemNonMusicPlaylist("VLcustomId", "Sounds from Shorts"))
        assertFalse(YouTubePlaylistRepository.isSystemNonMusicPlaylist("PL12345", "Late Night Mix"))
    }

    @Test
    fun `repeat import reconciliation counts existing DB rows accurately with zero unaccounted`() {
        // First import: 11 tracks, all newly inserted
        val firstRun = YouTubePlaylistRepository.reconcileImportRows(
            rawRows = 11,
            withinResponseDuplicates = 0,
            parseUnavailable = 0,
            nonMusicCount = 0,
            unresolvedCount = 0,
            truncated = false,
            insertRowIds = List(11) { (it + 1).toLong() }
        )
        assertEquals(11, firstRun.imported)
        assertEquals(0, firstRun.alreadyExisting)
        assertTrue(firstRun.fullyAccounted)

        // Repeat sync: Room OnConflictStrategy.IGNORE returns -1L for existing rows
        val repeatRun = YouTubePlaylistRepository.reconcileImportRows(
            rawRows = 23,
            withinResponseDuplicates = 1,
            parseUnavailable = 0,
            nonMusicCount = 0,
            unresolvedCount = 0,
            truncated = false,
            insertRowIds = List(22) { -1L }
        )
        assertEquals(0, repeatRun.imported)
        assertEquals(23, repeatRun.alreadyExisting)
        assertTrue(repeatRun.fullyAccounted)
    }
    @Test
    fun rejectLookalikeHostsAndContainerRowsButKeepRepeatedVideoIds() {
        assertEquals(null, YouTubePlaylistRepository.parseYouTubeImportTarget("https://youtube.com.invalid/playlist?list=PL1234567890"))
        val items = org.json.JSONArray()
        for (id in listOf("video000001", "PL1234567890123456", "video000001")) {
            items.put(org.json.JSONObject("""{"playlistVideoRenderer":{"videoId":"$id","title":{"simpleText":"Song"}}}"""))
        }
        val out = mutableListOf<YouTubePlaylistRepository.ScrapedTrack>()
        val stats = YouTubePlaylistRepository.TrackParseStats()
        YouTubePlaylistRepository.parseTrackItemsInto(items, out, hashSetOf(), stats)
        assertEquals(listOf("video000001", "video000001"), out.map { it.videoId })
        assertEquals(1, stats.unresolved)
    }

    @Test
    fun orderedSnapshotKeepsEachOccurrenceAndItsStableRowId() {
        val source = List(5000) { index ->
            com.varun.obsidian.core.data.local.PlaylistTrackEntity(
                playlistId = 1L, videoId = "v${index % 200}", title = "title", artist = "artist", thumbnailUrl = ""
            )
        }
        val first = com.varun.obsidian.core.data.local.orderedSnapshot(1L, emptyList(), source)
            .mapIndexed { index, row -> row.copy(id = index.toLong() + 1) }
        assertEquals(5000, first.distinctBy { it.videoId to it.occurrence }.size)
        val changed = source.drop(1).reversed()
        val second = com.varun.obsidian.core.data.local.orderedSnapshot(1L, first, changed)
        assertEquals(changed.map { it.videoId }, second.map { it.videoId })
        assertEquals(4999, second.map { it.id }.toSet().size)
        assertTrue(second.all { it.id > 0 })
        assertEquals(second, com.varun.obsidian.core.data.local.orderedSnapshot(1L, second, changed))
    }

    @Test
    fun syncCooldownSkipsAutomaticDuplicatesWithinWindowUnlessForcedOrExpired() {
        val t0 = 1_000_000L
        assertFalse(YouTubePlaylistRepository.shouldSkipSyncedWindow(null, t0, YouTubePlaylistRepository.LIKED_SYNC_COOLDOWN_MS, force = false))
        assertTrue(YouTubePlaylistRepository.shouldSkipSyncedWindow(t0, t0 + 1_500L, YouTubePlaylistRepository.LIKED_SYNC_COOLDOWN_MS, force = false))
        assertFalse(YouTubePlaylistRepository.shouldSkipSyncedWindow(t0, t0 + 1_500L, YouTubePlaylistRepository.LIKED_SYNC_COOLDOWN_MS, force = true))
        assertFalse(YouTubePlaylistRepository.shouldSkipSyncedWindow(t0, t0 + YouTubePlaylistRepository.LIKED_SYNC_COOLDOWN_MS, YouTubePlaylistRepository.LIKED_SYNC_COOLDOWN_MS, force = false))
    }
}
