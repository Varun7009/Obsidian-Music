package com.varun.obsidian.core.download

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DownloadQueueAndHlsTest {

    @Test
    fun queueManager_interleavesMultiplePlaylistsFairlyAndDeduplicates() {
        val queue = DownloadQueueManager<String>()
        assertTrue(queue.enqueue(DownloadQueueManager.Entry("a1", folderId = 1L, payload = "A1")))
        assertTrue(queue.enqueue(DownloadQueueManager.Entry("a2", folderId = 1L, payload = "A2")))
        assertTrue(queue.enqueue(DownloadQueueManager.Entry("b1", folderId = 2L, payload = "B1")))
        assertTrue(queue.enqueue(DownloadQueueManager.Entry("b2", folderId = 2L, payload = "B2")))
        assertFalse(queue.enqueue(DownloadQueueManager.Entry("a1", folderId = 2L, payload = "DUP")))
        assertEquals(4, queue.queuedCount())
        assertEquals(setOf(1L, 2L), queue.queuedFolderIds())

        // On cellular (metered = true), only 1 slot runs at a time.
        val first = queue.pollNext(metered = true)
        assertEquals("a1", first?.videoId)
        assertNull(queue.pollNext(metered = true))
        queue.markFinished("a1")

        // Round-robin picks Playlist 2 next instead of starving behind Playlist 1.
        val second = queue.pollNext(metered = true)
        assertEquals("b1", second?.videoId)
        queue.markFinished("b1")

        val third = queue.pollNext(metered = true)
        assertEquals("a2", third?.videoId)
        queue.markFinished("a2")

        val fourth = queue.pollNext(metered = true)
        assertEquals("b2", fourth?.videoId)
        queue.markFinished("b2")
        assertEquals(0, queue.queuedCount())
        assertEquals(0, queue.activeCount())
    }

    @Test
    fun queueManager_adaptsConcurrencyOnSlowWifiAndResetsOnRouteChange() {
        var now = 1_000L
        val queue = DownloadQueueManager<String>(nowMs = { now })
        assertEquals(1, queue.maxConcurrency(metered = true))
        assertEquals(1, queue.maxConcurrency(metered = null))
        assertEquals(2, queue.maxConcurrency(metered = false))

        queue.reportSlowNetwork()
        assertEquals(1, queue.maxConcurrency(metered = false))

        // After slowdown expires, Wi-Fi returns to 2 concurrent slots.
        now += DownloadQueueManager.SLOWDOWN_DURATION_MS + 1L
        assertEquals(2, queue.maxConcurrency(metered = false))

        // Route change resets immediately even during slowdown.
        queue.reportSlowNetwork()
        assertEquals(1, queue.maxConcurrency(metered = false))
        queue.onNetworkRouteChanged()
        assertEquals(2, queue.maxConcurrency(metered = false))
    }

    @Test
    fun queueManager_coolsDownBlockedClientTagsAndRecovers() {
        var now = 10_000L
        val queue = DownloadQueueManager<String>(nowMs = { now })
        queue.recordClientRefusal("VISIONOS")
        assertTrue(queue.cooledDownClientTags().isEmpty())

        queue.recordClientRefusal("visionos")
        assertEquals(setOf("VISIONOS"), queue.cooledDownClientTags())

        // Success clears cooldown immediately.
        queue.recordClientSuccess("VISIONOS")
        assertTrue(queue.cooledDownClientTags().isEmpty())

        // Two refusals again put it in cooldown until TTL expires or route changes.
        queue.recordClientRefusal("VISIONOS")
        queue.recordClientRefusal("VISIONOS")
        assertEquals(setOf("VISIONOS"), queue.cooledDownClientTags())

        now += DownloadQueueManager.CLIENT_COOLDOWN_MS + 1L
        assertTrue(queue.cooledDownClientTags().isEmpty())
    }

    @Test
    fun queueManager_removeQueuedAndBackoffWork() {
        val queue = DownloadQueueManager<String>()
        queue.enqueue(DownloadQueueManager.Entry("x1", folderId = 10L, payload = "X1"))
        assertTrue(queue.removeQueued("x1"))
        assertFalse(queue.removeQueued("x1"))
        assertEquals(0, queue.queuedCount())

        assertEquals(1_200L, DownloadQueueManager.retryDelayMs(1))
        assertEquals(3_000L, DownloadQueueManager.retryDelayMs(2))
        assertEquals(6_000L, DownloadQueueManager.retryDelayMs(3))
    }

    @Test
    fun hlsParser_handlesMasterMediaAndRejectsEncryptedPlaylists() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=64000
            low/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=160000
            high/index.m3u8
        """.trimIndent()
        val parsedMaster = HlsAudioDownloader.parseManifest("https://example.com/hls/master.m3u8", master)
        assertTrue(parsedMaster is HlsAudioDownloader.ParsedPlaylist.Master)
        assertEquals(
            "https://example.com/hls/high/index.m3u8",
            (parsedMaster as HlsAudioDownloader.ParsedPlaylist.Master).variantUrl,
        )

        val media = """
            #EXTM3U
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:5.0,
            seg1.m4s
            #EXTINF:5.0,
            seg2.m4s
        """.trimIndent()
        val parsedMedia = HlsAudioDownloader.parseManifest("https://example.com/hls/high/index.m3u8", media)
        assertTrue(parsedMedia is HlsAudioDownloader.ParsedPlaylist.Media)
        val m = parsedMedia as HlsAudioDownloader.ParsedPlaylist.Media
        assertEquals("https://example.com/hls/high/init.mp4", m.initSegmentUrl)
        assertEquals(
            listOf(
                "https://example.com/hls/high/seg1.m4s",
                "https://example.com/hls/high/seg2.m4s",
            ),
            m.segmentUrls,
        )

        val encrypted = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="https://example.com/key"
            seg1.ts
        """.trimIndent()
        val parsedEnc = HlsAudioDownloader.parseManifest("https://example.com/hls/enc.m3u8", encrypted)
        assertTrue(parsedEnc is HlsAudioDownloader.ParsedPlaylist.Unsupported)
    }

    @Test
    fun hlsDownloader_stitchesMasterInitAndSegmentsIntoSingleFile() = runBlocking {
        val initBytes = byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        val seg1Bytes = byteArrayOf(1, 2, 3, 4)
        val seg2Bytes = byteArrayOf(5, 6, 7, 8)
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.endsWith("master.m3u8") -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=128000\nmedia.m3u8\n".toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                        .build()
                    url.endsWith("media.m3u8") -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:5.0,\nseg1.m4s\n#EXTINF:5.0,\nseg2.m4s\n".toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                        .build()
                    url.endsWith("init.mp4") -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(initBytes.toResponseBody("audio/mp4".toMediaType()))
                        .build()
                    url.endsWith("seg1.m4s") -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(seg1Bytes.toResponseBody("audio/mp4".toMediaType()))
                        .build()
                    url.endsWith("seg2.m4s") -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(seg2Bytes.toResponseBody("audio/mp4".toMediaType()))
                        .build()
                    else -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                        .body("".toResponseBody()).build()
                }
            }
            .build()

        val temp = File.createTempFile("hls_test", ".m4a")
        val progressUpdates = mutableListOf<Float>()
        try {
            val result = HlsAudioDownloader.downloadToFile(
                client = mockClient,
                manifestUrl = "https://example.com/master.m3u8",
                headers = emptyMap(),
                outputFile = temp,
                userAgent = "TestAgent",
                isAllowedNow = { true },
                ensureActive = {},
                onCallCreated = {},
                onProgress = { progressUpdates.add(it) },
            )
            assertTrue(result.success)
            assertEquals(3, result.segmentsDownloaded)
            assertArrayEquals(initBytes + seg1Bytes + seg2Bytes, temp.readBytes())
            assertNotNull(progressUpdates.lastOrNull())
            assertTrue(progressUpdates.last() >= 0.90f)
        } finally {
            temp.delete()
        }
    }
}
