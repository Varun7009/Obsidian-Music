package com.varun.obsidian.features.search

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSearchStateTest {

    @Test
    fun voiceSearchState_transitions_correctly() {
        var state: VoiceSearchState = VoiceSearchState.Idle
        assertTrue(state is VoiceSearchState.Idle)

        state = VoiceSearchState.Listening("Coldplay")
        assertEquals("Coldplay", (state as VoiceSearchState.Listening).partialText)

        state = VoiceSearchState.Processing
        assertTrue(state is VoiceSearchState.Processing)

        state = VoiceSearchState.Success("Coldplay Yellow")
        assertEquals("Coldplay Yellow", (state as VoiceSearchState.Success).text)

        state = VoiceSearchState.Error("Network error")
        assertEquals("Network error", (state as VoiceSearchState.Error).message)
    }

    @Test
    fun voiceSearchManager_getErrorMessage_mapsKnownCodes() {
        assertEquals("Audio recording error", VoiceSearchManager.getErrorMessage(SpeechRecognizer.ERROR_AUDIO))
        assertEquals("Speech recognition error", VoiceSearchManager.getErrorMessage(SpeechRecognizer.ERROR_CLIENT))
        assertEquals("Microphone permission required", VoiceSearchManager.getErrorMessage(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
        assertEquals("Network connection error", VoiceSearchManager.getErrorMessage(SpeechRecognizer.ERROR_NETWORK))
        assertEquals("Network timeout", VoiceSearchManager.getErrorMessage(SpeechRecognizer.ERROR_NETWORK_TIMEOUT))
        assertEquals("Didn't catch that, try again.", VoiceSearchManager.getErrorMessage(SpeechRecognizer.ERROR_NO_MATCH))
        assertEquals("Speech recognizer busy, try again.", VoiceSearchManager.getErrorMessage(SpeechRecognizer.ERROR_RECOGNIZER_BUSY))
        assertEquals("Speech server error", VoiceSearchManager.getErrorMessage(SpeechRecognizer.ERROR_SERVER))
        assertEquals("Didn't catch that, try again.", VoiceSearchManager.getErrorMessage(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        // Unknown codes fall back to a friendly retry message, never a raw error code
        assertEquals("Didn't catch that, try again.", VoiceSearchManager.getErrorMessage(999))
        assertEquals("Didn't catch that, try again.", VoiceSearchManager.getErrorMessage(-1))
    }

    @Test
    fun voiceSearchManager_normalizeRmsDb_clampsCorrectly() {
        // -7 dB or lower should clamp to 0.0f
        assertEquals(0f, VoiceSearchManager.normalizeRmsDb(-9f), 0.001f)
        assertEquals(0f, VoiceSearchManager.normalizeRmsDb(-7f), 0.001f)

        // +8 dB or higher should clamp to 1.0f
        assertEquals(1f, VoiceSearchManager.normalizeRmsDb(8f), 0.001f)
        assertEquals(1f, VoiceSearchManager.normalizeRmsDb(15f), 0.001f)

        // 0.5 dB maps to ((0.5+7)/15) = 0.5 → sqrt(0.5) ≈ 0.7071 (sqrt curve for natural response)
        assertEquals(0.7071f, VoiceSearchManager.normalizeRmsDb(0.5f), 0.001f)

        // Monotonic: louder input never decreases the output
        assertTrue(VoiceSearchManager.normalizeRmsDb(-3f) < VoiceSearchManager.normalizeRmsDb(0f))
        assertTrue(VoiceSearchManager.normalizeRmsDb(0f) < VoiceSearchManager.normalizeRmsDb(3f))
    }
}
