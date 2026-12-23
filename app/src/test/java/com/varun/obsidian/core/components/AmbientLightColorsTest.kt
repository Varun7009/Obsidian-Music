package com.varun.obsidian.core.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientLightColorsTest {

    @Test
    fun extractsFourDistinctCornerColorsAndCapsWhiteGlare() {
        val pixels = intArrayOf(
            0xFFFF0000.toInt(), 0xFF0000FF.toInt(), // TL red, TR blue
            0xFF00FF00.toInt(), 0xFFFFFFFF.toInt(), // BL green, BR bright white
        )
        val colors = extractAmbientQuadrantColors(pixels, 2, 2)
        assertNotNull(colors)
        assertEquals(4, colors!!.size)
        assertTrue("Top-left should stay red-dominant", colors[0].red > colors[0].blue)
        assertTrue("Top-right should stay blue-dominant", colors[1].blue > colors[1].red)
        assertTrue("Bottom-left should stay green-dominant", colors[2].green > colors[2].red)
        assertTrue("Bright white corner must be capped so UI text stays legible", colors[3].red <= 0.6f)
    }

    @Test
    fun returnsNullWhenInputIsInvalidOrAnyQuadrantIsTransparent() {
        assertNull(extractAmbientQuadrantColors(IntArray(0), 0, 0))
        val pixels = intArrayOf(
            0xFFFF0000.toInt(), 0x00000000,
            0xFF00FF00.toInt(), 0xFF0000FF.toInt(),
        )
        assertNull(extractAmbientQuadrantColors(pixels, 2, 2))
    }
}
