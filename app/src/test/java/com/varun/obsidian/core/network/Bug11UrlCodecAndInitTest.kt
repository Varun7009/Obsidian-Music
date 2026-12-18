package com.varun.obsidian.core.network

import com.varun.obsidian.core.data.lyrics.YouTubeMusicLyrics
import com.varun.obsidian.core.data.lyrics.YouTubeTranscriptLyrics
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeStreamLinkHandlerFactory
import org.schabi.newpipe.extractor.utils.Utils
import java.io.IOException

class Bug11UrlCodecAndInitTest {

    private var savedDownloader: Downloader? = null
    private lateinit var savedFetchStreamInfo: (String) -> org.schabi.newpipe.extractor.stream.StreamInfo

    @Before
    fun setUp() {
        savedDownloader = NewPipe.getDownloader()
        savedFetchStreamInfo = YouTubeTranscriptLyrics.fetchStreamInfo
    }

    @After
    fun tearDown() {
        YouTubeTranscriptLyrics.fetchStreamInfo = savedFetchStreamInfo
        NewPipe.init(savedDownloader)
    }

    @Test
    fun basicDownloader_ensureInitialized_setsBasicDownloaderIdempotently() {
        NewPipe.init(null)
        assertNull(NewPipe.getDownloader())

        BasicDownloader.ensureInitialized()
        val first = NewPipe.getDownloader()
        assertNotNull("NewPipe downloader must be initialized", first)
        assertTrue("Downloader must be BasicDownloader", first is BasicDownloader)

        BasicDownloader.ensureInitialized()
        val second = NewPipe.getDownloader()
        assertSame("Repeated ensureInitialized calls must reuse existing downloader", first, second)
    }

    @Test
    fun basicDownloader_ensureInitialized_recoversWhenDownloaderCleared() {
        BasicDownloader.ensureInitialized()
        assertTrue(NewPipe.getDownloader() is BasicDownloader)

        NewPipe.init(null)
        assertNull(NewPipe.getDownloader())

        BasicDownloader.ensureInitialized()
        assertTrue(NewPipe.getDownloader() is BasicDownloader)
    }

    @Test
    fun youtubeTranscriptLyrics_invalidVideoId_returnsNullWithoutInitializingOrFetching() = runBlocking {
        NewPipe.init(null)
        var fetched = false
        YouTubeTranscriptLyrics.fetchStreamInfo = {
            fetched = true
            throw AssertionError("fetchStreamInfo must not be called for invalid videoId")
        }

        assertNull(YouTubeTranscriptLyrics.lyrics(""))
        assertNull(YouTubeTranscriptLyrics.lyrics("short"))
        assertNull(YouTubeTranscriptLyrics.lyrics("invalid/chars!"))
        assertNull(YouTubeMusicLyrics.lyrics("bad-id"))

        assertFalse(fetched)
        assertNull("Invalid videoId must fast-return before initializing NewPipe", NewPipe.getDownloader())
    }

    @Test
    fun youtubeTranscriptLyrics_validVideoId_initializesDownloaderBeforeStreamInfo() = runBlocking {
        NewPipe.init(null)
        assertNull(NewPipe.getDownloader())

        var capturedUrl: String? = null
        var downloaderAtFetchTime: Downloader? = null
        YouTubeTranscriptLyrics.fetchStreamInfo = { url ->
            capturedUrl = url
            downloaderAtFetchTime = NewPipe.getDownloader()
            throw IOException("offline stubbed StreamInfo")
        }

        val result = YouTubeTranscriptLyrics.lyrics("dQw4w9WgXcQ")

        assertNull(result)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", capturedUrl)
        assertNotNull("BasicDownloader must be initialized before StreamInfo.getInfo", downloaderAtFetchTime)
        assertTrue(downloaderAtFetchTime is BasicDownloader)
    }

    @Test
    fun youtubeMusicLyrics_validVideoId_delegatesAndInitializesDownloader() = runBlocking {
        NewPipe.init(null)
        var downloaderAtFetchTime: Downloader? = null
        YouTubeTranscriptLyrics.fetchStreamInfo = {
            downloaderAtFetchTime = NewPipe.getDownloader()
            throw IOException("offline stubbed StreamInfo")
        }

        val result = YouTubeMusicLyrics.lyrics("dQw4w9WgXcQ")

        assertNull(result)
        assertTrue(downloaderAtFetchTime is BasicDownloader)
    }

    @Test
    fun newPipeUtils_and_youtubeStreamLinkHandler_handleWatchUrlAndUtf8() {
        val raw = "Obsidian Audio: 100% & lossless"
        val encoded = Utils.encodeUrlUtf8(raw)
        assertEquals(raw, Utils.decodeUrlUtf8(encoded))

        val handler = YoutubeStreamLinkHandlerFactory.getInstance()
            .fromUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s")
        assertEquals("dQw4w9WgXcQ", handler.id)
    }
}
