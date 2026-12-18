package com.varun.obsidian.features.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetBlurStopTest {

    @Test
    fun sortBlurStops_clampsAndSortsByFractionAscending() {
        val unsorted = listOf(
            WidgetImageProcessor.WidgetBlurStop(fraction = 1.2f, radiusDp = 24f),
            WidgetImageProcessor.WidgetBlurStop(fraction = -0.1f, radiusDp = -5f),
            WidgetImageProcessor.WidgetBlurStop(fraction = 0.6f, radiusDp = 12f),
        )
        val sorted = WidgetImageProcessor.sortBlurStops(unsorted)

        assertEquals(3, sorted.size)
        assertEquals(0.0f, sorted[0].fraction, 0.0001f)
        assertEquals(0.0f, sorted[0].radiusDp, 0.0001f)
        assertEquals(0.6f, sorted[1].fraction, 0.0001f)
        assertEquals(12.0f, sorted[1].radiusDp, 0.0001f)
        assertEquals(1.0f, sorted[2].fraction, 0.0001f)
        assertEquals(24.0f, sorted[2].radiusDp, 0.0001f)
    }

    @Test
    fun interpolateBlurRadiusDp_keepsUpperArtworkSharpAndBlursBottomElementsZone() {
        val stops = WidgetImageProcessor.FOUR_BY_TWO_ELEMENTS_BLUR_STOPS

        // Entire upper region above bottom elements bar stays 0.dp sharp
        assertEquals(0f, WidgetImageProcessor.interpolateBlurRadiusDp(0.00f, stops), 0.001f)
        assertEquals(0f, WidgetImageProcessor.interpolateBlurRadiusDp(0.25f, stops), 0.001f)
        assertEquals(0f, WidgetImageProcessor.interpolateBlurRadiusDp(0.48f, stops), 0.001f)

        // Transition midpoint (0.52 is halfway between 0.48->0f and 0.56->6f => ~3f)
        assertEquals(3f, WidgetImageProcessor.interpolateBlurRadiusDp(0.52f, stops), 0.05f)

        // Bottom elements zone behind Title/Artist/Controls is frosted
        assertEquals(15f, WidgetImageProcessor.interpolateBlurRadiusDp(0.68f, stops), 0.05f)
        assertEquals(22f, WidgetImageProcessor.interpolateBlurRadiusDp(0.84f, stops), 0.05f)
        assertEquals(24f, WidgetImageProcessor.interpolateBlurRadiusDp(1.00f, stops), 0.001f)

        // Smooth monotonicity across elements band
        val r56 = WidgetImageProcessor.interpolateBlurRadiusDp(0.56f, stops)
        val r76 = WidgetImageProcessor.interpolateBlurRadiusDp(0.76f, stops)
        val r92 = WidgetImageProcessor.interpolateBlurRadiusDp(0.92f, stops)
        assertTrue(r56 < r76 && r76 < r92)
    }

    @Test
    fun blurStopPresets_preserveTopSharpZoneFor2x2TallAndLargeCards() {
        assertEquals(0f, WidgetImageProcessor.interpolateBlurRadiusDp(0.38f, WidgetImageProcessor.TWO_BY_TWO_ELEMENTS_BLUR_STOPS), 0.001f)
        assertTrue(WidgetImageProcessor.interpolateBlurRadiusDp(0.62f, WidgetImageProcessor.TWO_BY_TWO_ELEMENTS_BLUR_STOPS) >= 14f)

        assertEquals(0f, WidgetImageProcessor.interpolateBlurRadiusDp(0.58f, WidgetImageProcessor.TALL_ELEMENTS_BLUR_STOPS), 0.001f)
        assertTrue(WidgetImageProcessor.interpolateBlurRadiusDp(0.88f, WidgetImageProcessor.TALL_ELEMENTS_BLUR_STOPS) >= 20f)

        assertEquals(0f, WidgetImageProcessor.interpolateBlurRadiusDp(0.56f, WidgetImageProcessor.LARGE_ELEMENTS_BLUR_STOPS), 0.001f)
        assertTrue(WidgetImageProcessor.interpolateBlurRadiusDp(0.86f, WidgetImageProcessor.LARGE_ELEMENTS_BLUR_STOPS) >= 20f)

        // 4x1 horizontal pill: left circular art zone sharp, text + right-edge buttons zone blurred
        assertEquals(0f, WidgetImageProcessor.interpolateBlurRadiusDp(0.00f, WidgetImageProcessor.PILL_4X1_ELEMENTS_BLUR_STOPS), 0.001f)
        assertEquals(0f, WidgetImageProcessor.interpolateBlurRadiusDp(0.13f, WidgetImageProcessor.PILL_4X1_ELEMENTS_BLUR_STOPS), 0.001f)
        assertTrue(WidgetImageProcessor.interpolateBlurRadiusDp(0.34f, WidgetImageProcessor.PILL_4X1_ELEMENTS_BLUR_STOPS) >= 18f)
        assertEquals(24f, WidgetImageProcessor.interpolateBlurRadiusDp(1.00f, WidgetImageProcessor.PILL_4X1_ELEMENTS_BLUR_STOPS), 0.001f)
    }

    @Test
    fun selectCardFormFactor_routesAllDirectResizeTransitionsWithoutSquishing2x2() {
        // Real launcher grid metrics:
        // 2x2 is 150x217, 4x2/5x2 wide is 406x217, 4x4 is 320x455
        assertEquals(WidgetCardFormFactor.CARD_2X2, selectCardFormFactor(150.2f, 217.6f))
        assertEquals(WidgetCardFormFactor.CARD_4X2, selectCardFormFactor(406.2f, 217.6f))
        assertEquals(WidgetCardFormFactor.CARD_2X4, selectCardFormFactor(150.2f, 455.7f))
        assertEquals(WidgetCardFormFactor.CARD_4X4, selectCardFormFactor(320.9f, 455.7f))

        // Standard Pixel 4-col / 5-col grid metrics:
        assertEquals(WidgetCardFormFactor.CARD_2X2, selectCardFormFactor(widthDp = 148, heightDp = 152))
        assertEquals(WidgetCardFormFactor.CARD_2X2, selectCardFormFactor(widthDp = 180, heightDp = 165))
        assertEquals(WidgetCardFormFactor.CARD_3X2, selectCardFormFactor(widthDp = 230, heightDp = 160))
        assertEquals(WidgetCardFormFactor.CARD_4X2, selectCardFormFactor(widthDp = 310, heightDp = 160))
        assertEquals(WidgetCardFormFactor.CARD_2X3, selectCardFormFactor(widthDp = 152, heightDp = 240))
        assertEquals(WidgetCardFormFactor.CARD_2X4, selectCardFormFactor(widthDp = 152, heightDp = 315))
        assertEquals(WidgetCardFormFactor.CARD_3X4, selectCardFormFactor(widthDp = 230, heightDp = 310))
        assertEquals(WidgetCardFormFactor.CARD_4X4, selectCardFormFactor(widthDp = 310, heightDp = 310))
    }
}
