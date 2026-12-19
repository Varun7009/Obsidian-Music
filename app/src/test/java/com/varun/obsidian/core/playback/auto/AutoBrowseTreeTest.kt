package com.varun.obsidian.core.playback.auto

import android.net.Uri
import com.varun.obsidian.core.data.local.DownloadEntity
import com.varun.obsidian.core.data.local.DownloadState
import com.varun.obsidian.core.data.local.HistoryEntity
import com.varun.obsidian.core.data.local.PlaylistEntity
import com.varun.obsidian.core.data.local.PlaylistTrackEntity
import com.varun.obsidian.core.music.LocalFolderItem
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.features.home.data.local.model.HomeShelfEntity
import com.varun.obsidian.features.home.data.local.model.HomeShelfWithTracks
import com.varun.obsidian.features.home.data.local.model.HomeTrackEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoBrowseTreeTest {

    private class FakeDataSource(
        var homeShelves: List<HomeShelfWithTracks> = emptyList(),
        var playlists: List<PlaylistEntity> = emptyList(),
        var playlistTracks: Map<Long, List<PlaylistTrackEntity>> = emptyMap(),
        var downloads: List<DownloadEntity> = emptyList(),
        var history: List<HistoryEntity> = emptyList(),
        var hasPermission: Boolean = false,
        var folders: List<LocalFolderItem> = emptyList(),
        var folderSongs: Map<String, List<SearchResult>> = emptyMap(),
    ) : AutoLibraryDataSource {
        override suspend fun getHomeShelves() = homeShelves
        override suspend fun getAllLibraryPlaylists() = playlists
        override suspend fun getPlaylistById(playlistId: Long) = playlists.firstOrNull { it.id == playlistId }
        override suspend fun getTracksForPlaylist(playlistId: Long) = playlistTracks[playlistId].orEmpty()
        override suspend fun getCompletedDownloads() = downloads
        override suspend fun getHistory() = history
        override suspend fun hasLocalStoragePermission() = hasPermission
        override suspend fun getLocalFolders() = folders
        override suspend fun getSongsInLocalFolder(folderPath: String) = folderSongs[folderPath].orEmpty()
    }

    private val noOpArtworkResolver = object : AutoArtworkUriResolver {
        override fun tabIconUri(tabId: String): Uri? = null
        override fun folderIconUri(): Uri? = null
        override fun trackArtworkUri(rawUrlOrPath: String?, localArtworkPath: String?): Uri? = null
    }

    @Test
    fun `root returns at most 4 browsable non-playable tabs with zero artworkData`() = runTest {
        val tree = AutoBrowseTree(FakeDataSource(), noOpArtworkResolver)
        val rootItem = tree.getRootItem(isRecent = false)
        assertEquals(AutoMediaIds.ROOT, rootItem.mediaId)
        assertTrue(rootItem.mediaMetadata.isBrowsable == true)
        assertFalse(rootItem.mediaMetadata.isPlayable == true)

        val tabs = tree.getChildrenItems(AutoMediaIds.ROOT, page = 0, pageSize = 20)
        assertEquals(4, tabs.size)
        assertEquals(
            listOf(
                AutoMediaIds.TAB_HOME,
                AutoMediaIds.TAB_LIBRARY,
                AutoMediaIds.TAB_DOWNLOADS,
                AutoMediaIds.TAB_HISTORY,
            ),
            tabs.map { it.mediaId }
        )
        tabs.forEach { tab ->
            assertTrue(tab.mediaMetadata.isBrowsable == true)
            assertFalse(tab.mediaMetadata.isPlayable == true)
            assertNull(tab.mediaMetadata.artworkData)
        }
    }

    @Test
    fun `recent root returns recent history items`() = runTest {
        val ds = FakeDataSource(
            history = listOf(
                HistoryEntity("vid1", "Song 1", "Artist 1", "https://example.com/1.jpg", 200L, "now"),
                HistoryEntity("vid1", "Song 1", "Artist 1", "https://example.com/1.jpg", 100L, "earlier"),
                HistoryEntity("vid2", "Song 2", "Artist 2", "https://example.com/2.jpg", 50L, "old"),
            )
        )
        val tree = AutoBrowseTree(ds, noOpArtworkResolver)
        val recentRoot = tree.getRootItem(isRecent = true)
        assertEquals(AutoMediaIds.RECENT_ROOT, recentRoot.mediaId)

        val recentItems = tree.getChildrenItems(AutoMediaIds.RECENT_ROOT, 0, 10)
        assertEquals(2, recentItems.size) // deduplicated
        assertEquals(AutoMediaIds.playHistory("vid1"), recentItems[0].mediaId)
        assertTrue(recentItems[0].mediaMetadata.isPlayable == true)
        assertFalse(recentItems[0].mediaMetadata.isBrowsable == true)
        assertNull(recentItems[0].mediaMetadata.artworkData)
    }

    @Test
    fun `home tab falls back to history or downloads when home shelves empty`() = runTest {
        val ds = FakeDataSource(
            homeShelves = emptyList(),
            downloads = listOf(
                DownloadEntity("dl1", "Offline Track", "Artist", "", null, "/data/dl1.opus", 1f, DownloadState.COMPLETED.name)
            )
        )
        val tree = AutoBrowseTree(ds, noOpArtworkResolver)
        val items = tree.getChildrenItems(AutoMediaIds.TAB_HOME, 0, 20)
        assertEquals(1, items.size)
        assertEquals(AutoMediaIds.playDownload("dl1"), items[0].mediaId)
        assertTrue(items[0].mediaMetadata.isPlayable == true)
    }

    @Test
    fun `pagination handles page bounds safely`() = runTest {
        val tracks = (1..5).map { idx ->
            PlaylistTrackEntity(
                id = idx.toLong(),
                playlistId = 7L,
                videoId = "vid$idx",
                title = "Track $idx",
                artist = "Artist $idx",
                thumbnailUrl = "",
            )
        }
        val ds = FakeDataSource(
            playlists = listOf(PlaylistEntity(id = 7L, name = "Roadtrip", trackCount = 5)),
            playlistTracks = mapOf(7L to tracks),
        )
        val tree = AutoBrowseTree(ds, noOpArtworkResolver)

        val page0 = tree.getChildrenItems(AutoMediaIds.playlist(7L), page = 0, pageSize = 2)
        val page1 = tree.getChildrenItems(AutoMediaIds.playlist(7L), page = 1, pageSize = 2)
        val page2 = tree.getChildrenItems(AutoMediaIds.playlist(7L), page = 2, pageSize = 2)
        val page3 = tree.getChildrenItems(AutoMediaIds.playlist(7L), page = 3, pageSize = 2)
        val badPage = tree.getChildrenItems(AutoMediaIds.playlist(7L), page = -1, pageSize = 2)

        assertEquals(2, page0.size)
        assertEquals(2, page1.size)
        assertEquals(1, page2.size)
        assertEquals(0, page3.size)
        assertEquals(0, badPage.size)
        assertEquals(AutoMediaIds.playPlaylist(7L, "vid5"), page2[0].mediaId)
    }

    @Test
    fun `home shelf skips non-playable album and playlist entries`() = runTest {
        val shelf = HomeShelfWithTracks(
            shelf = HomeShelfEntity("shelf1", "Quick picks", "", 0),
            tracks = listOf(
                HomeTrackEntity("v1", "shelf1", "Playable Song", "Artist", "", 180, true, "song", null, 0),
                HomeTrackEntity("PL123", "shelf1", "Some Playlist", "Curator", "", 0, true, "playlist", "VLPL123", 1),
            )
        )
        val tree = AutoBrowseTree(FakeDataSource(homeShelves = listOf(shelf)), noOpArtworkResolver)
        val items = tree.getChildrenItems(AutoMediaIds.homeShelf("shelf1"), 0, 20)
        assertEquals(1, items.size)
        assertNotNull(items[0])
        assertEquals(AutoMediaIds.playHome("shelf1", "v1"), items[0].mediaId)
    }
}
