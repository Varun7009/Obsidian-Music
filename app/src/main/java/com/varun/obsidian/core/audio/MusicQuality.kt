package com.varun.obsidian.core.audio

/**
 * Canonical music-quality tier names + the pure helpers every layer (prefs, stream
 * repo, transcoder, UI) consumes so "Lossless (FLAC)" / "Lossless FLAC 16 Bits" /
 * "Lossless FLAC 24 Bits" behave consistently everywhere. Pure functions: JVM-testable.
 */
object MusicQuality {

    const val LOSSLESS = "Lossless"
    const val HIGH = "High"
    const val MEDIUM = "Medium"
    const val LOW = "Low"

    // Legacy tier constants preserved for backward compatibility
    const val FLAC_LEGACY = "Lossless (FLAC)"
    const val FLAC_16 = "Lossless FLAC 16 Bits"
    const val FLAC_24 = "Lossless FLAC 24 Bits"
    const val MONOCHROME_LOSSLESS = "Native Lossless"

    val losslessTiers = listOf(LOSSLESS, MONOCHROME_LOSSLESS, FLAC_24, FLAC_16, FLAC_LEGACY)

    fun isLossless(name: String?): Boolean = name != null && (
        losslessTiers.any { it.equals(name, ignoreCase = true) } ||
        name.contains("Lossless", ignoreCase = true) ||
        name.contains("Monochrome", ignoreCase = true) ||
        name.contains("FLAC", ignoreCase = true)
    )

    /** Target FLAC bit depth for the tier; null for non-lossless tiers. */
    fun bitDepthOf(name: String?): Int? = when {
        name == null -> null
        FLAC_24.equals(name, ignoreCase = true) -> 24
        FLAC_16.equals(name, ignoreCase = true) -> 16
        FLAC_LEGACY.equals(name, ignoreCase = true) -> 16
        LOSSLESS.equals(name, ignoreCase = true) -> 16
        isLossless(name) -> 16
        else -> null
    }

    /** AAC-160 baseline for storage/data comparisons (bytes/second). */
    const val AAC160_BYTES_PER_SEC = 20_000.0 // 160 kbps

    /** FLAC compression typically shrinks raw PCM to ~55–65%; 0.62 is the planning value. */
    const val FLAC_RATIO = 0.62

    /** Estimated bytes/second of a depth-bit FLAC at [sampleRateHz]. */
    fun flacBytesPerSec(bitDepth: Int, sampleRateHz: Int = 44100, channels: Int = 2): Double =
        bitDepth / 8.0 * channels * sampleRateHz * FLAC_RATIO

    /** Estimated storage MB per minute for a depth-bit FLAC. */
    fun mbPerMinute(bitDepth: Int, sampleRateHz: Int = 44100, channels: Int = 2): Double =
        flacBytesPerSec(bitDepth, sampleRateHz, channels) * 60.0 / (1024.0 * 1024.0)

    /** Estimated MB of mobile/wifi data per 3.5-minute song for a depth-bit FLAC. */
    fun mbPerSong(bitDepth: Int): Double =
        flacBytesPerSec(bitDepth) * 3.5 * 60.0 / (1024.0 * 1024.0)

    /** Storage multiplier vs the AAC-160 baseline. */
    fun storageVsAac(bitDepth: Int): Double = flacBytesPerSec(bitDepth) / AAC160_BYTES_PER_SEC
}
