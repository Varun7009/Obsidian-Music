package com.varun.obsidian.core.audio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Converts a remote (Opus/AAC) audio stream into a native FLAC file using the bundled
 * libFLAC (JNI). Pipeline:
 *
 *   Opus/AAC stream → MediaCodec decoder (interleaved PCM)
 *                   → JNI FLAC encoder (level 5) → <cache>/<videoId>[_24].flac
 *
 * Bit depth: the requested tier (16 or 24) selects both the encoder's bitsPerSample
 * and the PCM wire conversion. Every decoded encoding (16/24/float/int32) is
 * converted to the target depth; 16-bit content fed to the 24-bit encoder is
 * upconverted losslessly (<< 8). YouTube sources are lossy ~16-bit, so the 24-bit
 * tier is a genuine 24-bit ENCODING, never a claim of added source fidelity.
 *
 * Single-flight per videoId: concurrent callers share one conversion. Cancelling the
 * caller cancels the shared work only when no one else is waiting.
 *
 * The transcoding runs on Default dispatcher workers and never touches the playback or
 * main threads.
 */
@Singleton
class FlacTranscoder @Inject constructor(
    private val cacheManager: FlacCacheManager
) {
    companion object {
        private const val TAG = "FlacTranscoder"
        private const val TIMEOUT_US = 10_000L
        private const val FLAC_COMPRESSION_LEVEL = 5
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val inFlight = ConcurrentHashMap<String, kotlinx.coroutines.Deferred<File?>>()

    init {
        // One-time purge of caches written by the pre-fix (corrupt) encoder format.
        cacheManager.purgeLegacyFormatIfNeeded()
    }

    /** Parsed STREAMINFO of a FLAC file (integrity/quality gate input). */
    data class FlacFormatInfo(
        val sampleRate: Long,
        val channels: Long,
        val bitsPerSample: Long,
        val totalSamples: Long
    ) {
        val durationMs: Long
            get() = if (sampleRate > 0) totalSamples * 1000L / sampleRate else 0L
        override fun toString(): String =
            "sr=$sampleRate ch=$channels bits=$bitsPerSample samples=$totalSamples"
    }

    /**
     * Outcome of validating a FLAC file. The three states MUST be handled
     * differently: only [Corrupt] may trigger cache deletion. A validator
     * failure ([Inconclusive]) is never proof that the audio is bad.
     */
    sealed interface ProbeResult {
        /** Valid FLAC stream; [info] holds the parsed STREAMINFO. */
        data class Valid(val info: FlacFormatInfo) : ProbeResult

        /**
         * Genuinely corrupt: not a FLAC stream, malformed metadata, or the
         * unfinalized-STREAMINFO signature of the pre-fix encoder (audible
         * crackle). The ONLY verdict that justifies deleting cached audio.
         */
        object Corrupt : ProbeResult

        /**
         * The probe itself failed (init/IO/OOM). Says NOTHING about the file's
         * validity — potentially valid audio must never be destroyed on this.
         */
        object Inconclusive : ProbeResult
    }

    /**
     * STREAMINFO probe of a FLAC file (metadata-only; zero audio decoded).
     * Never throws; maps the JNI tri-state onto [ProbeResult].
     */
    fun probe(file: File): ProbeResult {
        // <64 bytes cannot hold even "fLaC" + STREAMINFO — genuine file verdict.
        if (!file.exists() || file.length() < 64L) return ProbeResult.Corrupt
        val out = LongArray(4)
        return when (FlacNative.flacProbeFormat(file.absolutePath, out)) {
            FlacNative.Probe.OK -> {
                val info = FlacFormatInfo(
                    sampleRate = out[0], channels = out[1],
                    bitsPerSample = out[2], totalSamples = out[3]
                )
                if (info.totalSamples > 0L && info.sampleRate > 0L && info.channels > 0L) {
                    ProbeResult.Valid(info)
                } else {
                    // Unfinalized/zero STREAMINFO = pre-fix corrupt-encoder signature.
                    ProbeResult.Corrupt
                }
            }
            FlacNative.Probe.NOT_FLAC -> ProbeResult.Corrupt
            else -> ProbeResult.Inconclusive
        }
    }

    /**
     * Validated cached FLAC for [videoId], or null if none.
     *
     * Crackle root cause: the pre-fix encoder passed TOTAL interleaved samples to
     * libFLAC's per-channel API. Where that overread stayed inside mapped memory it
     * silently produced files with wrong sample counts / unfinalized STREAMINFO —
     * every chunk boundary then decodes as garbage (crackle every ~21 ms) on devices
     * where it never crashed outright. Only genuinely corrupt files are deleted;
     * an inconclusive probe leaves the file in place.
     */
    fun cached(videoId: String, bitDepth: Int = 16): File? {
        val f = cacheManager.get(videoId, bitDepth) ?: return null
        return when (val result = probe(f)) {
            is ProbeResult.Valid -> {
                if (result.info.bitsPerSample == bitDepth.toLong()) {
                    f
                } else {
                    // Depth-mismatched file at this depth's cache slot (e.g. a stale
                    // entry from a toggled tier): discard, re-transcode at the tier's
                    // requested depth. STREAMINFO is the authority, never the filename.
                    ObsidianLog.w(TAG, "Cached FLAC for $videoId has depth=${result.info.bitsPerSample}, tier expects $bitDepth — re-transcoding")
                    cacheManager.delete(videoId, bitDepth)
                    null
                }
            }
            is ProbeResult.Corrupt -> {
                ObsidianLog.w(TAG, "Cached FLAC for $videoId is corrupt ($result) — deleting, will re-transcode")
                cacheManager.delete(videoId, bitDepth)
                null
            }
            is ProbeResult.Inconclusive -> {
                // Validator failure is not corruption: serve the file, never destroy it.
                ObsidianLog.w(TAG, "LOSSLESS_PROBE_RESULT=inconclusive videoId=$videoId path=${f.absolutePath} — serving cached file unvalidated")
                f
            }
        }
    }

    /**
     * Returns the FLAC file for [streamUrl], converting it first if necessary.
     * Returns null on failure (caller must fall back to the original stream).
     *
     * Caller-cancellation-safe: the transcode lives in this class's own scope, so a
     * caller that stops waiting (e.g. bounded playback timeout) does NOT abort the
     * shared conversion — it keeps running and lands in the cache for the next play.
     * The in-flight entry removes itself when the work completes, never from the
     * caller side, so late callers can never start a duplicate .part writer.
     */
    suspend fun getOrTranscode(videoId: String, streamUrl: String, bitDepth: Int = 16): File? {
        // Route through cached() so every serve path is probe-validated
        // (corrupt entries deleted; inconclusive entries served, never deleted).
        cached(videoId, bitDepth)?.let { return it }
        // In-flight key includes the depth so a 16-bit and a 24-bit conversion of the
        // same track run (and cache) independently.
        val flightKey = "$videoId|d$bitDepth"
        val deferred = inFlight.computeIfAbsent(flightKey) {
            scope.async {
                try {
                    transcode(videoId, streamUrl, bitDepth)
                } finally {
                    inFlight.remove(flightKey)
                }
            }
        }
        return deferred.await()
    }

    private suspend fun transcode(videoId: String, streamUrl: String, bitDepth: Int): File? = withContext(Dispatchers.Default) {
        val sessionId = "flac-" + Integer.toHexString(videoId.hashCode() * 31 + System.nanoTime().toInt())
        // .tmp suffix (depth-distinct name): the cache NEVER sees a partially-written
        // file; promotion is an atomic rename after validation.
        val temp = File(cacheManager.destination(videoId, bitDepth).parent, cacheManager.fileName(videoId, bitDepth) + ".tmp")
        ObsidianLog.i(TAG, "[$sessionId] LOSSLESS_TRANSCODE_START videoId=$videoId depth=$bitDepth cache=${cacheManager.destination(videoId, bitDepth).absolutePath}")
        try {
            temp.delete()
            val sourceDurationMs = decodeAndEncode(streamUrl, temp, sessionId, bitDepth)
            if (sourceDurationMs <= 0L) {
                ObsidianLog.w(TAG, "[$sessionId] LOSSLESS_TRANSCODE_FAILED videoId=$videoId")
                temp.delete()
                return@withContext null
            }
            ObsidianLog.d(TAG, "[$sessionId] LOSSLESS_TRANSCODE_OUTPUT bytes=${temp.length()} sourceDurationMs=$sourceDurationMs")
            // VALIDATE-THEN-PROMOTE: all gates run on the .tmp file. The cache only ever
            // receives a file that passed every check — no window where a concurrent
            // cached() can serve a completed-but-invalid file.
            ObsidianLog.d(TAG, "[$sessionId] LOSSLESS_PROBE_START file=${temp.name}")
            var promoted: File? = null
            when (val fmt = probe(temp)) {
                    is ProbeResult.Valid -> {
                        // Contract gate: STREAMINFO must declare the REQUESTED depth
                        // (a real 24-bit encoding for the 24-bit tier), then a FULL
                        // decode proves the file end-to-end before it is ever served.
                        if (fmt.info.bitsPerSample != bitDepth.toLong()) {
                            ObsidianLog.w(TAG, "[$sessionId] LOSSLESS_PROBE_RESULT=corrupt bits=${fmt.info.bitsPerSample} (requested ${bitDepth}-bit contract) — discarding")
                            temp.delete()
                            return@withContext null
                        }
                        val decoded = LongArray(1)
                        when (FlacNative.flacVerifyFile(temp.absolutePath, decoded)) {
                            FlacNative.Verify.CORRUPT -> {
                                ObsidianLog.w(TAG, "[$sessionId] LOSSLESS_PROBE_RESULT=corrupt (full decode failed) — discarding")
                                temp.delete()
                                return@withContext null
                            }
                            FlacNative.Verify.PROBE_ERROR -> {
                                // Verifier-side failure is NOT a file verdict: promote the
                                // (already STREAMINFO-valid) file instead of destroying a
                                // completed network-cost transcode.
                                ObsidianLog.w(TAG, "[$sessionId] LOSSLESS_PROBE_RESULT=inconclusive (verifier failure) — promoting anyway")
                                promoted = cacheManager.promoteTemp(temp, videoId, bitDepth)
                            }
                            else -> {
                                val expected = fmt.info.totalSamples
                                if (decoded[0] != expected) {
                                    ObsidianLog.w(TAG, "[$sessionId] LOSSLESS_PROBE_RESULT=corrupt decoded=${decoded[0]} streaminfo=$expected — discarding")
                                    temp.delete()
                                    return@withContext null
                                }
                                // TIMELINE GATE (hard safety check): the FLAC's declared
                                // duration must match the SOURCE timeline. A mismatch — the
                                // container-vs-decoded sample-rate class of bug — makes Media3
                                // play at the wrong speed/pitch. Reject and fall back to the
                                // original stream; Lossless must never make a song unplayable.
                                val flacDurationMs = fmt.info.durationMs
                                if (sourceDurationMs > 0L) {
                                    val ratio = flacDurationMs.toDouble() / sourceDurationMs
                                    if (ratio < 0.9 || ratio > 1.1) {
                                        ObsidianLog.w(
                                            TAG,
                                            "[$sessionId] LOSSLESS_DURATION_MISMATCH flac=${flacDurationMs}ms source=${sourceDurationMs}ms ratio=${"%.2f".format(ratio)} — discarding, source stream keeps playing"
                                        )
                                        temp.delete()
                                        return@withContext null
                                    }
                                }
                                ObsidianLog.i(TAG, "[$sessionId] LOSSLESS_PROBE_RESULT=valid ${fmt.info} decodedSamples=${decoded[0]} duration=${flacDurationMs}ms sourceDurationMs=$sourceDurationMs")
                                promoted = cacheManager.promoteTemp(temp, videoId, bitDepth)
                                if (promoted != null) {
                                    ObsidianLog.i(TAG, "[$sessionId] LOSSLESS_CACHE_PROMOTED ${promoted.absolutePath} bytes=${promoted.length()}")
                                }
                            }
                        }
                    }
                    is ProbeResult.Corrupt -> {
                        ObsidianLog.w(TAG, "[$sessionId] LOSSLESS_PROBE_RESULT=corrupt (STREAMINFO) — discarding")
                        temp.delete()
                        return@withContext null
                    }
                    is ProbeResult.Inconclusive -> {
                        // Probe-side failure: promote, never destroy (never expose .tmp).
                        ObsidianLog.w(TAG, "[$sessionId] LOSSLESS_PROBE_RESULT=inconclusive (probe failure) — promoting anyway")
                        promoted = cacheManager.promoteTemp(temp, videoId, bitDepth)
                    }
            }
            promoted
        } catch (e: kotlinx.coroutines.CancellationException) {
            temp.delete()
            throw e
        } catch (e: Exception) {
            ObsidianLog.w(TAG, "[$sessionId] LOSSLESS_TRANSCODE_ERROR videoId=$videoId err=${ObsidianLog.describe(e)}")
            temp.delete()
            null
        }
    }

    /**
     * Streams the URL through MediaCodec → JNI encoder.
     * Returns the SOURCE duration in ms on full success, or -1 on failure.
     */
    private fun decodeAndEncode(streamUrl: String, outFile: File, sessionId: String, bitDepth: Int): Long {
        val extractor = MediaExtractor()
        var encoderHandle = 0L
        var codecRef: MediaCodec? = null
        var outPcmEncoding = android.media.AudioFormat.ENCODING_PCM_16BIT
        var sawInputEos = false
        var sawOutputEos = false
        try {
            extractor.setDataSource(streamUrl, null)
            var audioTrack = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    audioTrack = i
                    format = f
                    break
                }
            }
            if (audioTrack < 0 || format == null) {
                ObsidianLog.w(TAG, "No audio track found in stream")
                return -1L
            }
            extractor.selectTrack(audioTrack)

            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var lastPtsUs = 0L
            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            codecRef = codec
            // The DECODER's actual output format is the only authority for the encoder
            // config. It can differ from the container hint (HE-AAC/SBR reports the
            // core rate in the container; the decoder emits 2x) and can change at
            // INFO_OUTPUT_FORMAT_CHANGED — so the encoder is created LAZILY on the
            // first decoded buffer, from the then-current output format. Declaring a
            // wrong sample rate to libFLAC makes STREAMINFO lie and Media3 plays the
            // stream at the wrong rate (the 2x-slowdown + pitch-shift bug).
            var encoderConfigured = false
            var actualSr = 0
            var actualCh = 0
            var framesIn = 0L
            ObsidianLog.i(TAG, "[$sessionId] LOSSLESS_TRANSCODE_INPUT mime=$mime containerSr=$sampleRate containerCh=$channelCount")

            val bufferInfo = MediaCodec.BufferInfo()
            var encodeError: String? = null
            while (!sawOutputEos && encodeError == null) {
                when {
                    !sawInputEos -> {
                        val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val ib = codec.getInputBuffer(inIdx)!!
                            val size = extractor.readSampleData(ib, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                sawInputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                                framesIn++
                            }
                        }
                    }
                    else -> Unit
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                when {
                    outIdx >= 0 -> {
                        // Lazily create the encoder from the decoder's ACTUAL output
                        // format at the moment the first PCM arrives.
                        if (!encoderConfigured) {
                            val of = codec.outputFormat
                            actualSr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                            actualCh = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT, channelCount)
                            outPcmEncoding = of.getInteger(
                                MediaFormat.KEY_PCM_ENCODING,
                                android.media.AudioFormat.ENCODING_PCM_16BIT
                            )
                            ObsidianLog.i(TAG, "[$sessionId] LOSSLESS_TRANSCODE_INPUT mime=$mime containerSr=$sampleRate containerCh=$channelCount actualSr=$actualSr actualCh=$actualCh pcmEnc=$outPcmEncoding encoderDepth=$bitDepth")
                            // The encoder is created at the REQUESTED depth (16 or 24);
                            // chunks are converted to that wire contract. Rate/channels
                            // come from the DECODER, never the container (SBR doubles the
                            // rate; a container-rate encoder makes STREAMINFO lie →
                            // 2x-slowdown playback).
                            encoderHandle = FlacNative.flacCreateEncoder(
                                outFile.absolutePath, actualSr, actualCh, bitDepth, FLAC_COMPRESSION_LEVEL
                            )
                            if (encoderHandle == 0L) {
                                encodeError = "FLAC encoder init failed"
                                break
                            }
                            encoderConfigured = true
                        }
                        if (bufferInfo.size > 0) {
                            val ob = codec.getOutputBuffer(outIdx)!!
                            ob.position(bufferInfo.offset)
                            ob.limit(bufferInfo.offset + bufferInfo.size)
                            val ok = encodeChunk(encoderHandle, ob, bufferInfo, outPcmEncoding, bitDepth)
                            if (!ok) encodeError = "encoder rejected PCM chunk (enc=$outPcmEncoding)"
                        }
                        if (bufferInfo.presentationTimeUs > lastPtsUs) {
                            lastPtsUs = bufferInfo.presentationTimeUs
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            sawOutputEos = true
                        }
                    }
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                    else -> Unit
                }
            }
            codec.stop()
            codec.release()

            if (!encoderConfigured) {
                ObsidianLog.w(TAG, "[$sessionId] no decoded audio — aborting")
                return -1L
            }
            val finished = FlacNative.flacFinishEncoder(encoderHandle)
            encoderHandle = 0L
            if (!finished || encodeError != null) {
                ObsidianLog.w(TAG, "[$sessionId] FLAC finish failed: $encodeError")
                return -1L
            }
            // Source timeline from the DEMUXED input timestamps (authoritative; not
            // affected by sample-rate declaration).
            val sourceDurationMs = lastPtsUs / 1000L
            ObsidianLog.d(TAG, "[$sessionId] LOSSLESS_TRANSCODE_COMPLETE sourceDurationMs=$sourceDurationMs framesIn=$framesIn")
            return if (outFile.length() > 0L) sourceDurationMs else -1L
        } catch (e: Exception) {
            ObsidianLog.w(TAG, "Transcode pipeline error: ${ObsidianLog.describe(e)}")
            return -1L
        } finally {
            if (encoderHandle != 0L) {
                try { FlacNative.flacFinishEncoder(encoderHandle) } catch (_: Throwable) {}
            }
            codecRef?.let { c -> try { c.release() } catch (_: Throwable) {} }
            try { extractor.release() } catch (_: Throwable) {}
        }
    }

    /**
     * Converts one decoded PCM buffer to the encoder's target depth and hands it to
     * libFLAC. Driven by [pcmEncoding] — the decoder's ACTUAL output encoding, queried
     * after start — never by the container hint. [bitDepth] selects the wire format:
     * 16 → int16 LE, 24 → 3-byte LE signed (24-bit wire contract). Conversions are
     * lossless within the source precision (16→24 is << 8; 24→16 is >> 8) except
     * float sources, which are scaled+clamped. Returns false if the encoder rejected
     * the chunk (aborting the transcode).
     */
    private fun encodeChunk(
        encoderHandle: Long,
        buffer: java.nio.ByteBuffer,
        info: MediaCodec.BufferInfo,
        pcmEncoding: Int,
        bitDepth: Int
    ): Boolean {
        val bytes = info.size
        if (bitDepth == 24) {
            val bytesPer: Int
            val pcm24: ByteArray
            when (pcmEncoding) {
                android.media.AudioFormat.ENCODING_PCM_FLOAT -> {
                    // 4-byte LE float samples in [-1, 1). Scale to full 24-bit range.
                    bytesPer = 4
                    val sampleCount = bytes / bytesPer
                    val f = FloatArray(sampleCount)
                    // MediaCodec emits native-endian (LE) floats; a raw asFloatBuffer
                    // view would use the ByteBuffer's default BIG_ENDIAN order.
                    buffer.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        .asFloatBuffer().get(f)
                    pcm24 = ByteArray(sampleCount * 3)
                    for (i in 0 until sampleCount) {
                        val v = f[i] * 8388607f
                        val s24 = when {
                            v >= 8388607f -> 8388607
                            v <= -8388608 -> -8388608
                            else -> v.toInt()
                        }
                        writeLe24(pcm24, i * 3, s24)
                    }
                }
                android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                    // Already 3-byte LE signed — zero conversion, direct passthrough.
                    bytesPer = 3
                    val sampleCount = bytes / bytesPer
                    pcm24 = ByteArray(sampleCount * 3)
                    buffer.get(pcm24, 0, sampleCount * 3)
                }
                android.media.AudioFormat.ENCODING_PCM_32BIT -> {
                    // Full-range int32 PCM: arithmetic >> 8 (sign-preserving).
                    bytesPer = 4
                    val sampleCount = bytes / bytesPer
                    val b = ByteArray(bytes)
                    buffer.get(b, 0, bytes)
                    pcm24 = ByteArray(sampleCount * 3)
                    val ib = java.nio.ByteBuffer.wrap(b)
                        .order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer()
                    for (i in 0 until sampleCount) {
                        writeLe24(pcm24, i * 3, ib.get() shr 8)
                    }
                }
                else -> {
                    // ENCODING_PCM_16BIT (the overwhelmingly common decoder output):
                    // lossless upconvert — sign-preserving << 8 into the 24-bit container.
                    bytesPer = 2
                    val sampleCount = bytes / bytesPer
                    pcm24 = ByteArray(sampleCount * 3)
                    for (i in 0 until sampleCount) {
                        val lo = buffer.get(i * 2).toInt() and 0xFF
                        val hi = buffer.get(i * 2 + 1).toInt()
                        val s16 = (hi shl 8) or lo
                        val s24 = s16 shl 8
                        writeLe24(pcm24, i * 3, s24)
                    }
                }
            }
            val sampleCount = bytes / bytesPer
            if (sampleCount <= 0) return true
            return FlacNative.flacWritePcm(encoderHandle, pcm24, sampleCount)
        }

        // ── 16-bit contract (legacy tier) ─────────────────────────────────────
        val pcm16: ByteArray
        val sampleCount: Int
        when (pcmEncoding) {
            android.media.AudioFormat.ENCODING_PCM_FLOAT -> {
                // 4-byte float samples in [-1, 1). Scale + clamp; never reinterpret bits.
                sampleCount = bytes / 4
                val f = FloatArray(sampleCount)
                // MediaCodec emits native-endian (LE) floats; a raw asFloatBuffer view
                // would use the ByteBuffer's default BIG_ENDIAN order — wrong data.
                buffer.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    .asFloatBuffer().get(f)
                pcm16 = ByteArray(sampleCount * 2)
                for (i in 0 until sampleCount) {
                    val v = f[i] * 32767f
                    val s16 = when {
                        v >= 32767f -> 32767
                        v <= -32768f -> -32768
                        else -> v.toInt()
                    }
                    pcm16[i * 2] = (s16 and 0xFF).toByte()
                    pcm16[i * 2 + 1] = ((s16 shr 8) and 0xFF).toByte()
                }
            }
            android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                // 3-byte LE signed samples, sign-extended to int, then >> 8 to 16-bit.
                sampleCount = bytes / 3
                val b = ByteArray(bytes)
                buffer.get(b, 0, bytes)
                pcm16 = ByteArray(sampleCount * 2)
                for (i in 0 until sampleCount) {
                    val signed = ((b[i * 3 + 2].toInt() shl 24) or
                        ((b[i * 3 + 1].toInt() and 0xFF) shl 16) or
                        ((b[i * 3].toInt() and 0xFF) shl 8)) shr 8
                    val s16 = signed.coerceIn(-32768, 32767)
                    pcm16[i * 2] = (s16 and 0xFF).toByte()
                    pcm16[i * 2 + 1] = ((s16 shr 8) and 0xFF).toByte()
                }
            }
            android.media.AudioFormat.ENCODING_PCM_32BIT -> {
                // Full-range int32 PCM: arithmetic >> 16 (sign-preserving, no rescale).
                sampleCount = bytes / 4
                val b = ByteArray(bytes)
                buffer.get(b, 0, bytes)
                pcm16 = ByteArray(sampleCount * 2)
                val ib = java.nio.ByteBuffer.wrap(b)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer()
                for (i in 0 until sampleCount) {
                    val s16 = ib.get() shr 16
                    pcm16[i * 2] = (s16 and 0xFF).toByte()
                    pcm16[i * 2 + 1] = ((s16 shr 8) and 0xFF).toByte()
                }
            }
            else -> {
                // ENCODING_PCM_16BIT: already the target contract — zero conversion.
                sampleCount = bytes / 2
                pcm16 = ByteArray(bytes)
                buffer.get(pcm16, 0, bytes)
            }
        }
        if (sampleCount <= 0) return true
        return FlacNative.flacWritePcm(encoderHandle, pcm16, sampleCount)
    }

    /** Writes a signed 24-bit sample as 3 bytes, little-endian. */
    private fun writeLe24(dest: ByteArray, offset: Int, value: Int) {
        dest[offset] = (value and 0xFF).toByte()
        dest[offset + 1] = ((value shr 8) and 0xFF).toByte()
        dest[offset + 2] = ((value shr 16) and 0xFF).toByte()
    }

}
