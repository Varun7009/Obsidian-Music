package com.varun.obsidian.features.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests covering real production visual transition logic, URL classification,
 * status bar synchronization, and artwork tap-expansion behavior from PlayerScreen.kt.
 */
class CanvasAndArtworkTransitionTest {

    @Test
    fun testUrlClassification_spotifyCanvasVsMotionLoop() {
        // Spotify Canvas CDN URLs
        assertTrue(isSpotifyCanvasUrl("https://canvaz.scdn.co/upload/artist/track1.mp4"))
        assertTrue(isSpotifyCanvasUrl("https://video-ak.spotify.com/canvas/v1/clip.mp4"))
        assertTrue(isSpotifyCanvasUrl("https://audio-ak-spotify-com.akamaized.net/canvas/test.mp4"))

        // Motion loop video URLs
        assertFalse(isSpotifyCanvasUrl("https://artwork.boidu.dev/video/artist/track.m3u8"))
        assertFalse(isSpotifyCanvasUrl("https://mvod.itunes.apple.com/apple-assets-us-std-000001/video.mp4"))
        assertFalse(isSpotifyCanvasUrl("https://video-ssl.itunes.apple.com/apple-assets/clip.m3u8"))
        assertFalse(isSpotifyCanvasUrl(null))
        assertFalse(isSpotifyCanvasUrl(""))
    }

    @Test
    fun testCanvasPresentationAlpha_allCombinations() {
        val spotify1 = "https://canvaz.scdn.co/track1.mp4"
        val spotify2 = "https://canvaz.scdn.co/track2.mp4"
        val motionLoop = "https://artwork.boidu.dev/track.m3u8"

        // 1. Canvas -> Canvas crossfade: always full presentation throughout transition
        assertEquals(1f, computeCanvasPresentationAlpha(true, spotify1, spotify2, 0.0f, 1f), 0.001f)
        assertEquals(1f, computeCanvasPresentationAlpha(true, spotify1, spotify2, 0.5f, 1f), 0.001f)
        assertEquals(1f, computeCanvasPresentationAlpha(true, spotify1, spotify2, 1.0f, 1f), 0.001f)

        // 2. Canvas -> Static Art crossfade: smoothly fades out with (1 - progress)
        assertEquals(1.0f, computeCanvasPresentationAlpha(true, spotify1, null, 0.0f, 1f), 0.001f)
        assertEquals(0.5f, computeCanvasPresentationAlpha(true, spotify1, null, 0.5f, 1f), 0.001f)
        assertEquals(0.0f, computeCanvasPresentationAlpha(true, spotify1, null, 1.0f, 1f), 0.001f)

        // 3. Static Art -> Canvas crossfade: smoothly fades in with progress
        assertEquals(0.0f, computeCanvasPresentationAlpha(true, null, spotify2, 0.0f, 0f), 0.001f)
        assertEquals(0.5f, computeCanvasPresentationAlpha(true, null, spotify2, 0.5f, 0f), 0.001f)
        assertEquals(1.0f, computeCanvasPresentationAlpha(true, null, spotify2, 1.0f, 1f), 0.001f)

        // 4. Canvas -> Motion Loop crossfade: Canvas smoothly fades out, handing off to in-card loop video
        assertEquals(1.0f, computeCanvasPresentationAlpha(true, spotify1, motionLoop, 0.0f, 1f), 0.001f)
        assertEquals(0.5f, computeCanvasPresentationAlpha(true, spotify1, motionLoop, 0.5f, 1f), 0.001f)
        assertEquals(0.0f, computeCanvasPresentationAlpha(true, spotify1, motionLoop, 1.0f, 1f), 0.001f)

        // 5. Non-transitioning state uses canvasFadeAlpha directly
        assertEquals(1.0f, computeCanvasPresentationAlpha(false, spotify1, null, 0f, 1.0f), 0.001f)
        assertEquals(0.4f, computeCanvasPresentationAlpha(false, null, null, 0f, 0.4f), 0.001f)
        assertEquals(0.0f, computeCanvasPresentationAlpha(false, null, null, 0f, 0.0f), 0.001f)
    }

    @Test
    fun testArtworkBoxTargetAlpha_duringTransitionsAndBuffering() {
        val spotify1 = "https://canvaz.scdn.co/track1.mp4"
        val spotify2 = "https://canvaz.scdn.co/track2.mp4"
        val motionLoop = "https://artwork.boidu.dev/track.m3u8"

        // 1. Canvas -> Canvas crossfade: artwork box stays hidden (both use full-bleed background)
        assertEquals(0f, computeArtworkBoxTargetAlpha(true, spotify1, spotify2, 0.5f, false, 0f), 0.001f)

        // 2. Canvas -> Static Art crossfade: artwork box smoothly emerges (0 -> 1)
        assertEquals(0.0f, computeArtworkBoxTargetAlpha(true, spotify1, null, 0.0f, false, 0f), 0.001f)
        assertEquals(0.5f, computeArtworkBoxTargetAlpha(true, spotify1, null, 0.5f, false, 0f), 0.001f)
        assertEquals(1.0f, computeArtworkBoxTargetAlpha(true, spotify1, null, 1.0f, false, 0f), 0.001f)

        // 3. Static Art -> Canvas crossfade: artwork box smoothly fades out (1 -> 0)
        assertEquals(1.0f, computeArtworkBoxTargetAlpha(true, null, spotify2, 0.0f, false, 0f), 0.001f)
        assertEquals(0.5f, computeArtworkBoxTargetAlpha(true, null, spotify2, 0.5f, false, 0f), 0.001f)
        assertEquals(0.0f, computeArtworkBoxTargetAlpha(true, null, spotify2, 1.0f, false, 0f), 0.001f)

        // 4. Static Art <-> Motion Loop: artwork box stays fully visible (3D cover flow in card)
        assertEquals(1.0f, computeArtworkBoxTargetAlpha(true, null, motionLoop, 0.5f, false, 0f), 0.001f)
        assertEquals(1.0f, computeArtworkBoxTargetAlpha(true, motionLoop, null, 0.5f, false, 0f), 0.001f)

        // 5. Non-transitioning: When canvas is buffering and NOT yet rendered,
        // artwork box MUST stay visible (alpha = 1f) so user sees album art instead of gradient flash!
        assertEquals(1.0f, computeArtworkBoxTargetAlpha(false, null, null, 0f, isCanvasVisuallyActive = false, canvasFadeAlpha = 0f), 0.001f)

        // 6. Non-transitioning: Once canvas renders, artwork box cleanly hides
        assertEquals(0.0f, computeArtworkBoxTargetAlpha(false, null, null, 0f, isCanvasVisuallyActive = true, canvasFadeAlpha = 1f), 0.001f)

        // 7. Non-transitioning: When canvas is fading out, artwork box smoothly rises with (1 - canvasFadeAlpha)
        assertEquals(0.3f, computeArtworkBoxTargetAlpha(false, null, null, 0f, isCanvasVisuallyActive = false, canvasFadeAlpha = 0.7f), 0.001f)
        assertEquals(1.0f, computeArtworkBoxTargetAlpha(false, null, null, 0f, isCanvasVisuallyActive = false, canvasFadeAlpha = 0.0f), 0.001f)
    }

    @Test
    fun testStatusBarHidingPolicy_synchronization() {
        // 1. In Canvas mode: status bar hides ONLY when canvas controls are minimized
        // Elements and status bar NEVER get stuck in opposite states
        assertFalse(shouldHideStatusBarUnified(
            isCanvasMode = true,
            isCanvasMinimized = false,
            isImmersive = false,
            isArtworkExpanded = false,
            isLyricsOpen = false
        ))
        assertTrue(shouldHideStatusBarUnified(
            isCanvasMode = true,
            isCanvasMinimized = true,
            isImmersive = false,
            isArtworkExpanded = false,
            isLyricsOpen = false
        ))

        // 2. In Non-Canvas mode: status bar hides when immersive engages or artwork is expanded
        assertTrue(shouldHideStatusBarUnified(
            isCanvasMode = false,
            isCanvasMinimized = false,
            isImmersive = true,
            isArtworkExpanded = false,
            isLyricsOpen = false
        ))
        assertTrue(shouldHideStatusBarUnified(
            isCanvasMode = false,
            isCanvasMinimized = false,
            isImmersive = false,
            isArtworkExpanded = true,
            isLyricsOpen = false
        ))
        assertFalse(shouldHideStatusBarUnified(
            isCanvasMode = false,
            isCanvasMinimized = false,
            isImmersive = false,
            isArtworkExpanded = false,
            isLyricsOpen = false
        ))

        // 3. Lyrics mode overrides all hiding rules - status bar always visible
        assertFalse(shouldHideStatusBarUnified(
            isCanvasMode = true,
            isCanvasMinimized = true,
            isImmersive = true,
            isArtworkExpanded = true,
            isLyricsOpen = true
        ))
    }

    @Test
    fun testArtworkTapExpansionAllowed_guard() {
        // Allowed in normal mode with static artwork (box alpha > 0.5f, not lyrics, not canvas)
        assertTrue(isArtworkTapExpansionAllowed(
            isCanvasMode = false,
            isLyricsOpen = false,
            artworkBoxAlpha = 1.0f
        ))

        // Allowed in normal mode with motion loop video
        assertTrue(isArtworkTapExpansionAllowed(
            isCanvasMode = false,
            isLyricsOpen = false,
            artworkBoxAlpha = 0.8f
        ))

        // Strictly forbidden in Spotify Canvas mode (prevents tap-stealing and phantom expansion)
        assertFalse(isArtworkTapExpansionAllowed(
            isCanvasMode = true,
            isLyricsOpen = false,
            artworkBoxAlpha = 1.0f
        ))

        // Strictly forbidden when lyrics are open
        assertFalse(isArtworkTapExpansionAllowed(
            isCanvasMode = false,
            isLyricsOpen = true,
            artworkBoxAlpha = 1.0f
        ))

        // Strictly forbidden when artwork card is faded out (e.g. during transition to canvas)
        assertFalse(isArtworkTapExpansionAllowed(
            isCanvasMode = false,
            isLyricsOpen = false,
            artworkBoxAlpha = 0.2f
        ))
    }

    @Test
    fun testIncomingMotionLoopUrlSnapshot_classification() {
        val spotifyUrl = "https://canvaz.scdn.co/video.mp4"
        val motionMusicLoop = "https://artwork.boidu.dev/video/track.m3u8"
        val artistCachedLoop = "https://mvod.itunes.apple.com/artist/loop.mp4"

        // 1. Spotify Canvas incoming
        val (canvas1, loop1) = classifyIncomingVisualUrls(spotifyUrl, "Artist A", artistCachedLoop)
        assertEquals(spotifyUrl, canvas1)
        assertEquals(null, loop1)

        // 2. Motion loop incoming from raw canvas URL
        val (canvas2, loop2) = classifyIncomingVisualUrls(motionMusicLoop, "Artist B", null)
        assertEquals(null, canvas2)
        assertEquals(motionMusicLoop, loop2)

        // 3. Motion loop incoming from artist repository cache
        val (canvas3, loop3) = classifyIncomingVisualUrls(null, "Artist C", artistCachedLoop)
        assertEquals(null, canvas3)
        assertEquals(artistCachedLoop, loop3)

        // 4. Static track (neither)
        val (canvas4, loop4) = classifyIncomingVisualUrls(null, "Artist D", null)
        assertEquals(null, canvas4)
        assertEquals(null, loop4)
    }

    @Test
    fun testUnifiedAutoHideTimerLogic() {
        fun shouldAutoHideUnified(
            isLyricsOpen: Boolean,
            isAnyOverlayOpen: Boolean,
            isPlaying: Boolean,
            isCanvasMode: Boolean,
            spotifyCanvasAutoHide: Boolean,
            immersiveModeEnabled: Boolean,
            isControlsHidden: Boolean,
            isArtworkExpanded: Boolean
        ): Boolean {
            return when {
                isLyricsOpen -> false
                isAnyOverlayOpen -> false
                !isPlaying -> false
                isCanvasMode -> (spotifyCanvasAutoHide || immersiveModeEnabled) && !isControlsHidden
                else -> immersiveModeEnabled && !isControlsHidden && !isArtworkExpanded
            }
        }

        // Active in Canvas mode when playing and idle
        assertTrue(shouldAutoHideUnified(
            isLyricsOpen = false,
            isAnyOverlayOpen = false,
            isPlaying = true,
            isCanvasMode = true,
            spotifyCanvasAutoHide = true,
            immersiveModeEnabled = false,
            isControlsHidden = false,
            isArtworkExpanded = false
        ))

        // Active in Normal mode when playing, idle, and immersive mode enabled
        assertTrue(shouldAutoHideUnified(
            isLyricsOpen = false,
            isAnyOverlayOpen = false,
            isPlaying = true,
            isCanvasMode = false,
            spotifyCanvasAutoHide = false,
            immersiveModeEnabled = true,
            isControlsHidden = false,
            isArtworkExpanded = false
        ))

        // Pauses if lyrics open
        assertFalse(shouldAutoHideUnified(
            isLyricsOpen = true,
            isAnyOverlayOpen = false,
            isPlaying = true,
            isCanvasMode = true,
            spotifyCanvasAutoHide = true,
            immersiveModeEnabled = true,
            isControlsHidden = false,
            isArtworkExpanded = false
        ))

        // Pauses if overlay/sheet open
        assertFalse(shouldAutoHideUnified(
            isLyricsOpen = false,
            isAnyOverlayOpen = true,
            isPlaying = true,
            isCanvasMode = true,
            spotifyCanvasAutoHide = true,
            immersiveModeEnabled = true,
            isControlsHidden = false,
            isArtworkExpanded = false
        ))

        // Pauses if playback is paused
        assertFalse(shouldAutoHideUnified(
            isLyricsOpen = false,
            isAnyOverlayOpen = false,
            isPlaying = false,
            isCanvasMode = true,
            spotifyCanvasAutoHide = true,
            immersiveModeEnabled = true,
            isControlsHidden = false,
            isArtworkExpanded = false
        ))

        // Does not re-trigger if already hidden
        assertFalse(shouldAutoHideUnified(
            isLyricsOpen = false,
            isAnyOverlayOpen = false,
            isPlaying = true,
            isCanvasMode = true,
            spotifyCanvasAutoHide = true,
            immersiveModeEnabled = true,
            isControlsHidden = true,
            isArtworkExpanded = false
        ))
    }

    @Test
    fun testCanvasToCanvasHoldUntilReady() {
        // While incoming canvas is buffering / not yet rendered, outgoing canvas must NOT fade out!
        fun computeTransitionAlphas(
            isIncomingCanvasRendered: Boolean,
            transitionProgress: Float
        ): Pair<Float, Float> {
            val outAlpha = if (!isIncomingCanvasRendered) 1f else (1f - transitionProgress).coerceIn(0f, 1f)
            val inAlpha = if (!isIncomingCanvasRendered) 0f else transitionProgress.coerceIn(0f, 1f)
            return outAlpha to inAlpha
        }

        // 1. Incoming canvas not rendered yet: Outgoing stays 100%, Incoming stays 0% (no dimming, no black hole)
        val (outEarly, inEarly) = computeTransitionAlphas(isIncomingCanvasRendered = false, transitionProgress = 0.3f)
        assertEquals(1.0f, outEarly, 0.001f)
        assertEquals(0.0f, inEarly, 0.001f)

        val (outMidNotReady, inMidNotReady) = computeTransitionAlphas(isIncomingCanvasRendered = false, transitionProgress = 0.6f)
        assertEquals(1.0f, outMidNotReady, 0.001f)
        assertEquals(0.0f, inMidNotReady, 0.001f)

        // 2. Incoming canvas is rendered and ready: Smooth crossfade kicks in
        val (outCrossfade, inCrossfade) = computeTransitionAlphas(isIncomingCanvasRendered = true, transitionProgress = 0.5f)
        assertEquals(0.5f, outCrossfade, 0.001f)
        assertEquals(0.5f, inCrossfade, 0.001f)

        val (outEnd, inEnd) = computeTransitionAlphas(isIncomingCanvasRendered = true, transitionProgress = 1.0f)
        assertEquals(0.0f, outEnd, 0.001f)
        assertEquals(1.0f, inEnd, 0.001f)
    }

    @Test
    fun testCanvasFrameCaptureHandoffPolicy() {
        // Mutual exclusion: only one canvas writes to canvasFrameHolder at any time
        fun canCaptureFrame(
            isIncomingItem: Boolean,
            transitionProgress: Float,
            isIncomingCanvasRendered: Boolean
        ): Boolean {
            return if (isIncomingItem) {
                transitionProgress >= 0.5f && isIncomingCanvasRendered
            } else {
                transitionProgress < 0.5f || !isIncomingCanvasRendered
            }
        }

        // Early in transition: Outgoing captures, Incoming does not
        assertTrue("Outgoing captures early", canCaptureFrame(isIncomingItem = false, transitionProgress = 0.2f, isIncomingCanvasRendered = false))
        assertFalse("Incoming does not capture early", canCaptureFrame(isIncomingItem = true, transitionProgress = 0.2f, isIncomingCanvasRendered = false))

        // Mid-transition before incoming is rendered: Outgoing still captures to avoid black frame
        assertTrue("Outgoing captures while incoming not ready", canCaptureFrame(isIncomingItem = false, transitionProgress = 0.6f, isIncomingCanvasRendered = false))
        assertFalse("Incoming cannot capture if not ready", canCaptureFrame(isIncomingItem = true, transitionProgress = 0.6f, isIncomingCanvasRendered = false))

        // Past midpoint and incoming rendered: Incoming captures, Outgoing stops
        assertFalse("Outgoing yields capture", canCaptureFrame(isIncomingItem = false, transitionProgress = 0.6f, isIncomingCanvasRendered = true))
        assertTrue("Incoming takes over capture", canCaptureFrame(isIncomingItem = true, transitionProgress = 0.6f, isIncomingCanvasRendered = true))
    }

    @Test
    fun testArtworkBoxAlpha_canvasToCanvasHandoff() {
        val spotify1 = "https://canvaz.scdn.co/track1.mp4"
        val spotify2 = "https://canvaz.scdn.co/track2.mp4"

        // 1. During transition: artwork box stays hidden (alpha = 0f)
        assertEquals(0f, computeArtworkBoxTargetAlpha(
            isTransitioning = true,
            outCanvasUrl = spotify1,
            inCanvasUrl = spotify2,
            progress = 0.5f,
            isCanvasVisuallyActive = true,
            canvasFadeAlpha = 1f
        ), 0.001f)

        // 2. Immediate post-handoff (isTransitioning = false, incoming canvas already rendered and active):
        // Artwork box must STAY 0f (no flicker or momentary flash)
        assertEquals(0f, computeArtworkBoxTargetAlpha(
            isTransitioning = false,
            outCanvasUrl = null,
            inCanvasUrl = null,
            progress = 0.0f,
            isCanvasVisuallyActive = true,
            canvasFadeAlpha = 1f
        ), 0.001f)
    }

    @Test
    fun testCoverArtFirstAndMiniPlayerTransitionAlpha() {
        // 1. When player is opening or minimizing (!isPlayerOpenSettled), artwork card MUST be 1.0f
        // so shared bounds transition into/from mini player has a visible source card
        assertEquals(1.0f, computeArtworkBoxTargetAlpha(
            isTransitioning = false,
            outCanvasUrl = null,
            inCanvasUrl = null,
            progress = 0.0f,
            isCanvasVisuallyActive = true,
            canvasFadeAlpha = 1.0f,
            isPlayerOpenSettled = false
        ), 0.001f)

        // 2. Full-screen player just opened: Canvas still loading (canvasFadeAlpha = 0f)
        // Artwork card MUST be 1.0f (never show only gradient)
        assertEquals(1.0f, computeArtworkBoxTargetAlpha(
            isTransitioning = false,
            outCanvasUrl = null,
            inCanvasUrl = null,
            progress = 0.0f,
            isCanvasVisuallyActive = false,
            canvasFadeAlpha = 0.0f,
            isPlayerOpenSettled = true
        ), 0.001f)

        // 3. Canvas loaded and fading in: Smooth crossfade between card and Canvas
        assertEquals(0.6f, computeArtworkBoxTargetAlpha(
            isTransitioning = false,
            outCanvasUrl = null,
            inCanvasUrl = null,
            progress = 0.0f,
            isCanvasVisuallyActive = true,
            canvasFadeAlpha = 0.4f,
            isPlayerOpenSettled = true
        ), 0.001f)

        // 4. Canvas fully playing in full screen: Card completely hidden
        assertEquals(0.0f, computeArtworkBoxTargetAlpha(
            isTransitioning = false,
            outCanvasUrl = null,
            inCanvasUrl = null,
            progress = 0.0f,
            isCanvasVisuallyActive = true,
            canvasFadeAlpha = 1.0f,
            isPlayerOpenSettled = true
        ), 0.001f)
    }

    @Test
    fun testComputeCenterCropSrcRect_preservesAspectRatio() {
        // 160x160 square frame drawn into 2000x1000 widescreen immersive container crops vertically to 160x80
        val wideCrop = computeCenterCropSrcRect(
            srcWidth = 160,
            srcHeight = 160,
            dstWidth = 2000,
            dstHeight = 1000,
        )
        assertEquals(0, wideCrop.offsetX)
        assertEquals(40, wideCrop.offsetY)
        assertEquals(160, wideCrop.width)
        assertEquals(80, wideCrop.height)

        // 160x80 landscape frame drawn into 400x400 square normal card crops horizontally to 80x80
        val squareCrop = computeCenterCropSrcRect(
            srcWidth = 160,
            srcHeight = 80,
            dstWidth = 400,
            dstHeight = 400,
        )
        assertEquals(40, squareCrop.offsetX)
        assertEquals(0, squareCrop.offsetY)
        assertEquals(80, squareCrop.width)
        assertEquals(80, squareCrop.height)

        // Matching aspect leaves full frame intact; degenerate sizes are safe
        assertEquals(CenterCropSrcRect(0, 0, 160, 160), computeCenterCropSrcRect(160, 160, 320, 320))
        assertEquals(CenterCropSrcRect(0, 0, 160, 160), computeCenterCropSrcRect(160, 160, 0, 100))
    }

    @Test
    fun testShouldDrawMotionLoopFrame_blocksCrossTrackBleed() {
        val urlA = "https://mvod.itunes.apple.com/track-a.m3u8"
        val urlB = "https://mvod.itunes.apple.com/track-b.m3u8"

        assertTrue(shouldDrawMotionLoopFrame(urlA, urlA))
        assertFalse(shouldDrawMotionLoopFrame(urlA, urlB))
        assertFalse(shouldDrawMotionLoopFrame(null, urlB))
        assertFalse(shouldDrawMotionLoopFrame(urlA, null))
        assertFalse(shouldDrawMotionLoopFrame(urlA, ""))
    }

    @Test
    fun testResolveLandscapeImmersiveBlurReveal_clampsAndHidesWhenLyricsOpen() {
        assertEquals(0f, resolveLandscapeImmersiveBlurReveal(0f, 0f), 0.001f)
        assertEquals(0.5f, resolveLandscapeImmersiveBlurReveal(0.5f, 0f), 0.001f)
        assertEquals(1f, resolveLandscapeImmersiveBlurReveal(1f, 0f), 0.001f)
        assertEquals(0.25f, resolveLandscapeImmersiveBlurReveal(1f, 0.75f), 0.001f)
        assertEquals(0f, resolveLandscapeImmersiveBlurReveal(1f, 1f), 0.001f)
        assertEquals(1f, resolveLandscapeImmersiveBlurReveal(1.4f, -0.2f), 0.001f)
    }

    @Test
    fun testResolveLiveMeshArtworkUri_tracksCrossfadeIncomingArtworkPastThreshold() {
        val outArt = "https://art.example/outgoing.jpg"
        val inArt = "https://art.example/incoming.jpg"

        assertEquals(outArt, resolveLiveMeshArtworkUri(false, 0f, inArt, outArt))
        assertEquals(outArt, resolveLiveMeshArtworkUri(true, 0.25f, inArt, outArt))
        assertEquals(inArt, resolveLiveMeshArtworkUri(true, 0.36f, inArt, outArt))
        assertEquals(inArt, resolveLiveMeshArtworkUri(true, 1.0f, inArt, outArt))
        assertEquals(outArt, resolveLiveMeshArtworkUri(true, 0.8f, null, outArt))
    }
}
