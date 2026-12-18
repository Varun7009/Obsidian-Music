package com.varun.obsidian.core.audio

/**
 * JNI bridge to the bundled libFLAC (see app/src/main/cpp — LGPL, licenses in-tree).
 *
 * Encoder usage:
 * ```
 * val handle = FlacNative.flacCreateEncoder(path, sampleRate, channels, 16, 5)
 * FlacNative.flacWritePcm(handle, pcmChunk, chunkSampleCount)
 * val ok = FlacNative.flacFinishEncoder(handle)
 * ```
 *
 * Verification: flacVerifyFile fully decodes a file (no PCM retention) as an
 * integrity gate before cached audio is promoted/served.
 */
object FlacNative {

    init {
        System.loadLibrary("obsidian_flac")
    }

    /** Creates a file encoder. Returns 0 on failure. */
    external fun flacCreateEncoder(
        path: String,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        compressionLevel: Int
    ): Long

    /**
     * Writes 16-bit interleaved PCM. [sampleCount] counts INTERLEAVED SAMPLES
     * (frames × channels): a stereo chunk of N frames passes 2*N samples (4*N bytes).
     */
    external fun flacWritePcm(handle: Long, pcm: ByteArray, sampleCount: Int): Boolean

    /** Flushes and finalizes the FLAC stream; releases the encoder. */
    external fun flacFinishEncoder(handle: Long): Boolean

    /** Probe verdicts — callers MUST treat these differently. */
    object Probe {
        /** File parsed as FLAC; [out] holds [sampleRate, channels, bits, totalSamples]. */
        const val OK = 0

        /**
         * File is genuinely not a valid FLAC stream (magic/metadata malformed).
         * The ONLY verdict that may justify deleting cached audio.
         */
        const val NOT_FLAC = 1

        /**
         * The probe itself failed (init error, OOM, I/O). Says NOTHING about the
         * file — never delete cached audio on this result.
         */
        const val PROBE_ERROR = 2
    }

    /**
     * Parses a FLAC file's STREAMINFO block WITHOUT decoding any audio
     * (metadata-only; a no-op write callback satisfies libFLAC's callback
     * contract, decoded PCM is discarded).
     *
     * Returns [Probe.OK] and fills [out] (length >= 4) with
     * [sampleRate, channels, bitsPerSample, totalSamples] on success.
     *
     * totalSamples == 0 (with Probe.OK) identifies files whose STREAMINFO was
     * never finalized — the signature of output from the pre-fix corrupt
     * encoder, which plays as crackle on devices where it did not hard-crash.
     */
    external fun flacProbeFormat(path: String, out: LongArray): Int

    /** Verify verdicts — same tri-state discipline as [Probe]. */
    object Verify {
        /** File fully decodes; [out][0] receives the decoded per-channel frame count. */
        const val OK = 0

        /** Genuine corruption: decode errors / truncation / zero frames. */
        const val CORRUPT = 1

        /** Verifier itself failed (init/IO/OOM/abort) — NOT a verdict on the file. */
        const val PROBE_ERROR = 2
    }

    /**
     * Fully decodes the FLAC at [path] with a no-op write callback (decoded PCM is
     * never retained) and validates the stream end-to-end: STREAMINFO present, all
     * frames decode, no fatal error-callback statuses, END_OF_STREAM reached,
     * finalize succeeds, at least one audio frame.
     *
     * Returns [Verify.OK] (filling [out][0] with the decoded frame count when [out]
     * is non-empty), [Verify.CORRUPT], or [Verify.PROBE_ERROR].
     */
    external fun flacVerifyFile(path: String, out: LongArray): Int
}
