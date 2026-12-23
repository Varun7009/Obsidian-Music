package com.varun.obsidian.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ObsidianSemanticLayoutTest {
    @Test
    fun clearanceAccountsForActualInsetAndEachVisibleBar() {
        assertEquals(24.dp, ObsidianLayout.chromeClearance(0.dp, tabs = false, player = false))
        assertEquals(108.dp, ObsidianLayout.chromeClearance(20.dp, tabs = true, player = false))
        assertEquals(112.dp, ObsidianLayout.chromeClearance(20.dp, tabs = false, player = true))
        assertEquals(176.dp, ObsidianLayout.chromeClearance(20.dp, tabs = true, player = true))
        assertEquals(114.dp, ObsidianLayout.chromeClearance(20.dp, tabs = true, player = true, classic = true))
        assertEquals(110.dp, ObsidianLayout.chromeClearance(20.dp, tabs = true, player = true, compact = true))
        assertEquals(112.dp, ObsidianLayout.chromeClearance(20.dp, tabs = false, player = true, compact = true))
        assertEquals(48.dp, ObsidianLayout.touch)
    }

    @Test
    fun dockHandoffUsesSameInterpolatedSlotOnExitAndReturn() {
        assertEquals(124.dp, ObsidianLayout.stackedDockHeight(1f, 0f))
        assertEquals(92.dp, ObsidianLayout.stackedDockHeight(0.5f, 0f))
        assertEquals(60.dp, ObsidianLayout.stackedDockHeight(0f, 0f))
        assertEquals(58.dp, ObsidianLayout.stackedDockHeight(1f, 1f))
        assertEquals(60.dp, ObsidianLayout.stackedDockHeight(-0.2f, 0f))
        assertTrue(ObsidianLayout.stackedDockHeight(1.2f, 0f) < 127.dp)
    }

    @Test
    fun textAndAccentHaveAccessibleContrastOnBothSchemes() {
        fun ratio(a: Color, b: Color): Float {
            val x = a.luminance()
            val y = b.luminance()
            return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f)
        }
        listOf(ObsidianLightPalette, ObsidianDarkPalette).forEach { palette ->
            listOf(palette.bgCanvas, palette.bgSurface, palette.bgSurfaceElevated).forEach { surface ->
                listOf(palette.textPrimary, palette.textSecondary, palette.textTertiary).forEach { text ->
                    assertTrue("Contrast on $surface for $text", ratio(text, surface) >= 4.5f)
                }
            }
            assertTrue(ratio(palette.onAccent, palette.accentPrimary) >= 4.5f)
        }
    }
}
