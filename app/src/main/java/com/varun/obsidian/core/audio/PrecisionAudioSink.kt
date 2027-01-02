package com.varun.obsidian.core.audio

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.varun.obsidian.BuildConfig
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong

/**
 * Precision audio sink intercepting decoder PCM buffers before Media3's internal
 * processing pipeline can bypass custom DSP or cause buffer underruns/timestamp drift.
 *
 * Architecture:
 * - In Precision Mode (for all supported linear PCM sources):
 *   decoder PCM -> PcmBoundary.decode -> AudioBlock (Float32) -> DspChain (Spatial)
 *   -> PcmBoundary.encode -> delegate [DefaultAudioSink].
 *   Internal DSP precision and AudioTrack output precision are independent:
 *   - Float-capable route ([enableFloatOutput] is true and the delegate opens float natively):
 *     encodes to Float32 PCM -> delegate [DefaultAudioSink] (configured for Float32).
 *   - PCM16-only route ([enableFloatOutput] is false or unsupported by route/hardware):
 *     encodes to PCM16 -> delegate [DefaultAudioSink] (configured for PCM16).
 *
 *   Downstream, custom processors are excluded from [DefaultAudioSink]'s internal processor chain,
 *   guaranteeing ZERO duplicate processing, while SilenceSkipping and Sonic processors remain functional.
 *
 * - In Fallback/Legacy Mode (for non-linear PCM sources): decoder buffers pass straight through.
 *
 * Threading & Buffer Contract:
 * - Steady-state execution avoids heap allocations by reusing an audio-thread-owned [AudioBlock]
 *   and a native-order [outputByteBuffer].
 * - Partial delegate consumption is fully supported: when [delegate] returns false, the exact same
 *   [outputByteBuffer] instance is retained and drained on subsequent ticks before accepting new input.
 * - Sub-block timestamps are advanced proportionally so Media3's clock check never drifts.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class PrecisionAudioSink(
    private val delegate: AudioSink,
    val dspChain: DspChain,
    private val enableFloatOutput: Boolean,
    private val preferredOutputEncodingProvider: ((Format) -> PcmEncoding?)? = null,
    /**
     * Whether this sink is the one the listener can currently hear.
     * Only the audible one writes telemetry to prevent idle standby resets from clobbering active stats.
     */
    private val isAudible: () -> Boolean = { true },
    private val isBitPerfectEnabled: () -> Boolean = { false },
    private val onTargetConfigured: ((Format, PcmEncoding) -> Unit)? = null,
) : ForwardingAudioSink(delegate) {

    /** Whether the precision Float32 DSP path is currently active for the configured format. */
    var isPrecisionActive: Boolean = false
        private set

    /** The PCM encoding format of the incoming decoder buffers when precision mode is active. */
    var inputPcmEncoding: PcmEncoding? = null
        private set

    /** The target PCM encoding format written to [delegate] when precision mode is active. */
    var targetOutputEncoding: PcmEncoding? = null
        private set

    /** The format passed to the most recent [configure] invocation. */
    var activeFormat: Format? = null
        private set

    private var processCounter: Long = 0L

    /** Sample rate of the configured format, for timestamping split sub-blocks. */
    private var configuredSampleRate: Int = 0

    private var audioBlock: AudioBlock = AudioBlock(
        channelCount = AudioBlock.DEFAULT_CHANNELS,
        capacityFrames = DEFAULT_CAPACITY_FRAMES,
    )

    private var outputByteBuffer: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())

    private var pendingPresentationTimeUs: Long = C.TIME_UNSET
    private var pendingAccessUnitCount: Int = 0
    private var pendingZeroCopyBuffer: ByteBuffer? = null

    /**
     * Frames already emitted from the decoder buffer currently being drained,
     * and the timestamp that identifies it.
     */
    private var timestampedInputTimeUs: Long = C.TIME_UNSET
    private var framesEmittedForInput: Long = 0L

    /** Whether audio has flowed since the last flush. */
    private var streaming = false

    /** End of the last block the DSP chain processed, in the renderer's timebase. */
    private var processedEndUs: Long = C.TIME_UNSET

    private val configureCounter = AtomicLong(0L)
    private val buffersReceivedCounter = AtomicLong(0L)
    private val lastBufferElapsedMs = AtomicLong(0L)

    @Volatile
    private var configuredMimeType: String? = null

    @Volatile
    private var configuredSampleRateSnapshot: Int = 0

    @Volatile
    private var configuredChannelCountSnapshot: Int = 0

    data class AudioOutputSnapshot(
        val configureCount: Long,
        val buffersReceived: Long,
        val lastBufferElapsedMs: Long,
        val configuredMimeType: String?,
        val configuredSampleRateHz: Int,
        val configuredChannelCount: Int,
    )

    /** Thread-safe monotonic telemetry snapshot used to verify real decoded PCM output. */
    fun audioOutputSnapshot(): AudioOutputSnapshot = AudioOutputSnapshot(
        configureCount = configureCounter.get(),
        buffersReceived = buffersReceivedCounter.get(),
        lastBufferElapsedMs = lastBufferElapsedMs.get(),
        configuredMimeType = configuredMimeType,
        configuredSampleRateHz = configuredSampleRateSnapshot,
        configuredChannelCount = configuredChannelCountSnapshot,
    )

    override fun configure(
        inputFormat: Format,
        specifiedBufferSize: Int,
        outputChannels: IntArray?,
    ) {
        activeFormat = inputFormat
        configuredMimeType = inputFormat.sampleMimeType
        configuredSampleRateSnapshot = inputFormat.sampleRate
        configuredChannelCountSnapshot = inputFormat.channelCount
        configureCounter.incrementAndGet()
        processedEndUs = C.TIME_UNSET
        pendingPresentationTimeUs = C.TIME_UNSET
        pendingAccessUnitCount = 0
        pendingZeroCopyBuffer = null
        timestampedInputTimeUs = C.TIME_UNSET
        framesEmittedForInput = 0L
        streaming = false
        outputByteBuffer.clear()
        outputByteBuffer.flip()
        audioBlock.clear()
        if (isPrecisionActive) {
            dspChain.flush()
        }

        if (shouldActivatePrecision(inputFormat)) {
            val encoding = mapToPcmEncoding(inputFormat.pcmEncoding)
            if (encoding != null) {
                val sampleRate = inputFormat.sampleRate
                val channelCount = inputFormat.channelCount

                // 1. Configure the Float32 DSP chain
                dspChain.configure(sampleRate, channelCount)

                // 2. Ensure internal buffers are sized for max frames and channel count
                ensureBuffers(channelCount)
                configuredSampleRate = sampleRate

                // 3. Determine target output encoding and configure delegate sink with safe fallback
                val floatFormat = inputFormat.buildUpon()
                    .setPcmEncoding(C.ENCODING_PCM_FLOAT)
                    .build()
                val pcm16Format = inputFormat.buildUpon()
                    .setPcmEncoding(C.ENCODING_PCM_16BIT)
                    .build()

                val targetEncoding = resolveTargetEncoding(
                    preferred = preferredOutputEncodingProvider?.invoke(inputFormat),
                    inputFormat = inputFormat,
                    floatFormat = floatFormat,
                )

                val fallbackOrder = buildList {
                    add(targetEncoding)
                    if (targetEncoding == PcmEncoding.PCM_24BIT_PACKED && floatIsNative(floatFormat)) {
                        add(PcmEncoding.PCM_FLOAT)
                    }
                    if (targetEncoding != PcmEncoding.PCM_16BIT) {
                        add(PcmEncoding.PCM_16BIT)
                    }
                }
                for (candidate in fallbackOrder) {
                    val candidateFormat = when (candidate) {
                        PcmEncoding.PCM_16BIT -> pcm16Format
                        PcmEncoding.PCM_FLOAT -> floatFormat
                        else -> inputFormat.buildUpon().setPcmEncoding(candidate.toMedia3PcmEncoding()).build()
                    }
                    if (tryConfigureDelegate(candidateFormat, encoding, candidate, specifiedBufferSize, outputChannels)) {
                        return
                    }
                }
                isPrecisionActive = false
                inputPcmEncoding = null
                targetOutputEncoding = null
            }
        }

        // Fallback / legacy mode: forward configuration unchanged.
        isPrecisionActive = false
        inputPcmEncoding = null
        targetOutputEncoding = null
        if (isAudible()) {
            com.varun.obsidian.core.sources.NerdStats.recordDecodedPcmFormat(
                inputFormat.sampleRate,
                inputFormat.channelCount,
            )
            AudioOutputStatus.publishOutputExactness(exact = false, detail = null)
            AudioOutputStatus.publishDsp(
                decoderOutputEncoding = inputFormat.pcmEncoding.takeIf { Util.isEncodingLinearPcm(it) }?.let { encodingLabel(it) },
                dspFormat = "None (Passthrough)",
                dspAvailable = false,
            )
        }
        delegate.configure(inputFormat, specifiedBufferSize, outputChannels)
        logConfig(
            precisionActive = false,
            inputEncoding = inputFormat.pcmEncoding.toString(),
            sampleRate = inputFormat.sampleRate,
            channelCount = inputFormat.channelCount,
            targetOutputEncoding = "NONE",
            enableFloatOutput = enableFloatOutput,
            delegateEncoding = inputFormat.pcmEncoding,
        )
    }

    override fun handleBuffer(
        inputBuffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        if (inputBuffer.hasRemaining()) {
            buffersReceivedCounter.incrementAndGet()
            val nowMs = try {
                android.os.SystemClock.elapsedRealtime()
            } catch (_: RuntimeException) {
                0L
            }
            if (nowMs > 0L) lastBufferElapsedMs.set(nowMs)
        }
        if (!isPrecisionActive) {
            return delegate.handleBuffer(inputBuffer, presentationTimeUs, encodedAccessUnitCount)
        }

        val inEncoding = inputPcmEncoding ?: return delegate.handleBuffer(
            inputBuffer,
            presentationTimeUs,
            encodedAccessUnitCount,
        )
        val outEncoding = targetOutputEncoding ?: return delegate.handleBuffer(
            inputBuffer,
            presentationTimeUs,
            encodedAccessUnitCount,
        )

        val channelCount = audioBlock.channelCount
        val bytesPerFrame = inEncoding.bytesPerFrame(channelCount)
        if (bytesPerFrame <= 0) return true
        streaming = true

        // 1. Drain pending output from previous cycle if delegate had backpressure
        if (outputByteBuffer.hasRemaining()) {
            val consumed = delegate.handleBuffer(
                outputByteBuffer,
                pendingPresentationTimeUs,
                pendingAccessUnitCount,
            )
            if (!consumed || outputByteBuffer.hasRemaining()) {
                // Delegate still busy; backpressure to renderer
                return false
            }
        }

        // 2. Output buffer is drained; process available input in blocks.
        //    A decoder buffer larger than the block capacity is split, and each
        //    sub-block carries its own timestamp: handing the delegate the same
        //    presentation time for every piece makes its expected-position check
        //    drift by one block each time, and past 200ms of accumulated drift it
        //    raises UnexpectedDiscontinuityException and resyncs the clock.
        if (presentationTimeUs != timestampedInputTimeUs) {
            timestampedInputTimeUs = presentationTimeUs
            framesEmittedForInput = 0L
        }
        val activeZeroCopyBuffer = pendingZeroCopyBuffer
        if (activeZeroCopyBuffer != null && activeZeroCopyBuffer !== inputBuffer) {
            pendingZeroCopyBuffer = null
        }

        if (activeZeroCopyBuffer === inputBuffer || canZeroCopyPassthrough(inEncoding, outEncoding)) {
            if (inputBuffer.remaining() < bytesPerFrame) {
                inputBuffer.position(inputBuffer.limit())
                pendingZeroCopyBuffer = null
                return true
            }
            val startPos = inputBuffer.position()
            val blockTimeUs = advanceTimestamp(presentationTimeUs, framesEmittedForInput)
            val blockAccessUnits = if (framesEmittedForInput == 0L) encodedAccessUnitCount else 0
            val consumed = delegate.handleBuffer(
                inputBuffer,
                blockTimeUs,
                blockAccessUnits,
            )
            val consumedFrames = ((inputBuffer.position() - startPos).coerceAtLeast(0) / bytesPerFrame).toLong()
            if (consumedFrames > 0L) {
                framesEmittedForInput += consumedFrames
                if (blockTimeUs != C.TIME_UNSET && configuredSampleRate > 0) {
                    processedEndUs = blockTimeUs + Util.sampleCountToDurationUs(consumedFrames, configuredSampleRate)
                }
            }
            if (!consumed) {
                if (inputBuffer.hasRemaining()) {
                    pendingZeroCopyBuffer = inputBuffer
                } else {
                    pendingZeroCopyBuffer = null
                }
                return false
            }
            if (inputBuffer.remaining() in 1 until bytesPerFrame) {
                inputBuffer.position(inputBuffer.limit())
            }
            val fullyDrained = !inputBuffer.hasRemaining()
            pendingZeroCopyBuffer = if (fullyDrained) null else inputBuffer
            return fullyDrained
        }

        while (inputBuffer.remaining() >= bytesPerFrame) {
            val availableFrames = inputBuffer.remaining() / bytesPerFrame
            if (availableFrames <= 0) break

            val framesToRead = minOf(availableFrames, audioBlock.capacityFrames)
            val decodedFrames = PcmBoundary.decode(
                inputBuffer = inputBuffer,
                encoding = inEncoding,
                destinationBlock = audioBlock,
                maxFrames = framesToRead,
            )
            if (decodedFrames <= 0) break

            if (BuildConfig.DEBUG) {
                processCounter++
                if (processCounter == 1L || processCounter % 500L == 0L) {
                    try {
                        val count = processCounter
                        val active = isPrecisionActive
                        val inEnc = inEncoding.name
                        val outEnc = outEncoding.name
                        val frames = decodedFrames
                        Log.d(
                            TAG,
                            "handleBuffer() #$count precisionActive=$active inEnc=$inEnc outEnc=$outEnc frames=$frames",
                        )
                    } catch (_: Throwable) {
                    }
                }
            }

            // Process normalized Float32 samples through custom DSP chain
            dspChain.process(audioBlock)

            // Encode processed samples to target PCM output buffer (Float32 or PCM16)
            outputByteBuffer.clear()
            PcmBoundary.encode(
                sourceBlock = audioBlock,
                encoding = outEncoding,
                outputBuffer = outputByteBuffer,
            )
            outputByteBuffer.flip()

            val blockTimeUs = advanceTimestamp(presentationTimeUs, framesEmittedForInput)
            if (blockTimeUs != C.TIME_UNSET && configuredSampleRate > 0) {
                processedEndUs = blockTimeUs + Util.sampleCountToDurationUs(decodedFrames.toLong(), configuredSampleRate)
            }
            val blockAccessUnits = if (framesEmittedForInput == 0L) encodedAccessUnitCount else 0
            pendingPresentationTimeUs = blockTimeUs
            pendingAccessUnitCount = blockAccessUnits
            framesEmittedForInput += decodedFrames

            val consumed = delegate.handleBuffer(
                outputByteBuffer,
                blockTimeUs,
                blockAccessUnits,
            )

            if (!consumed || outputByteBuffer.hasRemaining()) {
                // Delegate could not accept all output frames in this cycle
                return false
            }
        }

        // Drop any incomplete trailing frame bytes so we don't stall
        if (inputBuffer.remaining() in 1 until bytesPerFrame) {
            inputBuffer.position(inputBuffer.limit())
        }

        return !inputBuffer.hasRemaining() && !outputByteBuffer.hasRemaining()
    }

    /** [presentationTimeUs] moved on by [frames], or left alone when the rate is unknown. */
    private fun advanceTimestamp(presentationTimeUs: Long, frames: Long): Long {
        if (frames <= 0L || configuredSampleRate <= 0 || presentationTimeUs == C.TIME_UNSET) {
            return presentationTimeUs
        }
        return presentationTimeUs + Util.sampleCountToDurationUs(frames, configuredSampleRate)
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        if (streaming) dspChain.onStreamBoundary()
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val position = super.getCurrentPositionUs(sourceEnded)
        val processed = processedEndUs
        if (position != AudioSink.CURRENT_POSITION_NOT_SET && processed != C.TIME_UNSET) {
            dspChain.transition.leadUs = (processed - position).coerceAtLeast(0L)
        }
        return position
    }

    override fun flush() {
        processedEndUs = C.TIME_UNSET
        dspChain.transition.leadUs = 0L
        streaming = false
        outputByteBuffer.clear()
        outputByteBuffer.flip()
        audioBlock.clear()
        pendingPresentationTimeUs = C.TIME_UNSET
        pendingAccessUnitCount = 0
        pendingZeroCopyBuffer = null
        timestampedInputTimeUs = C.TIME_UNSET
        framesEmittedForInput = 0L
        if (isPrecisionActive) {
            dspChain.flush()
        }
        delegate.flush()
    }

    override fun reset() {
        processedEndUs = C.TIME_UNSET
        dspChain.transition.leadUs = 0L
        streaming = false
        processCounter = 0L
        outputByteBuffer.clear()
        outputByteBuffer.flip()
        audioBlock.clear()
        pendingPresentationTimeUs = C.TIME_UNSET
        pendingAccessUnitCount = 0
        pendingZeroCopyBuffer = null
        timestampedInputTimeUs = C.TIME_UNSET
        framesEmittedForInput = 0L
        if (isPrecisionActive) {
            dspChain.reset()
        }
        isPrecisionActive = false
        inputPcmEncoding = null
        targetOutputEncoding = null
        activeFormat = null
        configuredMimeType = null
        configuredSampleRateSnapshot = 0
        configuredChannelCountSnapshot = 0
        configuredSampleRate = 0
        if (isAudible()) {
            AudioOutputStatus.publishOutputExactness(exact = false, detail = null)
            AudioOutputStatus.publishDsp(
                decoderOutputEncoding = null,
                dspFormat = "Float32",
                dspAvailable = true,
            )
        }
        delegate.reset()
    }

    override fun handleDiscontinuity() {
        processedEndUs = C.TIME_UNSET
        pendingPresentationTimeUs = C.TIME_UNSET
        pendingAccessUnitCount = 0
        pendingZeroCopyBuffer = null
        timestampedInputTimeUs = C.TIME_UNSET
        framesEmittedForInput = 0L
        streaming = false
        outputByteBuffer.clear()
        outputByteBuffer.flip()
        audioBlock.clear()
        if (isPrecisionActive) {
            dspChain.flush()
        }
        delegate.handleDiscontinuity()
    }

    /**
     * Re-publishes telemetry to [AudioOutputStatus] for the currently active format and encoding.
     * Called when a player transitions to audible/active role to ensure the UI badge and DSP status
     * reflect the active format without waiting for a re-configure.
     */
    fun refreshTelemetry() {
        if (!isAudible()) return
        val inEncoding = inputPcmEncoding
        val outEncoding = targetOutputEncoding
        if (isPrecisionActive && inEncoding != null && outEncoding != null) {
            publishTelemetry(inEncoding, outEncoding)
        } else {
            val format = activeFormat
            AudioOutputStatus.publishOutputExactness(exact = false, detail = null)
            AudioOutputStatus.publishDsp(
                decoderOutputEncoding = format?.pcmEncoding?.takeIf { Util.isEncodingLinearPcm(it) }?.let { encodingLabel(it) },
                dspFormat = "None (Passthrough)",
                dspAvailable = false,
            )
        }
    }

    override fun playToEndOfStream() {
        if (isPrecisionActive && outputByteBuffer.hasRemaining()) {
            delegate.handleBuffer(outputByteBuffer, pendingPresentationTimeUs, pendingAccessUnitCount)
        }
        delegate.playToEndOfStream()
    }

    override fun isEnded(): Boolean {
        if (isPrecisionActive && outputByteBuffer.hasRemaining()) {
            return false
        }
        return delegate.isEnded()
    }

    override fun hasPendingData(): Boolean {
        if (isPrecisionActive && outputByteBuffer.hasRemaining()) {
            return true
        }
        return delegate.hasPendingData()
    }

    override fun supportsFormat(format: Format): Boolean =
        getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    /**
     * How well this sink can carry [format].
     */
    override fun getFormatSupport(format: Format): Int {
        if (shouldActivatePrecision(format)) {
            val pcm16Format = format.buildUpon()
                .setPcmEncoding(C.ENCODING_PCM_16BIT)
                .build()
            val floatFormat = format.buildUpon()
                .setPcmEncoding(C.ENCODING_PCM_FLOAT)
                .build()
            val pcm16Playable =
                delegate.getFormatSupport(pcm16Format) != AudioSink.SINK_FORMAT_UNSUPPORTED
            val floatIsNative = floatIsNative(floatFormat)

            if (format.pcmEncoding == C.ENCODING_PCM_FLOAT) {
                return when {
                    floatIsNative -> AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
                    pcm16Playable -> AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING
                    else -> AudioSink.SINK_FORMAT_UNSUPPORTED
                }
            }
            if (floatIsNative || pcm16Playable) {
                // PrecisionAudioSink natively consumes every supported linear PCM input
                // encoding (Float32, PCM16, PCM24, PCM32) straight into its canonical
                // Float32 AudioBlock, without requiring Media3 to transcode first.
                return AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            }
        }
        return delegate.getFormatSupport(format)
    }

    private fun tryConfigureDelegate(
        delegateFormat: Format,
        inEncoding: PcmEncoding,
        targetEncoding: PcmEncoding,
        specifiedBufferSize: Int,
        outputChannels: IntArray?,
    ): Boolean {
        return try {
            delegate.configure(delegateFormat, specifiedBufferSize, outputChannels)
            if (isAudible()) {
                onTargetConfigured?.invoke(delegateFormat, targetEncoding)
            }
            inputPcmEncoding = inEncoding
            targetOutputEncoding = targetEncoding
            isPrecisionActive = true
            publishTelemetry(inEncoding, targetEncoding)
            logConfig(
                precisionActive = true,
                inputEncoding = inEncoding.name,
                sampleRate = delegateFormat.sampleRate,
                channelCount = delegateFormat.channelCount,
                targetOutputEncoding = targetEncoding.name,
                enableFloatOutput = enableFloatOutput,
                delegateEncoding = delegateFormat.pcmEncoding,
            )
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun canZeroCopyPassthrough(inEncoding: PcmEncoding, outEncoding: PcmEncoding): Boolean =
        isBitPerfectEnabled() &&
            inEncoding == outEncoding &&
            !dspChain.spatial.enabled &&
            !dspChain.spatial8dReverb.isProcessing &&
            !dspChain.transition.isFiltering &&
            dspChain.loudness.isZeroGainParked()

    private fun floatIsNative(floatFormat: Format): Boolean =
        enableFloatOutput &&
            delegate.getFormatSupport(floatFormat) == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY

    private fun resolveTargetEncoding(
        preferred: PcmEncoding?,
        inputFormat: Format,
        floatFormat: Format,
    ): PcmEncoding {
        val wantsAbove16Bit = when (preferred) {
            PcmEncoding.PCM_16BIT -> return PcmEncoding.PCM_16BIT
            PcmEncoding.PCM_24BIT_PACKED -> {
                val pcm24Format = inputFormat.buildUpon()
                    .setPcmEncoding(C.ENCODING_PCM_24BIT)
                    .build()
                if (delegate.getFormatSupport(pcm24Format) == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY) {
                    return PcmEncoding.PCM_24BIT_PACKED
                }
                true
            }
            PcmEncoding.PCM_FLOAT, PcmEncoding.PCM_32BIT -> true
            null -> enableFloatOutput
        }
        return if (wantsAbove16Bit && floatIsNative(floatFormat)) {
            PcmEncoding.PCM_FLOAT
        } else {
            PcmEncoding.PCM_16BIT
        }
    }

    private fun shouldActivatePrecision(format: Format): Boolean {
        val sampleMimeType = format.sampleMimeType
        if (sampleMimeType != null && sampleMimeType != MimeTypes.AUDIO_RAW) return false
        if (!Util.isEncodingLinearPcm(format.pcmEncoding)) return false
        if (mapToPcmEncoding(format.pcmEncoding) == null) return false
        if (format.channelCount !in 1..MAX_CHANNELS) return false
        if (format.sampleRate <= 0) return false
        return true
    }

    private fun ensureBuffers(channelCount: Int) {
        if (audioBlock.channelCount != channelCount) {
            audioBlock = AudioBlock(channelCount = channelCount, capacityFrames = DEFAULT_CAPACITY_FRAMES)
        } else {
            audioBlock.reset(0)
        }

        val requiredCapacity = audioBlock.capacityFrames * channelCount * PcmEncoding.PCM_FLOAT.bytesPerSample
        if (outputByteBuffer.capacity() < requiredCapacity) {
            outputByteBuffer = ByteBuffer.allocateDirect(requiredCapacity).order(ByteOrder.nativeOrder())
        }
        outputByteBuffer.clear()
        outputByteBuffer.flip()
    }

    private fun publishOutputExactness(source: PcmEncoding, target: PcmEncoding) {
        val exact = when (source) {
            PcmEncoding.PCM_16BIT -> target == PcmEncoding.PCM_16BIT
            PcmEncoding.PCM_24BIT_PACKED -> target == PcmEncoding.PCM_24BIT_PACKED || target == PcmEncoding.PCM_FLOAT
            PcmEncoding.PCM_FLOAT -> target == PcmEncoding.PCM_FLOAT
            PcmEncoding.PCM_32BIT -> false
        }
        val sourceLabel = encodingLabel(mapFromPcmEncoding(source))
        val detail = when {
            exact && canZeroCopyPassthrough(source, target) ->
                "$sourceLabel → ${encodingLabel(mapFromPcmEncoding(target))} (Bit-Exact)"
            exact -> "$sourceLabel → ${encodingLabel(mapFromPcmEncoding(target))}"
            source == PcmEncoding.PCM_32BIT ->
                "32-bit PCM exceeds what AudioTrack can carry; 8 bits lost"
            else -> "$sourceLabel → 16-bit; this route cannot open a float track"
        }
        AudioOutputStatus.publishOutputExactness(exact = exact, detail = detail)
    }

    private fun publishTelemetry(inEncoding: PcmEncoding, outEncoding: PcmEncoding) {
        if (!isAudible()) return
        val fmt = activeFormat
        if (fmt != null) {
            com.varun.obsidian.core.sources.NerdStats.recordDecodedPcmFormat(
                fmt.sampleRate,
                fmt.channelCount,
            )
        }
        publishOutputExactness(inEncoding, outEncoding)
        val isBitExactBypass = canZeroCopyPassthrough(inEncoding, outEncoding)
        AudioOutputStatus.publishDsp(
            decoderOutputEncoding = encodingLabel(mapFromPcmEncoding(inEncoding)),
            dspFormat = if (isBitExactBypass) "Bit-Exact Bypass" else "Float32",
            dspAvailable = true,
        )
    }

    private fun logConfig(
        precisionActive: Boolean,
        inputEncoding: String,
        sampleRate: Int,
        channelCount: Int,
        targetOutputEncoding: String,
        enableFloatOutput: Boolean,
        delegateEncoding: Int,
    ) {
        if (BuildConfig.DEBUG) {
            try {
                Log.d(
                    TAG,
                    "configure() precisionActive=$precisionActive inputEncoding=$inputEncoding sr=$sampleRate ch=$channelCount targetOutputEncoding=$targetOutputEncoding enableFloatOutput=$enableFloatOutput delegateEncoding=$delegateEncoding",
                )
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        private const val TAG = "PrecisionAudioSink"
        const val DEFAULT_CAPACITY_FRAMES: Int = 4096
        const val MAX_CHANNELS: Int = 8

        fun encodingLabel(pcmEncoding: Int): String = when (pcmEncoding) {
            C.ENCODING_PCM_16BIT -> "16-bit PCM"
            C.ENCODING_PCM_24BIT -> "24-bit PCM"
            C.ENCODING_PCM_32BIT -> "32-bit PCM"
            C.ENCODING_PCM_FLOAT -> "Float32"
            else -> "Non-PCM"
        }

        fun mapToPcmEncoding(pcmEncoding: Int): PcmEncoding? = when (pcmEncoding) {
            C.ENCODING_PCM_16BIT -> PcmEncoding.PCM_16BIT
            C.ENCODING_PCM_24BIT -> PcmEncoding.PCM_24BIT_PACKED
            C.ENCODING_PCM_32BIT -> PcmEncoding.PCM_32BIT
            C.ENCODING_PCM_FLOAT -> PcmEncoding.PCM_FLOAT
            else -> null
        }

        fun mapFromPcmEncoding(pcmEncoding: PcmEncoding): Int = when (pcmEncoding) {
            PcmEncoding.PCM_16BIT -> C.ENCODING_PCM_16BIT
            PcmEncoding.PCM_24BIT_PACKED -> C.ENCODING_PCM_24BIT
            PcmEncoding.PCM_32BIT -> C.ENCODING_PCM_32BIT
            PcmEncoding.PCM_FLOAT -> C.ENCODING_PCM_FLOAT
        }

        fun PcmEncoding.toMedia3PcmEncoding(): Int = mapFromPcmEncoding(this)
    }
}
