package com.varun.obsidian.core.audio

import com.varun.obsidian.features.profile.MusicQualityWarningCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-model tests for the lossless tier names, bit-depth resolution, and the
 * storage/data estimates that drive the one-time warning dialog.
 */
class MusicQualityTest {

    @Test
    fun `all three lossless tiers are classified as lossless`() {
        assertTrue(MusicQuality.isLossless(MusicQuality.FLAC_LEGACY))
        assertTrue(MusicQuality.isLossless(MusicQuality.FLAC_16))
        assertTrue(MusicQuality.isLossless(MusicQuality.FLAC_24))
    }

    @Test
    fun `non-lossless tiers are not classified as lossless`() {
        assertFalse(MusicQuality.isLossless("OPUS 160 kbps"))
        assertFalse(MusicQuality.isLossless("Obsidian Dolby Atmos"))
        assertFalse(MusicQuality.isLossless("True Dolby Atmos"))
        assertFalse(MusicQuality.isLossless(null))
    }

    @Test
    fun `bit depth resolves per tier`() {
        assertEquals(16, MusicQuality.bitDepthOf(MusicQuality.FLAC_16))
        assertEquals(24, MusicQuality.bitDepthOf(MusicQuality.FLAC_24))
        // Legacy tier behaves as the 16-bit tier.
        assertEquals(16, MusicQuality.bitDepthOf(MusicQuality.FLAC_LEGACY))
        assertEquals(null, MusicQuality.bitDepthOf("OPUS 160 kbps"))
        assertEquals(null, MusicQuality.bitDepthOf(null))
    }

    @Test
    fun `tier matching is case-insensitive`() {
        assertTrue(MusicQuality.isLossless("lossless flac 24 bits"))
        assertEquals(24, MusicQuality.bitDepthOf("LOSSLESS FLAC 24 BITS"))
        assertEquals(16, MusicQuality.bitDepthOf("lossless (flac)"))
    }

    @Test
    fun `24 bit flac storage estimate is larger than 16 bit`() {
        val mb16 = MusicQuality.mbPerMinute(16)
        val mb24 = MusicQuality.mbPerMinute(24)
        // 24-bit stores exactly 1.5x the PCM of 16-bit pre-compression.
        assertEquals(1.5, mb24 / mb16, 0.001)
        // Sanity: planning numbers per 3.5-minute song ≈ 22 MB (16-bit) / 33 MB (24-bit).
        // (16/44.1 stereo FLAC at 0.62 compression — consistent with real device files.)
        val song16 = MusicQuality.mbPerSong(16)
        val song24 = MusicQuality.mbPerSong(24)
        assertTrue("16-bit per-song estimate should be 18–26 MB, was $song16", song16 in 18.0..26.0)
        assertTrue("24-bit per-song estimate should be 27–39 MB, was $song24", song24 in 27.0..39.0)
    }

    @Test
    fun `storage multiplier vs aac baseline is plausible`() {
        // 16-bit FLAC ≈ 5.4x a 160 kbps AAC; 24-bit ≈ 8.1x.
        assertTrue(MusicQuality.storageVsAac(16) in 5.0..6.0)
        assertTrue(MusicQuality.storageVsAac(24) in 7.5..8.5)
    }

    @Test
    fun `warning copy differs between 16 and 24 bit tiers`() {
        val w16 = MusicQualityWarningCopy.forTier(MusicQuality.FLAC_16)
        val w24 = MusicQualityWarningCopy.forTier(MusicQuality.FLAC_24)
        assertTrue(w16.title.contains("16"))
        assertTrue(w24.title.contains("24"))
        // Storage numbers must be derived, realistic, and distinct per tier.
        assertTrue(w16.storageLine.contains("22 MB"))
        assertTrue(w24.storageLine.contains("33 MB"))
        assertTrue(w16.storageLine != w24.storageLine)
        // Both must warn about internet usage and give a per-song data estimate.
        assertTrue(w16.internetLine.contains("Internet"))
        assertTrue(w24.internetLine.contains("Internet"))
        assertTrue(w16.perSongLine.contains("per song"))
        assertTrue(w24.perSongLine.contains("per song"))
        // The 24-bit copy must stay honest about container depth vs source fidelity.
        assertTrue(w24.honestLine.contains("24-bit"))
    }

    @Test
    fun `unknown tier falls back to 16 bit copy`() {
        val w = MusicQualityWarningCopy.forTier("Something Else")
        assertEquals(MusicQualityWarningCopy.forTier(MusicQuality.FLAC_16), w)
    }
}
