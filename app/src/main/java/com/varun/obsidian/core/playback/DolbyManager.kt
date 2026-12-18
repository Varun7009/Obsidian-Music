package com.varun.obsidian.core.playback

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaCodecList
import android.media.Spatializer
import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import android.os.Build
import android.util.Log
import androidx.media3.common.C

data class DolbyHardwareReport(
    val isSupported: Boolean,
    val deviceName: String,
    val matchedFeatures: List<String>,
    val details: String
)

object DolbyDetector {
    private const val TAG = "DolbyDetector"

    fun checkHardwareSupport(context: Context): DolbyHardwareReport {
        val features = mutableListOf<String>()
        val deviceName = "${Build.MANUFACTURER.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }} ${Build.MODEL}"

        // 1. Check MediaCodecList for EAC3/AC4 decoders
        try {
            val codecList = MediaCodecList(MediaCodecList.ALL_CODECS)
            for (info in codecList.codecInfos) {
                if (info.isEncoder) continue
                for (type in info.supportedTypes) {
                    if (type.equals("audio/eac3", ignoreCase = true) && !features.contains("Dolby Digital Plus (E-AC-3) Decoder")) {
                        features.add("Dolby Digital Plus (E-AC-3) Decoder")
                    }
                    if (type.equals("audio/eac3-joc", ignoreCase = true) && !features.contains("Dolby Atmos (E-AC-3 JOC) Decoder")) {
                        features.add("Dolby Atmos (E-AC-3 JOC) Decoder")
                    }
                    if (type.equals("audio/ac4", ignoreCase = true) && !features.contains("Dolby AC-4 Immersive Decoder")) {
                        features.add("Dolby AC-4 Immersive Decoder")
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error checking MediaCodecList: ${e.message}")
        }

        // 2. Check AudioEffect.queryEffects for Dolby/Atmos descriptors
        try {
            val effects = AudioEffect.queryEffects()
            if (effects != null) {
                for (desc in effects) {
                    val name = desc.name ?: ""
                    val implementor = desc.implementor ?: ""
                    if (name.contains("Dolby", ignoreCase = true) ||
                        name.contains("Atmos", ignoreCase = true) ||
                        implementor.contains("Dolby", ignoreCase = true)
                    ) {
                        val feature = "Hardware Dolby DSP ($name)"
                        if (!features.contains(feature)) {
                            features.add(feature)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error querying audio effects: ${e.message}")
        }

        // 3. Check Android 13+ (API 33+) System Spatializer
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val spatializer = audioManager?.spatializer
                if (spatializer != null && spatializer.immersiveAudioLevel != Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE) {
                    features.add("Android ${Build.VERSION.RELEASE} Hardware Spatializer")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error querying Spatializer: ${e.message}")
        }

        // 4. Check OEM Dolby packages (Samsung, Xiaomi, OnePlus, Motorola)
        try {
            val pm = context.packageManager
            val dolbyPackages = listOf(
                "com.samsung.android.soundalive" to "Samsung SoundAlive Dolby Engine",
                "com.dolby.daxappui" to "Dolby Atmos Audio Service",
                "com.dolby.daxservice" to "Dolby DAX Hardware Service",
                "com.dolby.atmos" to "Dolby Atmos System Module",
                "com.dolby.audio" to "Dolby Audio Hardware Driver"
            )
            for ((pkg, label) in dolbyPackages) {
                try {
                    pm.getPackageInfo(pkg, 0)
                    if (!features.contains(label)) {
                        features.add(label)
                    }
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error checking package info: ${e.message}")
        }

        val isSupported = features.isNotEmpty()
        val details = if (isSupported) {
            "Hardware Dolby Atmos and Spatial Audio capabilities detected on $deviceName."
        } else {
            "No hardware Dolby Atmos decoders or OEM DSP found on this device."
        }

        return DolbyHardwareReport(
            isSupported = isSupported,
            deviceName = deviceName,
            matchedFeatures = features,
            details = details
        )
    }

    fun isHardwareDolbySupported(context: Context): Boolean =
        checkHardwareSupport(context).isSupported
}

/**
 * Manages system-level audio effect session broadcasts for OEM Dolby Atmos / SoundAlive
 * integration.
 *
 * Exists to notify Samsung/OEM DSP drivers of active media sessions via standard Android
 * broadcasts [ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION] and [ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION].
 *
 * NOTE: Does NOT instantiate custom [Virtualizer], [BassBoost], or [Equalizer] hardware audiofx
 * instances on the AudioTrack session ID. On Samsung Galaxy and modern OEM devices, creating
 * hardware audiofx directly on the player session forces AudioFlinger into legacy 16-bit effect chains,
 * causing severe buffer underruns, clicks, pops, and crackling on FLAC / high-bitrate / float audio.
 * Real-time audio processing is performed in software by [SpatialAudioProcessor] inside ExoPlayer's pipeline.
 */
class SpatialAudioEngine(private val context: Context) {
    private var advertisedSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var dolbyAtmosActive: Boolean = false

    companion object {
        private const val TAG = "SpatialAudioEngine"
    }

    fun updateSession(
        sessionId: Int,
        shouldAdvertise: Boolean,
        isLossless: Boolean = false,
        isFloat: Boolean = false
    ) {
        val nerdLossless = com.varun.obsidian.core.sources.NerdStats.current.value?.let { it.isLossless || it.isHiRes } == true
        val suppressEffects = isLossless || isFloat || nerdLossless

        if (!shouldAdvertise || sessionId <= 0 || sessionId == C.AUDIO_SESSION_ID_UNSET) {
            closeSession()
            return
        }
        if (suppressEffects) {
            if (advertisedSessionId != C.AUDIO_SESSION_ID_UNSET) {
                closeSession()
            }
            return
        }
        if (advertisedSessionId == sessionId) return
        advertisedSessionId = sessionId
        try {
            val intent = Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
            }
            context.sendBroadcast(intent)
            Log.d(TAG, "Broadcasted ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION for session $sessionId")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to broadcast session open: ${e.message}")
        }
    }

    fun closeSession() {
        val sessionId = advertisedSessionId
        if (sessionId <= 0 || sessionId == C.AUDIO_SESSION_ID_UNSET) return
        advertisedSessionId = C.AUDIO_SESSION_ID_UNSET
        try {
            val intent = Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
            }
            context.sendBroadcast(intent)
            Log.d(TAG, "Broadcasted ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION for session $sessionId")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to broadcast session close: ${e.message}")
        }
    }

    fun attachPlayerA(audioSessionId: Int, isLossless: Boolean = false, isFloat: Boolean = false) {
        if (audioSessionId > 0 && audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
            updateSession(audioSessionId, true, isLossless = isLossless, isFloat = isFloat)
        }
    }

    fun attachPlayerB(audioSessionId: Int) {
        // Player B is standby; do not steal active effect session from Player A
    }

    fun applyDolbyAtmos(enabled: Boolean) {
        dolbyAtmosActive = enabled
        if (enabled && advertisedSessionId > 0 && advertisedSessionId != C.AUDIO_SESSION_ID_UNSET) {
            val current = advertisedSessionId
            closeSession()
            updateSession(current, true)
        }
        Log.d(TAG, "Applied Dolby Atmos: $enabled")
    }

    fun applyQualityMode(quality: String) {
        val isDolby = quality.contains("Dolby", ignoreCase = true)
        if (isDolby) {
            applyDolbyAtmos(true)
        }
    }

    fun release() {
        closeSession()
    }
}
