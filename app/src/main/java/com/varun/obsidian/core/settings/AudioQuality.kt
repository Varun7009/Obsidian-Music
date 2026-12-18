package com.varun.obsidian.core.settings

import com.varun.obsidian.core.sources.SourceKind

/**
 * Stream bitrate ceiling on playback.
 *
 * - LOW: ~64 kbps, smallest download, 29 MB/hr
 * - MEDIUM: Best available, ~171 kbps Opus, 77 MB/hr
 * - HIGH: JioSaavn up to 320kbps, YouTube fallback, 144 MB/hr
 * - LOSSLESS: Your addons + JioSaavn, bit-exact where available, 300+ MB/hr
 */
enum class AudioQuality(
    val maxKbps: Int,
    val label: String,
    val detail: String,
    val hourly: String,
) {
    LOW(64, "Low", "~64 kbps · smallest download", "29 MB/hr"),
    MEDIUM(Int.MAX_VALUE, "Medium", "Best available · ~171 kbps Opus", "77 MB/hr"),
    HIGH(Int.MAX_VALUE, "High", "JioSaavn up to 320kbps, YouTube fallback", "144 MB/hr"),
    LOSSLESS(Int.MAX_VALUE, "Lossless", "Your addons + JioSaavn, bit-exact where available", "300+ MB/hr"),
    MONOCHROME_LOSSLESS(
        Int.MAX_VALUE,
        "Native Lossless",
        "Native Hi-Res / Lossless FLAC with automatic best fallback",
        "300–900+ MB/hr"
    ),
    ;

    val isLossless: Boolean
        get() = this == LOSSLESS || this == MONOCHROME_LOSSLESS

    fun permits(kind: SourceKind): Boolean = when (this) {
        MONOCHROME_LOSSLESS -> true
        LOSSLESS -> kind != SourceKind.MONOCHROME
        HIGH -> !kind.canServeLossless
        MEDIUM, LOW -> kind == SourceKind.YOUTUBE
    }

    companion object {
        fun fromName(name: String?): AudioQuality = when (name?.uppercase()) {
            "LOW" -> LOW
            "MEDIUM" -> MEDIUM
            "HIGH" -> HIGH
            "LOSSLESS" -> LOSSLESS
            "MONOCHROME_LOSSLESS", "MONOCHROME", "NATIVE LOSSLESS" -> MONOCHROME_LOSSLESS
            else -> when {
                name == null -> LOSSLESS
                name.contains("MONOCHROME", ignoreCase = true) -> MONOCHROME_LOSSLESS
                name.startsWith("LOW", ignoreCase = true) || name.contains("48", ignoreCase = true) || name.contains("64", ignoreCase = true) -> LOW
                name.startsWith("MED", ignoreCase = true) || name.contains("96", ignoreCase = true) -> MEDIUM
                name.startsWith("HI", ignoreCase = true) || name.contains("160", ignoreCase = true) || name.contains("320", ignoreCase = true) -> HIGH
                name.contains("LOSS", ignoreCase = true) || name.contains("FLAC", ignoreCase = true) -> LOSSLESS
                else -> entries.firstOrNull { it.label.equals(name, ignoreCase = true) } ?: LOSSLESS
            }
        }
    }
}
