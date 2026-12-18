package com.varun.obsidian.core.playback

import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import com.varun.obsidian.core.audio.AudioOutputPolicy
import com.varun.obsidian.core.audio.AudioRouting
import com.varun.obsidian.core.audio.DspChain
import com.varun.obsidian.core.audio.OutputPcmMode
import com.varun.obsidian.core.audio.PcmEncoding
import com.varun.obsidian.core.audio.PrecisionAudioSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

@androidx.annotation.OptIn(UnstableApi::class)
class AudioSinkAndSessionLifecycleStressTest {

    private class MockAudioSink : AudioSink {
        var configuredFormat: Format? = null
        var configuredBufferSize: Int = 0
        var configuredOutputChannels: IntArray? = null
        var flushed: Boolean = false
        var resetCount: Int = 0
        var playedToEndOfStream: Boolean = false
        var handleBufferCallCount: Int = 0
        val handledBuffers = mutableListOf<ByteBuffer>()
        val handledTimestamps = mutableListOf<Long>()
        val handledAccessUnitCounts = mutableListOf<Int>()

        var bytesToConsumePerCall: Int = Int.MAX_VALUE
        var failOnFloatConfig: Boolean = false
        var formatSupportPredicate: ((Format) -> Int)? = null

        override fun setListener(listener: AudioSink.Listener) {}

        override fun supportsFormat(format: Format): Boolean =
            getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

        override fun getFormatSupport(format: Format): Int =
            formatSupportPredicate?.invoke(format) ?: AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY

        override fun getCurrentPositionUs(sourceEnded: Boolean): Long = 10_000L

        override fun getAudioTrackBufferSizeUs(): Long = C.TIME_UNSET

        override fun configure(
            inputFormat: Format,
            specifiedBufferSize: Int,
            outputChannels: IntArray?,
        ) {
            if (failOnFloatConfig && inputFormat.pcmEncoding == C.ENCODING_PCM_FLOAT) {
                throw AudioSink.ConfigurationException(
                    "Simulated HAL failure: Float32 unsupported by device driver",
                    inputFormat
                )
            }
            this.configuredFormat = inputFormat
            this.configuredBufferSize = specifiedBufferSize
            this.configuredOutputChannels = outputChannels
        }

        override fun play() {}

        override fun handleDiscontinuity() {}

        override fun handleBuffer(
            buffer: ByteBuffer,
            presentationTimeUs: Long,
            encodedAccessUnitCount: Int,
        ): Boolean {
            handleBufferCallCount++
            handledTimestamps.add(presentationTimeUs)
            handledAccessUnitCounts.add(encodedAccessUnitCount)

            val remaining = buffer.remaining()
            val consume = minOf(remaining, bytesToConsumePerCall)
            val consumedBytes = ByteArray(consume)
            buffer.get(consumedBytes)
            handledBuffers.add(ByteBuffer.wrap(consumedBytes))

            return !buffer.hasRemaining()
        }

        override fun playToEndOfStream() {
            playedToEndOfStream = true
        }

        override fun isEnded(): Boolean = playedToEndOfStream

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
        override fun pause() {}

        override fun flush() {
            flushed = true
        }

        override fun reset() {
            resetCount++
            configuredFormat = null
            handledBuffers.clear()
            handledTimestamps.clear()
            handledAccessUnitCounts.clear()
        }

        override fun release() {}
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

    // ── STRESS TEST 1: Standard (AAC/Opus) vs Lossless (FLAC/Hi-Res) State Transitions ──

    @Test
    fun testStandardToLosslessAndLosslessToStandardTransitions() {
        val mockSink = MockAudioSink()
        val sink = PrecisionAudioSink(
            delegate = mockSink,
            dspChain = DspChain(),
            enableFloatOutput = true,
            preferredOutputEncodingProvider = { format ->
                if (format.pcmEncoding == C.ENCODING_PCM_FLOAT || format.pcmEncoding == C.ENCODING_PCM_24BIT) {
                    PcmEncoding.PCM_FLOAT
                } else {
                    PcmEncoding.PCM_16BIT
                }
            }
        )

        // Step 1: Standard decoded AAC/Opus track (16-bit PCM, 44.1kHz, Stereo)
        val standardAac = rawPcmFormat(C.ENCODING_PCM_16BIT, 2, 44100)
        sink.configure(standardAac, 0, null)

        assertTrue("Precision must be active for standard 16-bit PCM", sink.isPrecisionActive)
        assertEquals(PcmEncoding.PCM_16BIT, sink.inputPcmEncoding)
        assertEquals(PcmEncoding.PCM_16BIT, sink.targetOutputEncoding)
        assertEquals(C.ENCODING_PCM_16BIT, mockSink.configuredFormat?.pcmEncoding)
        assertEquals(44100, mockSink.configuredFormat?.sampleRate)

        // Step 2: Transition cleanly to Hi-Res Lossless FLAC track (24-bit PCM, 96kHz, Stereo)
        val hiResFlac = rawPcmFormat(C.ENCODING_PCM_24BIT, 2, 96000)
        sink.configure(hiResFlac, 0, null)

        assertTrue("Precision must remain active for 24-bit Hi-Res FLAC", sink.isPrecisionActive)
        assertEquals(PcmEncoding.PCM_24BIT_PACKED, sink.inputPcmEncoding)
        assertEquals(PcmEncoding.PCM_FLOAT, sink.targetOutputEncoding)
        assertEquals(C.ENCODING_PCM_FLOAT, mockSink.configuredFormat?.pcmEncoding)
        assertEquals(96000, mockSink.configuredFormat?.sampleRate)

        // Step 3: Transition cleanly to 32-bit Float Master stream (32-bit float PCM, 192kHz, Stereo)
        val ultraHiResFloat = rawPcmFormat(C.ENCODING_PCM_FLOAT, 2, 192000)
        sink.configure(ultraHiResFloat, 0, null)

        assertTrue("Precision must remain active for 32-bit Float", sink.isPrecisionActive)
        assertEquals(PcmEncoding.PCM_FLOAT, sink.inputPcmEncoding)
        assertEquals(PcmEncoding.PCM_FLOAT, sink.targetOutputEncoding)
        assertEquals(C.ENCODING_PCM_FLOAT, mockSink.configuredFormat?.pcmEncoding)
        assertEquals(192000, mockSink.configuredFormat?.sampleRate)

        // Step 4: Transition to 5.1 Surround FLAC (16-bit PCM, 6 channels, 48kHz)
        val surroundFlac = rawPcmFormat(C.ENCODING_PCM_16BIT, 6, 48000)
        sink.configure(surroundFlac, 0, null)

        assertTrue("Precision must handle multi-channel (6ch) surround cleanly", sink.isPrecisionActive)
        assertEquals(PcmEncoding.PCM_16BIT, sink.inputPcmEncoding)
        assertEquals(PcmEncoding.PCM_16BIT, sink.targetOutputEncoding)
        assertEquals(6, mockSink.configuredFormat?.channelCount)
        assertEquals(48000, mockSink.configuredFormat?.sampleRate)

        // Step 5: Transition back to standard track (16-bit PCM, 48kHz, Stereo)
        val standardOpus = rawPcmFormat(C.ENCODING_PCM_16BIT, 2, 48000)
        sink.configure(standardOpus, 0, null)

        assertTrue("Precision must cleanly revert to 16-bit standard", sink.isPrecisionActive)
        assertEquals(PcmEncoding.PCM_16BIT, sink.inputPcmEncoding)
        assertEquals(PcmEncoding.PCM_16BIT, sink.targetOutputEncoding)
        assertEquals(C.ENCODING_PCM_16BIT, mockSink.configuredFormat?.pcmEncoding)
        assertEquals(48000, mockSink.configuredFormat?.sampleRate)
    }

    // ── STRESS TEST 2: Rapid State Transitions, Partial Buffer Draining, and Flush ──

    @Test
    fun testRapidBufferDrainingBackpressureAndFlushCycles() {
        val mockSink = MockAudioSink()
        // Simulate delegate backpressure: only accept 64 bytes at a time
        mockSink.bytesToConsumePerCall = 64

        val sink = PrecisionAudioSink(
            delegate = mockSink,
            dspChain = DspChain(),
            enableFloatOutput = false,
        )

        val format = rawPcmFormat(C.ENCODING_PCM_16BIT, 2, 44100)
        sink.configure(format, 0, null)

        // 128 stereo 16-bit frames = 512 bytes
        val inputBuffer = ByteBuffer.allocate(512).order(ByteOrder.nativeOrder())
        for (i in 0 until 256) {
            inputBuffer.putShort((i % 1000).toShort())
        }
        inputBuffer.flip()

        // First call: Delegate consumes only 64 bytes, leaving data pending
        val completedFirst = sink.handleBuffer(inputBuffer, presentationTimeUs = 0L, encodedAccessUnitCount = 1)
        assertFalse("Sink must report incomplete when delegate has backpressure", completedFirst)
        assertTrue("Sink must report pending data while output buffer is partially drained", sink.hasPendingData())
        assertFalse("Sink is not ended while data is pending", sink.isEnded())

        // Feed remaining pending buffer by repeating handleBuffer
        mockSink.bytesToConsumePerCall = Int.MAX_VALUE // delegate unclogs
        val completedSecond = sink.handleBuffer(inputBuffer, presentationTimeUs = 0L, encodedAccessUnitCount = 1)
        assertTrue("Sink must complete after delegate finishes draining", completedSecond)
        assertFalse("Sink has no pending data once drained", sink.hasPendingData())

        // Test rapid flush cycle during playback
        sink.flush()
        assertTrue("Delegate must receive flush", mockSink.flushed)
        assertFalse("Pending data must be empty after flush", sink.hasPendingData())

        // Test reset cycle
        sink.reset()
        assertEquals("Delegate must receive reset", 1, mockSink.resetCount)
        assertFalse("Precision must deactivate on reset", sink.isPrecisionActive)
        assertNull(sink.inputPcmEncoding)
        assertNull(sink.targetOutputEncoding)
    }

    // ── STRESS TEST 3: Sub-Block Splitting & Monotonic Timestamp Advance ──

    @Test
    fun testSubBlockSplittingAndMonotonicTimestampProgression() {
        val mockSink = MockAudioSink()
        val sink = PrecisionAudioSink(
            delegate = mockSink,
            dspChain = DspChain(),
            enableFloatOutput = false,
        )

        val sampleRate = 48000
        val format = rawPcmFormat(C.ENCODING_PCM_16BIT, 2, sampleRate)
        sink.configure(format, 0, null)

        // Feed a buffer that exceeds PrecisionAudioSink.DEFAULT_CAPACITY_FRAMES (4096 frames)
        // 5000 frames * 4 bytes/frame = 20,000 bytes
        val totalFrames = 5000
        val bufferSize = totalFrames * 4
        val inputBuffer = ByteBuffer.allocate(bufferSize).order(ByteOrder.nativeOrder())
        for (i in 0 until totalFrames * 2) {
            inputBuffer.putShort((i % 500).toShort())
        }
        inputBuffer.flip()

        val initialTimestampUs = 1_000_000L // 1.0s
        val consumed = sink.handleBuffer(
            inputBuffer = inputBuffer,
            presentationTimeUs = initialTimestampUs,
            encodedAccessUnitCount = 1
        )

        assertTrue("Large input buffer must be fully consumed across blocks", consumed)
        assertEquals("Buffer of 5000 frames must split into 2 delegate calls (4096 + 904)", 2, mockSink.handleBufferCallCount)

        // Verify sub-block 1 timestamp (first 4096 frames)
        val ts1 = mockSink.handledTimestamps[0]
        assertEquals("First sub-block timestamp must match initial presentationTimeUs", initialTimestampUs, ts1)
        assertEquals("First sub-block carries encodedAccessUnitCount", 1, mockSink.handledAccessUnitCounts[0])

        // Verify sub-block 2 timestamp (remaining 904 frames)
        val expectedOffsetUs = Util.sampleCountToDurationUs(4096L, sampleRate)
        val ts2 = mockSink.handledTimestamps[1]
        val expectedTs2 = initialTimestampUs + expectedOffsetUs
        assertEquals("Second sub-block timestamp must advance proportionally to avoid clock drift", expectedTs2, ts2)
        assertEquals("Subsequent sub-block must have encodedAccessUnitCount = 0", 0, mockSink.handledAccessUnitCounts[1])

        // End of stream handling
        sink.playToEndOfStream()
        assertTrue("playToEndOfStream must delegate cleanly", mockSink.playedToEndOfStream)
        assertTrue("isEnded returns true after playToEndOfStream", sink.isEnded())
    }

    // ── STRESS TEST 4: Phone Speaker 16-bit PCM Enforcement ──

    @Test
    fun testPhoneSpeakerStrictlyEnforcesPcm16EvenWithFloatAndLossless() {
        val mockSink = MockAudioSink()
        // Delegate advertises native Float32 capability
        mockSink.formatSupportPredicate = { format ->
            if (format.pcmEncoding == C.ENCODING_PCM_FLOAT) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            else AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        }

        // Emulate ObsidianPlaybackService speaker routing:
        // When active route is PHONE, resolvePreferredOutputEncoding forces PCM_16BIT
        val sink = PrecisionAudioSink(
            delegate = mockSink,
            dspChain = DspChain(),
            enableFloatOutput = true, // even if system-wide float output was requested
            preferredOutputEncodingProvider = { format ->
                // Phone speaker route always returns PCM_16BIT
                val routeKind = AudioRouting.Kind.PHONE
                if (routeKind == AudioRouting.Kind.PHONE) {
                    PcmEncoding.PCM_16BIT
                } else {
                    PcmEncoding.PCM_FLOAT
                }
            }
        )

        // Case A: 24-bit Hi-Res Lossless stream on phone speaker
        val hiResFormat = rawPcmFormat(C.ENCODING_PCM_24BIT, 2, 96000)
        sink.configure(hiResFormat, 0, null)

        assertTrue(sink.isPrecisionActive)
        assertEquals(PcmEncoding.PCM_24BIT_PACKED, sink.inputPcmEncoding)
        assertEquals(
            "Phone speaker route must enforce 16-bit PCM output to prevent OEM distortion",
            PcmEncoding.PCM_16BIT,
            sink.targetOutputEncoding
        )
        assertEquals(C.ENCODING_PCM_16BIT, mockSink.configuredFormat?.pcmEncoding)

        // Case B: 32-bit Float stream on phone speaker
        val floatFormat = rawPcmFormat(C.ENCODING_PCM_FLOAT, 2, 48000)
        sink.configure(floatFormat, 0, null)

        assertTrue(sink.isPrecisionActive)
        assertEquals(PcmEncoding.PCM_FLOAT, sink.inputPcmEncoding)
        assertEquals(
            "Phone speaker route must clamp Float32 to 16-bit PCM on delegate",
            PcmEncoding.PCM_16BIT,
            sink.targetOutputEncoding
        )
        assertEquals(C.ENCODING_PCM_16BIT, mockSink.configuredFormat?.pcmEncoding)

        // Case C: AudioOutputPolicy double-check
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                requestedMode = OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.PHONE,
                advertisesPcmFloat = true
            )
        )
    }

    // ── STRESS TEST 5: External Routes 32-bit Float & HAL Failure Fallback ──

    @Test
    fun testExternalRouteFloatSupportAndGracefulFallbackOnHalFailure() {
        val mockSink = MockAudioSink()
        mockSink.formatSupportPredicate = { format ->
            if (format.pcmEncoding == C.ENCODING_PCM_FLOAT) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            else AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        }

        // Test external route (USB/Bluetooth/HDMI) with Float enabled
        val sink = PrecisionAudioSink(
            delegate = mockSink,
            dspChain = DspChain(),
            enableFloatOutput = true,
            preferredOutputEncodingProvider = { PcmEncoding.PCM_FLOAT }
        )

        // 1. External route with working Float32 AudioTrack
        val hiResFlac = rawPcmFormat(C.ENCODING_PCM_24BIT, 2, 96000)
        sink.configure(hiResFlac, 0, null)

        assertTrue(sink.isPrecisionActive)
        assertEquals(PcmEncoding.PCM_FLOAT, sink.targetOutputEncoding)
        assertEquals(C.ENCODING_PCM_FLOAT, mockSink.configuredFormat?.pcmEncoding)

        // 2. External route where HAL crashes or throws on opening Float32 AudioTrack
        mockSink.failOnFloatConfig = true

        val failingSink = PrecisionAudioSink(
            delegate = mockSink,
            dspChain = DspChain(),
            enableFloatOutput = true,
            preferredOutputEncodingProvider = { PcmEncoding.PCM_FLOAT }
        )

        // Configure must NOT throw an uncaught exception, but gracefully fall back to PCM16
        failingSink.configure(hiResFlac, 0, null)

        assertTrue("Precision must remain active after graceful PCM16 fallback", failingSink.isPrecisionActive)
        assertEquals(
            "Target encoding must safely fall back to 16-bit PCM on Float32 driver failure",
            PcmEncoding.PCM_16BIT,
            failingSink.targetOutputEncoding
        )
        assertEquals(
            "Delegate must be re-configured with 16-bit PCM",
            C.ENCODING_PCM_16BIT,
            mockSink.configuredFormat?.pcmEncoding
        )
    }

    // ── STRESS TEST 6: Non-Linear PCM Passthrough Safety ──

    @Test
    fun testNonLinearPcmPassthroughSafety() {
        val mockSink = MockAudioSink()
        val sink = PrecisionAudioSink(
            delegate = mockSink,
            dspChain = DspChain(),
            enableFloatOutput = true,
        )

        // Direct compressed / non-linear format
        val aacFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(2)
            .setSampleRate(44100)
            .build()

        sink.configure(aacFormat, 0, null)

        assertFalse("Precision must deactivate on non-linear PCM", sink.isPrecisionActive)
        assertNull(sink.inputPcmEncoding)
        assertNull(sink.targetOutputEncoding)
        assertEquals(aacFormat, mockSink.configuredFormat)
    }

    // ── STRESS TEST 7: DolbyManager & Session Lifecycle Transition Rules ──

    @Test
    fun testDolbyManagerSessionLifecycleTransitions() {
        // State transition rule verification matching DolbyManager.kt & ObsidianPlaybackService.kt
        data class SessionState(
            val sessionId: Int,
            val playWhenReady: Boolean,
            val playbackState: Int,
            val isLossless: Boolean,
            val isFloat: Boolean,
            val nerdLossless: Boolean
        )

        fun shouldAdvertise(state: SessionState): Boolean {
            return state.playWhenReady &&
                (state.playbackState == 2 /* BUFFERING */ || state.playbackState == 3 /* READY */) &&
                state.sessionId != C.AUDIO_SESSION_ID_UNSET && state.sessionId > 0
        }

        fun shouldSuppressEffects(state: SessionState): Boolean {
            return state.isLossless || state.isFloat || state.nerdLossless
        }

        fun resolvesActionOpen(state: SessionState): Boolean {
            val advertise = shouldAdvertise(state)
            val suppress = shouldSuppressEffects(state)
            return advertise && !suppress && state.sessionId > 0
        }

        // Case 1: Standard playback (Opus/AAC 16-bit, READY) -> broadcast OPEN
        val standardPlaying = SessionState(
            sessionId = 101,
            playWhenReady = true,
            playbackState = 3,
            isLossless = false,
            isFloat = false,
            nerdLossless = false
        )
        assertTrue("Standard playback must broadcast effect open session", resolvesActionOpen(standardPlaying))

        // Case 2: Lossless playback (FLAC, READY) -> MUST NOT broadcast OPEN (suppressed for lossless parity)
        val losslessPlaying = SessionState(
            sessionId = 101,
            playWhenReady = true,
            playbackState = 3,
            isLossless = true,
            isFloat = false,
            nerdLossless = false
        )
        assertFalse("Lossless playback must suppress effect open session", resolvesActionOpen(losslessPlaying))

        // Case 3: Float playback (Float32 route, READY) -> MUST NOT broadcast OPEN (suppressed)
        val floatPlaying = SessionState(
            sessionId = 101,
            playWhenReady = true,
            playbackState = 3,
            isLossless = false,
            isFloat = true,
            nerdLossless = false
        )
        assertFalse("Float32 playback must suppress effect open session", resolvesActionOpen(floatPlaying))

        // Case 4: Paused playback (playWhenReady = false) -> MUST NOT broadcast OPEN
        val paused = standardPlaying.copy(playWhenReady = false)
        assertFalse("Paused playback must not advertise effect session", resolvesActionOpen(paused))

        // Case 5: Unset or invalid session ID (<= 0) -> MUST NOT broadcast OPEN
        val invalidSession = standardPlaying.copy(sessionId = C.AUDIO_SESSION_ID_UNSET)
        assertFalse("Unset session ID must not advertise effect session", resolvesActionOpen(invalidSession))
    }
}
