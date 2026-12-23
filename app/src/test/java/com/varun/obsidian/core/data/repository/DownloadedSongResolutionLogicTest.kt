package com.varun.obsidian.core.data.repository

import com.varun.obsidian.core.artwork.ArtworkKey
import com.varun.obsidian.core.download.DownloadManager
import com.varun.obsidian.core.playback.StreamContainer
import com.varun.obsidian.core.sources.StreamFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying path resolution, SAF content:// detection,
 * codec/MIME mapping, manifest rejection, local-file fallback guards,
 * and offline artwork lookup for downloaded songs.
 */
class DownloadedSongResolutionLogicTest {
    @Test
    fun localOrInvalidStreamsNeverReachHttp() {
        listOf("content://media/external/audio/media/23818", "file:///storage/a.mp3", "/storage/a.mp3",
            "content%3A%2F%2Fmedia%2F123", "ftp://host/song", "https://", "https:invalid", "")
            .forEach { assertFalse(DownloadManager.isDownloadHttpUrl(it)) }
        assertTrue(DownloadManager.isDownloadHttpUrl("https://cdn.example/track?sig=abc"))
    }

    @Test
    fun onlyVerifiedCopiesCanBePublished() {
        assertTrue(DownloadManager.isVerifiedCopy(500, 500))
        assertFalse(DownloadManager.isVerifiedCopy(500, 499))
        assertFalse(DownloadManager.isVerifiedCopy(500, -1))
        assertFalse(DownloadManager.isVerifiedCopy(0, 0))
        assertFalse(DownloadManager.isVerifiedCopy(10, 11))
    }

    @Test
    fun failedOrMissingRowsCannotCompleteFolder() {
        fun state(total: Int, complete: Int, running: Int) =
            com.varun.obsidian.core.data.local.DownloadFolderCounts(total, complete, running).state
        assertEquals("IDLE", state(0, 0, 0))
        assertEquals("ERROR", state(1, 0, 0))
        assertEquals("ERROR", state(5000, 4999, 0))
        assertEquals("SYNCING", state(10, 8, 1))
        assertEquals("COMPLETED", state(10, 10, 0))
    }

    @Test
    fun invalidResponseBodiesCannotBePublishedAsAudio() {
        for (type in listOf("text/html", "application/json", "application/problem+json",
            "application/vnd.apple.mpegurl", "application/dash+xml", "image/png")) {
            assertFalse(DownloadManager.isAudioResponse(type))
        }
        assertTrue(DownloadManager.isAudioResponse("audio/mp4; codecs=mp4a"))
        assertTrue(DownloadManager.isAudioResponse("application/octet-stream"))
    }

    @Test
    fun errorBodiesWithBinaryContentTypeAreNotAudio() {
        val sample = java.io.File.createTempFile("obs", ".tmp")
        try {
            for (body in listOf("", "ID3", "<html>Access denied</html>", "{\"message\":\"not available\"}")) {
                sample.writeText(body)
                assertFalse(DownloadManager.hasAudioHeader(sample))
            }
            for (prefix in listOf("OggS", "fLaC", "ID3", "RIFF....WAVE", "....ftyp")) {
                sample.writeText(prefix + "0".repeat(100))
                assertTrue(DownloadManager.hasAudioHeader(sample))
            }
        } finally {
            sample.delete()
        }
    }

    @Test
    fun mismatchedRangesAndTruncatedResponsesAreRejected() {
        DownloadManager.validateRange("bytes 100-199/300", 100, 100, 300)
        for (header in listOf(null, "bytes 0-99/300", "bytes 100-149/300", "bytes 100-199/150", "bytes 100-199/301")) {
            assertTrue(runCatching { DownloadManager.validateRange(header, 100, 100, 300) }.isFailure)
        }
    }

    @Test
    fun shortRangeDoesNotPublishIncompleteAudio() {
        assertFalse(DownloadManager.isTransferComplete(true, 300, 100, 100, 200))
        assertTrue(DownloadManager.isTransferComplete(true, 300, 300, 100, 200))
        assertTrue(runCatching { DownloadManager.isTransferComplete(false, 300, 100, 100, 200) }.isFailure)
        assertTrue(runCatching { DownloadManager.isTransferComplete(true, 300, 100, 0, 100) }.isFailure)
    }


    private fun isValidCompletedDownload(path: String, length: Long): Boolean =
        path.isNotBlank() && length > 0

    private fun normalizeFilesystemPath(path: String): String =
        path.removePrefix("file://")

    private fun resolveLocalDownload(path: String): Pair<Boolean, String> {
        val isContentUri = path.startsWith("content://")
        val clean = normalizeFilesystemPath(path)
        val extension = clean.substringAfterLast(".", "").ifBlank { "m4a" }
        return Pair(isContentUri, extension.lowercase())
    }

    private fun resolveExtensionAndMime(codec: String?, isLossless: Boolean?, streamUrl: String): Pair<String, String> {
        val isFlac = codec?.contains("flac", ignoreCase = true) == true ||
            isLossless == true ||
            streamUrl.contains(".flac", ignoreCase = true)
        val isWebmOrOpus = codec?.contains("opus", ignoreCase = true) == true ||
            streamUrl.contains(".webm", ignoreCase = true) ||
            streamUrl.contains(".opus", ignoreCase = true)
        return when {
            isFlac -> "flac" to "audio/flac"
            isWebmOrOpus -> "webm" to "audio/webm"
            else -> "m4a" to "audio/mp4"
        }
    }

    private fun isLosslessCodec(codec: String): Boolean =
        codec.equals("flac", ignoreCase = true) || codec.equals("wav", ignoreCase = true)

    private fun shouldFallbackAlternativeToYouTube(uriString: String, isAlternative: Boolean): Boolean {
        val isLocal = uriString.startsWith("file:") || uriString.startsWith("content:")
        return !isLocal && (isAlternative || uriString.endsWith(".flac"))
    }

    @Test
    fun `detects content URIs from Storage Access Framework`() {
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2FObsidian%2Fsong.flac"
        val (isContent, ext) = resolveLocalDownload(safUri)

        assertTrue(isContent)
        assertEquals("flac", ext)
        assertTrue(isLosslessCodec(ext))
    }

    @Test
    fun `detects standard file paths and file URIs`() {
        val filePath = "/storage/emulated/0/Music/Obsidian Music/Downloads/ATM.m4a"
        val (isContent, ext) = resolveLocalDownload(filePath)

        assertFalse(isContent)
        assertEquals("m4a", ext)
        assertFalse(isLosslessCodec(ext))

        val fileUri = "file:///data/user/0/com.varun.obsidian/files/Obsidian%20Music/Downloads/ATM.webm"
        val (isUriContent, uriExt) = resolveLocalDownload(fileUri)
        assertFalse(isUriContent)
        assertEquals("webm", uriExt)
        assertEquals("/data/user/0/com.varun.obsidian/files/Obsidian%20Music/Downloads/ATM.webm", normalizeFilesystemPath(fileUri))
    }

    @Test
    fun `correctly derives lossless status for various codecs`() {
        assertTrue(isLosslessCodec("flac"))
        assertTrue(isLosslessCodec("FLAC"))
        assertTrue(isLosslessCodec("wav"))
        assertFalse(isLosslessCodec("mp3"))
        assertFalse(isLosslessCodec("m4a"))
        assertFalse(isLosslessCodec("opus"))
        assertFalse(isLosslessCodec("webm"))
    }

    @Test
    fun `maps codecs and URLs to Android SAF-safe extensions and MIME types`() {
        assertEquals("flac" to "audio/flac", resolveExtensionAndMime("flac", true, "https://cdn.example/track.flac"))
        assertEquals("webm" to "audio/webm", resolveExtensionAndMime("opus", false, "https://rr1.googlevideo.com/videoplayback?mime=audio/webm"))
        assertEquals("m4a" to "audio/mp4", resolveExtensionAndMime("m4a", false, "https://rr1.googlevideo.com/videoplayback?mime=audio/mp4"))
    }

    @Test
    fun `rejects HLS and DASH manifests from raw download`() {
        assertTrue(StreamContainer.isManifest("https://example.com/master.m3u8?token=abc"))
        assertTrue(StreamContainer.isManifest("https://example.com/stream.mpd"))
        assertFalse(StreamContainer.isManifest("https://rr1.googlevideo.com/videoplayback?mime=audio/mp4"))
    }

    @Test
    fun `local downloaded flac files never trigger remote YouTube error fallback`() {
        assertFalse(shouldFallbackAlternativeToYouTube("file:///data/user/0/com.varun.obsidian/files/Obsidian%20Music/Downloads/song.flac", isAlternative = false))
        assertFalse(shouldFallbackAlternativeToYouTube("content://com.android.externalstorage.documents/document/song.flac", isAlternative = false))
        assertTrue(shouldFallbackAlternativeToYouTube("https://cdn.example/song.flac", isAlternative = true))
    }

    @Test
    fun `canonical ArtworkKey matches resolution variants for offline artwork lookup`() {
        val thumbUrl = "https://lh3.googleusercontent.com/AbCdEf12345=w120-h120-l90-rj"
        val ultraUrl = "https://lh3.googleusercontent.com/AbCdEf12345=w2048-h2048-l90-rj"
        val keyThumb = ArtworkKey.parse(thumbUrl)?.value
        val keyUltra = ArtworkKey.parse(ultraUrl)?.value
        assertEquals(keyThumb, keyUltra)
    }

    @Test
    fun `only non-empty completed files are eligible for offline playback`() {
        assertTrue(isValidCompletedDownload("/storage/emulated/0/Music/song.flac", 1024))
        assertTrue(isValidCompletedDownload("content://com.android.externalstorage.documents/document/song.m4a", 2048))
        assertFalse(isValidCompletedDownload("", 2048))
        assertFalse(isValidCompletedDownload("/storage/emulated/0/Music/song.flac", 0))
    }

    @Test
    fun `AudioStreamRepository identifies local content, file, and path mediaIds without wrapping as youtube`() {
        assertTrue(AudioStreamRepository.isLocalMediaId("content://media/external/audio/media/89245"))
        assertTrue(AudioStreamRepository.isLocalMediaId("content://com.android.externalstorage.documents/document/song.flac"))
        assertTrue(AudioStreamRepository.isLocalMediaId("file:///storage/emulated/0/Music/song.mp3"))
        assertTrue(AudioStreamRepository.isLocalMediaId("/storage/emulated/0/Music/song.mp3"))
        assertFalse(AudioStreamRepository.isLocalMediaId("dQw4w9WgXcQ"))
        assertFalse(AudioStreamRepository.isLocalMediaId(""))
        assertFalse(AudioStreamRepository.isLocalMediaId(null))
    }

    @Test
    fun `resolveDownloadContainer avoids mislabeling ALAC WAV AIFF and Atmos as flac or webm`() {
        assertEquals(
            "m4a" to "audio/mp4",
            DownloadManager.resolveDownloadContainer(
                StreamFormat(codec = "alac", isLossless = true, bitDepth = 24, sampleRateHz = 96_000),
                "https://cdn.example/track.m4a"
            )
        )
        assertEquals(
            "wav" to "audio/wav",
            DownloadManager.resolveDownloadContainer(
                StreamFormat(codec = "wav", isLossless = true, bitDepth = 24, sampleRateHz = 48_000),
                "https://cdn.example/track.wav"
            )
        )
        assertEquals(
            "aiff" to "audio/aiff",
            DownloadManager.resolveDownloadContainer(
                StreamFormat(codec = "aiff", isLossless = true),
                "https://cdn.example/track.aiff"
            )
        )
        assertEquals(
            "m4a" to "audio/mp4",
            DownloadManager.resolveDownloadContainer(
                StreamFormat(codec = "eac3-joc", isDolbyAtmos = true),
                "https://cdn.example/atmos.mp4"
            )
        )
        assertEquals(
            "eac3" to "audio/eac3",
            DownloadManager.resolveDownloadContainer(
                StreamFormat(codec = "eac3-joc", isDolbyAtmos = true),
                "https://cdn.example/atmos.ec3"
            )
        )
        assertEquals(
            "opus" to "audio/opus",
            DownloadManager.resolveDownloadContainer(
                StreamFormat(codec = "opus", isLossless = false),
                "https://cdn.example/track.opus"
            )
        )
        assertEquals(
            "webm" to "audio/webm",
            DownloadManager.resolveDownloadContainer(
                StreamFormat(codec = "opus", isLossless = false),
                "https://rr1.googlevideo.com/videoplayback?mime=audio/webm"
            )
        )
    }

    @Test
    fun artworkMetadataLookupKey_normalizesCaseWhitespaceAndUnknownArtist() {
        assertEquals(
            "harleys in hawaii|katy perry",
            DownloadRepository.normalizeArtworkLookupKey("  Harleys   In Hawaii ", "Katy  Perry")
        )
        assertEquals(
            "midnight track",
            DownloadRepository.normalizeArtworkLookupKey("Midnight Track", "<unknown>")
        )
        assertEquals(
            "midnight track",
            DownloadRepository.normalizeArtworkLookupKey("Midnight Track", "Unknown Artist")
        )
        assertEquals(
            "title:midnight track",
            DownloadRepository.titleOnlyArtworkLookupKey("  Midnight   Track ")
        )
    }

    @Test
    fun parseContentRangeTotal_handlesStandardWildcardAndInvalidHeaders() {
        assertEquals(2_839_440L, DownloadManager.parseContentRangeTotal("bytes 0-1048575/2839440"))
        assertEquals(1_048_576L, DownloadManager.parseContentRangeTotal("bytes 0-1048575/1048576"))
        assertEquals(null, DownloadManager.parseContentRangeTotal("bytes 0-1048575/*"))
        assertEquals(null, DownloadManager.parseContentRangeTotal(null))
        assertEquals(null, DownloadManager.parseContentRangeTotal(""))
    }

    @Test
    fun downloadManager_guardsRejectedCooldownRangeFallbackAndMobileUserAgent() {
        assertFalse(DownloadManager.DEFAULT_USER_AGENT.contains("Macintosh", ignoreCase = true))
        assertTrue(DownloadManager.DEFAULT_USER_AGENT.contains("Android", ignoreCase = true))
        assertEquals(
            "CustomAgent/1.0",
            DownloadManager.resolveEffectiveUserAgent("https://example.com/a.m4a", mapOf("user-agent" to "CustomAgent/1.0")),
        )
        assertTrue(DownloadManager.shouldFallbackDirectWithoutRange(useRange = true, offset = 0L, responseCode = 403, alreadyTriedDirect = false))
        assertTrue(DownloadManager.shouldFallbackDirectWithoutRange(useRange = true, offset = 0L, responseCode = 400, alreadyTriedDirect = false))
        assertTrue(DownloadManager.shouldFallbackDirectWithoutRange(useRange = true, offset = 0L, responseCode = 416, alreadyTriedDirect = false))
        assertTrue(DownloadManager.shouldFallbackDirectWithoutRange(useRange = true, offset = 0L, responseCode = 501, alreadyTriedDirect = false))
        assertFalse(DownloadManager.shouldFallbackDirectWithoutRange(useRange = true, offset = 1024L, responseCode = 403, alreadyTriedDirect = false))
        assertFalse(DownloadManager.shouldFallbackDirectWithoutRange(useRange = true, offset = 0L, responseCode = 403, alreadyTriedDirect = true))
        assertTrue(DownloadManager.isRefusalStatus(403))
        assertTrue(DownloadManager.isRefusalStatus(404))
        assertTrue(DownloadManager.isRefusalStatus(410))
        assertFalse(DownloadManager.isRefusalStatus(500))
        // Disguised manifests and random 0xFF 0xE0 garbage must be rejected.
        assertEquals(
            DownloadManager.Companion.SniffResult.Manifest,
            DownloadManager.sniffContainer("#EXTM3U\n#EXT-X-VERSION:3".toByteArray(), "application/octet-stream")
        )
        assertEquals(
            DownloadManager.Companion.SniffResult.Manifest,
            DownloadManager.sniffContainer("ï»¿#EXTM3U\n".toByteArray(Charsets.ISO_8859_1), "")
        )
        assertEquals(
            DownloadManager.Companion.SniffResult.Manifest,
            DownloadManager.sniffContainer("<?xml version=\"1.0\"?><MPD></MPD>".toByteArray(), "application/octet-stream")
        )
        assertEquals(null, DownloadManager.sniffContainer(byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0x00, 0x00)))
        assertEquals(null, DownloadManager.sniffContainer(byteArrayOf(0x1A.toByte(), 0x45.toByte(), 0x00, 0x00)))
        assertEquals(
            DownloadManager.Companion.SniffResult.Audio("webm", "audio/webm"),
            DownloadManager.sniffContainer(byteArrayOf(0x1A.toByte(), 0x45.toByte(), 0xDF.toByte(), 0xA3.toByte(), 0x00))
        )
        assertEquals(
            DownloadManager.Companion.SniffResult.Audio("aac", "audio/aac"),
            DownloadManager.sniffContainer(byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50, 0x80.toByte()))
        )
        assertEquals(
            DownloadManager.Companion.SniffResult.Audio("mp3", "audio/mpeg"),
            DownloadManager.sniffContainer(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00))
        )
        assertEquals(
            DownloadManager.Companion.SniffResult.Audio("mp3", "audio/mpeg"),
            DownloadManager.sniffContainer("ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0000".toByteArray(), statedCodec = "flac")
        )
        val now = 500_000L
        assertTrue(DownloadManager.isRejectedCooldownActive(now + DownloadManager.REJECTED_403_COOLDOWN_MS, now))
        assertFalse(DownloadManager.isRejectedCooldownActive(now, now))
        assertEquals(
            com.varun.obsidian.core.data.local.DownloadState.PENDING,
            DownloadManager.resolveFailureDownloadStatus(wifiOnlyAborted = true),
        )
        assertEquals(
            com.varun.obsidian.core.data.local.DownloadState.FAILED,
            DownloadManager.resolveFailureDownloadStatus(wifiOnlyAborted = false),
        )
    }

    @Test
    fun downloadQualitySelection_prefersBestBitrateOpusOr256AacInsteadOfDowngradingTo128M4a() {
        val m4a128 = StreamFormat(codec = "m4a", kbps = 128)
        val opus160 = StreamFormat(codec = "opus", kbps = 160)
        val aac256 = StreamFormat(codec = "m4a", kbps = 256)

        assertEquals(
            opus160,
            AudioStreamRepository.selectStreamForDownloadQuality(
                streams = listOf(m4a128, opus160),
                downloadQuality = com.varun.obsidian.core.download.DownloadQuality.LOSSLESS,
                isMusicContainer = { it.codec == "m4a" || it.codec == "flac" },
                rawBitrateOf = { (it.kbps ?: 128) * 1000 },
            )
        )
        assertEquals(
            opus160,
            AudioStreamRepository.selectStreamForDownloadQuality(
                streams = listOf(m4a128, opus160),
                downloadQuality = com.varun.obsidian.core.download.DownloadQuality.MONOCHROME_LOSSLESS,
                isMusicContainer = { it.codec == "m4a" || it.codec == "flac" },
                rawBitrateOf = { (it.kbps ?: 128) * 1000 },
            )
        )
        assertEquals(
            aac256,
            AudioStreamRepository.selectStreamForDownloadQuality(
                streams = listOf(m4a128, opus160, aac256),
                downloadQuality = com.varun.obsidian.core.download.DownloadQuality.HIGH,
                isMusicContainer = { it.codec == "m4a" || it.codec == "flac" },
                rawBitrateOf = { (it.kbps ?: 128) * 1000 },
            )
        )
        assertEquals(
            m4a128,
            AudioStreamRepository.selectStreamForDownloadQuality(
                streams = listOf(m4a128, opus160),
                downloadQuality = com.varun.obsidian.core.download.DownloadQuality.STANDARD,
                isMusicContainer = { it.codec == "m4a" || it.codec == "flac" },
                rawBitrateOf = { (it.kbps ?: 128) * 1000 },
            )
        )
        assertTrue(
            AudioStreamRepository.syncFallbackBestRequest(
                downloadQuality = com.varun.obsidian.core.download.DownloadQuality.LOSSLESS,
                initialRequest = com.varun.obsidian.core.sources.StreamRequest.Lossless(wantsDolbyAtmos = true),
                dolbyAtmos = true,
            ) is com.varun.obsidian.core.sources.StreamRequest.Best
        )
        assertEquals(
            null,
            AudioStreamRepository.syncFallbackBestRequest(
                downloadQuality = com.varun.obsidian.core.download.DownloadQuality.HIGH,
                initialRequest = com.varun.obsidian.core.sources.StreamRequest.Best(),
                dolbyAtmos = false,
            )
        )
    }
}
