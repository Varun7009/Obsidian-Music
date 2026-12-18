package com.varun.obsidian.core.audio.dsp

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.varun.obsidian.core.audio.AudioRouting
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

data class DspRouteContext(
    val kind: AudioRouting.Kind = AudioRouting.Kind.PHONE,
    val deviceName: String = "Phone Speaker",
    val sampleRateHz: Float = 48_000f,
    val volumeFraction: Float = 0.7f,
) {
    val isBluetooth: Boolean get() = kind == AudioRouting.Kind.BLUETOOTH
    val isHeadphone: Boolean get() = kind == AudioRouting.Kind.BLUETOOTH || kind == AudioRouting.Kind.WIRED || kind == AudioRouting.Kind.USB
}

@Singleton
class JadooDspManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "JadooDspManager"
        private const val PREFS_NAME = "obsidian_dsp_prefs"
        const val SAFE_EQ_MIN_DB = -12f
        const val SAFE_EQ_MAX_DB = 12f
        const val EQ_WARN_ABS_DB = 6f
        const val EQ_CLIFF_DELTA_DB = 10f

        internal fun shouldAttachHardwareEffect(masterEnabled: Boolean): Boolean = masterEnabled

        internal fun quantizeDb(db: Float, min: Float = -15f, max: Float = 15f): Float {
            if (!db.isFinite()) return 0f
            val clamped = db.coerceIn(min, max)
            val rounded = kotlin.math.round(clamped * 20f) / 20f
            return if (kotlin.math.abs(rounded) < 0.03f) 0f else rounded
        }

        internal fun sanitizeBandGains(gains: FloatArray): FloatArray =
            FloatArray(EqBands.count) { i ->
                quantizeDb(gains.getOrNull(i) ?: 0f, SAFE_EQ_MIN_DB, SAFE_EQ_MAX_DB)
            }

        internal fun hasExtremeBandCurve(gains: FloatArray): Boolean {
            for (i in 0 until gains.size) {
                val g = gains[i]
                if (!g.isFinite() || kotlin.math.abs(g) > EQ_WARN_ABS_DB) return true
                if (i > 0 && kotlin.math.abs(g - gains[i - 1]) >= EQ_CLIFF_DELTA_DB) return true
            }
            return false
        }

        internal fun quantizeUnit(value: Float): Float =
            kotlin.math.round(value.coerceIn(0f, 1f) * 100f) / 100f

        val BUILT_IN_PRESETS = listOf(
            SavedEqPreset("Flat", FloatArray(EqBands.count) { 0f }),
            SavedEqPreset("Bass Boost", floatArrayOf(5.5f, 5.0f, 4.0f, 3.0f, 1.5f, 0.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
            SavedEqPreset("Treble Boost", floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0.5f, 1.0f, 2.0f, 3.0f, 4.0f, 4.5f, 5.0f, 5.5f)),
            SavedEqPreset("Rock", floatArrayOf(4.5f, 3.5f, 2.5f, 1.0f, -0.5f, -1.0f, 0.5f, 1.5f, 2.5f, 3.0f, 3.5f, 4.0f, 4.0f, 4.5f, 5.0f)),
            SavedEqPreset("Electronic", floatArrayOf(5.0f, 4.5f, 3.5f, 1.5f, 0f, -1.0f, 0.5f, 1.0f, 1.5f, 2.5f, 3.5f, 4.0f, 4.5f, 5.0f, 5.0f)),
            SavedEqPreset("Vocal", floatArrayOf(-1.5f, -1.0f, -0.5f, 0f, 1.0f, 2.0f, 2.5f, 3.0f, 2.5f, 1.5f, 1.0f, 0f, -0.5f, -1.0f, -1.5f)),
            SavedEqPreset("Classical", floatArrayOf(3.0f, 2.5f, 2.0f, 1.5f, 1.0f, 0.5f, 0f, 0f, 0f, 0.5f, 1.0f, 1.5f, 2.0f, 2.5f, 3.0f)),
            SavedEqPreset("Pop", floatArrayOf(1.5f, 2.0f, 3.0f, 3.5f, 2.0f, 0.5f, 0f, 0.5f, 1.0f, 2.0f, 3.0f, 3.5f, 3.0f, 2.5f, 2.0f))
        )
    }

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    val dspEngine = DspEngine()
    private var activeSessionId: Int = -1

    private val _activeSessionIdState = MutableStateFlow(-1)
    val activeSessionIdState: StateFlow<Int> = _activeSessionIdState.asStateFlow()

    private val _isAttached = MutableStateFlow(false)
    val isAttached: StateFlow<Boolean> = _isAttached.asStateFlow()

    private val _attachError = MutableStateFlow<String?>(null)
    val attachError: StateFlow<String?> = _attachError.asStateFlow()

    private val _routeContext = MutableStateFlow(DspRouteContext())
    val routeContext: StateFlow<DspRouteContext> = _routeContext.asStateFlow()

    val digitalFilterEngine = DigitalFilterEngine()

    // State flows
    private val _masterEnabled = MutableStateFlow(prefs.getBoolean("master_enabled", false))
    val masterEnabled: StateFlow<Boolean> = _masterEnabled.asStateFlow()

    private val _bandGains = MutableStateFlow(loadBandGains())
    val bandGains: StateFlow<FloatArray> = _bandGains.asStateFlow()

    private val _selectedPresetName = MutableStateFlow(prefs.getString("selected_preset", "Flat") ?: "Flat")
    val selectedPresetName: StateFlow<String> = _selectedPresetName.asStateFlow()

    private val _analogBassEnabled = MutableStateFlow(prefs.getBoolean("analog_bass_enabled", false))
    val analogBassEnabled: StateFlow<Boolean> = _analogBassEnabled.asStateFlow()

    private val _analogBassDrive = MutableStateFlow(prefs.getFloat("analog_bass_drive", 0.4f))
    val analogBassDrive: StateFlow<Float> = _analogBassDrive.asStateFlow()

    private val _analogBassWarmth = MutableStateFlow(prefs.getFloat("analog_bass_warmth", 0.7f))
    val analogBassWarmth: StateFlow<Float> = _analogBassWarmth.asStateFlow()

    private val _analogBassDrift = MutableStateFlow(prefs.getFloat("analog_bass_drift", 0.2f))
    val analogBassDrift: StateFlow<Float> = _analogBassDrift.asStateFlow()

    private val _analogBassPultecBoost = MutableStateFlow(prefs.getFloat("analog_bass_pultec_boost", 0.5f))
    val analogBassPultecBoost: StateFlow<Float> = _analogBassPultecBoost.asStateFlow()

    private val _analogBassPultecCut = MutableStateFlow(prefs.getFloat("analog_bass_pultec_cut", 0.3f))
    val analogBassPultecCut: StateFlow<Float> = _analogBassPultecCut.asStateFlow()

    private val _analogBassPultecFreqIndex = MutableStateFlow(prefs.getInt("analog_bass_pultec_freq", 2).coerceIn(0, AnalogBassEngine.PULTEC_FREQUENCIES.lastIndex))
    val analogBassPultecFreqIndex: StateFlow<Int> = _analogBassPultecFreqIndex.asStateFlow()

    private val _dbfbMode = MutableStateFlow(loadDbfbMode())
    val dbfbMode: StateFlow<DbfbMode> = _dbfbMode.asStateFlow()

    private val _hiResEnabled = MutableStateFlow(prefs.getBoolean("hi_res_enabled", false))
    val hiResEnabled: StateFlow<Boolean> = _hiResEnabled.asStateFlow()

    private val _hdrDynamicsEnabled = MutableStateFlow(prefs.getBoolean("hdr_dynamics_enabled", false))
    val hdrDynamicsEnabled: StateFlow<Boolean> = _hdrDynamicsEnabled.asStateFlow()

    private val _hdrMode = MutableStateFlow(loadHdrMode())
    val hdrMode: StateFlow<HdrMode> = _hdrMode.asStateFlow()

    private val _surroundMode = MutableStateFlow(loadSurroundMode())
    val surroundMode: StateFlow<SurroundMode> = _surroundMode.asStateFlow()

    private val _tubeWarmthEnabled = MutableStateFlow(prefs.getBoolean("tube_warmth_enabled", false))
    val tubeWarmthEnabled: StateFlow<Boolean> = _tubeWarmthEnabled.asStateFlow()

    private val _tubeWarmthIntensity = MutableStateFlow(prefs.getFloat("tube_warmth_intensity", 0.5f))
    val tubeWarmthIntensity: StateFlow<Float> = _tubeWarmthIntensity.asStateFlow()

    private val _mobileBassEnabled = MutableStateFlow(prefs.getBoolean("mobile_bass_enabled", false))
    val mobileBassEnabled: StateFlow<Boolean> = _mobileBassEnabled.asStateFlow()

    private val _mobileBassIntensity = MutableStateFlow(prefs.getFloat("mobile_bass_intensity", 0.5f))
    val mobileBassIntensity: StateFlow<Float> = _mobileBassIntensity.asStateFlow()

    private val _harmonicExciterEnabled = MutableStateFlow(prefs.getBoolean("harmonic_exciter_enabled", false))
    val harmonicExciterEnabled: StateFlow<Boolean> = _harmonicExciterEnabled.asStateFlow()

    private val _harmonicExciterIntensity = MutableStateFlow(prefs.getFloat("harmonic_exciter_intensity", 0.5f))
    val harmonicExciterIntensity: StateFlow<Float> = _harmonicExciterIntensity.asStateFlow()

    private val _autoDeviceProfile = MutableStateFlow(prefs.getBoolean("auto_device_profile", true))
    val autoDeviceProfile: StateFlow<Boolean> = _autoDeviceProfile.asStateFlow()

    private val _deviceType = MutableStateFlow(loadDeviceType())
    val deviceType: StateFlow<DeviceType> = _deviceType.asStateFlow()

    private val _effectiveDeviceType = MutableStateFlow(resolveEffectiveDeviceType())
    val effectiveDeviceType: StateFlow<DeviceType> = _effectiveDeviceType.asStateFlow()

    private val _deviceQualityTier = MutableStateFlow(prefs.getFloat("device_quality_tier", 0.6f).coerceIn(0f, 1f))
    val deviceQualityTier: StateFlow<Float> = _deviceQualityTier.asStateFlow()

    private val _crossfeedEnabled = MutableStateFlow(prefs.getBoolean("crossfeed_enabled", false))
    val crossfeedEnabled: StateFlow<Boolean> = _crossfeedEnabled.asStateFlow()

    private val _crossfeedStrength = MutableStateFlow(prefs.getFloat("crossfeed_strength", 0.5f).coerceIn(0f, 1f))
    val crossfeedStrength: StateFlow<Float> = _crossfeedStrength.asStateFlow()

    private val _sbcModeEnabled = MutableStateFlow(prefs.getBoolean("sbc_mode_enabled", false))
    val sbcModeEnabled: StateFlow<Boolean> = _sbcModeEnabled.asStateFlow()

    private val _loudnessEnabled = MutableStateFlow(prefs.getBoolean("loudness_enabled", false))
    val loudnessEnabled: StateFlow<Boolean> = _loudnessEnabled.asStateFlow()

    private val _loudnessAmount = MutableStateFlow(prefs.getFloat("loudness_amount", 0.7f).coerceIn(0f, 1f))
    val loudnessAmount: StateFlow<Float> = _loudnessAmount.asStateFlow()

    private val _loudnessReferencePhon = MutableStateFlow(
        prefs.getFloat("loudness_ref_phon", LoudnessContour.DEFAULT_REFERENCE_PHON)
            .coerceIn(60f, LoudnessContour.MAX_PHON)
    )
    val loudnessReferencePhon: StateFlow<Float> = _loudnessReferencePhon.asStateFlow()

    private val _peqEnabled = MutableStateFlow(prefs.getBoolean("peq_enabled", false))
    val peqEnabled: StateFlow<Boolean> = _peqEnabled.asStateFlow()
    val peqBandStates: StateFlow<List<DigitalFilterEngine.BiquadBandState>> = digitalFilterEngine.bandStates

    private val _preciseGainStaging = MutableStateFlow(prefs.getBoolean("precise_gain_staging", true))
    val preciseGainStaging: StateFlow<Boolean> = _preciseGainStaging.asStateFlow()

    private val _gainBudgetDb = MutableStateFlow(0f)
    val gainBudgetDb: StateFlow<Float> = _gainBudgetDb.asStateFlow()

    private val _headroomMakeupDb = MutableStateFlow(0f)
    val headroomMakeupDb: StateFlow<Float> = _headroomMakeupDb.asStateFlow()

    private val _preGainDb = MutableStateFlow(prefs.getFloat("pre_gain", 0f))
    val preGainDb: StateFlow<Float> = _preGainDb.asStateFlow()

    private val _postGainDb = MutableStateFlow(prefs.getFloat("post_gain", 0f))
    val postGainDb: StateFlow<Float> = _postGainDb.asStateFlow()

    private val _savedPresets = MutableStateFlow(loadSavedCustomPresets())
    val savedPresets: StateFlow<List<SavedEqPreset>> = _savedPresets.asStateFlow()

    private val _netPreEqCurveDb = MutableStateFlow(FloatArray(EqBands.count))
    val netPreEqCurveDb: StateFlow<FloatArray> = _netPreEqCurveDb.asStateFlow()

    init {
        digitalFilterEngine.initialize(_routeContext.value.sampleRateHz)
        digitalFilterEngine.enabled = _peqEnabled.value
        val decodedPeq = PeqBandCodec.decode(prefs.getString("peq_bands", "") ?: "")
        decodedPeq.forEachIndexed { idx, band -> digitalFilterEngine.setBand(idx, band) }
        _netPreEqCurveDb.value = computeNetPreEqGains()
    }

    // ── Session & Route Attachment ──

    fun attach(sessionId: Int, forceReattach: Boolean = false) {
        if (sessionId <= 0) return
        if (!shouldAttachHardwareEffect(_masterEnabled.value)) {
            activeSessionId = sessionId
            _activeSessionIdState.value = sessionId
            _netPreEqCurveDb.value = computeNetPreEqGains()
            if (dspEngine.dynamicsProcessing != null || DspEngine.latestAttachedState != null || _isAttached.value) {
                dspEngine.release()
                _isAttached.value = false
                _attachError.value = null
                syncHeadroomStateFlows()
            }
            DspEngine.lastDetachReason = "Master EQ OFF"
            return
        }
        if (!forceReattach &&
            sessionId == activeSessionId &&
            dspEngine.dynamicsProcessing != null &&
            DspEngine.latestAttachedState?.sessionId == sessionId
        ) {
            return
        }
        activeSessionId = sessionId
        _activeSessionIdState.value = sessionId
        reapplyDspPipeline()
    }

    fun detach(reason: String = "using saved prefs") {
        activeSessionId = -1
        _activeSessionIdState.value = -1
        _isAttached.value = false
        _attachError.value = null
        dspEngine.release()
        DspEngine.lastDetachReason = reason
    }

    fun updateRouteContext(context: DspRouteContext, forceReattach: Boolean = false) {
        val prev = _routeContext.value
        val routeKindChanged = prev.kind != context.kind
        val sampleRateChanged = kotlin.math.abs(prev.sampleRateHz - context.sampleRateHz) >= 1f
        val volumeChanged = kotlin.math.abs(prev.volumeFraction - context.volumeFraction) >= 0.015f
        if (prev == context && !forceReattach) return
        _routeContext.value = context
        _effectiveDeviceType.value = resolveEffectiveDeviceType()
        if (sampleRateChanged) {
            digitalFilterEngine.initialize(context.sampleRateHz)
        }
        val needsFullReattach = forceReattach || (routeKindChanged && (_sbcModeEnabled.value || _autoDeviceProfile.value || _crossfeedEnabled.value))
        when {
            activeSessionId > 0 && needsFullReattach -> reapplyDspPipeline()
            activeSessionId > 0 && (volumeChanged || sampleRateChanged || routeKindChanged) -> applyLivePreEqAndHeadroom()
            else -> _netPreEqCurveDb.value = computeNetPreEqGains()
        }
    }

    private fun resolveEffectiveDeviceType(): DeviceType {
        if (!_autoDeviceProfile.value) return _deviceType.value
        return when (_routeContext.value.kind) {
            AudioRouting.Kind.BLUETOOTH,
            AudioRouting.Kind.WIRED,
            AudioRouting.Kind.USB -> DeviceType.Iem
            AudioRouting.Kind.PHONE -> DeviceType.CompactSpeaker
            AudioRouting.Kind.HDMI,
            AudioRouting.Kind.OTHER -> DeviceType.HomeSpeaker
        }
    }

    private fun reapplyDspPipeline() {
        val netGains = computeNetPreEqGains()
        _netPreEqCurveDb.value = netGains
        if (activeSessionId <= 0) {
            _isAttached.value = false
            return
        }
        if (!shouldAttachHardwareEffect(_masterEnabled.value)) {
            if (dspEngine.dynamicsProcessing != null || DspEngine.latestAttachedState != null || _isAttached.value) {
                dspEngine.release()
            }
            _isAttached.value = false
            _attachError.value = null
            DspEngine.lastDetachReason = "Master EQ OFF"
            syncHeadroomStateFlows()
            return
        }
        try {
            val effectiveDevice = resolveEffectiveDeviceType()
            _effectiveDeviceType.value = effectiveDevice
            val tier = _deviceQualityTier.value
            val bassExt = effectiveDevice.bassExtension(tier)
            val trebleExt = effectiveDevice.trebleExtension(tier)
            val mobileBassExt = DeviceType.CompactSpeaker.bassExtension(tier)
            val sbcActive = _sbcModeEnabled.value && _routeContext.value.isBluetooth
            val sbcCutoff = SbcEngine.crestBandCutoffHz(_routeContext.value.sampleRateHz)
            val (preEqBassPeak, preEqTreblePeak) = computePreEqZonePeaks()

            val attached = dspEngine.attach(
                sessionId = activeSessionId,
                initialGains = netGains,
                initialPreGainDb = _preGainDb.value,
                initialPostGainDb = _postGainDb.value,
                initialMasterEnabled = _masterEnabled.value,
                hiResEnabled = _hiResEnabled.value,
                dbfbMode = _dbfbMode.value,
                surroundMode = _surroundMode.value,
                hdrDynamicsEnabled = _hdrDynamicsEnabled.value,
                hdrMode = _hdrMode.value,
                analogBassEnabled = _analogBassEnabled.value,
                analogBassDrive = _analogBassDrive.value,
                analogBassWarmth = _analogBassWarmth.value,
                analogBassDrift = _analogBassDrift.value,
                analogBassPultecBoost = _analogBassPultecBoost.value,
                analogBassPultecCut = _analogBassPultecCut.value,
                analogBassPultecFreqIndex = _analogBassPultecFreqIndex.value,
                tubeWarmthEnabled = _tubeWarmthEnabled.value,
                tubeWarmthIntensity = _tubeWarmthIntensity.value,
                mobileBassEnabled = _mobileBassEnabled.value,
                mobileBassIntensity = _mobileBassIntensity.value,
                harmonicExciterEnabled = _harmonicExciterEnabled.value,
                harmonicExciterIntensity = _harmonicExciterIntensity.value,
                preciseGainStaging = _preciseGainStaging.value,
                bassExtension = bassExt,
                trebleExtension = trebleExt,
                mobileBassExtension = mobileBassExt,
                preEqBassPeakDb = preEqBassPeak,
                preEqTreblePeakDb = preEqTreblePeak,
                sbcConditioningEnabled = sbcActive,
                sbcCrestCutoffHz = sbcCutoff,
            )
            _isAttached.value = attached
            _attachError.value = if (attached) null else "Audio HAL rejected effect topology"
            if (attached) {
                dspEngine.setEnabled(_masterEnabled.value)
            }
            syncHeadroomStateFlows()
            Log.d(TAG, "Attached JadOO DSP session=$activeSessionId attached=$attached dev=$effectiveDevice sbc=$sbcActive enabled=${_masterEnabled.value}")
        } catch (e: Exception) {
            _isAttached.value = false
            _attachError.value = e.message ?: "Failed to attach DSP"
            Log.w(TAG, "Failed to attach JadOO DSP: ${e.message}")
        }
    }

    private fun syncHeadroomStateFlows() {
        _gainBudgetDb.value = dspEngine.gainBudgetDb
        _headroomMakeupDb.value = DspEngine.latestAttachedState?.headroomMakeupDb ?: 0f
    }

    private fun currentLoudnessCompensation(): FloatArray? {
        if (!_loudnessEnabled.value) return null
        val refPhon = _loudnessReferencePhon.value.coerceIn(60f, LoudnessContour.MAX_PHON)
        val curPhon = LoudnessContour.MIN_PHON + _routeContext.value.volumeFraction.coerceIn(0f, 1f) * (refPhon - LoudnessContour.MIN_PHON)
        val bassExt = resolveEffectiveDeviceType().bassExtension(_deviceQualityTier.value)
        return LoudnessContour.compensationDb(
            referencePhon = refPhon,
            currentPhon = curPhon,
            amount = _loudnessAmount.value,
            driverExtension = bassExt,
        )
    }

    private fun computePreEqZonePeaks(): Pair<Float, Float> {
        val userGains = _bandGains.value
        val loudness = currentLoudnessCompensation()
        var bassPeak = 0f
        for (i in LoudnessContour.BASS_BANDS) {
            val g = (userGains.getOrNull(i) ?: 0f) + (loudness?.getOrNull(i) ?: 0f)
            if (g > bassPeak) bassPeak = g
        }
        var treblePeak = 0f
        for (i in LoudnessContour.TREBLE_BANDS) {
            val g = (userGains.getOrNull(i) ?: 0f) + (loudness?.getOrNull(i) ?: 0f)
            if (g > treblePeak) treblePeak = g
        }
        return bassPeak to treblePeak
    }

    private fun computeBandNetGain(
        index: Int,
        effectiveDevice: DeviceType,
        loudness: FloatArray?,
        crossfeedEffectiveStrength: Float,
        sbcActive: Boolean,
    ): Float {
        var g = _bandGains.value.getOrNull(index) ?: 0f
        g += effectiveDevice.correctionDb(index, _deviceQualityTier.value)
        g += surroundBandGain(_surroundMode.value, index)
        if (crossfeedEffectiveStrength > 0f) {
            g += crossfeedBandGain(index, crossfeedEffectiveStrength)
        }
        if (loudness != null) {
            g += loudness.getOrNull(index) ?: 0f
        }
        if (_hdrDynamicsEnabled.value && _hdrMode.value == HdrMode.Restoration) {
            g += when (index) {
                13 -> 1.0f
                14 -> if (sbcActive) 0.4f else 1.5f
                else -> 0f
            }
        }
        if (sbcActive) {
            g += SbcEngine.conditioningCurveDb.getOrNull(index) ?: 0f
        }
        if (_peqEnabled.value && digitalFilterEngine.hasActiveBand()) {
            val loHz = if (index == 0) 20f else EqBands.cutoffFrequencies[index - 1]
            val hiHz = EqBands.cutoffFrequencies[index]
            g += digitalFilterEngine.evaluateBandPeakDb(loHz, hiHz)
        }
        return g.coerceIn(-15f, 15f)
    }

    private fun computeNetPreEqGains(): FloatArray {
        val effectiveDevice = resolveEffectiveDeviceType()
        val loudness = currentLoudnessCompensation()
        val crossfeedAllowed = effectiveDevice != DeviceType.CompactSpeaker && effectiveDevice != DeviceType.HomeSpeaker
        val crossfeedStrength = if (_crossfeedEnabled.value && crossfeedAllowed) {
            _crossfeedStrength.value.coerceIn(0f, 1f) * effectiveDevice.crossfeedFactor()
        } else 0f
        val sbcActive = _sbcModeEnabled.value && _routeContext.value.isBluetooth

        return FloatArray(EqBands.count) { i ->
            computeBandNetGain(i, effectiveDevice, loudness, crossfeedStrength, sbcActive)
        }
    }

    private fun applyLivePreEqAndHeadroom() {
        val netGains = computeNetPreEqGains()
        _netPreEqCurveDb.value = netGains
        dspEngine.setAllPreEqBandsGainAllChannels(netGains)
        refreshHeadroomLive()
    }

    private fun refreshHeadroomLive() {
        val effectiveDevice = resolveEffectiveDeviceType()
        val tier = _deviceQualityTier.value
        val (bassPeak, treblePeak) = computePreEqZonePeaks()
        dspEngine.updateHeadroom(
            hiResEnabled = _hiResEnabled.value,
            dbfbMode = _dbfbMode.value,
            analogBassEnabled = _analogBassEnabled.value,
            tubeWarmthEnabled = _tubeWarmthEnabled.value,
            tubeWarmthIntensity = _tubeWarmthIntensity.value,
            mobileBassEnabled = _mobileBassEnabled.value,
            mobileBassIntensity = _mobileBassIntensity.value,
            surroundMode = _surroundMode.value,
            harmonicExciterEnabled = _harmonicExciterEnabled.value,
            harmonicExciterIntensity = _harmonicExciterIntensity.value,
            bassExtension = effectiveDevice.bassExtension(tier),
            trebleExtension = effectiveDevice.trebleExtension(tier),
            mobileBassExtension = DeviceType.CompactSpeaker.bassExtension(tier),
            preEqBassPeakDb = bassPeak,
            preEqTreblePeakDb = treblePeak,
            preciseGainStaging = _preciseGainStaging.value,
        )
        syncHeadroomStateFlows()
    }

    private fun crossfeedBandGain(index: Int, effectiveStrength: Float): Float {
        if (effectiveStrength <= 0f) return 0f
        val curve = when (index) {
            4 -> 1.2f
            5 -> 1.5f
            6 -> 1.0f
            10 -> -0.8f
            11 -> -1.5f
            12 -> -1.2f
            13 -> -0.6f
            else -> 0f
        }
        return curve * effectiveStrength
    }

    private fun surroundBandGain(mode: SurroundMode, index: Int): Float = when (mode) {
        SurroundMode.Off -> 0f
        SurroundMode.Traditional -> when (index) {
            0  ->  1.5f
            1  ->  2.2f
            2  ->  2.0f
            3  ->  1.0f
            4  ->  0.3f
            7  -> -0.3f
            11 ->  1.0f
            12 ->  2.0f
            13 ->  2.9f
            14 ->  3.6f
            else -> 0f
        }
        SurroundMode.Front -> when (index) {
            3  ->  1.5f
            4  ->  2.0f
            8  ->  1.2f
            9  ->  1.5f
            11 -> -1.0f
            12 -> -2.0f
            13 -> -2.5f
            else -> 0f
        }
        SurroundMode.Wide -> when (index) {
            0  ->  2.0f
            1  ->  3.0f
            2  ->  2.8f
            3  ->  1.5f
            11 ->  1.8f
            12 ->  3.2f
            13 ->  4.2f
            14 ->  5.0f
            else -> 0f
        }
    }

    // ── User Mutators ──

    fun setMasterEnabled(enabled: Boolean) {
        _masterEnabled.value = enabled
        prefs.edit().putBoolean("master_enabled", enabled).apply()
        dspEngine.setEnabled(enabled)
        if (enabled) {
            if (activeSessionId > 0 && dspEngine.dynamicsProcessing == null) {
                reapplyDspPipeline()
            }
        } else {
            if (dspEngine.dynamicsProcessing != null || DspEngine.latestAttachedState != null || _isAttached.value) {
                dspEngine.release()
            }
            _isAttached.value = false
            _attachError.value = null
            DspEngine.lastDetachReason = "Master EQ OFF"
        }
        syncHeadroomStateFlows()
    }

    fun setBandGain(index: Int, gainDb: Float) {
        if (index !in 0 until EqBands.count) return
        val quantized = quantizeDb(gainDb, SAFE_EQ_MIN_DB, SAFE_EQ_MAX_DB)
        if (_bandGains.value.getOrNull(index) == quantized) return
        val current = _bandGains.value.copyOf()
        current[index] = quantized
        _bandGains.value = current
        _selectedPresetName.value = "Custom"
        saveBandGains(current)
        prefs.edit().putString("selected_preset", "Custom").apply()

        val netGains = computeNetPreEqGains()
        _netPreEqCurveDb.value = netGains
        dspEngine.setPreEqBandGainAllChannels(index, netGains[index])
        refreshHeadroomLive()
    }

    fun setPreset(preset: SavedEqPreset) {
        val newGains = sanitizeBandGains(preset.gains)
        val newPre = quantizeDb(preset.preGainDb, -12f, 12f)
        val newPost = quantizeDb(preset.postGainDb, -12f, 12f)
        _bandGains.value = newGains
        _preGainDb.value = newPre
        _postGainDb.value = newPost
        _selectedPresetName.value = preset.name
        saveBandGains(newGains)
        prefs.edit()
            .putString("selected_preset", preset.name)
            .putFloat("pre_gain", newPre)
            .putFloat("post_gain", newPost)
            .apply()
        dspEngine.setPreGain(newPre)
        dspEngine.setPostGain(newPost)
        applyLivePreEqAndHeadroom()
    }

    fun saveCustomPreset(rawName: String): Boolean {
        val cleanName = rawName.trim().take(32)
        if (cleanName.isBlank()) return false
        if (BUILT_IN_PRESETS.any { it.name.equals(cleanName, ignoreCase = true) }) return false
        val newPreset = SavedEqPreset(
            name = cleanName,
            gains = sanitizeBandGains(_bandGains.value),
            preGainDb = _preGainDb.value,
            postGainDb = _postGainDb.value,
        )
        val updated = _savedPresets.value.filterNot { it.name.equals(cleanName, ignoreCase = true) } + newPreset
        _savedPresets.value = updated
        saveCustomPresets(updated)
        _selectedPresetName.value = cleanName
        prefs.edit().putString("selected_preset", cleanName).apply()
        return true
    }

    fun deleteCustomPreset(name: String) {
        val updated = _savedPresets.value.filterNot { it.name == name }
        if (updated.size == _savedPresets.value.size) return
        _savedPresets.value = updated
        saveCustomPresets(updated)
        if (_selectedPresetName.value == name) {
            _selectedPresetName.value = "Custom"
            prefs.edit().putString("selected_preset", "Custom").apply()
        }
    }

    fun setAnalogBassEnabled(enabled: Boolean) {
        _analogBassEnabled.value = enabled
        prefs.edit().putBoolean("analog_bass_enabled", enabled).apply()
        reapplyDspPipeline()
    }

    fun setAnalogBassDrive(drive: Float) {
        val d = quantizeUnit(drive)
        if (d == _analogBassDrive.value) return
        _analogBassDrive.value = d
        prefs.edit().putFloat("analog_bass_drive", d).apply()
        dspEngine.updateAnalogBassMbc(d, _analogBassWarmth.value, _analogBassDrift.value, effectiveBassExtension())
        refreshHeadroomLive()
    }

    fun setAnalogBassWarmth(warmth: Float) {
        val w = quantizeUnit(warmth)
        if (w == _analogBassWarmth.value) return
        _analogBassWarmth.value = w
        prefs.edit().putFloat("analog_bass_warmth", w).apply()
        val bassExt = effectiveBassExtension()
        dspEngine.updateAnalogBassMbc(_analogBassDrive.value, w, _analogBassDrift.value, bassExt)
        dspEngine.updateAnalogBassPostEq(
            _analogBassPultecBoost.value,
            _analogBassPultecCut.value,
            _analogBassPultecFreqIndex.value,
            w,
            bassExt,
        )
        refreshHeadroomLive()
    }

    fun setAnalogBassDrift(drift: Float) {
        val d = quantizeUnit(drift)
        if (d == _analogBassDrift.value) return
        _analogBassDrift.value = d
        prefs.edit().putFloat("analog_bass_drift", d).apply()
        dspEngine.updateAnalogBassMbc(_analogBassDrive.value, _analogBassWarmth.value, d, effectiveBassExtension())
    }

    fun setAnalogBassPultecBoost(boost: Float) {
        val b = quantizeUnit(boost)
        if (b == _analogBassPultecBoost.value) return
        _analogBassPultecBoost.value = b
        prefs.edit().putFloat("analog_bass_pultec_boost", b).apply()
        dspEngine.updateAnalogBassPostEq(b, _analogBassPultecCut.value, _analogBassPultecFreqIndex.value, _analogBassWarmth.value, effectiveBassExtension())
    }

    fun setAnalogBassPultecCut(cut: Float) {
        val c = quantizeUnit(cut)
        if (c == _analogBassPultecCut.value) return
        _analogBassPultecCut.value = c
        prefs.edit().putFloat("analog_bass_pultec_cut", c).apply()
        dspEngine.updateAnalogBassPostEq(_analogBassPultecBoost.value, c, _analogBassPultecFreqIndex.value, _analogBassWarmth.value, effectiveBassExtension())
    }

    fun setAnalogBassPultecFreqIndex(freqIndex: Int) {
        val clamped = freqIndex.coerceIn(0, AnalogBassEngine.PULTEC_FREQUENCIES.lastIndex)
        if (clamped == _analogBassPultecFreqIndex.value) return
        _analogBassPultecFreqIndex.value = clamped
        prefs.edit().putInt("analog_bass_pultec_freq", clamped).apply()
        dspEngine.updateAnalogBassPostEq(_analogBassPultecBoost.value, _analogBassPultecCut.value, clamped, _analogBassWarmth.value, effectiveBassExtension())
    }

    fun setDbfbMode(mode: DbfbMode) {
        val oldMode = _dbfbMode.value
        _dbfbMode.value = mode
        prefs.edit().putString("dbfb_mode", mode.name).apply()
        if (oldMode == DbfbMode.Off || mode == DbfbMode.Off) {
            reapplyDspPipeline()
        } else {
            dspEngine.updateDbfbGain(mode, _analogBassEnabled.value, effectiveBassExtension())
            refreshHeadroomLive()
        }
    }

    fun setHiResEnabled(enabled: Boolean) {
        _hiResEnabled.value = enabled
        prefs.edit().putBoolean("hi_res_enabled", enabled).apply()
        reapplyDspPipeline()
    }

    fun setHdrDynamicsEnabled(enabled: Boolean) {
        _hdrDynamicsEnabled.value = enabled
        prefs.edit().putBoolean("hdr_dynamics_enabled", enabled).apply()
        reapplyDspPipeline()
    }

    fun setHdrMode(mode: HdrMode) {
        _hdrMode.value = mode
        prefs.edit().putString("hdr_mode", mode.name).apply()
        reapplyDspPipeline()
    }

    fun setSurroundMode(mode: SurroundMode) {
        _surroundMode.value = mode
        prefs.edit().putString("surround_mode", mode.name).apply()
        applyLivePreEqAndHeadroom()
    }

    fun setTubeWarmthEnabled(enabled: Boolean) {
        _tubeWarmthEnabled.value = enabled
        prefs.edit().putBoolean("tube_warmth_enabled", enabled).apply()
        reapplyDspPipeline()
    }

    fun setTubeWarmthIntensity(intensity: Float) {
        val i = quantizeUnit(intensity)
        if (i == _tubeWarmthIntensity.value) return
        _tubeWarmthIntensity.value = i
        prefs.edit().putFloat("tube_warmth_intensity", i).apply()
        dspEngine.updateTubeWarmthIntensity(i)
        refreshHeadroomLive()
    }

    fun setMobileBassEnabled(enabled: Boolean) {
        _mobileBassEnabled.value = enabled
        prefs.edit().putBoolean("mobile_bass_enabled", enabled).apply()
        reapplyDspPipeline()
    }

    fun setMobileBassIntensity(intensity: Float) {
        val i = quantizeUnit(intensity)
        if (i == _mobileBassIntensity.value) return
        _mobileBassIntensity.value = i
        prefs.edit().putFloat("mobile_bass_intensity", i).apply()
        dspEngine.updateMobileBassIntensity(i, _analogBassEnabled.value, _dbfbMode.value)
        refreshHeadroomLive()
    }

    fun setHarmonicExciterEnabled(enabled: Boolean) {
        _harmonicExciterEnabled.value = enabled
        prefs.edit().putBoolean("harmonic_exciter_enabled", enabled).apply()
        reapplyDspPipeline()
    }

    fun setHarmonicExciterIntensity(intensity: Float) {
        val i = quantizeUnit(intensity)
        if (i == _harmonicExciterIntensity.value) return
        _harmonicExciterIntensity.value = i
        prefs.edit().putFloat("harmonic_exciter_intensity", i).apply()
        dspEngine.updateHarmonicExciterIntensity(
            intensity = i,
            analogBassEnabled = _analogBassEnabled.value,
            dbfbMode = _dbfbMode.value,
            mobileBassEnabled = _mobileBassEnabled.value,
            hdrDynamicsEnabled = _hdrDynamicsEnabled.value,
            trebleExtension = effectiveTrebleExtension(),
        )
        refreshHeadroomLive()
    }

    fun setAutoDeviceProfile(auto: Boolean) {
        if (auto == _autoDeviceProfile.value) return
        _autoDeviceProfile.value = auto
        prefs.edit().putBoolean("auto_device_profile", auto).apply()
        _effectiveDeviceType.value = resolveEffectiveDeviceType()
        reapplyDspPipeline()
    }

    fun setDeviceType(type: DeviceType) {
        _autoDeviceProfile.value = false
        _deviceType.value = type
        prefs.edit()
            .putBoolean("auto_device_profile", false)
            .putString("device_type", type.name)
            .apply()
        _effectiveDeviceType.value = resolveEffectiveDeviceType()
        reapplyDspPipeline()
    }

    fun setDeviceQualityTier(tier: Float) {
        val t = quantizeUnit(tier)
        if (t == _deviceQualityTier.value) return
        _deviceQualityTier.value = t
        prefs.edit().putFloat("device_quality_tier", t).apply()
        val eff = resolveEffectiveDeviceType()
        val bassExt = eff.bassExtension(t)
        val trebleExt = eff.trebleExtension(t)
        if (_analogBassEnabled.value) {
            dspEngine.updateAnalogBassMbc(_analogBassDrive.value, _analogBassWarmth.value, _analogBassDrift.value, bassExt)
            dspEngine.updateAnalogBassPostEq(_analogBassPultecBoost.value, _analogBassPultecCut.value, _analogBassPultecFreqIndex.value, _analogBassWarmth.value, bassExt)
        }
        if (_dbfbMode.value != DbfbMode.Off) {
            dspEngine.updateDbfbGain(_dbfbMode.value, _analogBassEnabled.value, bassExt)
        }
        if (_hiResEnabled.value) {
            dspEngine.updateHiResGain(trebleExt, _analogBassEnabled.value, _dbfbMode.value, _mobileBassEnabled.value, _hdrDynamicsEnabled.value, _harmonicExciterEnabled.value)
        }
        applyLivePreEqAndHeadroom()
    }

    fun setCrossfeedEnabled(enabled: Boolean) {
        _crossfeedEnabled.value = enabled
        prefs.edit().putBoolean("crossfeed_enabled", enabled).apply()
        applyLivePreEqAndHeadroom()
    }

    fun setCrossfeedStrength(strength: Float) {
        val s = quantizeUnit(strength)
        if (s == _crossfeedStrength.value) return
        _crossfeedStrength.value = s
        prefs.edit().putFloat("crossfeed_strength", s).apply()
        applyLivePreEqAndHeadroom()
    }

    fun setSbcModeEnabled(enabled: Boolean) {
        _sbcModeEnabled.value = enabled
        prefs.edit().putBoolean("sbc_mode_enabled", enabled).apply()
        reapplyDspPipeline()
    }

    fun setLoudnessEnabled(enabled: Boolean) {
        _loudnessEnabled.value = enabled
        prefs.edit().putBoolean("loudness_enabled", enabled).apply()
        applyLivePreEqAndHeadroom()
    }

    fun setLoudnessAmount(amount: Float) {
        val a = quantizeUnit(amount)
        if (a == _loudnessAmount.value) return
        _loudnessAmount.value = a
        prefs.edit().putFloat("loudness_amount", a).apply()
        applyLivePreEqAndHeadroom()
    }

    fun setLoudnessReferencePhon(phon: Float) {
        val p = kotlin.math.round(phon.coerceIn(60f, LoudnessContour.MAX_PHON))
        if (p == _loudnessReferencePhon.value) return
        _loudnessReferencePhon.value = p
        prefs.edit().putFloat("loudness_ref_phon", p).apply()
        applyLivePreEqAndHeadroom()
    }

    fun setPeqEnabled(enabled: Boolean) {
        _peqEnabled.value = enabled
        digitalFilterEngine.enabled = enabled
        prefs.edit().putBoolean("peq_enabled", enabled).apply()
        applyLivePreEqAndHeadroom()
    }

    fun setPeqBand(index: Int, band: DigitalFilterEngine.FilterBand) {
        if (index !in 0 until DigitalFilterEngine.MAX_BANDS) return
        digitalFilterEngine.setBand(index, band)
        persistPeqBands()
        applyLivePreEqAndHeadroom()
    }

    fun resetPeqBands() {
        for (i in 0 until DigitalFilterEngine.MAX_BANDS) {
            digitalFilterEngine.setBand(i, DigitalFilterEngine.defaultBand(i))
        }
        persistPeqBands()
        applyLivePreEqAndHeadroom()
    }

    private fun persistPeqBands() {
        val list = List(DigitalFilterEngine.MAX_BANDS) { digitalFilterEngine.getBand(it) }
        prefs.edit().putString("peq_bands", PeqBandCodec.encode(list)).apply()
    }

    fun setPreciseGainStaging(enabled: Boolean) {
        if (enabled == _preciseGainStaging.value) return
        _preciseGainStaging.value = enabled
        prefs.edit().putBoolean("precise_gain_staging", enabled).apply()
        refreshHeadroomLive()
    }

    fun setPreGain(db: Float) {
        val g = quantizeDb(db, -12f, 12f)
        if (g == _preGainDb.value) return
        _preGainDb.value = g
        _selectedPresetName.value = "Custom"
        prefs.edit()
            .putFloat("pre_gain", g)
            .putString("selected_preset", "Custom")
            .apply()
        dspEngine.setPreGain(g)
    }

    fun setPostGain(db: Float) {
        val g = quantizeDb(db, -12f, 12f)
        if (g == _postGainDb.value) return
        _postGainDb.value = g
        _selectedPresetName.value = "Custom"
        prefs.edit()
            .putFloat("post_gain", g)
            .putString("selected_preset", "Custom")
            .apply()
        dspEngine.setPostGain(g)
    }

    fun resetAllSettings() {
        val flatGains = FloatArray(EqBands.count) { 0f }
        _bandGains.value = flatGains
        _selectedPresetName.value = "Flat"
        _preGainDb.value = 0f
        _postGainDb.value = 0f
        _analogBassEnabled.value = false
        _analogBassDrive.value = 0.4f
        _analogBassWarmth.value = 0.7f
        _analogBassDrift.value = 0.2f
        _analogBassPultecBoost.value = 0.5f
        _analogBassPultecCut.value = 0.3f
        _analogBassPultecFreqIndex.value = 2
        _dbfbMode.value = DbfbMode.Off
        _hiResEnabled.value = false
        _hdrDynamicsEnabled.value = false
        _hdrMode.value = HdrMode.Restoration
        _surroundMode.value = SurroundMode.Off
        _tubeWarmthEnabled.value = false
        _tubeWarmthIntensity.value = 0.5f
        _mobileBassEnabled.value = false
        _mobileBassIntensity.value = 0.5f
        _harmonicExciterEnabled.value = false
        _harmonicExciterIntensity.value = 0.5f
        _autoDeviceProfile.value = true
        _deviceType.value = DeviceType.General
        _effectiveDeviceType.value = resolveEffectiveDeviceType()
        _deviceQualityTier.value = 0.6f
        _crossfeedEnabled.value = false
        _crossfeedStrength.value = 0.5f
        _sbcModeEnabled.value = false
        _loudnessEnabled.value = false
        _loudnessAmount.value = 0.7f
        _loudnessReferencePhon.value = LoudnessContour.DEFAULT_REFERENCE_PHON
        _peqEnabled.value = false
        digitalFilterEngine.enabled = false
        for (i in 0 until DigitalFilterEngine.MAX_BANDS) {
            digitalFilterEngine.setBand(i, DigitalFilterEngine.defaultBand(i))
        }
        _preciseGainStaging.value = true

        saveBandGains(flatGains)
        persistPeqBands()
        prefs.edit().apply {
            putString("selected_preset", "Flat")
            putFloat("pre_gain", 0f)
            putFloat("post_gain", 0f)
            putBoolean("analog_bass_enabled", false)
            putFloat("analog_bass_drive", 0.4f)
            putFloat("analog_bass_warmth", 0.7f)
            putFloat("analog_bass_drift", 0.2f)
            putFloat("analog_bass_pultec_boost", 0.5f)
            putFloat("analog_bass_pultec_cut", 0.3f)
            putInt("analog_bass_pultec_freq", 2)
            putString("dbfb_mode", DbfbMode.Off.name)
            putBoolean("hi_res_enabled", false)
            putBoolean("hdr_dynamics_enabled", false)
            putString("hdr_mode", HdrMode.Restoration.name)
            putString("surround_mode", SurroundMode.Off.name)
            putBoolean("tube_warmth_enabled", false)
            putFloat("tube_warmth_intensity", 0.5f)
            putBoolean("mobile_bass_enabled", false)
            putFloat("mobile_bass_intensity", 0.5f)
            putBoolean("harmonic_exciter_enabled", false)
            putFloat("harmonic_exciter_intensity", 0.5f)
            putBoolean("auto_device_profile", true)
            putString("device_type", DeviceType.General.name)
            putFloat("device_quality_tier", 0.6f)
            putBoolean("crossfeed_enabled", false)
            putFloat("crossfeed_strength", 0.5f)
            putBoolean("sbc_mode_enabled", false)
            putBoolean("loudness_enabled", false)
            putFloat("loudness_amount", 0.7f)
            putFloat("loudness_ref_phon", LoudnessContour.DEFAULT_REFERENCE_PHON)
            putBoolean("peq_enabled", false)
            putBoolean("precise_gain_staging", true)
            apply()
        }
        reapplyDspPipeline()
    }

    private fun effectiveBassExtension(): Float =
        resolveEffectiveDeviceType().bassExtension(_deviceQualityTier.value)

    private fun effectiveTrebleExtension(): Float =
        resolveEffectiveDeviceType().trebleExtension(_deviceQualityTier.value)

    // ── Backup & Restore ──

    fun exportBackupJson(): String {
        val encodedPeq = PeqBandCodec.encode(List(DigitalFilterEngine.MAX_BANDS) { digitalFilterEngine.getBand(it) })
        val state = SessionState(
            masterEnabled = _masterEnabled.value,
            preGain = _preGainDb.value,
            postGain = _postGainDb.value,
            hiResEnabled = _hiResEnabled.value,
            dbfbMode = _dbfbMode.value.name,
            hdrEnabled = _hdrDynamicsEnabled.value,
            hdrMode = _hdrMode.value.name,
            surroundMode = _surroundMode.value.name,
            bandGains = _bandGains.value,
            analogBassEnabled = _analogBassEnabled.value,
            analogBassDrive = _analogBassDrive.value,
            analogBassWarmth = _analogBassWarmth.value,
            analogBassDrift = _analogBassDrift.value,
            analogBassPultecBoost = _analogBassPultecBoost.value,
            analogBassPultecCut = _analogBassPultecCut.value,
            analogBassPultecFreqIndex = _analogBassPultecFreqIndex.value,
            tubeWarmthEnabled = _tubeWarmthEnabled.value,
            tubeWarmthIntensity = _tubeWarmthIntensity.value,
            mobileBassEnabled = _mobileBassEnabled.value,
            mobileBassIntensity = _mobileBassIntensity.value,
            harmonicExciterEnabled = _harmonicExciterEnabled.value,
            harmonicExciterIntensity = _harmonicExciterIntensity.value,
            peqEnabled = _peqEnabled.value,
            peqBands = encodedPeq,
            sbcModeEnabled = _sbcModeEnabled.value,
            deviceType = _deviceType.value.name,
            deviceQualityTier = _deviceQualityTier.value,
            crossfeedEnabled = _crossfeedEnabled.value,
            crossfeedStrength = _crossfeedStrength.value,
            loudnessEnabled = _loudnessEnabled.value,
            loudnessAmount = _loudnessAmount.value,
            loudnessReferencePhon = _loudnessReferencePhon.value,
            preciseGainStaging = _preciseGainStaging.value,
            selectedPresetName = _selectedPresetName.value
        )
        val allPresets = BUILT_IN_PRESETS + _savedPresets.value
        return BackupCodec.encode(state, allPresets)
    }

    fun importBackupJson(rawJson: String): Boolean {
        val decoded = BackupCodec.decode(rawJson) ?: return false
        val s = decoded.sessionState

        val cleanBands = sanitizeBandGains(s.bandGains)
        val decodedPeq = PeqBandCodec.decode(s.peqBands)
        val parsedDbfb = runCatching { DbfbMode.valueOf(s.dbfbMode) }.getOrDefault(DbfbMode.Off)
        val parsedHdr = runCatching { HdrMode.valueOf(s.hdrMode) }.getOrDefault(HdrMode.Restoration)
        val parsedSurround = runCatching { SurroundMode.valueOf(s.surroundMode) }.getOrDefault(SurroundMode.Off)
        val parsedDevice = runCatching { DeviceType.valueOf(s.deviceType) }.getOrDefault(DeviceType.General)
        val freqIdx = s.analogBassPultecFreqIndex.coerceIn(0, AnalogBassEngine.PULTEC_FREQUENCIES.lastIndex)
        val tier = quantizeUnit(s.deviceQualityTier)
        val refPhon = s.loudnessReferencePhon.coerceIn(60f, LoudnessContour.MAX_PHON)

        _masterEnabled.value = s.masterEnabled
        _preGainDb.value = quantizeDb(s.preGain, SAFE_EQ_MIN_DB, SAFE_EQ_MAX_DB)
        _postGainDb.value = quantizeDb(s.postGain, SAFE_EQ_MIN_DB, SAFE_EQ_MAX_DB)
        _hiResEnabled.value = s.hiResEnabled
        _bandGains.value = cleanBands
        _analogBassEnabled.value = s.analogBassEnabled
        _analogBassDrive.value = quantizeUnit(s.analogBassDrive)
        _analogBassWarmth.value = quantizeUnit(s.analogBassWarmth)
        _analogBassDrift.value = quantizeUnit(s.analogBassDrift)
        _analogBassPultecBoost.value = quantizeUnit(s.analogBassPultecBoost)
        _analogBassPultecCut.value = quantizeUnit(s.analogBassPultecCut)
        _analogBassPultecFreqIndex.value = freqIdx
        _tubeWarmthEnabled.value = s.tubeWarmthEnabled
        _tubeWarmthIntensity.value = quantizeUnit(s.tubeWarmthIntensity)
        _mobileBassEnabled.value = s.mobileBassEnabled
        _mobileBassIntensity.value = quantizeUnit(s.mobileBassIntensity)
        _harmonicExciterEnabled.value = s.harmonicExciterEnabled
        _harmonicExciterIntensity.value = quantizeUnit(s.harmonicExciterIntensity)
        _peqEnabled.value = s.peqEnabled
        digitalFilterEngine.enabled = s.peqEnabled
        decodedPeq.forEachIndexed { idx, band -> digitalFilterEngine.setBand(idx, band) }
        _sbcModeEnabled.value = s.sbcModeEnabled
        _deviceType.value = parsedDevice
        _autoDeviceProfile.value = parsedDevice == DeviceType.General && s.deviceType == DeviceType.General.name
        _effectiveDeviceType.value = resolveEffectiveDeviceType()
        _deviceQualityTier.value = tier
        _crossfeedEnabled.value = s.crossfeedEnabled
        _crossfeedStrength.value = quantizeUnit(s.crossfeedStrength)
        _loudnessEnabled.value = s.loudnessEnabled
        _loudnessAmount.value = quantizeUnit(s.loudnessAmount)
        _loudnessReferencePhon.value = refPhon
        _preciseGainStaging.value = s.preciseGainStaging
        _hdrDynamicsEnabled.value = s.hdrEnabled
        _dbfbMode.value = parsedDbfb
        _hdrMode.value = parsedHdr
        _surroundMode.value = parsedSurround
        _selectedPresetName.value = s.selectedPresetName.ifEmpty { "Custom" }

        val customPresets = decoded.eqPresets.filterNot { imported ->
            BUILT_IN_PRESETS.any { it.name.equals(imported.name, ignoreCase = true) }
        }
        if (customPresets.isNotEmpty()) {
            _savedPresets.value = customPresets
            saveCustomPresets(customPresets)
        }

        saveBandGains(cleanBands)
        persistPeqBands()
        prefs.edit().apply {
            putBoolean("master_enabled", _masterEnabled.value)
            putFloat("pre_gain", _preGainDb.value)
            putFloat("post_gain", _postGainDb.value)
            putBoolean("hi_res_enabled", _hiResEnabled.value)
            putBoolean("analog_bass_enabled", _analogBassEnabled.value)
            putFloat("analog_bass_drive", _analogBassDrive.value)
            putFloat("analog_bass_warmth", _analogBassWarmth.value)
            putFloat("analog_bass_drift", _analogBassDrift.value)
            putFloat("analog_bass_pultec_boost", _analogBassPultecBoost.value)
            putFloat("analog_bass_pultec_cut", _analogBassPultecCut.value)
            putInt("analog_bass_pultec_freq", freqIdx)
            putBoolean("tube_warmth_enabled", _tubeWarmthEnabled.value)
            putFloat("tube_warmth_intensity", _tubeWarmthIntensity.value)
            putBoolean("mobile_bass_enabled", _mobileBassEnabled.value)
            putFloat("mobile_bass_intensity", _mobileBassIntensity.value)
            putBoolean("harmonic_exciter_enabled", _harmonicExciterEnabled.value)
            putFloat("harmonic_exciter_intensity", _harmonicExciterIntensity.value)
            putBoolean("peq_enabled", _peqEnabled.value)
            putBoolean("sbc_mode_enabled", _sbcModeEnabled.value)
            putBoolean("auto_device_profile", _autoDeviceProfile.value)
            putString("device_type", parsedDevice.name)
            putFloat("device_quality_tier", tier)
            putBoolean("crossfeed_enabled", _crossfeedEnabled.value)
            putFloat("crossfeed_strength", _crossfeedStrength.value)
            putBoolean("loudness_enabled", _loudnessEnabled.value)
            putFloat("loudness_amount", _loudnessAmount.value)
            putFloat("loudness_ref_phon", refPhon)
            putBoolean("precise_gain_staging", _preciseGainStaging.value)
            putBoolean("hdr_dynamics_enabled", _hdrDynamicsEnabled.value)
            putString("dbfb_mode", parsedDbfb.name)
            putString("hdr_mode", parsedHdr.name)
            putString("surround_mode", parsedSurround.name)
            putString("selected_preset", _selectedPresetName.value)
            apply()
        }

        reapplyDspPipeline()
        return true
    }

    // ── Internal Helpers ──

    private fun loadDeviceType(): DeviceType {
        val name = prefs.getString("device_type", DeviceType.General.name)
        return runCatching { DeviceType.valueOf(name!!) }.getOrDefault(DeviceType.General)
    }

    private fun saveCustomPresets(presets: List<SavedEqPreset>) {
        val arr = JSONArray()
        presets.forEach { preset ->
            val gainsArr = JSONArray().apply { sanitizeBandGains(preset.gains).forEach { put(it.toDouble()) } }
            arr.put(
                JSONObject()
                    .put("name", preset.name)
                    .put("gains", gainsArr)
                    .put("preGainDb", quantizeDb(preset.preGainDb, -12f, 12f).toDouble())
                    .put("postGainDb", quantizeDb(preset.postGainDb, -12f, 12f).toDouble())
            )
        }
        prefs.edit().putString("saved_custom_presets", arr.toString()).apply()
    }

    private fun loadBandGains(): FloatArray {
        val str = prefs.getString("band_gains", null)
        if (str.isNullOrBlank()) return FloatArray(EqBands.count) { 0f }
        return try {
            val arr = JSONArray(str)
            val raw = FloatArray(EqBands.count) { i -> arr.optDouble(i, 0.0).toFloat() }
            val clean = sanitizeBandGains(raw)
            if (raw.indices.any { kotlin.math.abs(raw[it] - clean[it]) > 0.001f }) {
                saveBandGains(clean)
            }
            clean
        } catch (e: Exception) {
            FloatArray(EqBands.count) { 0f }
        }
    }

    private fun saveBandGains(gains: FloatArray) {
        val clean = sanitizeBandGains(gains)
        val arr = JSONArray()
        clean.forEach { arr.put(it.toDouble()) }
        prefs.edit().putString("band_gains", arr.toString()).apply()
    }

    private fun loadDbfbMode(): DbfbMode {
        val name = prefs.getString("dbfb_mode", DbfbMode.Off.name)
        return runCatching { DbfbMode.valueOf(name!!) }.getOrDefault(DbfbMode.Off)
    }

    private fun loadHdrMode(): HdrMode {
        val name = prefs.getString("hdr_mode", HdrMode.Restoration.name)
        return runCatching { HdrMode.valueOf(name!!) }.getOrDefault(HdrMode.Restoration)
    }

    private fun loadSurroundMode(): SurroundMode {
        val name = prefs.getString("surround_mode", SurroundMode.Off.name)
        return runCatching { SurroundMode.valueOf(name!!) }.getOrDefault(SurroundMode.Off)
    }

    private fun loadSavedCustomPresets(): List<SavedEqPreset> {
        val raw = prefs.getString("saved_custom_presets", null) ?: return emptyList()
        return try {
            val root = JSONArray(raw)
            List(root.length()) { i ->
                val obj = root.getJSONObject(i)
                val arr = obj.getJSONArray("gains")
                SavedEqPreset(
                    name = obj.getString("name"),
                    gains = sanitizeBandGains(
                        FloatArray(EqBands.count) { idx -> arr.optDouble(idx, 0.0).toFloat() }
                    ),
                    preGainDb = quantizeDb(obj.optDouble("preGainDb", 0.0).toFloat(), -12f, 12f),
                    postGainDb = quantizeDb(obj.optDouble("postGainDb", 0.0).toFloat(), -12f, 12f),
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }
}
