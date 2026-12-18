package com.varun.obsidian.core.download

/**
 * What to keep when a track is saved to the device.
 *
 * Capped per file rather than per hour: a download is paid for once, kept,
 * and played from disk forever.
 */
enum class DownloadQuality(
    val maxKbps: Int,
    val label: String,
    val detail: String,
    val perTrack: String,
    val keepsLossless: Boolean,
) {
    STANDARD(128, "Standard", "~128 kbps Opus · fits more on the device", "~4 MB", false),
    HIGH(Int.MAX_VALUE, "High", "Best audio on offer; source quality first", "~8 MB", false),
    LOSSLESS(Int.MAX_VALUE, "Lossless", "Bit-exact if a source has it, best Opus if not", "~35 MB", true),
    MONOCHROME_LOSSLESS(Int.MAX_VALUE, "Native Lossless", "Native Hi-Res / Lossless FLAC with best fallback", "~35–90 MB", true);

    companion object {
        fun fromName(name: String): DownloadQuality = entries.firstOrNull { it.name.equals(name, ignoreCase = true) || it.label.equals(name, ignoreCase = true) }
            ?: when {
                name.contains("monochrome", ignoreCase = true) -> MONOCHROME_LOSSLESS
                name.contains("standard", ignoreCase = true) -> STANDARD
                name.contains("medium", ignoreCase = true) -> STANDARD
                name.contains("low", ignoreCase = true) -> STANDARD
                name.contains("high", ignoreCase = true) && !name.contains("flac", ignoreCase = true) -> HIGH
                name.contains("lossless", ignoreCase = true) || name.contains("flac", ignoreCase = true) -> LOSSLESS
                else -> LOSSLESS
            }
    }
}
