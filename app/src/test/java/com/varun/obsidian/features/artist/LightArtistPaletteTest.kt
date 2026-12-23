package com.varun.obsidian.features.artist

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

class LightArtistPaletteTest {
    @Test fun artworkTonesMakeDistinctPalePalettesAndReadableAccents() {
        val base = Color(0xFFF9F9FA)
        val ink = Color(0xFF1C1D20)
        val secondary = Color(0xFF555962)
        val palettes = listOf(Color.Red, Color.Green, Color.Blue, Color.Magenta, Color.Yellow)
            .map { lightArtistPalette(it, base, ink) }
        assertEquals(palettes.size, palettes.map { it.body }.toSet().size)
        for (palette in palettes) {
            assertTrue(palette.body != palette.hero)
            assertTrue(palette.body.luminance() >= 0.72f)
            for (foreground in listOf(secondary, palette.accent)) {
                assertTrue((palette.body.luminance() + 0.05f) / (foreground.luminance() + 0.05f) >= 4.5f)
            }
        }
    }

    @Test fun neutralMotionBackgroundCanUseItsAuthenticAccent() {
        assertEquals(Color.Blue, chooseLightArtistTone(Color.Black, Color.Blue, Color.Red))
        assertEquals(Color.Green, chooseLightArtistTone(Color.Green, Color.Blue))
        assertNull(chooseLightArtistTone(Color.Gray, Color.White, null))
    }

    @Test fun supportedColorSurvivesNeutralBordersButMonochromeRemainsNeutral() {
        val neutral = 0xff202020.toInt()
        val cyan = 0xff1682a3.toInt()
        assertEquals(Color(cyan), sampleLightArtistTone(List(90) { neutral } + List(10) { cyan }))
        assertNull(sampleLightArtistTone(List(100) { neutral }))
        assertNull(sampleLightArtistTone(List(99) { neutral } + cyan))
    }
}
