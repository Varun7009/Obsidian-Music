package com.varun.obsidian.features.search

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.varun.obsidian.core.components.GooeyVoiceSearchBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GooeyVoiceSearchBarTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun idle_state_displays_search_input_and_mic_button() {
        composeTestRule.setContent {
            GooeyVoiceSearchBar(
                query = "",
                onQueryChange = {},
                voiceSearchState = VoiceSearchState.Idle
            )
        }

        // Verify search input field exists
        composeTestRule.onNodeWithTag("search_text_input").assertExists()

        // Verify Mic action button exists when query is empty
        composeTestRule.onNodeWithContentDescription("Voice search").assertExists()
    }

    @Test
    fun text_entered_state_displays_arrow_button_and_announces_search() {
        composeTestRule.setContent {
            GooeyVoiceSearchBar(
                query = "Bohemian Rhapsody",
                onQueryChange = {},
                voiceSearchState = VoiceSearchState.Idle
            )
        }

        // Verify input field has text
        composeTestRule.onNodeWithText("Bohemian Rhapsody").assertExists()

        // Verify Arrow button is displayed and announces "Search"
        composeTestRule.onNodeWithContentDescription("Search").assertExists()

        // Verify Clear button is also present
        composeTestRule.onNodeWithTag("clear_search_button").assertExists()
    }

    @Test
    fun microphone_button_click_triggers_voice_search() {
        var voiceClicked = false

        composeTestRule.setContent {
            GooeyVoiceSearchBar(
                query = "",
                onQueryChange = {},
                onVoiceSearchClick = { voiceClicked = true },
                voiceSearchState = VoiceSearchState.Idle
            )
        }

        composeTestRule.onNodeWithContentDescription("Voice search").performClick()
        assertTrue("Clicking mic button should invoke onVoiceSearchClick callback", voiceClicked)
    }

    @Test
    fun listening_state_exposes_listening_semantics() {
        composeTestRule.setContent {
            GooeyVoiceSearchBar(
                query = "",
                onQueryChange = {},
                voiceSearchState = VoiceSearchState.Listening("Imagine")
            )
        }

        // Verify visual listening hint
        composeTestRule.onNodeWithText("Imagine").assertExists()

        // Verify mic button has stop / listening description
        composeTestRule.onNodeWithContentDescription("Stop voice search").assertExists()

        // Verify stateDescription contains "Listening"
        composeTestRule.onNode(hasStateDescription("Listening")).assertExists()
    }

    @Test
    fun search_arrow_click_submits_query() {
        var submittedQuery = ""

        composeTestRule.setContent {
            GooeyVoiceSearchBar(
                query = "Starboy",
                onQueryChange = {},
                onSearch = { submittedQuery = it },
                voiceSearchState = VoiceSearchState.Idle
            )
        }

        // Click search arrow
        composeTestRule.onNodeWithContentDescription("Search").performClick()
        assertEquals("Starboy", submittedQuery)
    }
}
