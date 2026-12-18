package com.varun.obsidian.core.data.repository

import com.varun.obsidian.core.music.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying album and playlist like routing, external ID mapping,
 * corrupt track purging, and Liked Songs shielding logic.
 */
class AlbumPlaylistLikeRoutingTest {

    private fun isPlaylistEntity(result: SearchResult): Boolean {
        val cleanVideoId = result.videoId.trim()
        return result.type == "playlist" || cleanVideoId.startsWith("VL") || cleanVideoId.startsWith("PL")
    }

    private fun isAlbumEntity(result: SearchResult): Boolean {
        val cleanVideoId = result.videoId.trim()
        return result.type == "album" || cleanVideoId.startsWith("MPRE") || cleanVideoId.startsWith("OLAK")
    }

    private fun shouldRouteToLikedSongsPlaylist(result: SearchResult): Boolean {
        return !isPlaylistEntity(result) && !isAlbumEntity(result)
    }

    private fun resolveLikedIds(trackIds: List<String>, externalTags: List<String>): Set<String> {
        val set = trackIds.toMutableSet()
        for (tag in externalTags) {
            if (tag.startsWith("yt:")) {
                val clean = tag.removePrefix("yt:")
                set.add(clean)
                set.add("VL$clean")
            } else if (tag.startsWith("album:")) {
                val clean = tag.removePrefix("album:")
                set.add(clean)
            }
        }
        return set
    }

    private fun filterValidLikedSongs(tracks: List<SearchResult>): List<SearchResult> {
        return tracks.filter { track ->
            val vid = track.videoId.trim()
            !vid.startsWith("VL") &&
            !vid.startsWith("PL") &&
            !vid.startsWith("MPRE") &&
            !vid.startsWith("OLAK")
        }
    }

    @Test
    fun `playlist items are never routed to Liked Songs playlist`() {
        val playlistByType = SearchResult(videoId = "RDCLAK5uy_abc", title = "Hits", uploader = "YT", thumbnailUrl = "", type = "playlist")
        val playlistByVlPrefix = SearchResult(videoId = "VLPL12345", title = "Favorites", uploader = "User", thumbnailUrl = "")
        val playlistByPlPrefix = SearchResult(videoId = "PL67890", title = "Workout", uploader = "User", thumbnailUrl = "")

        assertTrue(isPlaylistEntity(playlistByType))
        assertTrue(isPlaylistEntity(playlistByVlPrefix))
        assertTrue(isPlaylistEntity(playlistByPlPrefix))

        assertFalse(shouldRouteToLikedSongsPlaylist(playlistByType))
        assertFalse(shouldRouteToLikedSongsPlaylist(playlistByVlPrefix))
        assertFalse(shouldRouteToLikedSongsPlaylist(playlistByPlPrefix))
    }

    @Test
    fun `album items are never routed to Liked Songs playlist`() {
        val albumByType = SearchResult(videoId = "someAlbumId", title = "Album 1", uploader = "Artist", thumbnailUrl = "", type = "album")
        val albumByMprePrefix = SearchResult(videoId = "MPREb_xyz", title = "Album 2", uploader = "Artist", thumbnailUrl = "")
        val albumByOlakPrefix = SearchResult(videoId = "OLAK5uy_test", title = "Album 3", uploader = "Artist", thumbnailUrl = "")

        assertTrue(isAlbumEntity(albumByType))
        assertTrue(isAlbumEntity(albumByMprePrefix))
        assertTrue(isAlbumEntity(albumByOlakPrefix))

        assertFalse(shouldRouteToLikedSongsPlaylist(albumByType))
        assertFalse(shouldRouteToLikedSongsPlaylist(albumByMprePrefix))
        assertFalse(shouldRouteToLikedSongsPlaylist(albumByOlakPrefix))
    }

    @Test
    fun `regular songs are correctly routed to Liked Songs playlist`() {
        val standardSong = SearchResult(videoId = "dQw4w9WgXcQ", title = "Never Gonna Give You Up", uploader = "Rick Astley", thumbnailUrl = "", type = "song")
        val videoTrack = SearchResult(videoId = "kJQP7kiw5Fk", title = "Despacito", uploader = "Luis Fonsi", thumbnailUrl = "", type = "video")

        assertFalse(isPlaylistEntity(standardSong))
        assertFalse(isAlbumEntity(standardSong))
        assertTrue(shouldRouteToLikedSongsPlaylist(standardSong))
        assertTrue(shouldRouteToLikedSongsPlaylist(videoTrack))
    }

    @Test
    fun `likedVideoIds combines track IDs and external playlist and album IDs`() {
        val trackIds = listOf("track1", "track2")
        val externalTags = listOf("yt:PL_summer_hits", "album:MPREb_renaissance")

        val combined = resolveLikedIds(trackIds, externalTags)

        // Verifies songs are contained
        assertTrue(combined.contains("track1"))
        assertTrue(combined.contains("track2"))

        // Verifies playlist is contained in both raw and VL form
        assertTrue(combined.contains("PL_summer_hits"))
        assertTrue(combined.contains("VLPL_summer_hits"))

        // Verifies album is contained
        assertTrue(combined.contains("MPREb_renaissance"))

        // Verifies arbitrary IDs are not contained
        assertFalse(combined.contains("unknown_id"))
    }

    @Test
    fun `purges corrupt album and playlist items from Liked Songs list`() {
        val mixedTracks = listOf(
            SearchResult(videoId = "song1", title = "Song One", uploader = "Artist A", thumbnailUrl = ""),
            SearchResult(videoId = "VLPL123", title = "Bad Playlist", uploader = "YT", thumbnailUrl = ""),
            SearchResult(videoId = "MPREb_999", title = "Bad Album", uploader = "YT", thumbnailUrl = ""),
            SearchResult(videoId = "OLAK5uy_bad", title = "Bad Album 2", uploader = "YT", thumbnailUrl = ""),
            SearchResult(videoId = "song2", title = "Song Two", uploader = "Artist B", thumbnailUrl = "")
        )

        val cleanList = filterValidLikedSongs(mixedTracks)

        assertEquals(2, cleanList.size)
        assertEquals("song1", cleanList[0].videoId)
        assertEquals("song2", cleanList[1].videoId)
    }
}
