package com.varun.obsidian.core.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MoodCategoryContrastTest {

    @Test
    fun paleServerColorsAreDarkenedForWhiteTitles() {
        listOf(Color.White, Color.Yellow, Color(0xFFA5FFA5), Color(0xFFA0C8FF), Color(0xFFFFC400)).forEach {
            val contrast = 1.05f / (MoodCategoryCurator.readableUnderWhite(it).luminance() + 0.05f)
            assertTrue("$it gave $contrast", contrast >= 4.5f)
        }
    }

    @Test
    fun alreadyReadableColorsAreUntouched() {
        val red = Color(0xFFC00000)
        assertEquals(red, MoodCategoryCurator.readableUnderWhite(red))
    }
}
