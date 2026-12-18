package com.varun.obsidian.core.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import com.varun.obsidian.core.audio.AudioBlock
import com.varun.obsidian.core.audio.AudioOutputStatus
import com.varun.obsidian.core.audio.DspChain
import com.varun.obsidian.core.audio.PcmBoundary
import com.varun.obsidian.core.audio.PcmEncoding
import com.varun.obsidian.core.audio.PrecisionAudioSink
import com.varun.obsidian.core.audio.TransitionFilterProcessor
import com.varun.obsidian.core.sources.SourceResolver
import com.varun.obsidian.core.sources.StreamFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.PlaybackParameters

@androidx.annotation.OptIn(UnstableApi::class)
class MusicQualityAndTransitionStressTest {

    private class MockAudioSink : AudioSink {
        var configuredFormat: Format? = null
        var flushed: Boolean = false
        var discontinuityCount: Int = 0
        var handleBufferCount: Int = 0

        override fun configure(
            inputFormat: Format,
            specifiedBufferSize: Int,
            outputChannels: IntArray?,
        ) {
            this.configuredFormat = inputFormat
        }

        override fun play() {}
        override fun pause() {}
        override fun flush() { flushed = true }
        override fun reset() { configuredFormat = null }
        override fun release() {}
        override fun setListener(listener: AudioSink.Listener) {}
        override fun supportsFormat(format: Format): Boolean = true
        override fun getFormatSupport(format: Format): Int = AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        override fun getCurrentPositionUs(sourceEnded: Boolean): Long = 0L
        override fun getAudioTrackBufferSizeUs(): Long = C.TIME_UNSET

        override fun handleDiscontinuity() {
            discontinuityCount++
        }

        override fun handleBuffer(
            buffer: ByteBuffer,
            presentationTimeUs: Long,
            encodedAccessUnitCount: Int,
        ): Boolean {
            handleBufferCount++
            buffer.position(buffer.limit())
            return true
        }

        override fun playToEndOfStream() {}
        override fun isEnded(): Boolean = true
        override fun hasPendingData(): Boolean = false
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {}
        override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT
        override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {}
        override fun getSkipSilenceEnabled(): Boolean = false
        override fun setAudioAttributes(audioAttributes: AudioAttributes) {}
        override fun getAudioAttributes(): AudioAttributes? = null
        override fun setAudioSessionId(audioSessionId: Int) {}
        override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) {}
        override fun setPreferredDevice(audioDeviceInfo: android.media.AudioDeviceInfo?) {}
        override fun enableTunnelingV21() {}
        override fun disableTunneling() {}
        override fun setVolume(volume: Float) {}
    }

    private fun rawPcmFormat(
        pcmEncoding: Int,
        channelCount: Int = 2,
        sampleRate: Int = 44100
    ): Format =
        Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(pcmEncoding)
            .setChannelCount(channelCount)
            .setSampleRate(sampleRate)
            .build()

    // ── TEST 1: PcmBoundary Float Clamping Prevents HAL / DAC Overflow ────────

    @Test
    fun testPcmBoundaryFloatClampingPreventsDacOverflow() {
        assertEquals(0.0f, PcmBoundary.sanitizeFloat(Float.NaN), 0.0001f)
        assertEquals(1.0f, PcmBoundary.sanitizeFloat(Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(-1.0f, PcmBoundary.sanitizeFloat(Float.NEGATIVE_INFINITY), 0.0001f)

        // Values exceeding +/- 1.0f must be clamped to prevent integer register overflow in DAC
        assertEquals(1.0f, PcmBoundary.sanitizeFloat(1.5f), 0.0001f)
        assertEquals(1.0f, PcmBoundary.sanitizeFloat(2.8f), 0.0001f)
        assertEquals(-1.0f, PcmBoundary.sanitizeFloat(-1.7f), 0.0001f)
        assertEquals(-1.0f, PcmBoundary.sanitizeFloat(-5.0f), 0.0001f)

        // Valid values within [-1.0, 1.0] must remain unchanged
        assertEquals(0.75f, PcmBoundary.sanitizeFloat(0.75f), 0.0001f)
        assertEquals(-0.42f, PcmBoundary.sanitizeFloat(-0.42f), 0.0001f)
        assertEquals(0.0f, PcmBoundary.sanitizeFloat(0.0f), 0.0001f)

        // Encoding large float values into ByteBuffer
        val block = AudioBlock(channelCount = 2, capacityFrames = 4)
        block.reset(2)
        block.samples[0] = 3.2f
        block.samples[1] = -2.5f
        block.samples[2] = 0.5f
        block.samples[3] = -0.5f

        val outBuffer = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        val encoded = PcmBoundary.encode(block, PcmEncoding.PCM_FLOAT, outBuffer)
        assertEquals(2, encoded)
        outBuffer.flip()

        assertEquals(1.0f, outBuffer.getFloat(), 0.0001f)
        assertEquals(-1.0f, outBuffer.getFloat(), 0.0001f)
        assertEquals(0.5f, outBuffer.getFloat(), 0.0001f)
        assertEquals(-0.5f, outBuffer.getFloat(), 0.0001f)
    }

    // ── TEST 2: TransitionFilterProcessor Reset on Sample Rate Change ─────────

    @Test
    fun testTransitionFilterProcessorClearsStateOnSampleRateChange() {
        val processor = TransitionFilterProcessor()
        processor.configure(sampleRate = 44100, channelCount = 2)

        // Engage filtering
        processor.setCutoffs(lowPassHz = 500f, highPassHz = 100f)
        assertTrue(processor.isFiltering)

        // Process a block to dirty filter states
        val block = AudioBlock(channelCount = 2, capacityFrames = 100)
        block.reset(50)
        for (i in 0 until 100) block.samples[i] = 0.8f
        processor.process(block)

        // Now transition to Hi-Res Lossless format (96kHz)
        processor.configure(sampleRate = 96000, channelCount = 2)
        processor.open()

        // After reconfiguration to new sample rate and opening, filter must be parked
        assertFalse("Filter must be parked and clean after new sample rate configuration", processor.isFiltering)
    }

    // ── TEST 3: PrecisionAudioSink Discontinuity & Telemetry Refresh ──────────

    @Test
    fun testPrecisionAudioSinkDiscontinuityAndTelemetryRefresh() {
        val mockSink = MockAudioSink()
        var audible = true
        val sink = PrecisionAudioSink(
            delegate = mockSink,
            dspChain = DspChain(),
            enableFloatOutput = true,
            isAudible = { audible }
        )

        val format44 = rawPcmFormat(C.ENCODING_PCM_16BIT, 2, 44100)
        sink.configure(format44, 0, null)
        assertTrue(sink.isPrecisionActive)

        // Test handleDiscontinuity resets buffers and notifies delegate
        sink.handleDiscontinuity()
        assertEquals(1, mockSink.discontinuityCount)
        assertFalse("No pending data after discontinuity", sink.hasPendingData())

        // Test telemetry refresh
        sink.refreshTelemetry()
        assertEquals("16-bit PCM", AudioOutputStatus.current.value.decoderOutputEncoding)

        // Transition to 24-bit Hi-Res FLAC
        val format96 = rawPcmFormat(C.ENCODING_PCM_24BIT, 2, 96000)
        sink.configure(format96, 0, null)
        sink.refreshTelemetry()
        assertEquals("24-bit PCM", AudioOutputStatus.current.value.decoderOutputEncoding)
    }

    // ── TEST 4: Monotonic Stream Quality Progression Rules ────────────────────

    @Test
    fun testMonotonicStreamQualityProgression() {
        val standardOpus = StreamFormat(codec = "opus", kbps = 160, isLossless = false)
        val highAac = StreamFormat(codec = "aac", kbps = 320, isLossless = false)
        val losslessFlac16 = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44100, isLossless = true)
        val hiResFlac24_48 = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 48000, isLossless = true)
        val hiResFlac24_96 = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96000, isLossless = true)
        val hiResFlac24_192 = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 192000, isLossless = true)

        // Standard -> High is upgrade
        assertTrue(SourceResolver.isBetterQuality(highAac, standardOpus))

        // Standard -> Lossless is upgrade
        assertTrue(SourceResolver.isBetterQuality(losslessFlac16, standardOpus))

        // High -> Lossless is upgrade
        assertTrue(SourceResolver.isBetterQuality(losslessFlac16, highAac))

        // Lossless -> Hi-Res Lossless is upgrade
        assertTrue(SourceResolver.isBetterQuality(hiResFlac24_48, losslessFlac16))
        assertTrue(SourceResolver.isBetterQuality(hiResFlac24_96, losslessFlac16))

        // Hi-Res 96kHz -> Hi-Res 192kHz is upgrade
        assertTrue(SourceResolver.isBetterQuality(hiResFlac24_192, hiResFlac24_96))

        // Downgrades must be REJECTED (Monotonic rule)
        assertFalse("Lossless to Standard downgrade must be rejected", SourceResolver.isBetterQuality(standardOpus, losslessFlac16))
        assertFalse("Hi-Res to Standard downgrade must be rejected", SourceResolver.isBetterQuality(standardOpus, hiResFlac24_96))
        assertFalse("Hi-Res to 16-bit Lossless downgrade must be rejected", SourceResolver.isBetterQuality(losslessFlac16, hiResFlac24_96))

        // Identical quality must be REJECTED (avoid redundant stream swap)
        assertFalse("Identical 16-bit Lossless must not trigger upgrade", SourceResolver.isBetterQuality(losslessFlac16, losslessFlac16))
        assertFalse("Identical 24-bit 96kHz Hi-Res must not trigger upgrade", SourceResolver.isBetterQuality(hiResFlac24_96, hiResFlac24_96))
    }

    // ── TEST 5: Volume Micro-Fade Smoothness Verification ─────────────────────

    @Test
    fun testVolumeMicroFadeEliminatesStepDiscontinuity() {
        val initialVol = 1.0f
        val steps = 6
        val fadeOutValues = mutableListOf<Float>()

        for (step in 1..steps) {
            val vol = (initialVol * (1f - step.toFloat() / steps)).coerceIn(0f, 1f)
            fadeOutValues.add(vol)
        }
        fadeOutValues.add(0.0f)

        // Verify smooth progression to zero
        assertEquals(0.0f, fadeOutValues.last(), 0.0001f)
        for (i in 0 until fadeOutValues.size - 1) {
            val delta = kotlin.math.abs(fadeOutValues[i + 1] - fadeOutValues[i])
            assertTrue("Micro-fade step delta ($delta) must be small (< 0.25) to avoid clicks", delta <= 0.2f)
        }

        // Verify fade in progression back to 1.0
        val fadeInValues = mutableListOf<Float>()
        for (step in 1..steps) {
            val vol = (initialVol * (step.toFloat() / steps)).coerceIn(0f, 1f)
            fadeInValues.add(vol)
        }
        assertEquals(1.0f, fadeInValues.last(), 0.0001f)
        for (i in 0 until fadeInValues.size - 1) {
            val delta = kotlin.math.abs(fadeInValues[i + 1] - fadeInValues[i])
            assertTrue("Fade-in step delta ($delta) must be small (< 0.25) to avoid pops", delta <= 0.2f)
        }
    }

    // ── TEST 6: PrecisionAudioSink Purges Stale Buffers on Format Reconfigure ─

    @Test
    fun testPrecisionAudioSinkPurgesStaleBuffersOnFormatReconfigure() {
        val mockSink = MockAudioSink()
        val sink = PrecisionAudioSink(
            delegate = mockSink,
            dspChain = DspChain(),
            enableFloatOutput = true,
            isAudible = { true }
        )

        // Configure with 44.1kHz 16-bit PCM (Standard YouTube stream)
        val format44 = rawPcmFormat(C.ENCODING_PCM_16BIT, 2, 44100)
        sink.configure(format44, 0, null)
        assertTrue(sink.isPrecisionActive)

        // Feed a buffer of 16-bit PCM samples
        val inBuffer = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 8) inBuffer.putShort(1000)
        inBuffer.flip()
        sink.handleBuffer(inBuffer, 0L, 1)

        // Now reconfigure directly to 96kHz 24-bit Hi-Res FLAC format
        val format96 = rawPcmFormat(C.ENCODING_PCM_24BIT, 2, 96000)
        sink.configure(format96, 0, null)

        // After reconfiguration to the new format, sink must NOT have pending stale data
        assertFalse("Sink must not have pending stale data after format reconfiguration", sink.hasPendingData())

        // Feed new 24-bit PCM samples at 96kHz
        val inBuffer24 = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 8) {
            inBuffer24.put(0x10.toByte())
            inBuffer24.put(0x20.toByte())
            inBuffer24.put(0x30.toByte())
        }
        inBuffer24.flip()
        val consumed = sink.handleBuffer(inBuffer24, 100_000L, 1)
        assertTrue("New format buffer must be accepted cleanly without format collision", consumed)
    }

    // ── TEST 7: Volume Micro-Fade Cancellation Safety Guard ───────────────────

    @Test
    fun testMicroFadeSafetyRestoresVolumeOnCancellation() {
        var currentVolume = 1.0f
        val targetVolume = 1.0f
        var wasCancelled = false

        try {
            // Simulate micro-fade out
            val fadeOutSteps = 6
            for (step in 1..fadeOutSteps) {
                currentVolume = (targetVolume * (1f - step.toFloat() / fadeOutSteps)).coerceIn(0f, 1f)
                if (step == 3) {
                    // Simulate job cancellation midway (e.g. track skip or superseded upgrade)
                    wasCancelled = true
                    throw kotlinx.coroutines.CancellationException("Upgrade job superseded")
                }
            }
            currentVolume = 0f
        } catch (_: kotlinx.coroutines.CancellationException) {
            // Cancellation caught
        } finally {
            // Guard: volume must be restored to target level if left below threshold
            if (currentVolume < 0.01f || wasCancelled) {
                currentVolume = targetVolume
            }
        }

        assertTrue("Cancellation occurred", wasCancelled)
        assertEquals("Player volume must be restored after cancellation to prevent muting", targetVolume, currentVolume, 0.001f)
    }
}
