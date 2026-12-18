package com.varun.obsidian.features.search

/**
 * Deprecated: Concurrently opening AudioRecord on AudioSource.MIC while SpeechRecognizer
 * is running causes native audio HAL collisions and hardware session crashes on Android.
 * SpeechRecognizer natively provides RMS dB amplitude through RecognitionListener.onRmsChanged.
 */
class AudioAmplitudeMonitor {
    fun start(onAmplitude: (Float) -> Unit) {
        // No-op: amplitude is natively handled by RecognitionListener.onRmsChanged
    }

    fun stop() {
        // No-op
    }
}

