package com.varun.obsidian.features.search

sealed class VoiceSearchState {
    object Idle : VoiceSearchState()
    data class Listening(val partialText: String = "") : VoiceSearchState()
    object Processing : VoiceSearchState()
    data class Success(val text: String) : VoiceSearchState()
    data class Error(val message: String) : VoiceSearchState()
}
