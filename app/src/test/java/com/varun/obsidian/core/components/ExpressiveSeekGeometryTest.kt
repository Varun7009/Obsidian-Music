package com.varun.obsidian.core.components

import org.junit.Assert.assertEquals
import org.junit.Test

class ExpressiveSeekGeometryTest {
    @Test fun insetClampsEndpointsAndRightToLeftReversesThem() {
        assertEquals(0f, expressiveSeekFraction(0f, 200f, 9f, false), 0f)
        assertEquals(1f, expressiveSeekFraction(191f, 200f, 9f, false), 0f)
        assertEquals(0.5f, expressiveSeekFraction(100f, 200f, 9f, false), 0f)
        assertEquals(1f, expressiveSeekFraction(0f, 200f, 9f, true), 0f)
        assertEquals(0f, expressiveSeekFraction(191f, 200f, 9f, true), 0f)
        assertEquals(0f, expressiveSeekFraction(Float.NaN, 0f, 9f, false), 0f)
    }

    @Test fun glowingAndWaveStylesSeekAcrossTheirOwnPaintedEndpoints() {
        for (wavy in listOf(false, true)) {
            val inset = seekTrackInsetDp(wavy)
            assertEquals(if (wavy) 9f else 6f, inset, 0f)
            assertEquals(0f, expressiveSeekFraction(inset, 200f, inset, false), 0f)
            assertEquals(1f, expressiveSeekFraction(200f - inset, 200f, inset, false), 0f)
            assertEquals(1f, expressiveSeekFraction(inset, 200f, inset, true), 0f)
            assertEquals(0.5f, expressiveSeekFraction(100f, 200f, inset, true), 0f)
        }
    }

    @Test fun trackSegmentsKeepAGapAroundTheThumbIncludingDuringAutomixFill() {
        assertEquals(43f, expressiveActiveEnd(50f, 50f, 191f, 7f), 0f)
        assertEquals(57f, expressiveInactiveStart(50f, 50f, 191f, 7f), 0f)
        assertEquals(100f, expressiveActiveEnd(50f, 100f, 191f, 7f), 0f)
        assertEquals(102f, expressiveInactiveStart(50f, 100f, 191f, 7f), 0f)
        assertEquals(191f, expressiveInactiveStart(191f, 191f, 191f, 7f), 0f)
    }
}
