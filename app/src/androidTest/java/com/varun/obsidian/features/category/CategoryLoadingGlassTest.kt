package com.varun.obsidian.features.category

import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.filters.SdkSuppress
import com.varun.obsidian.theme.ObsidianTheme
import dev.chrisbanes.haze.HazeState
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Hardware-only: the former parent capture throws while Android records the first frame. */
@SdkSuppress(minSdkVersion = 31)
class CategoryLoadingGlassTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun loadingShelfDrawsWithLiveGlassAndBackRemainsClickable() {
        var accelerated = false
        var dismissed = 0
        compose.setContent {
            accelerated = LocalView.current.isHardwareAccelerated
            ObsidianTheme {
                CategoryShelvesLoading("Moods", remember { HazeState() }) { dismissed++ }
            }
        }
        compose.waitForIdle()
        assumeTrue(accelerated)
        compose.onNodeWithText("Moods").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, dismissed) }
    }
}
