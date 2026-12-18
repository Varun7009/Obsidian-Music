package com.varun.obsidian.core.audio

import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

@androidx.annotation.OptIn(UnstableApi::class)
class PrecisionAudioSinkTest {

    private class FakeAudioSink : AudioSink {
        var configuredFormat: Format? = null
        var configuredBufferSize: Int = 0
        var configuredOutputChannels: IntArray? = null
        private var sinkListener: AudioSink.Listener? = null
        var flushed: Boolean = false
        var resetCount: Int = 0
        var discontinuityHandled: Boolean = false
        var playedToEndOfStream: Boolean = false
        var isEndedReturn: Boolean = false
        var hasPendingDataReturn: Boolean = false

        var bytesToConsumePerCall: Int = Int.MAX_VALUE
        var lastHandledBuffer: ByteBuffer? = null
        var handleBufferCallCount: Int = 0
        var lastPresentationTimeUs: Long = C.TIME_UNSET
        var lastEncodedAccessUnitCount: Int = 0

        var supportsFormatReturn: Boolean = true
        var supportsFormatPredicate: ((Format) -> Boolean)? = null
        var formatSupportReturn: Int = AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        var formatSupportPredicate: ((Format) -> Int)? = null
        var onConfigureAttempt: ((Format) -> Unit)? = null

        override fun setListener(listener: AudioSink.Listener) {
            this.sinkListener = listener
        }

        override fun supportsFormat(format: Format): Boolean {
            return supportsFormatPredicate?.invoke(format) ?: supportsFormatReturn
        }

        override fun getFormatSupport(format: Format): Int =
            formatSupportPredicate?.invoke(format) ?: formatSupportReturn

        override fun getCurrentPositionUs(sourceEnded: Boolean): Long = 0L

        override fun getAudioTrackBufferSizeUs(): Long = C.TIME_UNSET

        override fun configure(
            inputFormat: Format,
            specifiedBufferSize: Int,
            outputChannels: IntArray?,
        ) {
            onConfigureAttempt?.invoke(inputFormat)
            this.configuredFormat = inputFormat
            this.configuredBufferSize = specifiedBufferSize
            this.configuredOutputChannels = outputChannels
        }

        override fun play() {}

        override fun handleDiscontinuity() {
            discontinuityHandled = true
        }

        override fun handleBuffer(
            buffer: ByteBuffer,
            presentationTimeUs: Long,
            encodedAccessUnitCount: Int,
        ): Boolean {
            handleBufferCallCount++
            lastHandledBuffer = buffer
            lastPresentationTimeUs = presentationTimeUs
            lastEncodedAccessUnitCount = encodedAccessUnitCount

            val remaining = buffer.remaining()
            val consume = minOf(remaining, bytesToConsumePerCall)
            buffer.position(buffer.position() + consume)

            return !buffer.hasRemaining()
        }

        override fun playToEndOfStream() {
            playedToEndOfStream = true
        }

        override fun isEnded(): Boolean = isEndedReturn

        override fun hasPendingData(): Boolean = hasPendingDataReturn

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
        }

        override fun release() {}
    }

    private fun rawFormat(pcmEncoding: Int, channelCount: Int = 2, sampleRate: Int = 44100): Format =
        Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(pcmEncoding)
            .setChannelCount(channelCount)
            .setSampleRate(sampleRate)
            .build()

    @Test
    fun `precision mode activates for 16-bit linear PCM and outputs 16-bit PCM when float disabled`() {
        val fakeSink = FakeAudioSink()
        val sink = PrecisionAudioSink(
            delegate = fakeSink,
            dspChain = DspChain(),
            enableFloatOutput = false,
        )

        val input = rawFormat(C.ENCODING_PCM_16BIT)
        sink.configure(input, 0, null)

        assertTrue("Precision should be active for 16-bit PCM", sink.isPrecisionActive)
        assertEquals(PcmEncoding.PCM_16BIT, sink.inputPcmEncoding)
        assertEquals(PcmEncoding.PCM_16BIT, sink.targetOutputEncoding)
        assertEquals(C.ENCODING_PCM_16BIT, fakeSink.configuredFormat?.pcmEncoding)
    }

    @Test
    fun `precision mode activates for 24-bit linear PCM and outputs float when float enabled`() {
        val fakeSink = FakeAudioSink()
        fakeSink.formatSupportPredicate = { format ->
            if (format.pcmEncoding == C.ENCODING_PCM_FLOAT) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            else AudioSink.SINK_FORMAT_UNSUPPORTED
        }
        val sink = PrecisionAudioSink(
            delegate = fakeSink,
            dspChain = DspChain(),
            enableFloatOutput = true,
        )

        val input = rawFormat(C.ENCODING_PCM_24BIT)
        sink.configure(input, 0, null)

        assertTrue(sink.isPrecisionActive)
        assertEquals(PcmEncoding.PCM_24BIT_PACKED, sink.inputPcmEncoding)
        assertEquals(PcmEncoding.PCM_FLOAT, sink.targetOutputEncoding)
        assertEquals(C.ENCODING_PCM_FLOAT, fakeSink.configuredFormat?.pcmEncoding)
    }

    @Test
    fun `preferredOutputEncodingProvider forces 16-bit PCM even when float output is enabled (speaker path parity)`() {
        val fakeSink = FakeAudioSink()
        fakeSink.formatSupportPredicate = { AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY }

        val sink = PrecisionAudioSink(
            delegate = fakeSink,
            dspChain = DspChain(),
            enableFloatOutput = true,
            preferredOutputEncodingProvider = { PcmEncoding.PCM_16BIT },
        )

        val input = rawFormat(C.ENCODING_PCM_24BIT)
        sink.configure(input, 0, null)

        assertTrue(sink.isPrecisionActive)
        assertEquals(PcmEncoding.PCM_24BIT_PACKED, sink.inputPcmEncoding)
        assertEquals(
            "Speaker route must force 16-bit output to prevent AudioFlinger downsampling crackles",
            PcmEncoding.PCM_16BIT,
            sink.targetOutputEncoding,
        )
        assertEquals(C.ENCODING_PCM_16BIT, fakeSink.configuredFormat?.pcmEncoding)
    }

    @Test
    fun `handleBuffer correctly processes PCM frames through DSP and drains to delegate`() {
        val fakeSink = FakeAudioSink()
        val sink = PrecisionAudioSink(
            delegate = fakeSink,
            dspChain = DspChain(),
            enableFloatOutput = false,
        )

        val input = rawFormat(C.ENCODING_PCM_16BIT, channelCount = 2, sampleRate = 44100)
        sink.configure(input, 0, null)

        // 4 stereo frames = 8 samples = 16 bytes
        val buffer = ByteBuffer.allocate(16).order(ByteOrder.nativeOrder())
        buffer.putShort(100.toShort())
        buffer.putShort((-100).toShort())
        buffer.putShort(200.toShort())
        buffer.putShort((-200).toShort())
        buffer.putShort(300.toShort())
        buffer.putShort((-300).toShort())
        buffer.putShort(400.toShort())
        buffer.putShort((-400).toShort())
        buffer.flip()

        val consumed = sink.handleBuffer(buffer, 0L, 1)
        assertTrue("Buffer should be fully consumed by sink", consumed)
        assertEquals("Delegate should have received handleBuffer call", 1, fakeSink.handleBufferCallCount)
        assertNotNull(fakeSink.lastHandledBuffer)
        assertEquals(0, fakeSink.lastHandledBuffer?.remaining())
    }

    @Test
    fun `non-PCM format falls through to fallback mode without activating precision DSP`() {
        val fakeSink = FakeAudioSink()
        val sink = PrecisionAudioSink(
            delegate = fakeSink,
            dspChain = DspChain(),
            enableFloatOutput = true,
        )

        val encodedFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(2)
            .setSampleRate(44100)
            .build()
        sink.configure(encodedFormat, 0, null)

        assertFalse("Precision must not activate on encoded non-linear PCM", sink.isPrecisionActive)
        assertEquals(encodedFormat, fakeSink.configuredFormat)
    }

    @Test
    fun `bit-perfect mode passes matching 16-bit PCM zero-copy untouched even at full scale`() {
        val fakeSink = FakeAudioSink()
        val sink = PrecisionAudioSink(
            delegate = fakeSink,
            dspChain = DspChain(),
            enableFloatOutput = false,
            preferredOutputEncodingProvider = { PcmEncoding.PCM_16BIT },
            isBitPerfectEnabled = { true },
        )

        val input = rawFormat(C.ENCODING_PCM_16BIT, channelCount = 2, sampleRate = 44100)
        sink.configure(input, 0, null)

        // Include full-scale peak (32767 / -32768) that LoudnessProcessor limiter would alter if active
        val buffer = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putShort(Short.MAX_VALUE)
        buffer.putShort(Short.MIN_VALUE)
        buffer.putShort(12345.toShort())
        buffer.putShort((-12345).toShort())
        buffer.flip()

        val consumed = sink.handleBuffer(buffer, 1000L, 1)
        assertTrue(consumed)
        assertSame("Bit-perfect passthrough must forward original ByteBuffer zero-copy", buffer, fakeSink.lastHandledBuffer)
        assertTrue(AudioOutputStatus.current.value.outputExact)
        assertEquals("Bit-Exact Bypass", AudioOutputStatus.current.value.dspFormat)
    }

    @Test
    fun `bit-perfect mode configures direct 24-bit packed output and passes zero-copy when delegate supports it`() {
        val fakeSink = FakeAudioSink()
        fakeSink.formatSupportPredicate = { AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY }
        val configuredTargets = mutableListOf<PcmEncoding>()

        val sink = PrecisionAudioSink(
            delegate = fakeSink,
            dspChain = DspChain(),
            enableFloatOutput = true,
            preferredOutputEncodingProvider = { PcmEncoding.PCM_24BIT_PACKED },
            isBitPerfectEnabled = { true },
            onTargetConfigured = { _, enc -> configuredTargets.add(enc) },
        )

        val input = rawFormat(C.ENCODING_PCM_24BIT, channelCount = 2, sampleRate = 96000)
        sink.configure(input, 0, null)

        assertEquals(PcmEncoding.PCM_24BIT_PACKED, sink.targetOutputEncoding)
        assertEquals(C.ENCODING_PCM_24BIT, fakeSink.configuredFormat?.pcmEncoding)
        assertEquals(listOf(PcmEncoding.PCM_24BIT_PACKED), configuredTargets)
        assertTrue(AudioOutputStatus.current.value.outputExact)

        val buffer = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        repeat(12) { idx -> buffer.put((idx + 1).toByte()) }
        buffer.flip()

        assertTrue(sink.handleBuffer(buffer, 2000L, 1))
        assertSame(buffer, fakeSink.lastHandledBuffer)
    }

    @Test
    fun `zero-copy passthrough pins same buffer across delegate backpressure even if filter toggles mid-drain`() {
        val fakeSink = FakeAudioSink().apply { bytesToConsumePerCall = 4 }
        var bitPerfect = true
        val sink = PrecisionAudioSink(
            delegate = fakeSink,
            dspChain = DspChain(),
            enableFloatOutput = false,
            preferredOutputEncodingProvider = { PcmEncoding.PCM_16BIT },
            isBitPerfectEnabled = { bitPerfect },
        )

        val input = rawFormat(C.ENCODING_PCM_16BIT, channelCount = 2, sampleRate = 48000)
        sink.configure(input, 0, null)

        val buffer = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putShort(100).putShort(200).putShort(300).putShort(400)
        buffer.flip()

        assertFalse(sink.handleBuffer(buffer, 1000L, 1))
        assertEquals(4, buffer.remaining())

        // Flip bit-perfect passthrough eligibility off between backpressure retries
        bitPerfect = false

        assertTrue(sink.handleBuffer(buffer, 1000L, 1))
        assertFalse(buffer.hasRemaining())
        assertSame("Same pinned zero-copy buffer must finish draining on zero-copy path", buffer, fakeSink.lastHandledBuffer)
    }

    @Test
    fun `onTargetConfigured invokes only after delegate configure succeeds on fallback`() {
        val events = mutableListOf<String>()
        val fakeSink = FakeAudioSink().apply {
            formatSupportPredicate = { AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY }
            onConfigureAttempt = { fmt ->
                events.add("delegate:${fmt.pcmEncoding}")
                if (fmt.pcmEncoding == C.ENCODING_PCM_24BIT || fmt.pcmEncoding == C.ENCODING_PCM_FLOAT) {
                    throw AudioSink.ConfigurationException("Unsupported", fmt)
                }
            }
        }
        val configuredTargets = mutableListOf<PcmEncoding>()

        val sink = PrecisionAudioSink(
            delegate = fakeSink,
            dspChain = DspChain(),
            enableFloatOutput = true,
            preferredOutputEncodingProvider = { PcmEncoding.PCM_24BIT_PACKED },
            isBitPerfectEnabled = { true },
            onTargetConfigured = { _, enc ->
                events.add("callback:$enc")
                configuredTargets.add(enc)
            },
        )

        val input = rawFormat(C.ENCODING_PCM_24BIT, channelCount = 2, sampleRate = 96000)
        sink.configure(input, 0, null)

        assertEquals(listOf(PcmEncoding.PCM_16BIT), configuredTargets)
        assertEquals(
            listOf(
                "delegate:${C.ENCODING_PCM_24BIT}",
                "delegate:${C.ENCODING_PCM_FLOAT}",
                "delegate:${C.ENCODING_PCM_16BIT}",
                "callback:${PcmEncoding.PCM_16BIT}",
            ),
            events,
        )
    }
}
