package com.varun.obsidian.core.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationMotionTest {
    @Test fun popupHandsOffOnlyAtTheOriginalButtonBounds() {
        val closed = notificationFrame(0f, true)
        val open = PopupMorphSample(notificationFrame(500f, true), 0f)
        assertTrue(popupMorphSample(275f, false, open).frame.height < 0f)
        assertEquals(0f, popupMorphSample(299f, false, open).triggerAlpha, 0f)
        val handoff = popupMorphSample(320f, false, open)
        assertEquals(closed, handoff.frame)
        assertEquals(0.5f, handoff.triggerAlpha, 0f)
        assertEquals(PopupMorphSample(closed, 1f), popupMorphSample(340f, false, open))
    }

    @Test fun popupHandoffCanReverseWithoutAnAlphaOrGeometryJump() {
        val open = PopupMorphSample(notificationFrame(500f, true), 0f)
        val closing = popupMorphSample(320f, false, open)
        assertEquals(closing, popupMorphSample(0f, true, closing))
        val opened = popupMorphSample(500f, true, closing)
        assertEquals(open, opened)
        val original = PopupMorphSample(notificationFrame(0f, true), 0f)
        assertEquals(notificationFrame(142f, true), popupMorphSample(142f, true, original).frame)
    }

    @Test fun focusAndBellFollowReferenceWindows() {
        fun at(t: Float) = notificationFrame(t, true)
        assertEquals(0f, at(45f).bell, 0f)
        assertEquals(0f, at(65f).focus, 0f)
        assertEquals(0.5f, at(152.5f).focus, 0.0001f)
        assertEquals(1f, at(240f).focus, 0f)
        assertEquals(0f, notificationFrame(130f, false).focus, 0f)
        assertEquals(0f, notificationFrame(220f, false).bell, 0f)
        assertEquals(1f, notificationFrame(320f, false).bell, 0f)
    }

    @Test fun independentOvershootAndContinuousReversal() {
        val closed = notificationFrame(0f, true)
        val open = notificationFrame(500f, true)
        assertEquals(closed, notificationFrame(340f, false))
        assertEquals(open, notificationFrame(0f, false))
        assertTrue(notificationFrame(108f, true).height > 1f)
        assertTrue(notificationFrame(275f, true).width > 1f)
        assertTrue(notificationFrame(275f, false).height < 0f)
        for (opening in listOf(true, false)) {
            val midway = notificationFrame(109f, !opening)
            assertEquals(midway, notificationFrame(0f, opening, midway))
            assertEquals(if (opening) open else closed, notificationFrame(500f, opening, midway))
        }
    }

    @Test fun liquidAnchorBoundsMatchTriggerAndTargetAcrossAnchors() {
        val topEndSource = Rect(900f, 100f, 1020f, 220f)
        val bottomSource = Rect(700f, 2000f, 820f, 2120f)
        val target = Rect(60f, 300f, 1020f, 1700f)
        val closed = notificationFrame(0f, true)
        val open = notificationFrame(500f, true)

        val topClosedSpec = computeLiquidPopupBounds(topEndSource, target, Offset.Zero, closed, LiquidAnchorEdge.TOP_END, rtl = false, maxCornerRadiusPx = 80f)
        assertEquals(topEndSource, topClosedSpec.rect)
        assertEquals(60f, topClosedSpec.cornerRadiusPx, 0.01f)

        val topOpenSpec = computeLiquidPopupBounds(topEndSource, target, Offset.Zero, open, LiquidAnchorEdge.TOP_END, rtl = false, maxCornerRadiusPx = 80f)
        assertEquals(target, topOpenSpec.rect)
        assertEquals(80f, topOpenSpec.cornerRadiusPx, 0.01f)

        val bottomClosedSpec = computeLiquidPopupBounds(bottomSource, target, Offset.Zero, closed, LiquidAnchorEdge.BOTTOM_CENTER, rtl = false, maxCornerRadiusPx = 80f)
        assertEquals(bottomSource, bottomClosedSpec.rect)

        val bottomOpenSpec = computeLiquidPopupBounds(bottomSource, target, Offset.Zero, open, LiquidAnchorEdge.BOTTOM_CENTER, rtl = false, maxCornerRadiusPx = 80f)
        assertEquals(target, bottomOpenSpec.rect)

        val midOvershoot = notificationFrame(142f, true)
        val overshootSpec = computeLiquidPopupBounds(bottomSource, target, Offset.Zero, midOvershoot, LiquidAnchorEdge.BOTTOM_CENTER, rtl = false, maxCornerRadiusPx = 80f)
        assertTrue(overshootSpec.rect.height > target.height)
    }
}
