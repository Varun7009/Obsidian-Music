package com.varun.obsidian.features.search

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

class VoiceSearchManager(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null

    private val _state = MutableStateFlow<VoiceSearchState>(VoiceSearchState.Idle)
    val state: StateFlow<VoiceSearchState> = _state.asStateFlow()

    private val _voiceAmplitude = MutableStateFlow(0f)
    val voiceAmplitude: StateFlow<Float> = _voiceAmplitude.asStateFlow()

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            _state.value = VoiceSearchState.Error("Speech recognition not available on this device.")
            return
        }

        runOnMain {
            cleanupInternal()

            try {
                var latestPartialText = ""

                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                    setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            _state.value = VoiceSearchState.Listening("")
                        }

                        override fun onBeginningOfSpeech() {
                            if (_state.value !is VoiceSearchState.Listening) {
                                _state.value = VoiceSearchState.Listening("")
                            }
                        }

                        override fun onRmsChanged(rmsdB: Float) {
                            _voiceAmplitude.value = normalizeRmsDb(rmsdB)
                        }

                        override fun onBufferReceived(buffer: ByteArray?) {}

                        override fun onEndOfSpeech() {
                            _voiceAmplitude.value = 0f
                            _state.value = VoiceSearchState.Processing
                        }

                        override fun onError(error: Int) {
                            _voiceAmplitude.value = 0f
                            // If engine timed out on final silence but we already captured valid partial words, use them!
                            if ((error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) && latestPartialText.isNotBlank()) {
                                _state.value = VoiceSearchState.Success(latestPartialText)
                            } else {
                                val message = getErrorMessage(error)
                                _state.value = VoiceSearchState.Error(message)
                            }
                            cleanupInternal()
                        }

                        override fun onResults(results: Bundle?) {
                            _voiceAmplitude.value = 0f
                            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            val text = matches?.firstOrNull()?.trim()
                            val finalText = if (!text.isNullOrBlank()) text else latestPartialText
                            if (finalText.isNotBlank()) {
                                _state.value = VoiceSearchState.Success(finalText)
                            } else {
                                _state.value = VoiceSearchState.Error("Didn't catch that, try again.")
                            }
                            cleanupInternal()
                        }

                        override fun onPartialResults(partialResults: Bundle?) {
                            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            val text = matches?.firstOrNull()?.trim()
                            if (!text.isNullOrBlank()) {
                                latestPartialText = text
                                _state.value = VoiceSearchState.Listening(text)
                            }
                        }

                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                    putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 3500L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
                    putExtra("android.speech.extra.DICTATION_MODE", true)
                }

                _state.value = VoiceSearchState.Listening("")
                _voiceAmplitude.value = 0f
                speechRecognizer?.startListening(intent)
            } catch (e: Exception) {
                _voiceAmplitude.value = 0f
                _state.value = VoiceSearchState.Error(e.message ?: "Failed to start listening")
                cleanupInternal()
            }
        }
    }

    fun stopListening() {
        runOnMain {
            if (_state.value is VoiceSearchState.Listening) {
                _state.value = VoiceSearchState.Processing
            }
            _voiceAmplitude.value = 0f
            try {
                speechRecognizer?.stopListening()
            } catch (e: Exception) {
                // Ignore
            }
        }
    }

    fun reset() {
        runOnMain {
            cleanupInternal()
            _state.value = VoiceSearchState.Idle
            _voiceAmplitude.value = 0f
        }
    }

    fun resetIfTerminal() {
        runOnMain {
            if (_state.value is VoiceSearchState.Success || _state.value is VoiceSearchState.Error) {
                cleanupInternal()
                _state.value = VoiceSearchState.Idle
                _voiceAmplitude.value = 0f
            }
        }
    }

    fun cleanup() {
        runOnMain {
            cleanupInternal()
            _state.value = VoiceSearchState.Idle
            _voiceAmplitude.value = 0f
        }
    }

    private fun cleanupInternal() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (e: Exception) {
            // Ignore cleanup errors
        } finally {
            speechRecognizer = null
        }
    }

    companion object {
        fun getErrorMessage(error: Int): String {
            return when (error) {
                SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
                SpeechRecognizer.ERROR_CLIENT -> "Speech recognition error"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required"
                SpeechRecognizer.ERROR_NETWORK -> "Network connection error"
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timeout"
                SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that, try again."
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer busy, try again."
                SpeechRecognizer.ERROR_SERVER -> "Speech server error"
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that, try again."
                else -> "Didn't catch that, try again."
            }
        }

        fun normalizeRmsDb(rmsdB: Float): Float {
            // Android onRmsChanged typically yields -8.0 to +10.0+ dB
            val normalized = ((rmsdB + 7f) / 15f).coerceIn(0f, 1f)
            return kotlin.math.sqrt(normalized)
        }
    }
}