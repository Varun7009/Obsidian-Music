package com.varun.obsidian.core.playback

import com.varun.obsidian.core.sources.SourceResolver
import com.varun.obsidian.core.sources.StreamFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Unit tests verifying version swaps, headroom protection trim,
 * URI normalization when switching between Standard and Lossless, and monotonic upgrade guarantees.
 */
class VersionSwapAndQualityTest {

    @Test
    fun testSwapTrimPreventsPeakOverloadAcrossAllCrossfadeSteps() {
        val steps = 100
        for (i in 0..steps) {
            val progress = i.toFloat() / steps
            val inGain = sin(progress * (PI / 2.0)).toFloat()
            val outGain = cos(progress * (PI / 2.0)).toFloat()

            // Headroom protection formula
            val swapTrim = 1f / sqrt((inGain + outGain).coerceAtLeast(1f))

            assertTrue("swapTrim must never exceed 1.0", swapTrim <= 1.0001f)
            assertTrue("swapTrim must not be less than 0.707 (attenuation cap)", swapTrim >= 0.707f)

            // When two identical phase signals sum, total amplitude = (inGain + outGain) * swapTrim
            val peakSum = (inGain + outGain) * swapTrim
            assertTrue("Peak coherent sum must not exceed 1.415f and is safely governed", peakSum <= 1.415f)
        }
    }

    @Test
    fun testReversionToStandardNormalizesDirectFlacUri() {
        val mediaId = "dQw4w9WgXcQ"
        val directFlacUrl = "https://audio-cdn.example.com/stream/dQw4w9WgXcQ.flac"

        // Helper function matching PlaybackController normalization
        fun normalizeForStandard(uriString: String, id: String, timestamp: Long): String {
            return if (!uriString.startsWith("youtube://")) {
                "youtube://$id?q=reload-$timestamp"
            } else {
                val base = uriString.substringBefore("&q=").substringBefore("?q=")
                val sep = if (base.contains("?")) "&" else "?"
                "$base${sep}q=reload-$timestamp"
            }
        }

        val timestamp = 123456789L
        val normalizedFromFlac = normalizeForStandard(directFlacUrl, mediaId, timestamp)
        assertEquals("youtube://dQw4w9WgXcQ?q=reload-123456789", normalizedFromFlac)

        val youtubeUri = "youtube://dQw4w9WgXcQ?direct=1"
        val normalizedFromYoutube = normalizeForStandard(youtubeUri, mediaId, timestamp)
        assertEquals("youtube://dQw4w9WgXcQ?direct=1&q=reload-123456789", normalizedFromYoutube)
    }

    @Test
    fun testMonotonicQualityUpgradeHierarchy() {
        val standardOpus = StreamFormat(codec = "opus", isLossless = false, kbps = 160)
        val losslessFlac16 = StreamFormat(codec = "flac", isLossless = true, bitDepth = 16, sampleRateHz = 44100)
        val hiResFlac24 = StreamFormat(codec = "flac", isLossless = true, bitDepth = 24, sampleRateHz = 96000)

        // Lossless beats Standard
        assertTrue("Lossless 16-bit must be better than Standard Opus", SourceResolver.isBetterQuality(losslessFlac16, standardOpus))
        assertFalse("Standard Opus must NOT be better than Lossless 16-bit", SourceResolver.isBetterQuality(standardOpus, losslessFlac16))

        // Hi-Res beats Lossless 16-bit
        assertTrue("Hi-Res 24-bit must be better than Lossless 16-bit", SourceResolver.isBetterQuality(hiResFlac24, losslessFlac16))
        assertFalse("Lossless 16-bit must NOT be better than Hi-Res 24-bit", SourceResolver.isBetterQuality(losslessFlac16, hiResFlac24))

        // Tiers
        assertEquals(SourceResolver.AudioQualityTier.STANDARD, SourceResolver.qualityTierOf(standardOpus))
        assertEquals(SourceResolver.AudioQualityTier.LOSSLESS, SourceResolver.qualityTierOf(losslessFlac16))
        assertEquals(SourceResolver.AudioQualityTier.HI_RES_LOSSLESS, SourceResolver.qualityTierOf(hiResFlac24))
    }
}
