package com.varun.obsidian.features.player

/** What the Audio Pipeline panel says about the equalizer. */
internal data class PipelineDspStatus(
    val bitPerfect: Boolean,
    val masterEnabled: Boolean,
    val attached: Boolean,
    val attachFailed: Boolean,
    val presetName: String,
    val peqEnabled: Boolean,
    val peqBandsOn: Int,
) {
    /** Bit-Perfect overrides the equalizer. */
    val isActive: Boolean get() = masterEnabled && !bitPerfect

    /** True only while the equalizer is enabled and actually attached to an audio session. */
    val isProcessing: Boolean get() = isActive && attached

    val isUnavailable: Boolean get() = attachFailed && !attached

    val masterLabel: String
        get() = when {
            bitPerfect -> "Bypassed (Bit-Perfect)"
            !masterEnabled -> "Bypassed (Direct)"
            attached -> "Active (Studio Dynamics)"
            attachFailed -> "Effect unavailable"
            else -> "Enabled (Waiting for audio)"
        }

    val equalizerLabel: String
        get() = when {
            !isActive -> "Bypassed"
            isUnavailable -> "Unavailable"
            else -> "$presetName (15-Band)"
        }

    val parametricLabel: String
        get() = when {
            !isActive -> "Bypassed"
            !peqEnabled -> "Disabled"
            isUnavailable -> "Unavailable"
            peqBandsOn == 0 -> "Enabled (No bands on)"
            peqBandsOn == 1 -> "Enabled (1 band on)"
            else -> "Enabled ($peqBandsOn bands on)"
        }

    fun dbfbLabel(modeName: String, enabled: Boolean): String = when {
        !isActive || !enabled -> "Disabled"
        isUnavailable -> "Unavailable"
        attached -> "$modeName (Dual MBC)"
        else -> "$modeName (Waiting for audio)"
    }

    fun analogBassLabel(enabled: Boolean): String = when {
        !isActive || !enabled -> "Disabled"
        isUnavailable -> "Unavailable"
        attached -> "Active (Tube Drive & Warmth)"
        else -> "Enabled (Waiting for audio)"
    }
}

/** An enabled equalizer always processes the sound, even when its curve is flat. */
internal fun isPipelineBitExact(
    lossless: Boolean,
    outputExact: Boolean,
    dsp: PipelineDspStatus,
    otherEffectsActive: Boolean,
): Boolean = lossless && outputExact && !dsp.isActive && !otherEffectsActive

internal fun bitExactnessLabel(
    bitExact: Boolean,
    lossless: Boolean,
    dsp: PipelineDspStatus,
    fx8dReverbActive: Boolean,
    otherEffectsActive: Boolean,
): String = when {
    bitExact -> "Bit-Exact (Unaltered PCM)"
    dsp.isProcessing && fx8dReverbActive -> "Enhanced (32-bit Float JadOO DSP + 8D/Reverb)"
    dsp.isProcessing -> "Enhanced (32-bit Float JadOO DSP)"
    fx8dReverbActive -> "Enhanced (32-bit Float 8D/Reverb)"
    otherEffectsActive -> "Enhanced (32-bit Float)"
    !lossless -> "Not Bit-Exact (Lossy Source)"
    dsp.isUnavailable -> "Unaltered by EQ (Effect unavailable)"
    dsp.isActive -> "Waiting for audio (EQ enabled)"
    else -> "Not Bit-Exact (Converted for Output)"
}
