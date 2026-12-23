package com.varun.obsidian.features.library

import com.varun.obsidian.core.data.local.PlaylistEntity
import org.junit.Assert.*
import org.junit.Test

class FavoriteArtistEntriesTest {
    @Test fun groupsOnlyArtistMarkersAndDoesNotDuplicateRegularPlaylists() {
        val normal = PlaylistEntity(id = 1, name = "Artist A")
        val favorite = PlaylistEntity(id = 2, name = "Artist A (Artist)", spotifyPlaylistId = "artist:artist a")
        val duplicate = favorite.copy(id = 3)
        val remote = PlaylistEntity(id = 4, name = "Artist A", spotifyPlaylistId = "yt:PL123")
        assertFalse(isFavoriteArtistEntry(normal))
        assertFalse(isFavoriteArtistEntry(remote))
        assertEquals(listOf(favorite), favoriteArtistEntries(listOf(normal, favorite, duplicate, remote)))
        assertEquals("Artist A", favoriteArtistTitle(favorite))
    }

    @Test fun missingOrBlankMarkersRemainNormalCollections() {
        assertTrue(favoriteArtistEntries(emptyList()).isEmpty())
        assertFalse(isFavoriteArtistEntry(PlaylistEntity(name = "No author", spotifyPlaylistId = "artist: ")))
    }
}
