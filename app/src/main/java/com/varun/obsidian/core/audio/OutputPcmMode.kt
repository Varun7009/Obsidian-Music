package com.varun.obsidian.core.audio

/**
 * Requested PCM bit depth at the Android AudioTrack boundary.
 */
enum class OutputPcmMode(
    val label: String,
    val subtitle: String
) {
    PCM_16(
        label = "16-bit PCM",
        subtitle = "Standard linear PCM audio output"
    ),
    FLOAT_32(
        label = "32-bit float",
        subtitle = "High-headroom IEEE float audio output"
    );

    companion object {
        fun fromName(name: String?): OutputPcmMode {
            return entries.find { it.name.equals(name, ignoreCase = true) } ?: PCM_16
        }
    }
}
