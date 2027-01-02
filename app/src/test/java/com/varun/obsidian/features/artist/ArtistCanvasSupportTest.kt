package com.varun.obsidian.features.artist

import androidx.media3.common.PlaybackException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ArtistCanvasSupportTest {

    @Test fun transientStreamFailuresAreNotPermanentCodecFailures() {
        assertFalse(ArtistCanvasSupport.isPermanentCodecOrFormatError(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, "Timed out"))
        assertTrue(ArtistCanvasSupport.isPermanentCodecOrFormatError(
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES, "2160x2160"))
    }

    @Before
    @After
    fun resetFailedUrls() {
        ArtistCanvasSupport.clearForTest()
    }

    @Test
    fun parseDimensionsAndBlockUnsupportedHighResMotionHevcLoops() {
        val unsupportedUrl =
            "https://mvod.itunes.apple.com/itunes-assets/HLSVideo122/v4/1a/c7/40/1ac7404f-33d3-1874-a443-80adcd5acb79/P836712194_Anull_video_gr698_sdr_2048x2732-.mp4"
        assertEquals(2048 to 2732, ArtistCanvasSupport.parseDimensionsFromUrl(unsupportedUrl))
        assertNull(ArtistCanvasSupport.parseDimensionsFromUrl("https://canvaz.scdn.co/upload/artist/video.mp4"))

        // Simulated device whose HEVC decoder caps below 2048x2732 blocks once and stays blocked
        assertFalse(
            ArtistCanvasSupport.supportsVideoUrl(unsupportedUrl) { w, h -> w <= 1920 && h <= 1920 }
        )
        assertTrue(ArtistCanvasSupport.isBlocked(unsupportedUrl))
        assertFalse(ArtistCanvasSupport.supportsVideoUrl(unsupportedUrl) { _, _ -> true })
    }

    @Test
    fun runtimeCapabilityFailureMarksUrlBlockedAfterFirstAttempt() {
        val hlsUrl = "https://mvod.itunes.apple.com/itunes-assets/master.m3u8"
        assertTrue(ArtistCanvasSupport.supportsVideoUrl(hlsUrl) { _, _ -> true })
        assertTrue(
            ArtistCanvasSupport.isCapabilitiesExceededError(
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                "MediaCodecVideoRenderer error, format_supported=NO_EXCEEDS_CAPABILITIES",
            )
        )
        ArtistCanvasSupport.markFailed(hlsUrl)
        assertTrue(ArtistCanvasSupport.isBlocked(hlsUrl))
        assertFalse(ArtistCanvasSupport.supportsVideoUrl(hlsUrl) { _, _ -> true })
    }

    @Test
    fun decoderMemoryPressureIsTransientButUnsupportedDecoderIsPermanent() {
        for (reason in listOf("NO_MEMORY", "0xfffffff4", "0xfffffff4/NO_MEMORY")) {
            val chain = "Decoder init failed: MediaCodec\$CodecException | Codec reported err $reason"
            for (code in listOf(PlaybackException.ERROR_CODE_UNSPECIFIED, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)) {
                assertTrue(ArtistCanvasSupport.isTransientMemoryError(code, chain))
                assertFalse(ArtistCanvasSupport.isPermanentCodecOrFormatError(code, chain))
            }
        }
        assertTrue(
            ArtistCanvasSupport.isPermanentCodecOrFormatError(
                PlaybackException.ERROR_CODE_UNSPECIFIED,
                "Decoder init failed: c2.qti.vp9.decoder"
            )
        )
    }

    @Test
    fun supportsVideoUrlNonBlocking_usesOnlyCachedStateUntilExplicitMarkFailed() {
        val url = "https://mvod.itunes.apple.com/itunes-assets/P836712194_Anull_video_gr698_sdr_2048x2732-.mp4"
        assertTrue(ArtistCanvasSupport.supportsVideoUrlNonBlocking(url))
        ArtistCanvasSupport.markFailed(url)
        assertFalse(ArtistCanvasSupport.supportsVideoUrlNonBlocking(url))
        assertFalse(ArtistCanvasSupport.supportsVideoUrlNonBlocking(""))
    }
}
