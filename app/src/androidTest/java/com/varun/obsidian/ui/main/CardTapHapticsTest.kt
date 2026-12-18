package com.varun.obsidian.ui.main

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import com.varun.obsidian.core.components.obsidianClickable
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CardTapHapticsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val taps = AtomicInteger()
    private val pulses = AtomicInteger()
    private val list = LazyListState()

    private fun showCards() {
        val recordingHaptics = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                pulses.incrementAndGet()
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides recordingHaptics) {
                LazyColumn(state = list, modifier = Modifier.fillMaxSize().testTag("card-list")) {
                    items(30) { index ->
                        Box(
                            Modifier.fillMaxWidth().height(72.dp)
                                .obsidianClickable { taps.incrementAndGet() }
                                .testTag("card-$index")
                        )
                    }
                }
            }
        }
    }

    @Test fun completedCardTapPulsesOnce() {
        showCards()
        compose.onNodeWithTag("card-1").performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, taps.get())
            assertEquals(1, pulses.get())
        }
    }

    @Test fun scrollingOverCardsPulsesZeroTimes() {
        showCards()
        compose.onNodeWithTag("card-list").performTouchInput { swipeUp() }
        compose.runOnIdle {
            assertTrue(list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0)
            assertEquals(0, taps.get())
            assertEquals(0, pulses.get())
        }
    }
}
