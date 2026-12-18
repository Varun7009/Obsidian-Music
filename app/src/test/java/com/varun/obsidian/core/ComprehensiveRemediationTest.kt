package com.varun.obsidian.core

import com.varun.obsidian.core.audio.AudioQuality
import com.varun.obsidian.core.audio.AudioQualityStore
import com.varun.obsidian.core.audio.FlacStreamInfoParser
import com.varun.obsidian.core.sources.NerdStats
import com.varun.obsidian.core.sources.StreamFormat
import com.varun.obsidian.core.utils.AppDiagnosticManager
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class ComprehensiveRemediationTest {

    @Test
    fun testNerdStatsRecordDecoder() {
        val mediaId = "test-track-123"
        NerdStats.setActiveMediaId(mediaId)
        NerdStats.onSourceStream(
            mediaId,
            StreamFormat(codec = "flac", isLossless = true, bitDepth = 24, sampleRateHz = 96000),
            "Test Provider"
        )
        assertEquals("flac", NerdStats.current.value?.mimeType)

        // Record hardware decoder
        NerdStats.recordDecoder(mediaId, "c2.android.flac.decoder")
        assertEquals("c2.android.flac.decoder", NerdStats.current.value?.decoderName)
        assertEquals(24, NerdStats.current.value?.bitDepth)
        assertEquals(96000, NerdStats.current.value?.sampleRateHz)

        NerdStats.clear(mediaId)
        assertNull(NerdStats.current.value)
    }

    @Test
    fun testAppDiagnosticManagerIgnoresCancellation() {
        AppDiagnosticManager.clearEvents()

        // Record standard events
        AppDiagnosticManager.recordEvent("INFO", "TestTag", "Normal operation started")

        // Spurious cancellation events should be dropped silently
        AppDiagnosticManager.recordEvent(
            "WARN",
            "Obsidian",
            "Operation failed -> Error: JobCancellationException: StandaloneCoroutine was cancelled",
            CancellationException("StandaloneCoroutine was cancelled")
        )

        AppDiagnosticManager.recordEvent(
            "WARN",
            "MainActivity",
            "Update check failed: ForgottenCoroutineScopeException: rememberCoroutineScope left the composition"
        )

        // Spurious coroutine cancellation with nested cause
        AppDiagnosticManager.recordEvent(
            "WARN",
            "HomeNetworkService",
            "Category fetch failed",
            RuntimeException("Wrapper", CancellationException("Scope cancelled"))
        )

        val recorded = AppDiagnosticManager.getRecordedEvents()
        assertEquals("Only non-cancellation events should be recorded in buffer", 1, recorded.size)
        assertEquals("Normal operation started", recorded[0].message)
        assertEquals("TestTag", recorded[0].tag)
    }

    @Test
    fun testAudioQualityStorePublishAndClearWithSourceName() {
        val store = AudioQualityStore()
        val trackId = "flac-song-999"

        store.publish(trackId, AudioQuality.flac(24, 96000, 2, "JioSaavn Lossless"))
        val quality = store.qualityFor(trackId)
        assertNotNull(quality)
        assertEquals("FLAC", quality?.codec)
        assertTrue(quality?.lossless == true)
        assertEquals(24, quality?.bitDepth)
        assertEquals(96000, quality?.sampleRateHz)
        assertEquals(2, quality?.channels)
        assertEquals("JioSaavn Lossless", quality?.sourceName)

        store.clear(trackId)
        assertNull(store.qualityFor(trackId))
    }

    @Test
    fun testFlacStreamInfoParserValid() {
        // Construct valid FLAC STREAMINFO header bytes
        // 4 bytes: "fLaC"
        // 4 bytes: block header (type 0 = STREAMINFO, length = 34)
        // 34 bytes body
        val bout = ByteArrayOutputStream()
        bout.write("fLaC".toByteArray(Charsets.US_ASCII))
        bout.write(0x00) // not last block, type 0
        bout.write(0x00) // len hi
        bout.write(0x00) // len mid
        bout.write(34)   // len lo (34 bytes)

        // 34-byte body:
        // [0..1] min block size = 4096
        // [2..3] max block size = 4096
        // [4..6] min frame size = 0
        // [7..9] max frame size = 0
        val dout = DataOutputStream(bout)
        dout.writeShort(4096)
        dout.writeShort(4096)
        dout.writeByte(0); dout.writeByte(0); dout.writeByte(0)
        dout.writeByte(0); dout.writeByte(0); dout.writeByte(0)

        // Bits: 20b sampleRate (44100 = 0x0AC44) | 3b channels-1 (2 ch -> 1) | 5b bps-1 (16 bit -> 15 = 0x0F) | 36b total samples
        // sampleRate (44100): 0000 1010 1100 0100 0100
        // channels-1 (1): 001
        // bps-1 (15): 01111
        // total samples (say 1000000): 0x00000F4240
        val sampleRate = 44100L
        val channels = 2L
        val bps = 16L
        val totalSamples = 1_000_000L

        val packedBits = ((sampleRate and 0xFFFFFL) shl 44) or
            (((channels - 1) and 0x7L) shl 41) or
            (((bps - 1) and 0x1FL) shl 36) or
            (totalSamples and 0xFFFFFFFFFL)

        dout.writeLong(packedBits)
        // 16 bytes MD5 signature:
        dout.write(ByteArray(16))

        val headerBytes = bout.toByteArray()
        val info = FlacStreamInfoParser.parse(headerBytes)
        assertNotNull(info)
        assertEquals(44100, info?.sampleRateHz)
        assertEquals(2, info?.channels)
        assertEquals(16, info?.bitDepth)
        assertEquals(1_000_000L, info?.totalSamples)
    }

    @Test
    fun testFlacStreamInfoParserCorrupt() {
        val invalidBytes = "RIFF1234WAVEfmt ".toByteArray()
        val info = FlacStreamInfoParser.parse(invalidBytes)
        assertNull(info)
    }
}
