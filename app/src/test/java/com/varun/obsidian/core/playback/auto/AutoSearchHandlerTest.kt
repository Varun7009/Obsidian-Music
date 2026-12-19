package com.varun.obsidian.core.playback.auto

import android.net.Uri
import com.varun.obsidian.core.data.local.DownloadEntity
import com.varun.obsidian.core.data.local.DownloadState
import com.varun.obsidian.core.data.local.HistoryEntity
import com.varun.obsidian.core.data.local.PlaylistEntity
import com.varun.obsidian.core.data.local.PlaylistTrackEntity
import com.varun.obsidian.core.music.LocalFolderItem
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.features.home.data.local.model.HomeShelfWithTracks
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class AutoSearchHandlerTest {

    private class FakeDataSource(
        var downloads: List<DownloadEntity> = emptyList(),
        var playlists: List<PlaylistEntity> = emptyList(),
        var tracks: Map<Long, List<PlaylistTrackEntity>> = emptyMap(),
        var history: List<HistoryEntity> = emptyList(),
    ) : AutoLibraryDataSource {
        override suspend fun getHomeShelves(): List<HomeShelfWithTracks> = emptyList()
        override suspend fun getAllLibraryPlaylists() = playlists
        override suspend fun getPlaylistById(playlistId: Long) = playlists.firstOrNull { it.id == playlistId }
        override suspend fun getTracksForPlaylist(playlistId: Long) = tracks[playlistId].orEmpty()
        override suspend fun getCompletedDownloads() = downloads
        override suspend fun getHistory() = history
        override suspend fun hasLocalStoragePermission() = false
        override suspend fun getLocalFolders(): List<LocalFolderItem> = emptyList()
        override suspend fun getSongsInLocalFolder(folderPath: String): List<SearchResult> = emptyList()
    }

    private val noOpArtworkResolver = object : AutoArtworkUriResolver {
        override fun tabIconUri(tabId: String): Uri? = null
        override fun folderIconUri(): Uri? = null
        override fun trackArtworkUri(rawUrlOrPath: String?, localArtworkPath: String?): Uri? = null
    }

    @Test
    fun `merges offline and online results with deduplication`() = runTest {
        val ds = FakeDataSource(
            downloads = listOf(
                DownloadEntity("v1", "Midnight City", "M83", "", null, "/dl/v1.opus", 1f, DownloadState.COMPLETED.name)
            ),
            history = listOf(
                HistoryEntity("v2", "Midnight Drive", "Synthwave", "", 100L, "now")
            ),
        )
        val online = object : OnlineMusicSearcher {
            override suspend fun search(query: String): List<SearchResult> = listOf(
                SearchResult("v1", "Midnight City (Online Dup)", "M83", ""),
                SearchResult("v3", "Midnight Train", "Journey", ""),
            )
        }
        val handler = AutoSearchHandler(ds, online, noOpArtworkResolver)
        val items = handler.search("midnight")

        assertEquals(3, items.size)
        assertEquals(
            listOf(
                AutoMediaIds.playSearch("v1"),
                AutoMediaIds.playSearch("v2"),
                AutoMediaIds.playSearch("v3"),
            ),
            items.map { it.mediaId }
        )
        assertNotNull(handler.findSearchResultsForVideoId("v3"))
    }

    @Test
    fun `returns offline results when online search times out or throws`() = runTest {
        val ds = FakeDataSource(
            playlists = listOf(PlaylistEntity(id = 1L, name = "Chill Vibes", trackCount = 1)),
            tracks = mapOf(
                1L to listOf(PlaylistTrackEntity(1L, 1L, "v_local", "Rainy Day", "LoFi", ""))
            )
        )
        val slowOnline = object : OnlineMusicSearcher {
            override suspend fun search(query: String): List<SearchResult> {
                delay(5_000L)
                return listOf(SearchResult("v_slow", "Should Timeout", "Artist", ""))
            }
        }
        val handler = AutoSearchHandler(ds, slowOnline, noOpArtworkResolver, onlineTimeoutMs = 50L)
        val items = handler.search("chill")

        assertEquals(1, items.size)
        assertEquals(AutoMediaIds.playSearch("v_local"), items[0].mediaId)

        val failingOnline = object : OnlineMusicSearcher {
            override suspend fun search(query: String): List<SearchResult> {
                throw RuntimeException("Network down")
            }
        }
        val handler2 = AutoSearchHandler(ds, failingOnline, noOpArtworkResolver)
        val items2 = handler2.search("rainy")
        assertEquals(1, items2.size)
        assertEquals(AutoMediaIds.playSearch("v_local"), items2[0].mediaId)
    }
}
