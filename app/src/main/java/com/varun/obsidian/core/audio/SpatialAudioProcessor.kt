package com.varun.obsidian.core.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Mid-side stereo image widening with low-passed cross-feed between channels,
 * running directly inside ExoPlayer's audio processor pipeline.
 *
 * This provides true stereo widening and acoustic depth directly on the PCM audio stream
 * without relying on device-specific OEM AudioEffect bugs or AudioFlinger limits.
 */
@UnstableApi
class SpatialAudioProcessor : BaseAudioProcessor() {

    @Volatile
    var enabled: Boolean = false

    /** How much wider the stereo image gets. 1.0 = untouched. */
    private val widthGain = 2.5f

    /** Makeup attenuation after widening, so the wider side energy doesn't clip. */
    private val outputGain = 0.82f

    /** How much of the delayed, low-passed opposite channel gets mixed back in. */
    private val crossfeedGain = 0.2f

    /** One-pole lowpass factor applied to the cross-fed signal — dulls it, like a far ear would. */
    private val lowpassCoeff = 0.3f

    private var sampleRate: Int = 0
    private var channelCount: Int = 0

    private var delayLeft = FloatArray(0)
    private var delayRight = FloatArray(0)
    private var delayIndex = 0
    private var lowpassLeft = 0f
    private var lowpassRight = 0f

    private var encoding: Int = C.ENCODING_PCM_16BIT

    /**
     * Configures the Float32 DSP engine for [sampleRate] and [channelCount].
     */
    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        if (channelCount != 2 || sampleRate <= 0) {
            delayLeft = FloatArray(0)
            delayRight = FloatArray(0)
            delayIndex = 0
            lowpassLeft = 0f
            lowpassRight = 0f
            return
        }
        val delaySamples = (sampleRate * DELAY_MS / 1000f)
            .roundToInt()
            .coerceAtLeast(1)
        if (delayLeft.size != delaySamples) {
            delayLeft = FloatArray(delaySamples)
            delayRight = FloatArray(delaySamples)
        }
        onFlush()
    }

    /**
     * Processes interleaved Float32 audio samples in [block] in-place.
     * Preserves dynamic headroom without clamping to [-1.0f, +1.0f].
     */
    fun process(block: AudioBlock) {
        if (!enabled || block.frameCount == 0) return
        if (block.channelCount != 2) return // Spatial widening only applies to stereo

        val delaySize = delayLeft.size
        if (delaySize == 0) return

        val totalSamples = block.frameCount * 2
        var idx = 0
        var dIdx = delayIndex
        var lpL = lowpassLeft
        var lpR = lowpassRight

        while (idx < totalSamples) {
            val left = block.samples[idx]
            val right = block.samples[idx + 1]

            val mid = (left + right) * 0.5f
            val side = (left - right) * 0.5f * widthGain
            var widenedLeft = mid + side
            var widenedRight = mid - side

            val delayedRight = delayRight[dIdx]
            val delayedLeft = delayLeft[dIdx]
            lpL += lowpassCoeff * (delayedRight - lpL)
            lpR += lowpassCoeff * (delayedLeft - lpR)
            widenedLeft += lpL * crossfeedGain
            widenedRight += lpR * crossfeedGain

            delayLeft[dIdx] = left
            delayRight[dIdx] = right
            dIdx = (dIdx + 1) % delaySize

            // Headroom is preserved: no clamping to [-1.0f, +1.0f]
            block.samples[idx] = widenedLeft * outputGain
            block.samples[idx + 1] = widenedRight * outputGain
            idx += 2
        }

        delayIndex = dIdx
        lowpassLeft = lpL
        lowpassRight = lpR
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if ((inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) || inputAudioFormat.channelCount != 2) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        this.encoding = inputAudioFormat.encoding
        configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun onFlush() {
        delayLeft.fill(0f)
        delayRight.fill(0f)
        delayIndex = 0
        lowpassLeft = 0f
        lowpassRight = 0f
    }

    override fun onReset() {
        delayLeft = FloatArray(0)
        delayRight = FloatArray(0)
        delayIndex = 0
        lowpassLeft = 0f
        lowpassRight = 0f
        channelCount = 0
        sampleRate = 0
        encoding = C.ENCODING_PCM_16BIT
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!enabled) {
            val remaining = inputBuffer.remaining()
            if (remaining > 0) {
                val outputBuffer = replaceOutputBuffer(remaining)
                outputBuffer.put(inputBuffer)
                outputBuffer.flip()
            }
            return
        }

        val isFloat = encoding == C.ENCODING_PCM_FLOAT
        val bytesPerFrame = if (isFloat) 8 else 4
        val frameCount = inputBuffer.remaining() / bytesPerFrame
        if (frameCount == 0) return
        val outputBuffer = replaceOutputBuffer(frameCount * bytesPerFrame)

        inputBuffer.order(ByteOrder.nativeOrder())
        outputBuffer.order(ByteOrder.nativeOrder())

        val delaySize = delayLeft.size
        if (delaySize == 0) {
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        var dIdx = delayIndex
        var lpL = lowpassLeft
        var lpR = lowpassRight
        val invScale = 1.0f / 32768.0f

        if (isFloat) {
            repeat(frameCount) {
                val left = sanitizeFloat(inputBuffer.float)
                val right = sanitizeFloat(inputBuffer.float)

                val mid = (left + right) * 0.5f
                val side = (left - right) * 0.5f * widthGain
                var widenedLeft = mid + side
                var widenedRight = mid - side

                val delayedRight = delayRight[dIdx]
                val delayedLeft = delayLeft[dIdx]
                lpL += lowpassCoeff * (delayedRight - lpL)
                lpR += lowpassCoeff * (delayedLeft - lpR)
                widenedLeft += lpL * crossfeedGain
                widenedRight += lpR * crossfeedGain

                delayLeft[dIdx] = left
                delayRight[dIdx] = right
                dIdx = (dIdx + 1) % delaySize

                outputBuffer.putFloat(sanitizeFloat(widenedLeft * outputGain))
                outputBuffer.putFloat(sanitizeFloat(widenedRight * outputGain))
            }
        } else {
            repeat(frameCount) {
                val left = inputBuffer.short.toFloat() * invScale
                val right = inputBuffer.short.toFloat() * invScale

                val mid = (left + right) * 0.5f
                val side = (left - right) * 0.5f * widthGain
                var widenedLeft = mid + side
                var widenedRight = mid - side

                val delayedRight = delayRight[dIdx]
                val delayedLeft = delayLeft[dIdx]
                lpL += lowpassCoeff * (delayedRight - lpL)
                lpR += lowpassCoeff * (delayedLeft - lpR)
                widenedLeft += lpL * crossfeedGain
                widenedRight += lpR * crossfeedGain

                delayLeft[dIdx] = left
                delayRight[dIdx] = right
                dIdx = (dIdx + 1) % delaySize

                outputBuffer.putShort(clamp16FromFloat(widenedLeft * outputGain))
                outputBuffer.putShort(clamp16FromFloat(widenedRight * outputGain))
            }
        }

        delayIndex = dIdx
        lowpassLeft = lpL
        lowpassRight = lpR

        outputBuffer.flip()
    }

    /**
     * Signed 16-bit quantization matching [PcmBoundary].
     */
    private fun clamp16FromFloat(f: Float): Short {
        if (f.isNaN()) return 0
        val scaled = f * 32768.0f
        if (scaled <= -32768.0f) return Short.MIN_VALUE
        if (scaled >= 32767.0f) return Short.MAX_VALUE
        return Math.round(scaled).toShort()
    }

    /**
     * Sanitizes floating point samples, converting NaN to 0.0f and clamping infinities to +/-1.0f.
     */
    private fun sanitizeFloat(f: Float): Float {
        if (f.isNaN()) return 0.0f
        if (f == Float.POSITIVE_INFINITY) return 1.0f
        if (f == Float.NEGATIVE_INFINITY) return -1.0f
        return f
    }

    private companion object {
        const val DELAY_MS = 15
    }
}
