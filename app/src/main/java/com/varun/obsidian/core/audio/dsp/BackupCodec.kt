package com.varun.obsidian.core.audio.dsp

import org.json.JSONArray
import org.json.JSONObject

/**
 * Serializes [SessionState] plus saved [SavedEqPreset]s into a single JSON document, and back.
 * Used for exporting and importing equalizer & sound enhancements in Obsidian.
 */
object BackupCodec {
    private const val FORMAT_VERSION = 1

    fun encode(state: SessionState, presets: List<SavedEqPreset>): String {
        val root = JSONObject()
        root.put("formatVersion", FORMAT_VERSION)

        val s = JSONObject()
        s.put("masterEnabled", state.masterEnabled)
        s.put("preGain", state.preGain.toDouble())
        s.put("postGain", state.postGain.toDouble())
        s.put("hiResEnabled", state.hiResEnabled)
        s.put("dbfbMode", state.dbfbMode)
        s.put("hdrEnabled", state.hdrEnabled)
        s.put("hdrMode", state.hdrMode)
        s.put("surroundMode", state.surroundMode)
        s.put("bandGains", JSONArray().apply { state.bandGains.forEach { put(it.toDouble()) } })
        s.put("analogBassEnabled", state.analogBassEnabled)
        s.put("analogBassDrive", state.analogBassDrive.toDouble())
        s.put("analogBassWarmth", state.analogBassWarmth.toDouble())
        s.put("analogBassDrift", state.analogBassDrift.toDouble())
        s.put("analogBassPultecBoost", state.analogBassPultecBoost.toDouble())
        s.put("analogBassPultecCut", state.analogBassPultecCut.toDouble())
        s.put("analogBassPultecFreqIndex", state.analogBassPultecFreqIndex)
        s.put("tubeWarmthEnabled", state.tubeWarmthEnabled)
        s.put("tubeWarmthIntensity", state.tubeWarmthIntensity.toDouble())
        s.put("mobileBassEnabled", state.mobileBassEnabled)
        s.put("mobileBassIntensity", state.mobileBassIntensity.toDouble())
        s.put("harmonicExciterEnabled", state.harmonicExciterEnabled)
        s.put("harmonicExciterIntensity", state.harmonicExciterIntensity.toDouble())
        s.put("peqEnabled", state.peqEnabled)
        s.put("peqBands", state.peqBands)
        s.put("sbcModeEnabled", state.sbcModeEnabled)
        s.put("deviceType", state.deviceType)
        s.put("deviceQualityTier", state.deviceQualityTier.toDouble())
        s.put("crossfeedEnabled", state.crossfeedEnabled)
        s.put("crossfeedStrength", state.crossfeedStrength.toDouble())
        s.put("loudnessEnabled", state.loudnessEnabled)
        s.put("loudnessAmount", state.loudnessAmount.toDouble())
        s.put("loudnessReferencePhon", state.loudnessReferencePhon.toDouble())
        s.put("preciseGainStaging", state.preciseGainStaging)
        s.put("selectedPresetName", state.selectedPresetName)
        root.put("sessionState", s)

        val presetsArray = JSONArray()
        presets.forEach { preset ->
            val gains = JSONArray().apply { preset.gains.forEach { put(it.toDouble()) } }
            presetsArray.put(JSONObject().put("name", preset.name).put("gains", gains))
        }
        root.put("eqPresets", presetsArray)

        return root.toString(2)
    }

    data class DecodedBackup(
        val sessionState: SessionState,
        val eqPresets: List<SavedEqPreset>
    )

    fun decode(raw: String): DecodedBackup? = runCatching {
        val root = JSONObject(raw)
        val s = root.getJSONObject("sessionState")

        fun bandGainsFrom(json: JSONObject): FloatArray {
            val arr = json.getJSONArray("bandGains")
            return JadooDspManager.sanitizeBandGains(
                FloatArray(EqBands.count) { i -> arr.optDouble(i, 0.0).toFloat() }
            )
        }

        val sessionState = SessionState(
            masterEnabled = s.optBoolean("masterEnabled", false),
            preGain = s.optDouble("preGain", 0.0).toFloat(),
            postGain = s.optDouble("postGain", 0.0).toFloat(),
            hiResEnabled = s.optBoolean("hiResEnabled", false),
            dbfbMode = s.optString("dbfbMode", "Off"),
            hdrEnabled = s.optBoolean("hdrEnabled", false),
            hdrMode = s.optString("hdrMode", "Restoration"),
            surroundMode = s.optString("surroundMode", "Off"),
            bandGains = bandGainsFrom(s),
            analogBassEnabled = s.optBoolean("analogBassEnabled", false),
            analogBassDrive = s.optDouble("analogBassDrive", 0.4).toFloat(),
            analogBassWarmth = s.optDouble("analogBassWarmth", 0.7).toFloat(),
            analogBassDrift = s.optDouble("analogBassDrift", 0.2).toFloat(),
            analogBassPultecBoost = s.optDouble("analogBassPultecBoost", 0.5).toFloat(),
            analogBassPultecCut = s.optDouble("analogBassPultecCut", 0.3).toFloat(),
            analogBassPultecFreqIndex = s.optInt("analogBassPultecFreqIndex", 2),
            tubeWarmthEnabled = s.optBoolean("tubeWarmthEnabled", false),
            tubeWarmthIntensity = s.optDouble("tubeWarmthIntensity", 0.5).toFloat(),
            mobileBassEnabled = s.optBoolean("mobileBassEnabled", false),
            mobileBassIntensity = s.optDouble("mobileBassIntensity", 0.5).toFloat(),
            harmonicExciterEnabled = s.optBoolean("harmonicExciterEnabled", false),
            harmonicExciterIntensity = s.optDouble("harmonicExciterIntensity", 0.5).toFloat(),
            peqEnabled = s.optBoolean("peqEnabled", false),
            peqBands = s.optString("peqBands", ""),
            sbcModeEnabled = s.optBoolean("sbcModeEnabled", false),
            deviceType = s.optString("deviceType", "General"),
            deviceQualityTier = s.optDouble("deviceQualityTier", 0.5).toFloat(),
            crossfeedEnabled = s.optBoolean("crossfeedEnabled", false),
            crossfeedStrength = s.optDouble("crossfeedStrength", 0.5).toFloat(),
            loudnessEnabled = s.optBoolean("loudnessEnabled", false),
            loudnessAmount = s.optDouble("loudnessAmount", 0.7).toFloat(),
            loudnessReferencePhon = s.optDouble("loudnessReferencePhon", 80.0).toFloat(),
            preciseGainStaging = s.optBoolean("preciseGainStaging", true),
            selectedPresetName = s.optString("selectedPresetName", "")
        )

        val presets = mutableListOf<SavedEqPreset>()
        val presetsArr = root.optJSONArray("eqPresets")
        if (presetsArr != null) {
            for (i in 0 until presetsArr.length()) {
                val obj = presetsArr.getJSONObject(i)
                val gainsArr = obj.getJSONArray("gains")
                presets.add(
                    SavedEqPreset(
                        name = obj.getString("name"),
                        gains = JadooDspManager.sanitizeBandGains(
                            FloatArray(EqBands.count) { idx ->
                                gainsArr.optDouble(idx, 0.0).toFloat()
                            }
                        )
                    )
                )
            }
        }

        DecodedBackup(sessionState, presets)
    }.getOrNull()
}
