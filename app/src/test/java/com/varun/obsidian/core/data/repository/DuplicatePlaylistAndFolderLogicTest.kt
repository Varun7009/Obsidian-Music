package com.varun.obsidian.core.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying collision detection and duplicate prevention logic
 * for online playlists and download folders.
 */
class DuplicatePlaylistAndFolderLogicTest {

    data class MockPlaylist(
        val id: Long,
        val name: String,
        val isDownloadFolder: Boolean
    )

    private fun isPlaylistDuplicate(existing: List<MockPlaylist>, newName: String, isDownloadFolder: Boolean): Boolean {
        val clean = newName.trim()
        if (clean.isBlank()) return true
        return existing.any {
            it.isDownloadFolder == isDownloadFolder && it.name.trim().equals(clean, ignoreCase = true)
        }
    }

    private fun isRenameCollision(
        existing: List<MockPlaylist>,
        targetId: Long,
        newName: String,
        isDownloadFolder: Boolean
    ): Boolean {
        val clean = newName.trim()
        if (clean.isBlank()) return true
        return existing.any {
            it.id != targetId && it.isDownloadFolder == isDownloadFolder && it.name.trim().equals(clean, ignoreCase = true)
        }
    }

    @Test
    fun `detects case-insensitive and trimmed playlist duplicates`() {
        val playlists = listOf(
            MockPlaylist(1L, "Rock Classics", false),
            MockPlaylist(2L, "Chill Vibes", false)
        )

        assertTrue(isPlaylistDuplicate(playlists, "rock classics", false))
        assertTrue(isPlaylistDuplicate(playlists, "  Rock Classics  ", false))
        assertTrue(isPlaylistDuplicate(playlists, "CHILL VIBES", false))
        assertFalse(isPlaylistDuplicate(playlists, "Rock Classics 2", false))
        assertFalse(isPlaylistDuplicate(playlists, "Pop Hits", false))
    }

    @Test
    fun `detects download folder duplicates independently from online playlists`() {
        val mixed = listOf(
            MockPlaylist(1L, "Workout", false), // online playlist
            MockPlaylist(2L, "Workout", true)   // download folder
        )

        // Attempting to create duplicate download folder "workout"
        assertTrue(isPlaylistDuplicate(mixed, "workout", true))
        assertTrue(isPlaylistDuplicate(mixed, " WORKOUT ", true))

        // But creating a new download folder "Road Trip" is allowed
        assertFalse(isPlaylistDuplicate(mixed, "Road Trip", true))
    }

    @Test
    fun `rename collision correctly detects collision with other playlists but allows self`() {
        val playlists = listOf(
            MockPlaylist(1L, "Indie", false),
            MockPlaylist(2L, "Jazz", false)
        )

        // Renaming "Indie" (id=1) to "Jazz" is blocked
        assertTrue(isRenameCollision(playlists, 1L, "jazz", false))
        assertTrue(isRenameCollision(playlists, 1L, "  JAZZ  ", false))

        // Renaming "Indie" (id=1) to "Indie" (self) is allowed
        assertFalse(isRenameCollision(playlists, 1L, "Indie", false))
        assertFalse(isRenameCollision(playlists, 1L, "indie", false))

        // Renaming "Indie" (id=1) to a brand new name "Blues" is allowed
        assertFalse(isRenameCollision(playlists, 1L, "Blues", false))
    }

    @Test
    fun `blank or whitespace only names are rejected`() {
        val playlists = listOf(MockPlaylist(1L, "Favorites", false))
        assertTrue(isPlaylistDuplicate(playlists, "   ", false))
        assertTrue(isPlaylistDuplicate(playlists, "", false))
    }
}
