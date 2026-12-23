package com.varun.obsidian.features.category

import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.playback.QueueSourceType
import org.junit.Assert.*
import org.junit.Test

class RemotePlaylistProgressTest {
    @Test fun aRestartedOrFailedContinuationDoesNotReplaceHundredsOfLoadedRows() {
        val previous = FolderUiState.Success("Playlist", "", "", List(280) { SearchResult("track-$it", "Song $it", "Artist", "") }, isLoadingMore = true)
        assertFalse(shouldPublishRemotePlaylistPage(previous.tracks.size, 50))
        assertFalse(shouldPublishRemotePlaylistPage(previous.tracks.size, 280))
        assertTrue(shouldPublishRemotePlaylistPage(previous.tracks.size, 310))
        val preserved = finishRemotePlaylist(previous, null) as FolderUiState.Success
        assertSame(previous.tracks, preserved.tracks)
        assertTrue(preserved.continuationIncomplete)
        assertFalse(preserved.isLoadingMore)
        assertTrue(finishRemotePlaylist(null, null) is FolderUiState.Error)
        val complete = previous.copy(isLoadingMore = false)
        assertSame(complete, finishRemotePlaylist(previous, complete))
    }

    @Test fun onlyAnExplicitAlreadyLoadedRemoteRowCanStartDuringContinuation() {
        assertTrue(canPlayPartialRemoteRow(QueueSourceType.REMOTE_PLAYLIST, selectedRow = true, snapshotContainsTrack = true))
        assertFalse(canPlayPartialRemoteRow(QueueSourceType.REMOTE_PLAYLIST, selectedRow = false, snapshotContainsTrack = true))
        assertFalse(canPlayPartialRemoteRow(QueueSourceType.REMOTE_PLAYLIST, selectedRow = true, snapshotContainsTrack = false))
        assertFalse(canPlayPartialRemoteRow(QueueSourceType.ARTIST, selectedRow = true, snapshotContainsTrack = true))
    }
}
