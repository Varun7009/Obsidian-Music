package com.varun.obsidian.core.audio.dsp

data class SessionState(
    val masterEnabled: Boolean = false,
    val preGain: Float = 0f,
    val postGain: Float = 0f,
    val hiResEnabled: Boolean = false,
    val dbfbMode: String = "Off",
    val hdrEnabled: Boolean = false,
    val hdrMode: String = "Restoration",
    val surroundMode: String = "Off",
    val bandGains: FloatArray = FloatArray(15),
    // Analog Bass
    val analogBassEnabled: Boolean = false,
    val analogBassDrive: Float = 0.4f,
    val analogBassWarmth: Float = 0.7f,
    val analogBassDrift: Float = 0.2f,
    val analogBassPultecBoost: Float = 0.5f,
    val analogBassPultecCut: Float = 0.3f,
    val analogBassPultecFreqIndex: Int = 2,
    // Tube Warmth
    val tubeWarmthEnabled: Boolean = false,
    val tubeWarmthIntensity: Float = 0.5f,
    // Mobile Bass
    val mobileBassEnabled: Boolean = false,
    val mobileBassIntensity: Float = 0.5f,
    // Harmonic Exciter
    val harmonicExciterEnabled: Boolean = false,
    val harmonicExciterIntensity: Float = 0.5f,
    // Parametric EQ
    val peqEnabled: Boolean = false,
    val peqBands: String = "",
    // SBC Enhancement
    val sbcModeEnabled: Boolean = false,
    // Device type & quality tier
    val deviceType: String = "General",
    val deviceQualityTier: Float = 0.5f,
    // Crossfeed
    val crossfeedEnabled: Boolean = false,
    val crossfeedStrength: Float = 0.5f,
    // Loudness Contour (ISO 226)
    val loudnessEnabled: Boolean = false,
    val loudnessAmount: Float = 0.7f,
    val loudnessReferencePhon: Float = 80f,
    // Gain staging
    val preciseGainStaging: Boolean = true,
    // Selected EQ preset name
    val selectedPresetName: String = ""
)
