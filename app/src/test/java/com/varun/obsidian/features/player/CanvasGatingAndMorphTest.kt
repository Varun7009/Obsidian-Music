package com.varun.obsidian.features.player

import com.varun.obsidian.core.data.repository.SpotifyRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasGatingAndMorphTest {
    @Test
    fun lyricsNeverOverrideTheMasterArtworkSwitch() {
        for (lyrics in listOf(true, false)) {
            assertFalse(allowAnimatedArtwork(false, true, lyrics))
            assertFalse(allowAnimatedArtwork(false, false, lyrics))
            assertEquals(lyrics, allowAnimatedArtwork(true, true, lyrics))
            assertTrue(allowAnimatedArtwork(true, false, lyrics))
        }
    }


    @Test
    fun shouldLoadSpotifyCanvas_blocksWheneverPrioritizeOrShowCanvasIsOff() {
        assertFalse(
            SpotifyRepository.shouldLoadSpotifyCanvas(
                showCanvas = true,
                prioritizeSpotifyCanvas = false,
                spdcToken = "valid_spdc_token",
                canvasOverCellular = true,
                meteredConnection = false
            )
        )
        assertFalse(
            SpotifyRepository.shouldLoadSpotifyCanvas(
                showCanvas = false,
                prioritizeSpotifyCanvas = true,
                spdcToken = "valid_spdc_token",
                canvasOverCellular = true,
                meteredConnection = false
            )
        )
        assertFalse(
            SpotifyRepository.shouldLoadSpotifyCanvas(
                showCanvas = true,
                prioritizeSpotifyCanvas = true,
                spdcToken = "",
                canvasOverCellular = true,
                meteredConnection = false
            )
        )
        assertTrue(
            SpotifyRepository.shouldLoadSpotifyCanvas(
                showCanvas = true,
                prioritizeSpotifyCanvas = true,
                spdcToken = "valid_spdc_token",
                canvasOverCellular = false,
                meteredConnection = false
            )
        )
        assertFalse(
            SpotifyRepository.shouldLoadSpotifyCanvas(
                showCanvas = true,
                prioritizeSpotifyCanvas = true,
                spdcToken = "valid_spdc_token",
                canvasOverCellular = false,
                meteredConnection = true
            )
        )
        assertFalse(
            SpotifyRepository.shouldLoadSpotifyCanvas(
                showCanvas = true,
                prioritizeSpotifyCanvas = true,
                spdcToken = "valid_spdc_token",
                canvasOverCellular = false,
                meteredConnection = null
            )
        )
    }

    @Test
    fun isAnimatedArtworkAllowedOnNetwork_blocksCellularAndUnknownWhenStreamOverCellularOff() {
        assertFalse(SpotifyRepository.isAnimatedArtworkAllowedOnNetwork(showCanvas = false, canvasOverCellular = true, meteredConnection = false))
        assertFalse(SpotifyRepository.isAnimatedArtworkAllowedOnNetwork(showCanvas = true, canvasOverCellular = false, meteredConnection = true))
        assertFalse(SpotifyRepository.isAnimatedArtworkAllowedOnNetwork(showCanvas = true, canvasOverCellular = false, meteredConnection = null))
        assertTrue(SpotifyRepository.isAnimatedArtworkAllowedOnNetwork(showCanvas = true, canvasOverCellular = false, meteredConnection = false))
        assertTrue(SpotifyRepository.isAnimatedArtworkAllowedOnNetwork(showCanvas = true, canvasOverCellular = true, meteredConnection = true))
        assertTrue(SpotifyRepository.isAnimatedArtworkAllowedOnNetwork(showCanvas = true, canvasOverCellular = true, meteredConnection = null))
    }

    @Test
    fun filterEffectiveCanvasUrl_stripsSpotifyCanvasWhenPrioritizeOffButAllowsMotionLoopArt() {
        val spotifyUrl = "https://canvaz.scdn.co/upload/artist/sample.cnvs.mp4"
        val motionLoopUrl = "https://mvod.itunes.apple.com/itunes-assets/Video126/sample.m3u8"

        assertNull(
            SpotifyRepository.filterEffectiveCanvasUrl(
                url = spotifyUrl,
                showCanvas = true,
                prioritizeSpotifyCanvas = false
            )
        )
        assertEquals(
            motionLoopUrl,
            SpotifyRepository.filterEffectiveCanvasUrl(
                url = motionLoopUrl,
                showCanvas = true,
                prioritizeSpotifyCanvas = false
            )
        )
        assertEquals(
            spotifyUrl,
            SpotifyRepository.filterEffectiveCanvasUrl(
                url = spotifyUrl,
                showCanvas = true,
                prioritizeSpotifyCanvas = true
            )
        )
        assertNull(
            SpotifyRepository.filterEffectiveCanvasUrl(
                url = motionLoopUrl,
                showCanvas = false,
                prioritizeSpotifyCanvas = true
            )
        )
    }

    @Test
    fun externalCircuitCooldownsEngageOnRepeatedFailuresAndResetOnSuccess() {
        val t0 = 500_000L

        com.varun.obsidian.core.sources.jiosaavn.JioSaavnService.recordSuccess()
        assertFalse(com.varun.obsidian.core.sources.jiosaavn.JioSaavnService.isCoolingDown(t0))
        repeat(2) { com.varun.obsidian.core.sources.jiosaavn.JioSaavnService.recordFailure(t0) }
        assertFalse(com.varun.obsidian.core.sources.jiosaavn.JioSaavnService.isCoolingDown(t0 + 1L))
        com.varun.obsidian.core.sources.jiosaavn.JioSaavnService.recordFailure(t0)
        assertTrue(com.varun.obsidian.core.sources.jiosaavn.JioSaavnService.isCoolingDown(t0 + 10_000L))
        assertFalse(com.varun.obsidian.core.sources.jiosaavn.JioSaavnService.isCoolingDown(t0 + 46_000L))
        com.varun.obsidian.core.sources.jiosaavn.JioSaavnService.recordSuccess()

        com.varun.obsidian.core.data.canvas.SpotifyCanvas.recordNetworkSuccess()
        assertFalse(com.varun.obsidian.core.data.canvas.SpotifyCanvas.isNetworkCoolingDown(t0))
        com.varun.obsidian.core.data.canvas.SpotifyCanvas.recordNetworkFailure(isOfflineOrDns = true, nowMs = t0)
        assertTrue(com.varun.obsidian.core.data.canvas.SpotifyCanvas.isNetworkCoolingDown(t0 + 10_000L))
        assertFalse(com.varun.obsidian.core.data.canvas.SpotifyCanvas.isNetworkCoolingDown(t0 + 31_000L))
        com.varun.obsidian.core.data.canvas.SpotifyCanvas.recordNetworkSuccess()
    }
}
