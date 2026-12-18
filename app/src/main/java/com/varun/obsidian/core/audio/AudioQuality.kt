package com.varun.obsidian.core.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.EOFException
import java.io.File
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Authoritative audio-quality metadata for the currently served source.
 *
 * Populated ONLY from real container/decoder metadata (FLAC STREAMINFO), never from
 * filenames, titles, URLs or user-supplied strings. The player, mini-player, library
 * and quality badge all consume this single source of truth (Section 7 contract).
 */
data class AudioQuality(
    val codec: String,
    val lossless: Boolean,
    /** PCM bit depth when authoritatively known (FLAC STREAMINFO), else null. */
    val bitDepth: Int?,
    val sampleRateHz: Int?,
    val channels: Int?,
    val sourceName: String? = null
) {
    companion object {
        fun flac(bitDepth: Int?, sampleRateHz: Int?, channels: Int?, sourceName: String? = null) =
            AudioQuality(
                codec = "FLAC",
                lossless = true,
                bitDepth = bitDepth,
                sampleRateHz = sampleRateHz,
                channels = channels,
                sourceName = sourceName
            )
    }
}

/**
 * Pure-Kotlin FLAC STREAMINFO parser (JVM-testable).
 *
 * Reads the actual metadata block from the file bytes:
 *   - "fLaC" magic (4 bytes)
 *   - block header: 1 byte (last-block flag << 7 | type), 3 bytes big-endian length.
 *     STREAMINFO is type 0 and (per spec) the first block.
 *   - STREAMINFO body (34 bytes), fields as bit ranges from the start of the body:
 *       [0..15]    min block size
 *       [16..31]   max block size
 *       [32..47]   min frame size
 *       [48..63]   max frame size
 *       [64..79]   sample rate (20 bits) | channels (3 bits) | bps-1 (5 bits)
 *                  → exact layout: bits 80..99 sample rate, 100..102 channels-1,
 *                    103..107 bits-per-sample-1, 108..143 total samples.
 */
object FlacStreamInfoParser {

    const val FLAC_MAGIC = "fLaC"

    data class StreamInfo(
        val sampleRateHz: Int,
        val channels: Int,
        val bitDepth: Int,
        val totalSamples: Long
    )

    /**
     * Parses the STREAMINFO block from [bytes] (a file head; the whole file is not needed
     * — STREAMINFO is required to be the first metadata block). Returns null when the
     * bytes are not a FLAC stream or the block is truncated/garbled — callers must then
     * treat bit depth as UNKNOWN rather than guessing.
     */
    fun parse(bytes: ByteArray): StreamInfo? {
        if (bytes.size < 42) return null // 4 magic + 4 header + 34 body
        if (!(bytes[0] == 'f'.code.toByte() && bytes[1] == 'L'.code.toByte() &&
              bytes[2] == 'a'.code.toByte() && bytes[3] == 'C'.code.toByte())
        ) return null

        val blockType = bytes[4].toInt() and 0x7F
        val isLast = (bytes[4].toInt() and 0x80) != 0
        if (blockType != 0) return null // STREAMINFO must be the first block
        if (!isLast && bytes.size < 4 + 4 + 34) return null

        // 34-byte STREAMINFO body starts at offset 8.
        val body = bytes
        fun uByte(i: Int) = body[i].toInt() and 0xFF

        // Pack bytes 8..19 (the 12 bytes covering min/max block, min/max frame sizes)
        // then the next 8 bytes holding the bit-packed fields. Simpler: assemble the
        // 18 bytes from offset 8+8=16? No — STREAMINFO body layout:
        //   body[0..1]  min block size
        //   body[2..3]  max block size
        //   body[4..5]  min frame size (3 bytes actually) — see below
        // Exact body layout (34 bytes):
        //   0..1   min block size (16 bits)
        //   2..3   max block size (16 bits)
        //   4..6   min frame size (24 bits)
        //   7..9   max frame size (24 bits)
        //   10..19 packed: 20b sampleRate | 3b channels-1 | 5b bps-1 | 36b totalSamples
        //   20..33 MD5 signature
        val base = 8 // body offset within [bytes]
        val p0 = uByte(base + 10); val p1 = uByte(base + 11); val p2 = uByte(base + 12)
        val p3 = uByte(base + 13); val p4 = uByte(base + 14); val p5 = uByte(base + 15)
        val p6 = uByte(base + 16); val p7 = uByte(base + 17)

        val bits = ((p0.toLong() and 0xFF) shl 56) or ((p1.toLong() and 0xFF) shl 48) or
                   ((p2.toLong() and 0xFF) shl 40) or ((p3.toLong() and 0xFF) shl 32) or
                   ((p4.toLong() and 0xFF) shl 24) or ((p5.toLong() and 0xFF) shl 16) or
                   ((p6.toLong() and 0xFF) shl 8) or (p7.toLong() and 0xFF)

        val sampleRate = ((bits shr 44) and 0xFFFFFL).toInt()          // bits 0..19 of packed
        val channels = (((bits shr 41) and 0x7L).toInt()) + 1          // bits 20..22
        val bitDepth = (((bits shr 36) and 0x1FL).toInt()) + 1         // bits 23..27
        val totalSamples = bits and 0xFFFFFFFFFL                       // bits 28..63 (36 used)

        if (sampleRate <= 0 || channels <= 0 || bitDepth <= 0) return null
        return StreamInfo(
            sampleRateHz = sampleRate,
            channels = channels,
            bitDepth = bitDepth,
            totalSamples = totalSamples
        )
    }

    /** Streamed variant for file heads. */
    fun parse(input: InputStream): StreamInfo? = try {
        val head = ByteArray(64)
        var off = 0
        while (off < head.size) {
            val n = input.read(head, off, head.size - off)
            if (n < 0) break
            off += n
        }
        parse(head.copyOf(off))
    } catch (_: EOFException) {
        null
    } catch (_: java.io.IOException) {
        null
    }

    fun parse(file: File): StreamInfo? = try {
        file.inputStream().use { parse(it) }
    } catch (_: java.io.IOException) {
        null
    }
}

/**
 * Single source of truth for the quality of the source CURRENTLY SERVED to the player.
 *
 * The publisher is [com.varun.obsidian.core.data.repository.AudioStreamRepository]:
 * it publishes real FLAC STREAMINFO quality when a FLAC file is served and clears the
 * entry for every non-FLAC source — publish/clear happen BEFORE the player opens the
 * URI, so the UI can never display a stale bit depth from the previous track.
 */
@Singleton
class AudioQualityStore @Inject constructor() {

    /** mediaId → authoritative quality. Immutable snapshot; observe via [state]. */
    data class State(
        val byMediaId: Map<String, AudioQuality> = emptyMap()
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Publishes the authoritative quality for [mediaId] (called before player open). */
    fun publish(mediaId: String, quality: AudioQuality) {
        if (mediaId.isBlank() || quality == currentQuality(mediaId)) return
        _state.value = State(_state.value.byMediaId + (mediaId to quality))
    }

    /** Clears the entry when a non-FLAC source is served for [mediaId]. */
    fun clear(mediaId: String) {
        if (mediaId.isBlank()) return
        if (_state.value.byMediaId[mediaId] == null) return
        _state.value = State(_state.value.byMediaId - mediaId)
    }

    private fun currentQuality(mediaId: String): AudioQuality? = _state.value.byMediaId[mediaId]

    /** Current quality for [mediaId], or null when unknown (never guessed). */
    fun qualityFor(mediaId: String?): AudioQuality? {
        if (mediaId.isNullOrBlank()) return null
        return _state.value.byMediaId[mediaId]
    }

    /**
     * User-facing badge for [mediaId]:
     *  - FLAC with detected depth → "FLAC 16 Bits" / "FLAC 24 Bits" (any other depth likewise)
     *  - FLAC with unknown depth / non-FLAC codecs → null (caller falls back to codec label)
     */
    fun badgeFor(mediaId: String?): String? {
        val q = qualityFor(mediaId) ?: return null
        return badgeOf(q)
    }

    companion object {
        /** Pure label logic — unit-testable without the store. */
        fun badgeOf(quality: AudioQuality?): String? {
            if (quality == null) return null
            if (!quality.lossless || quality.codec != "FLAC") return null
            val depth = quality.bitDepth ?: return null
            if (depth <= 0) return null
            return "FLAC $depth Bits"
        }
    }
}
