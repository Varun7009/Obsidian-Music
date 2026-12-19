package com.varun.obsidian.core.playback.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoMediaIdsTest {

    @Test
    fun `static root and tab IDs parse cleanly`() {
        assertEquals(ParsedAutoId.Root, AutoMediaIds.parse(AutoMediaIds.ROOT))
        assertEquals(ParsedAutoId.RecentRoot, AutoMediaIds.parse(AutoMediaIds.RECENT_ROOT))
        assertEquals(ParsedAutoId.TabHome, AutoMediaIds.parse(AutoMediaIds.TAB_HOME))
        assertEquals(ParsedAutoId.TabLibrary, AutoMediaIds.parse(AutoMediaIds.TAB_LIBRARY))
        assertEquals(ParsedAutoId.TabDownloads, AutoMediaIds.parse(AutoMediaIds.TAB_DOWNLOADS))
        assertEquals(ParsedAutoId.TabHistory, AutoMediaIds.parse(AutoMediaIds.TAB_HISTORY))
        assertEquals(ParsedAutoId.DownloadsAll, AutoMediaIds.parse(AutoMediaIds.DOWNLOADS_ALL))
        assertEquals(ParsedAutoId.LocalFolders, AutoMediaIds.parse(AutoMediaIds.LOCAL_FOLDERS))
    }

    @Test
    fun `home shelf and play home round trip with special characters`() {
        val shelfId = "FEmusic_liked:shelf/1 & 2"
        val videoId = "dQw4w9WgXcQ"

        val containerId = AutoMediaIds.homeShelf(shelfId)
        val parsedContainer = AutoMediaIds.parse(containerId)
        assertEquals(ParsedAutoId.HomeShelf(shelfId), parsedContainer)

        val playId = AutoMediaIds.playHome(shelfId, videoId)
        val parsedPlay = AutoMediaIds.parse(playId)
        assertEquals(ParsedAutoId.PlayHome(shelfId, videoId), parsedPlay)
    }

    @Test
    fun `playlist and play playlist round trip`() {
        val playlistId = 42L
        val videoId = "abc_123-XYZ"

        assertEquals(
            ParsedAutoId.Playlist(playlistId),
            AutoMediaIds.parse(AutoMediaIds.playlist(playlistId))
        )
        assertEquals(
            ParsedAutoId.PlayPlaylist(playlistId, videoId),
            AutoMediaIds.parse(AutoMediaIds.playPlaylist(playlistId, videoId))
        )
    }

    @Test
    fun `local folder and play local round trip with unicode and spaces`() {
        val folderPath = "/storage/emulated/0/Music/日本語 & Lo-Fi Beats (2026)"
        val mediaId = "content://media/external/audio/media/987654"

        val folderId = AutoMediaIds.localFolder(folderPath)
        assertEquals(ParsedAutoId.LocalFolder(folderPath), AutoMediaIds.parse(folderId))

        val playLocalId = AutoMediaIds.playLocal(folderPath, mediaId)
        assertEquals(ParsedAutoId.PlayLocal(folderPath, mediaId), AutoMediaIds.parse(playLocalId))
    }

    @Test
    fun `download history and search play IDs round trip`() {
        assertEquals(
            ParsedAutoId.PlayDownload("vid12345678"),
            AutoMediaIds.parse(AutoMediaIds.playDownload("vid12345678"))
        )
        assertEquals(
            ParsedAutoId.PlayHistory("vid12345678"),
            AutoMediaIds.parse(AutoMediaIds.playHistory("vid12345678"))
        )
        assertEquals(
            ParsedAutoId.PlaySearch("vid12345678"),
            AutoMediaIds.parse(AutoMediaIds.playSearch("vid12345678"))
        )
    }

    @Test
    fun `raw track IDs and malformed IDs handled safely`() {
        assertEquals(ParsedAutoId.RawTrack("dQw4w9WgXcQ"), AutoMediaIds.parse("dQw4w9WgXcQ"))
        assertFalse(AutoMediaIds.isAutoId("dQw4w9WgXcQ"))
        assertTrue(AutoMediaIds.isAutoId(AutoMediaIds.ROOT))

        assertTrue(AutoMediaIds.parse(null) is ParsedAutoId.Unknown)
        assertTrue(AutoMediaIds.parse("") is ParsedAutoId.Unknown)
        assertTrue(AutoMediaIds.parse("obsidian:playlist:not_a_long") is ParsedAutoId.Unknown)
        assertTrue(AutoMediaIds.parse("obsidian:play:home:onlyonepart") is ParsedAutoId.Unknown)
        assertTrue(AutoMediaIds.parse("obsidian:play:local:!!!") is ParsedAutoId.Unknown)
        assertNull(AutoMediaIds.decodeUrlSafeBase64("a")) // invalid length % 4 == 1
        assertNull(AutoMediaIds.decodeUrlSafeBase64("abc*")) // invalid char
    }
}
