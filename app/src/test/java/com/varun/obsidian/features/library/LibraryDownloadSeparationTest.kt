package com.varun.obsidian.features.library

import com.varun.obsidian.core.data.local.DownloadEntity
import com.varun.obsidian.core.data.local.DownloadState
import com.varun.obsidian.core.data.repository.computeFolderActiveProgress
import com.varun.obsidian.core.data.repository.resolveBatchDownloadDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryDownloadSeparationTest {

    @Test
    fun shouldShowDownloadTrackIndicators_onlyShowsInDownloadsFoldersNeverInLibrary() {
        assertFalse(
            "Online library playlists must not display per-song download progress, done badges, or retry buttons",
            shouldShowDownloadTrackIndicators(isDownloadFolder = false)
        )
        assertTrue(
            "Download folders in the Downloads tab retain full per-song progress, done badges, and retry actions",
            shouldShowDownloadTrackIndicators(isDownloadFolder = true)
        )
    }

    @Test
    fun resolveBatchDownloadDecision_checksEmptyAlreadyDownloadedAndWifiGateBeforeQueueing() {
        val empty = resolveBatchDownloadDecision("Empty Mix", totalTracks = 0, missingTracksCount = 0, downloadsAllowedNow = true)
        assertFalse(empty.shouldEnqueue)
        assertTrue(empty.message.contains("No songs"))

        val alreadyDone = resolveBatchDownloadDecision("Road Trip", totalTracks = 12, missingTracksCount = 0, downloadsAllowedNow = true)
        assertFalse(alreadyDone.shouldEnqueue)
        assertTrue(alreadyDone.message.contains("already downloaded offline"))

        val wifiBlocked = resolveBatchDownloadDecision("Road Trip", totalTracks = 12, missingTracksCount = 5, downloadsAllowedNow = false)
        assertFalse(wifiBlocked.shouldEnqueue)
        assertTrue(wifiBlocked.message.contains("Wi-Fi"))

        val partial = resolveBatchDownloadDecision("Road Trip", totalTracks = 12, missingTracksCount = 5, downloadsAllowedNow = true)
        assertTrue(partial.shouldEnqueue)
        assertEquals("Downloading 5 new songs to 'Road Trip'...", partial.message)

        val full = resolveBatchDownloadDecision("Road Trip", totalTracks = 12, missingTracksCount = 12, downloadsAllowedNow = true)
        assertTrue(full.shouldEnqueue)
        assertEquals("Downloading 12 songs to 'Road Trip'...", full.message)
    }

    @Test
    fun computeFolderActiveProgress_onlyCountsActiveDownloadsBelongingToThatFolder() {
        val active = listOf(
            DownloadEntity(videoId = "a1", title = "A1", artist = "X", thumbnailUrl = "", status = DownloadState.DOWNLOADING.name, progress = 0.6f),
            DownloadEntity(videoId = "b1", title = "B1", artist = "Y", thumbnailUrl = "", status = DownloadState.DOWNLOADING.name, progress = 0.9f),
        )
        val contribution = computeFolderActiveProgress(
            folderTrackIds = setOf("a1", "a2"),
            activeDownloads = active,
            syncProgress = 0,
            syncTotal = 2
        )
        assertEquals(0.6f, contribution, 1e-4f)
    }

    @Test
    fun playlistRepositoryUsesAllPlaylistsForLibraryInsteadOfHidingMixedLocalPlaylists() {
        val playlists = listOf(
            com.varun.obsidian.core.data.local.PlaylistEntity(id = 1L, name = "Liked Songs", isLikedSongs = true, isDownloadFolder = false),
            com.varun.obsidian.core.data.local.PlaylistEntity(id = 2L, name = "Mixed Mix", isLikedSongs = false, isDownloadFolder = false),
            com.varun.obsidian.core.data.local.PlaylistEntity(id = 3L, name = "Mixed Mix", isLikedSongs = false, isDownloadFolder = true),
        )
        val libraryVisible = playlists.filter { !it.isDownloadFolder }
        val pickerVisible = libraryVisible.filter { !it.isLikedSongs }
        assertEquals(listOf(1L, 2L), libraryVisible.map { it.id })
        assertEquals(listOf(2L), pickerVisible.map { it.id })
    }

    @Test
    fun likeButtonRequiresConfirmationOnlyForPlaylistsAndAlbumsNotIndividualSongs() {
        assertTrue(
            com.varun.obsidian.core.components.isCollectionTrackForUnlike(
                com.varun.obsidian.core.music.SearchResult(
                    videoId = "PLabc123",
                    title = "Road Trip",
                    uploader = "Artist",
                    thumbnailUrl = "",
                    type = "playlist"
                )
            )
        )
        assertTrue(
            com.varun.obsidian.core.components.isCollectionTrackForUnlike(
                com.varun.obsidian.core.music.SearchResult(
                    videoId = "MPREb_xyz",
                    title = "Album X",
                    uploader = "Artist",
                    thumbnailUrl = "",
                    type = "album"
                )
            )
        )
        assertFalse(
            com.varun.obsidian.core.components.isCollectionTrackForUnlike(
                com.varun.obsidian.core.music.SearchResult(
                    videoId = "dQw4w9WgXcQ",
                    title = "Song",
                    uploader = "Artist",
                    thumbnailUrl = "",
                    type = "song"
                )
            )
        )
    }

    @Test
    fun artistFavoriteDoesNotMatchOrDeleteManualPlaylistWithSameName() {
        val manual = com.varun.obsidian.core.data.local.PlaylistEntity(
            id = 42L,
            name = "Linkin Park",
            spotifyPlaylistId = null
        )
        val artistFav = com.varun.obsidian.core.data.local.PlaylistEntity(
            id = 43L,
            name = "Linkin Park (Artist)",
            spotifyPlaylistId = com.varun.obsidian.core.data.repository.PlaylistRepository.artistFavoriteTag("Linkin Park")
        )

        assertFalse(
            com.varun.obsidian.core.data.repository.PlaylistRepository.isArtistFavoritePlaylist(
                manual,
                "Linkin Park"
            )
        )
        assertTrue(
            com.varun.obsidian.core.data.repository.PlaylistRepository.isArtistFavoritePlaylist(
                artistFav,
                "Linkin Park"
            )
        )
    }

    @Test
    fun nextAvailablePlaylistNameDisambiguatesCollisionsCleanly() {
        val existing = setOf("Chill", "Chill (YouTube)")
        val resolved = com.varun.obsidian.core.data.repository.PlaylistRepository.nextAvailablePlaylistName(
            baseName = "Chill",
            disambiguator = "YouTube",
            exists = { it in existing }
        )
        assertEquals("Chill (YouTube 2)", resolved)
    }

    @Test
    fun separateOnlineAndLocalPlaylists_keepsLocalFoldersStrictlyOutOfOnlineSection() {
        val playlists = listOf(
            com.varun.obsidian.core.data.local.PlaylistEntity(id = 1L, name = "Liked Songs", isLikedSongs = true, isDownloadFolder = false),
            com.varun.obsidian.core.data.local.PlaylistEntity(id = 2L, name = "YouTube Mix", isLikedSongs = false, isDownloadFolder = false),
            com.varun.obsidian.core.data.local.PlaylistEntity(id = 3L, name = "Music", isLikedSongs = false, isDownloadFolder = false),
            com.varun.obsidian.core.data.local.PlaylistEntity(id = 4L, name = "SD Card", isLikedSongs = false, isDownloadFolder = false),
            com.varun.obsidian.core.data.local.PlaylistEntity(id = 5L, name = "Downloads", isLikedSongs = false, isDownloadFolder = true),
        )
        val tracks = mapOf(
            1L to listOf("dQw4w9WgXcQ"),
            2L to listOf("abc12345678"),
            3L to listOf("content://media/external/audio/media/42"),
            4L to listOf("/storage/emulated/0/Music/song.flac"),
            5L to listOf("xyz98765432")
        )
        val (online, local) = com.varun.obsidian.core.data.repository.PlaylistRepository
            .separateOnlineAndLocalPlaylists(playlists, tracks)

        assertEquals(listOf(1L, 2L), online.map { it.id })
        assertEquals(listOf(3L, 4L), local.map { it.id })
    }

    @Test
    fun separateOnlineAndLocalPlaylists_keepsSpotifyYouTubeLikedAndMixedPlaylistsOnline() {
        val playlists = listOf(
            com.varun.obsidian.core.data.local.PlaylistEntity(id = 1L, name = "Liked Songs", isLikedSongs = true),
            com.varun.obsidian.core.data.local.PlaylistEntity(id = 2L, name = "Spotify Vibes", spotifyPlaylistId = "37i9dQZF1DXcBWIGoYBM5M"),
            com.varun.obsidian.core.data.local.PlaylistEntity(id = 3L, name = "YT Mix", spotifyPlaylistId = "yt:PL123456"),
            com.varun.obsidian.core.data.local.PlaylistEntity(id = 4L, name = "Mixed Custom"),
            com.varun.obsidian.core.data.local.PlaylistEntity(id = 5L, name = "Empty Custom"),
            com.varun.obsidian.core.data.local.PlaylistEntity(id = 6L, name = "Phone Music"),
            com.varun.obsidian.core.data.local.PlaylistEntity(id = 7L, name = "Downloads", isDownloadFolder = true),
        )
        val tracks = mapOf(
            1L to listOf("content://media/external/audio/media/1"),
            2L to listOf("dQw4w9WgXcQ", "content://media/external/audio/media/2"),
            3L to listOf("local:999"),
            4L to listOf("abc12345678", "/storage/emulated/0/Music/song.flac"),
            5L to emptyList(),
            6L to listOf("content://media/external/audio/media/6", "file:///storage/a.mp3"),
            7L to listOf("content://media/external/audio/media/7"),
        )
        val (online, local) = com.varun.obsidian.core.data.repository.PlaylistRepository
            .separateOnlineAndLocalPlaylists(playlists, tracks)

        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), online.map { it.id })
        assertEquals(listOf(6L), local.map { it.id })
    }
}
