package com.varun.obsidian.features.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerMorphMathTest {

    @Test
    fun phaseProgress_clampsWithinWindow() {
        assertEquals(0f, phaseProgress(0f, 0.3f, 0.8f), 1e-5f)
        assertEquals(0f, phaseProgress(0.3f, 0.3f, 0.8f), 1e-5f)
        assertEquals(0.5f, phaseProgress(0.55f, 0.3f, 0.8f), 1e-5f)
        assertEquals(1f, phaseProgress(0.8f, 0.3f, 0.8f), 1e-5f)
        assertEquals(1f, phaseProgress(1f, 0.3f, 0.8f), 1e-5f)
    }

    @Test
    fun computeMiniPlayerStartRect_matchesCircleAndPillLayouts() {
        val circleRect = computeMiniPlayerStartRect(
            mode = MiniPlayerEntryMode.CIRCLE,
            screenWidthPx = 1000f,
            collapsedTopPx = 1800f,
            horizontalMarginPx = 30f,
            circleSizePx = 120f,
            spacingPx = 20f,
            dockExpandFrac = 0f
        )
        assertEquals(850f, circleRect.left, 1e-3f)
        assertEquals(120f, circleRect.width, 1e-3f)
        assertEquals(120f, circleRect.height, 1e-3f)

        val pillRect = computeMiniPlayerStartRect(
            mode = MiniPlayerEntryMode.PILL_WITH_TABS,
            screenWidthPx = 1000f,
            collapsedTopPx = 1800f,
            horizontalMarginPx = 30f,
            circleSizePx = 120f,
            spacingPx = 20f,
            dockExpandFrac = 1f
        )
        assertEquals(170f, pillRect.left, 1e-3f)
        assertEquals(800f, pillRect.width, 1e-3f)
        assertEquals(120f, pillRect.height, 1e-3f)

        val fullPillRect = computeMiniPlayerStartRect(
            mode = MiniPlayerEntryMode.PILL_FULL_WIDTH,
            screenWidthPx = 1000f,
            collapsedTopPx = 1800f,
            horizontalMarginPx = 30f,
            circleSizePx = 120f,
            spacingPx = 20f,
            dockExpandFrac = 0f
        )
        assertEquals(30f, fullPillRect.left, 1e-3f)
        assertEquals(940f, fullPillRect.width, 1e-3f)
    }

    @Test
    fun computeMorphedContainerGeometry_interpolatesStartToFullScreen() {
        val start = computeMiniPlayerStartRect(
            mode = MiniPlayerEntryMode.CIRCLE,
            screenWidthPx = 1000f,
            collapsedTopPx = 1800f,
            horizontalMarginPx = 30f,
            circleSizePx = 120f,
            spacingPx = 20f,
            dockExpandFrac = 0f
        )
        val atZero = computeMorphedContainerGeometry(start, MiniPlayerEntryMode.CIRCLE, 1000f, 2000f, 0f)
        assertEquals(850f, atZero.left, 1e-3f)
        assertEquals(1800f, atZero.top, 1e-3f)
        assertEquals(120f, atZero.width, 1e-3f)
        assertEquals(60f, atZero.cornerRadiusPx, 1e-3f)

        val atOne = computeMorphedContainerGeometry(start, MiniPlayerEntryMode.CIRCLE, 1000f, 2000f, 1f)
        assertEquals(0f, atOne.left, 1e-3f)
        assertEquals(0f, atOne.top, 1e-3f)
        assertEquals(1000f, atOne.width, 1e-3f)
        assertEquals(2000f, atOne.height, 1e-3f)
        assertEquals(0f, atOne.cornerRadiusPx, 1e-3f)
    }

    @Test
    fun shouldExpandOnRelease_respectsFlingVelocityAndDragThreshold() {
        // Deliberate strong flings still commit
        assertTrue(shouldExpandOnRelease(0.10f, -1100f, startedExpanded = false))
        assertFalse(shouldExpandOnRelease(0.90f, 1100f, startedExpanded = true))
        // Light brushes near anchor pull back cleanly rather than hyper-sensitively snapping
        assertFalse(shouldExpandOnRelease(0.08f, -500f, startedExpanded = false))
        assertTrue(shouldExpandOnRelease(0.92f, 500f, startedExpanded = true))
        // Static release thresholds (0.32 expand / 0.68 collapse)
        assertTrue(shouldExpandOnRelease(0.36f, 0f, startedExpanded = false))
        assertFalse(shouldExpandOnRelease(0.28f, 0f, startedExpanded = false))
        assertFalse(shouldExpandOnRelease(0.62f, 0f, startedExpanded = true))
        assertTrue(shouldExpandOnRelease(0.74f, 0f, startedExpanded = true))
    }

    @Test
    fun computeWeightedDragProgress_feelsHeavyInitiallyThenGlidesToCommit() {
        val travel = 1500f
        val earlyPull = computeWeightedDragProgress(0f, dragDeltaPx = -300f, dragTravelPx = travel)
        // Linear would be 0.20f; weighted resistance pulls noticeably less initially
        assertTrue(earlyPull in 0.12f..0.17f)
        val fullPull = computeWeightedDragProgress(0f, dragDeltaPx = -1500f, dragTravelPx = travel)
        assertEquals(1f, fullPull, 1e-4f)
        val earlyCollapse = computeWeightedDragProgress(1f, dragDeltaPx = 300f, dragTravelPx = travel)
        // Linear would be 0.80f; weighted resistance keeps it closer to full screen (~0.85f)
        assertTrue(earlyCollapse in 0.83f..0.88f)
    }

    @Test
    fun shatterTrackTransitionNormalReset_triggersOnlyForShatterAndNonCanvas() {
        assertTrue(
            shouldResetToNormalForTrackTransition(
                com.varun.obsidian.core.data.local.TrackTransitionStyle.SHATTER,
                isCanvasMode = false
            )
        )
        assertFalse(
            shouldResetToNormalForTrackTransition(
                com.varun.obsidian.core.data.local.TrackTransitionStyle.SHATTER,
                isCanvasMode = true
            )
        )
        assertFalse(
            shouldResetToNormalForTrackTransition(
                com.varun.obsidian.core.data.local.TrackTransitionStyle.SKETCH,
                isCanvasMode = false
            )
        )
        assertFalse(
            shouldResetToNormalForTrackTransition(
                com.varun.obsidian.core.data.local.TrackTransitionStyle.CLASSIC,
                isCanvasMode = false
            )
        )
        assertEquals(1200L, computeShatterPreTransitionLeadMs(crossfadeEnabled = false, crossfadeDurationMs = 5000L))
        assertEquals(5900L, computeShatterPreTransitionLeadMs(crossfadeEnabled = true, crossfadeDurationMs = 5000L))
    }

    @Test
    fun computeComfortableDragTravelPx_staysErgonomicInPortraitAndLandscape() {
        val portraitTravel = computeComfortableDragTravelPx(
            screenHeightPx = 2745f, // ~915dp at 3.0x
            density = 3.0f,
            isLandscape = false
        )
        // Deliberate weighted travel (~72% of 2745 = 1976.4px), capped at 660dp (1980px) on taller screens
        assertEquals(1976.4f, portraitTravel, 1e-2f)
        val tallPortraitTravel = computeComfortableDragTravelPx(
            screenHeightPx = 3120f,
            density = 3.0f,
            isLandscape = false
        )
        assertEquals(1980f, tallPortraitTravel, 1e-3f)

        val landscapeTravel = computeComfortableDragTravelPx(
            screenHeightPx = 1080f, // 360dp at 3.0x
            density = 3.0f,
            isLandscape = true
        )
        // 80% of 1080 = 864px (288dp), within [240dp, 440dp]
        assertEquals(864f, landscapeTravel, 1e-2f)
    }

    @Test
    fun computeMorphedContainerGeometry_interpolatesStartToFullScreenInLandscape() {
        val landscapeWidth = 2200f
        val landscapeHeight = 1000f
        val start = computeMiniPlayerStartRect(
            mode = MiniPlayerEntryMode.PILL_WITH_TABS,
            screenWidthPx = landscapeWidth,
            collapsedTopPx = landscapeHeight - 160f,
            horizontalMarginPx = 420f,
            circleSizePx = 120f,
            spacingPx = 24f,
            dockExpandFrac = 1f
        )
        assertTrue(start.left > 420f)
        assertTrue(start.width in 1000f..1400f)

        val atZero = computeMorphedContainerGeometry(
            start, MiniPlayerEntryMode.PILL_WITH_TABS, landscapeWidth, landscapeHeight, 0f
        )
        assertEquals(start.left, atZero.left, 1e-3f)
        assertEquals(start.width, atZero.width, 1e-3f)

        val atOne = computeMorphedContainerGeometry(
            start, MiniPlayerEntryMode.PILL_WITH_TABS, landscapeWidth, landscapeHeight, 1f
        )
        assertEquals(0f, atOne.left, 1e-3f)
        assertEquals(0f, atOne.top, 1e-3f)
        assertEquals(landscapeWidth, atOne.width, 1e-3f)
        assertEquals(landscapeHeight, atOne.height, 1e-3f)
        assertEquals(0f, atOne.cornerRadiusPx, 1e-3f)
    }

    @Test
    fun computeDialogLayoutMetrics_compactsChromeUnderLandscapeIme() {
        val standard = com.varun.obsidian.core.components.computeDialogLayoutMetrics(
            availableHeightDp = 700f,
            hasMessageOrContent = true,
            showButtons = true
        )
        assertFalse(standard.isCompact)
        assertEquals(24f, standard.cardPadVerticalDp, 1e-3f)

        val landscapeIme = com.varun.obsidian.core.components.computeDialogLayoutMetrics(
            availableHeightDp = 145f,
            hasMessageOrContent = true,
            showButtons = true
        )
        assertTrue(landscapeIme.isCompact)
        assertTrue(landscapeIme.maxHeightDp <= 140f)
        assertTrue(landscapeIme.cardPadVerticalDp < standard.cardPadVerticalDp)
        assertTrue(landscapeIme.contentBottomPadDp < standard.contentBottomPadDp)
    }

    @Test
    fun computeLandscapeVideoCropBounds_extractsVisibleCenterSliceForLandscape() {
        // Portrait 9:16 video on portrait screen returns null (no landscape slice crop needed)
        assertEquals(
            null,
            computeLandscapeVideoCropBounds(rawWidth = 90, rawHeight = 160, viewAspect = 0.46f, clipAspect = 0.5625f)
        )

        // Portrait 9:16 video on ~2:1 landscape screen crops center half vertically instead of cut-out bottom
        val crop = computeLandscapeVideoCropBounds(
            rawWidth = 160,
            rawHeight = 284,
            viewAspect = 2.0f,
            clipAspect = 0.5625f
        )!!
        assertEquals(160, crop.width)
        assertEquals(80, crop.height)
        assertEquals(102, crop.top)
        assertTrue(crop.top + crop.height <= 284)
    }

    @Test
    fun dockGlassAlpha_andControlsHandoff_blendSmoothlyWithoutHardCutoff() {
        assertEquals(0f, computeDockGlassAlpha(0f), 1e-5f)
        assertEquals(1f, computeDockGlassAlpha(0.06f), 1e-5f)
        assertEquals(1f, computeDockGlassAlpha(0.25f), 1e-5f)
        assertEquals(1f, computeDockGlassAlpha(0.48f), 1e-5f)
        assertTrue(computeDockGlassAlpha(0.63f) in 0.45f..0.55f)
        assertEquals(0f, computeDockGlassAlpha(0.78f), 1e-5f)

        assertEquals(0f, computeMorphControlsHandoff(0.84f), 1e-5f)
        assertEquals(0.5f, computeMorphControlsHandoff(0.90f), 1e-5f)
        assertEquals(1f, computeMorphControlsHandoff(0.96f), 1e-5f)

        assertFalse(isMeasuredRectValidForScreen(null, 1080f, 2340f))
        assertFalse(
            isMeasuredRectValidForScreen(
                androidx.compose.ui.geometry.Rect(900f, 2200f, 1060f, 2374f),
                1080f,
                1080f
            )
        )
        assertTrue(
            isMeasuredRectValidForScreen(
                androidx.compose.ui.geometry.Rect(900f, 2100f, 1060f, 2274f),
                1080f,
                2340f
            )
        )
    }

    @Test
    fun resolveMorphStartRect_locksCircleModeToSquareEvenIfPillBoundsWereMeasured() {
        val widePillMeasured = androidx.compose.ui.geometry.Rect(210f, 2100f, 1038f, 2274f)
        val circleRect = resolveMorphStartRect(
            measured = widePillMeasured,
            mode = MiniPlayerEntryMode.CIRCLE,
            screenWidthPx = 1080f,
            screenHeightPx = 2340f,
            collapsedTopPx = 2100f,
            horizontalMarginPx = 42f,
            circleSizePx = 174f,
            spacingPx = 30f
        )
        assertEquals(174f, circleRect.width, 1e-3f)
        assertEquals(174f, circleRect.height, 1e-3f)
        assertEquals(1038f, circleRect.right, 1e-3f)

        // Mid-drag Circle orb height must lead horizontal flattening (no flat bottom Pill)
        val midCircleGeom = computeMorphedContainerGeometry(
            startRect = circleRect,
            entryMode = MiniPlayerEntryMode.CIRCLE,
            screenWidthPx = 1080f,
            screenHeightPx = 2340f,
            progress = 0.25f
        )
        assertTrue(midCircleGeom.height > midCircleGeom.width)
    }

    @Test
    fun backdropDim_opticalGlow_andCurvedArtworkTrajectory_behaveSmoothly() {
        assertEquals(0f, computeMorphBackdropDimAlpha(0f), 1e-5f)
        assertEquals(0f, computeMorphBackdropDimAlpha(0.02f), 1e-5f)
        assertTrue(computeMorphBackdropDimAlpha(0.40f) in 0.15f..0.55f)
        assertEquals(0.56f, computeMorphBackdropDimAlpha(1f), 1e-4f)

        assertEquals(0f, computeMorphOpticalGlowAlpha(0f), 1e-5f)
        assertEquals(1f, computeMorphOpticalGlowAlpha(0.5f), 1e-4f)
        assertEquals(0f, computeMorphOpticalGlowAlpha(1f), 1e-4f)

        val arcMid = computeMorphArtworkOffset(
            startX = 800f,
            startY = 1900f,
            targetX = 120f,
            targetY = 300f,
            progress = 0.45f,
            isCircleEntry = true,
            arcDipPx = 120f,
        )
        val startPt = computeMorphArtworkOffset(800f, 1900f, 120f, 300f, 0f, isCircleEntry = true, arcDipPx = 120f)
        val endPt = computeMorphArtworkOffset(800f, 1900f, 120f, 300f, 1f, isCircleEntry = true, arcDipPx = 120f)
        assertEquals(800f, startPt.x, 1e-3f)
        assertEquals(1900f, startPt.y, 1e-3f)
        assertEquals(120f, endPt.x, 1e-3f)
        assertEquals(300f, endPt.y, 1e-3f)
        // Curved arc lifts upward & inward instead of following a flat line
        assertTrue(arcMid.x < 800f && arcMid.x > -40f)
        assertTrue(arcMid.y < 1900f && arcMid.y > 220f)
    }

    @Test
    fun circleExpansion_growsBothAxesProportionally_andDeckHandoffAvoidsBrightnessDip() {
        val start = computeMiniPlayerStartRect(
            mode = MiniPlayerEntryMode.CIRCLE,
            screenWidthPx = 1080f,
            collapsedTopPx = 2100f,
            horizontalMarginPx = 42f,
            circleSizePx = 174f,
            spacingPx = 30f,
            dockExpandFrac = 0f
        )
        val g = computeMorphedContainerGeometry(
            startRect = start,
            entryMode = MiniPlayerEntryMode.CIRCLE,
            screenWidthPx = 1080f,
            screenHeightPx = 2340f,
            progress = 0.35f
        )
        // Both axes expand by the exact same normalized progression fraction (neither leads the other)
        val widthFraction = (g.width - start.width) / (1080f - start.width)
        val heightFraction = (g.height - start.height) / (2340f - start.height)
        assertEquals(widthFraction, heightFraction, 1e-4f)

        // At 0.90 handoff midpoint, real PlayerScreen controls are rising while deck stays solid (>= 0.9)
        assertEquals(1f, computeMorphControlsDeckFadeOut(0.90f), 1e-5f)
        assertEquals(0.5f, computeMorphControlsHandoff(0.90f), 1e-5f)
        assertEquals(0f, computeMorphControlsDeckFadeOut(0.97f), 1e-5f)
    }

    @Test
    fun morphController_dragToUpdatesCurrentProgressSynchronouslyWithoutCoroutineJitter() {
        val controller = PlayerMorphController()
        assertFalse(controller.isVisible)
        assertEquals(0f, controller.currentProgress, 1e-5f)

        controller.startDrag(MiniPlayerEntryMode.PILL_WITH_TABS, fromExpanded = false)
        assertTrue(controller.isDragging)
        assertTrue(controller.isVisible)
        assertEquals(MiniPlayerEntryMode.PILL_WITH_TABS, controller.activeEntryMode)

        controller.dragTo(0.42f)
        assertEquals(0.42f, controller.currentProgress, 1e-5f)

        controller.dragTo(1.5f)
        assertEquals(1f, controller.currentProgress, 1e-5f)

        controller.dragTo(-0.3f)
        assertEquals(0f, controller.currentProgress, 1e-5f)
    }

    @Test
    fun morphSettleDuration_scalesWithoutZeroStallAndAcceleratesForFastFlings() {
        assertEquals(0, computeMorphSettleDurationMs(1f, 1f, velocityY = -5000f))
        assertEquals(0, computeMorphSettleDurationMs(0f, 0f, velocityY = 5000f))

        val fullTapMs = computeMorphSettleDurationMs(0f, 1f, velocityY = 0f)
        val fastFlingUpMs = computeMorphSettleDurationMs(0f, 1f, velocityY = -4500f)
        val partialCollapseMs = computeMorphSettleDurationMs(0.35f, 0f, velocityY = 0f)

        assertEquals(400, fullTapMs)
        assertTrue(fastFlingUpMs in 220 until fullTapMs)
        assertTrue(partialCollapseMs in 220 until fullTapMs)
    }

    @Test
    fun morphController_startDragAndCollapseResetCollapsingAndStaggerState() {
        val controller = PlayerMorphController()
        controller.startDrag(MiniPlayerEntryMode.PILL_WITH_TABS, fromExpanded = false)
        assertFalse(controller.isCollapsingToDock)
        controller.dragTo(0.55f)
        assertEquals(0.55f, controller.currentProgress, 1e-5f)
    }

    @Test
    fun lyricsProgressMask_clearsBeforePillCollapseMidpoint() {
        // Lyrics must fade out completely above 0.78f so Lyrics views never appear inside the shrinking pill.
        assertEquals(0f, phaseProgress(0.78f, 0.78f, 0.96f), 1e-5f)
        assertEquals(0f, phaseProgress(0.45f, 0.78f, 0.96f), 1e-5f)
        assertTrue(phaseProgress(0.90f, 0.78f, 0.96f) in 0.6f..0.7f)
        assertEquals(1f, phaseProgress(0.98f, 0.78f, 0.96f), 1e-5f)
    }
}
