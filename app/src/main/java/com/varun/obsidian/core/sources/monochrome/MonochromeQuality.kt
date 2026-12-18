package com.varun.obsidian.core.sources.monochrome

import java.util.Locale

/**
 * Streaming & download quality tiers for remote lossless playback.
 *
 * When a user selects any tier as their remote quality focus, [MonochromeSource] targets
 * that tier first and automatically cascades down [fallbackChain] to the best available quality
 * for the requested song if that tier is unavailable.
 */
enum class MonochromeFocusQuality(
    val apiToken: String,
    val listenParam: String,
    val label: String,
    val detail: String,
    val codecSummary: String,
    val isLosslessTier: Boolean,
    val isHiResTier: Boolean = false,
    val isDolbyAtmosTier: Boolean = false,
) {
    HI_RES_LOSSLESS(
        apiToken = "HI_RES_LOSSLESS",
        listenParam = "lossless",
        label = "Hi-Res Lossless",
        detail = "Up to 24-bit / 192 kHz FLAC (FLAC_HIRES) · studio master when available",
        codecSummary = "FLAC 24-bit Hi-Res",
        isLosslessTier = true,
        isHiResTier = true,
    ),
    LOSSLESS(
        apiToken = "LOSSLESS",
        listenParam = "lossless",
        label = "Lossless (CD)",
        detail = "16-bit / 44.1 kHz FLAC (FLAC) · bit-exact CD quality",
        codecSummary = "FLAC 16-bit",
        isLosslessTier = true,
    ),
    DOLBY_ATMOS(
        apiToken = "DOLBY_ATMOS_EAC3_HIGH",
        listenParam = "lossless",
        label = "Dolby Atmos",
        detail = "E-AC-3 JOC spatial mix (EAC3_JOC) · falls back to Lossless if stereo-only",
        codecSummary = "Dolby Atmos E-AC-3",
        isLosslessTier = false,
        isDolbyAtmosTier = true,
    ),
    HIGH(
        apiToken = "HIGH",
        listenParam = "high",
        label = "High (AAC 320)",
        detail = "Up to 320 kbps AAC-LC · balanced clarity & bandwidth",
        codecSummary = "AAC 320kbps",
        isLosslessTier = false,
    ),
    LOW(
        apiToken = "LOW",
        listenParam = "low",
        label = "Low Data (AAC 96)",
        detail = "96 kbps HE-AAC · minimal data consumption",
        codecSummary = "AAC 96kbps",
        isLosslessTier = false,
    );

    /**
     * Ordered resolution priority starting with this focused quality and degrading cleanly
     * to the best available quality for that track.
     */
    fun fallbackChain(allowDolbyAtmos: Boolean = true): List<MonochromeFocusQuality> {
        val baseOrder = if (allowDolbyAtmos && this == DOLBY_ATMOS) {
            listOf(DOLBY_ATMOS, HI_RES_LOSSLESS, LOSSLESS, HIGH, LOW)
        } else {
            val ranked = when (this) {
                HI_RES_LOSSLESS -> listOf(HI_RES_LOSSLESS, LOSSLESS, HIGH, LOW)
                LOSSLESS -> listOf(LOSSLESS, HI_RES_LOSSLESS, HIGH, LOW)
                DOLBY_ATMOS -> listOf(HI_RES_LOSSLESS, LOSSLESS, HIGH, LOW)
                HIGH -> listOf(HIGH, LOSSLESS, LOW)
                LOW -> listOf(LOW, HIGH)
            }
            ranked
        }
        return baseOrder.distinct()
    }

    companion object {
        fun fromName(raw: String?): MonochromeFocusQuality {
            if (raw.isNullOrBlank()) return HI_RES_LOSSLESS
            val upper = raw.trim().uppercase(Locale.ROOT)
            entries.firstOrNull { it.name == upper || it.apiToken == upper }?.let { return it }
            return when {
                upper.contains("HI_RES") || upper.contains("HIRES") -> HI_RES_LOSSLESS
                upper.contains("ATMOS") || upper.contains("EAC3") -> DOLBY_ATMOS
                upper.contains("LOSS") || upper.contains("FLAC") -> LOSSLESS
                upper.contains("LOW") -> LOW
                upper.contains("HIGH") -> HIGH
                else -> HI_RES_LOSSLESS
            }
        }
    }
}
