package com.varun.obsidian.core.audio.dsp

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DspDiagnosticSyncTest {

    @Before
    @After
    fun resetLiveState() {
        DspEngine.latestAttachedState = null
    }

    @Test
    fun dspEngine_liveAttachedStateTracksEnabledGainAndReleaseTransitions() {
        val state = DspEngine.AttachedState(
            sessionId = 34497,
            masterEnabled = true,
            hiResEnabled = false,
            dbfbMode = DbfbMode.Off,
            hdrDynamicsEnabled = false,
            hdrMode = HdrMode.Restoration,
            surroundMode = SurroundMode.Off,
            analogBassEnabled = false,
            analogBassDrive = 0.4f,
            analogBassWarmth = 0.7f,
            tubeWarmthEnabled = false,
            tubeWarmthIntensity = 0.5f,
            mobileBassEnabled = true,
            mobileBassIntensity = 0.8f,
            mbcBands = 3,
            headroomMakeupDb = 2.0f,
            preGainDb = -1.5f,
            postGainDb = 0.5f,
        )
        DspEngine.latestAttachedState = state

        val engine = DspEngine()
        engine.setEnabled(false)
        assertFalse(DspEngine.latestAttachedState!!.masterEnabled)
        assertEquals(0.0f, DspEngine.latestAttachedState!!.headroomMakeupDb, 0.001f)
        assertEquals(0.0f, DspEngine.effectiveHeadroomMakeupDb(-2.0f, usePreciseStaging = true, masterEnabled = false), 0.001f)
        assertEquals(2.0f, DspEngine.effectiveHeadroomMakeupDb(-2.0f, usePreciseStaging = true, masterEnabled = true), 0.001f)

        engine.setPreGain(-2.0f)
        engine.setPostGain(1.0f)
        assertEquals(-2.0f, DspEngine.latestAttachedState!!.preGainDb, 0.001f)
        assertEquals(1.0f, DspEngine.latestAttachedState!!.postGainDb, 0.001f)
        assertEquals(3, DspEngine.latestAttachedState!!.mbcBands)
        assertTrue(DspEngine.latestAttachedState!!.mobileBassEnabled)

        engine.release()
        assertNull(DspEngine.latestAttachedState)
    }

    @Test
    fun dspEngine_computeSafePostGainCapsClippingWhilePreservingMakeupAndNegativeTrim() {
        // Limiter at -2.3 dBFS (-0.3 base - 2.0 headroom): +2.0 makeup + 0.378 user boost must clamp at +2.0 dB (-0.3 dBFS)
        assertEquals(2.0f, DspEngine.computeSafePostGainDb(0.378f, 2.0f, 0f, -2.3f), 0.001f)
        // Tube Warmth threshold -6.0 dBFS allows makeup + positive gain safely below -0.3 dBFS
        assertEquals(4.0f, DspEngine.computeSafePostGainDb(2.0f, 2.0f, 0f, -6.0f), 0.001f)
        // Negative user attenuation & SBC trim remain intact
        assertEquals(-1.0f, DspEngine.computeSafePostGainDb(-3.0f, 2.0f, 0f, -2.3f), 0.001f)
    }

    @Test
    fun jadooDspQuantizeAndFormatter_removesRawFloatNoiseAndFormatsAlwaysPresent15Bands() {
        assertEquals(0f, JadooDspManager.quantizeDb(-0.0036740303f), 0.0001f)
        assertEquals(11.65f, JadooDspManager.quantizeDb(11.630729675292969f), 0.001f)
        assertEquals("0.00", com.varun.obsidian.core.utils.formatDspValue(-0.0036740303f, 2))
        assertEquals("0.38", com.varun.obsidian.core.utils.formatDspValue(0.37811565f, 2))

        val formattedFlat = com.varun.obsidian.core.utils.formatBandGainsJson(null, EqBands.count)
        assertEquals("[0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0]", formattedFlat)
        val formattedNoisy = com.varun.obsidian.core.utils.formatBandGainsJson("[4.5,7.9143218994140625,-0.003]", 3)
        assertEquals("[4.5,7.9,0.0]", formattedNoisy)
    }

    @Test
    fun dspEngine_shouldEmitSliderTickLogThrottlesHighFrequencySliderFloods() {
        // 7-9ms slider updates within 400ms cooldown must be throttled after the initial log
        assertTrue(DspEngine.shouldEmitSliderTickLog(nowMs = 1_000L, lastLogMs = 600L))
        assertFalse(DspEngine.shouldEmitSliderTickLog(nowMs = 1_008L, lastLogMs = 1_000L))
        assertFalse(DspEngine.shouldEmitSliderTickLog(nowMs = 1_399L, lastLogMs = 1_000L))
        assertTrue(DspEngine.shouldEmitSliderTickLog(nowMs = 1_400L, lastLogMs = 1_000L))
    }

    @Test
    fun jadooDspSanitizeAndExtremeDetection_eliminatesRawPrecisionAndExtremeNotchCliffs() {
        val rawBuggy22 = floatArrayOf(
            4.5f, 7.9143218994140625f, 2.5f, 1f, -0.5f, -1f, 0.5f, 1.5f,
            2.5f, 3f, 3.5f, 4f, 9.069879531860352f, 10.971874237060547f, 11.630729675292969f
        )
        val clean22 = JadooDspManager.sanitizeBandGains(rawBuggy22)
        assertEquals(7.90f, clean22[1], 0.001f)
        assertEquals(11.65f, clean22[14], 0.001f)
        assertTrue(JadooDspManager.hasExtremeBandCurve(clean22))

        val rawBuggy15 = floatArrayOf(5f, 4.5f, 3.5f, 1.5f, 0f, -15f, 0.5f, 1f, 1.5f, 2.5f, 3.5f, 4f, 4.5f, 5f, 5f)
        val clean15 = JadooDspManager.sanitizeBandGains(rawBuggy15)
        assertEquals(-12f, clean15[5], 0.001f)
        assertTrue(JadooDspManager.hasExtremeBandCurve(clean15))

        assertFalse(JadooDspManager.hasExtremeBandCurve(JadooDspManager.BUILT_IN_PRESETS.first { it.name == "Rock" }.gains))
    }

    @Test
    fun jadooDspManager_routeSwitchesAutoProfileAndEarbudsEffectsCleanly() {
        val manager = JadooDspManager(createFakeDspContext())
        assertEquals(DeviceType.CompactSpeaker, manager.effectiveDeviceType.value)

        // Switching to Bluetooth earbuds triggers Auto IEM profile
        manager.updateRouteContext(
            DspRouteContext(
                kind = com.varun.obsidian.core.audio.AudioRouting.Kind.BLUETOOTH,
                deviceName = "Galaxy Buds",
                sampleRateHz = 44_100f,
                volumeFraction = 0.5f,
            )
        )
        assertEquals(DeviceType.Iem, manager.effectiveDeviceType.value)

        val baselineCurve = manager.netPreEqCurveDb.value.copyOf()
        manager.setCrossfeedEnabled(true)
        manager.setCrossfeedStrength(0.8f)
        val withCrossfeed = manager.netPreEqCurveDb.value.copyOf()
        assertTrue(
            "Crossfeed must modify PreEQ curve on headphone/earbud route",
            withCrossfeed[5] > baselineCurve[5] && withCrossfeed[11] < baselineCurve[11]
        )

        manager.setSbcModeEnabled(true)
        val withSbc = manager.netPreEqCurveDb.value.copyOf()
        assertTrue(
            "SBC conditioning must cut 16 kHz hash on Bluetooth route",
            withSbc[14] < withCrossfeed[14]
        )

        // Switching back to speaker reverts SBC tonal curve even if toggle stays on
        manager.updateRouteContext(
            DspRouteContext(
                kind = com.varun.obsidian.core.audio.AudioRouting.Kind.PHONE,
                deviceName = "Phone Speaker",
                sampleRateHz = 48_000f,
                volumeFraction = 0.5f,
            )
        )
        assertEquals(DeviceType.CompactSpeaker, manager.effectiveDeviceType.value)
        assertTrue(manager.netPreEqCurveDb.value[14] > withSbc[14] + 3f)

        // Explicit manual DeviceType overrides auto-switching until re-enabled
        manager.setDeviceType(DeviceType.OverEar)
        assertFalse(manager.autoDeviceProfile.value)
        assertEquals(DeviceType.OverEar, manager.effectiveDeviceType.value)
    }

    @Test
    fun jadooDspManager_customPresetsBackupRoundTripAndResetAllWork() {
        val manager = JadooDspManager(createFakeDspContext())
        manager.setMasterEnabled(true)
        manager.setBandGain(1, 3.5f)
        manager.setBandGain(13, -2.5f)
        assertTrue(manager.saveCustomPreset("My Earbuds"))
        assertTrue(manager.savedPresets.value.any { it.name == "My Earbuds" })

        manager.setHiResEnabled(true)
        manager.setHarmonicExciterEnabled(true)
        manager.setHarmonicExciterIntensity(0.8f)
        manager.setAnalogBassEnabled(true)
        manager.setAnalogBassDrift(0.75f)
        manager.setAnalogBassPultecFreqIndex(3)
        manager.setSbcModeEnabled(true)
        manager.setCrossfeedEnabled(true)
        manager.setLoudnessEnabled(true)
        manager.setLoudnessAmount(0.9f)
        manager.setLoudnessReferencePhon(85f)
        manager.setPeqEnabled(true)
        manager.setPeqBand(0, DigitalFilterEngine.FilterBand(enabled = true, type = DigitalFilterEngine.FilterType.Peak, frequencyHz = 3200f, gainDb = -4.0f, q = 3.0f))
        manager.setPreciseGainStaging(false)
        manager.setPreGain(-2.0f)
        manager.setPostGain(1.5f)

        val backup = manager.exportBackupJson()

        manager.resetAllSettings()
        assertEquals("Flat", manager.selectedPresetName.value)
        assertEquals(0f, manager.bandGains.value[1], 0.001f)
        assertEquals(0f, manager.preGainDb.value, 0.001f)
        assertEquals(0f, manager.postGainDb.value, 0.001f)
        assertFalse(manager.hiResEnabled.value)
        assertFalse(manager.harmonicExciterEnabled.value)
        assertFalse(manager.analogBassEnabled.value)
        assertEquals(0.2f, manager.analogBassDrift.value, 0.001f)
        assertEquals(2, manager.analogBassPultecFreqIndex.value)
        assertFalse(manager.sbcModeEnabled.value)
        assertFalse(manager.crossfeedEnabled.value)
        assertFalse(manager.loudnessEnabled.value)
        assertFalse(manager.peqEnabled.value)
        assertFalse(manager.peqBandStates.value[0].isEnabled)
        assertTrue(manager.preciseGainStaging.value)
        assertTrue(manager.autoDeviceProfile.value)

        // Restore full configuration from exported backup JSON
        assertTrue(manager.importBackupJson(backup))
        assertTrue(manager.hiResEnabled.value)
        assertTrue(manager.harmonicExciterEnabled.value)
        assertEquals(0.8f, manager.harmonicExciterIntensity.value, 0.01f)
        assertTrue(manager.analogBassEnabled.value)
        assertEquals(0.75f, manager.analogBassDrift.value, 0.01f)
        assertEquals(3, manager.analogBassPultecFreqIndex.value)
        assertTrue(manager.sbcModeEnabled.value)
        assertTrue(manager.crossfeedEnabled.value)
        assertTrue(manager.loudnessEnabled.value)
        assertEquals(85f, manager.loudnessReferencePhon.value, 0.1f)
        assertTrue(manager.peqEnabled.value)
        assertTrue(manager.peqBandStates.value[0].isEnabled)
        assertFalse(manager.preciseGainStaging.value)
        assertEquals(-2.0f, manager.preGainDb.value, 0.01f)
        assertEquals(1.5f, manager.postGainDb.value, 0.01f)
    }

    @Test
    fun dspDetachRecordsDiagnosticReasonAndClearsCleanly() {
        val manager = JadooDspManager(createFakeDspContext())
        DspEngine.lastDetachReason = null

        manager.detach("Bypassed (Bit-Perfect mode)")
        assertEquals("Bypassed (Bit-Perfect mode)", DspEngine.lastDetachReason)

        manager.detach("Service stopped")
        assertEquals("Service stopped", DspEngine.lastDetachReason)

        DspEngine.lastDetachReason = null
        assertNull(DspEngine.lastDetachReason)
    }

    @Test
    fun presetAndGainStaySynchronizedOnGainEditAndPresetSwitch() {
        val manager = JadooDspManager(createFakeDspContext())
        val classical = JadooDspManager.BUILT_IN_PRESETS.first { it.name == "Classical" }
        val flat = JadooDspManager.BUILT_IN_PRESETS.first { it.name == "Flat" }

        manager.setPreset(classical)
        assertEquals("Classical", manager.selectedPresetName.value)

        // Editing Pre/Post gain must mark preset "Custom" rather than leaving "Classical" paired with +8.8dB
        manager.setPreGain(8.8f)
        manager.setPostGain(8.45f)
        assertEquals("Custom", manager.selectedPresetName.value)
        assertEquals(8.8f, manager.preGainDb.value, 0.01f)
        assertEquals(8.45f, manager.postGainDb.value, 0.01f)

        // Custom preset preserves pre/post gain
        assertTrue(manager.saveCustomPreset("Punch"))
        val punch = manager.savedPresets.value.first { it.name == "Punch" }
        assertEquals(8.8f, punch.preGainDb, 0.01f)
        assertEquals(8.45f, punch.postGainDb, 0.01f)

        // Switching back to built-in Flat resets stale pre/post gain back to 0 dB
        manager.setPreset(flat)
        assertEquals("Flat", manager.selectedPresetName.value)
        assertEquals(0f, manager.preGainDb.value, 0.001f)
        assertEquals(0f, manager.postGainDb.value, 0.001f)
    }

    @Test
    fun attachDoesNotConstructHardwareEffectWhileMasterEqIsOff() {
        assertFalse(JadooDspManager.shouldAttachHardwareEffect(false))
        assertTrue(JadooDspManager.shouldAttachHardwareEffect(true))

        val manager = JadooDspManager(createFakeDspContext())
        assertFalse(manager.masterEnabled.value)

        manager.attach(sessionId = 6489)
        assertEquals(6489, manager.activeSessionIdState.value)
        assertFalse(manager.isAttached.value)
        assertNull(DspEngine.latestAttachedState)
        assertEquals("Master EQ OFF", DspEngine.lastDetachReason)

        // Updating route context or disabling Master EQ keeps hardware DSP unattached while retaining activeSessionId
        manager.updateRouteContext(
            DspRouteContext(
                kind = com.varun.obsidian.core.audio.AudioRouting.Kind.BLUETOOTH,
                deviceName = "Buds",
                sampleRateHz = 48_000f,
                volumeFraction = 0.8f,
            ),
            forceReattach = true,
        )
        assertFalse(manager.isAttached.value)
        assertNull(DspEngine.latestAttachedState)

        manager.setMasterEnabled(false)
        assertEquals(6489, manager.activeSessionIdState.value)
        assertFalse(manager.isAttached.value)
        assertEquals("Master EQ OFF", DspEngine.lastDetachReason)
    }

    @Test
    fun routeSyncBeforeSessionSwitch_updatesContextWithoutReattachingStaleSession() {
        val manager = JadooDspManager(createFakeDspContext())
        manager.updateRouteContext(
            DspRouteContext(
                kind = com.varun.obsidian.core.audio.AudioRouting.Kind.WIRED,
                deviceName = "DAC",
                sampleRateHz = 96_000f,
                volumeFraction = 0.7f,
            ),
            forceReattach = false,
        )
        assertEquals(-1, manager.activeSessionIdState.value)
        assertEquals(DeviceType.Iem, manager.effectiveDeviceType.value)
        manager.attach(sessionId = 14705)
        assertEquals(14705, manager.activeSessionIdState.value)
    }

    @Test
    fun shouldAttachDspSession_detachesWhileIdleOrEndedAndAllowsActiveOrRebuild() {
        assertFalse(
            com.varun.obsidian.core.playback.shouldAttachDspSession(
                bitPerfectMode = false,
                sessionId = 2961,
                playbackState = androidx.media3.common.Player.STATE_IDLE,
                mediaItemCount = 0,
            )
        )
        assertFalse(
            com.varun.obsidian.core.playback.shouldAttachDspSession(
                bitPerfectMode = false,
                sessionId = 2961,
                playbackState = androidx.media3.common.Player.STATE_IDLE,
                mediaItemCount = 1,
            )
        )
        assertFalse(
            com.varun.obsidian.core.playback.shouldAttachDspSession(
                bitPerfectMode = false,
                sessionId = 2961,
                playbackState = androidx.media3.common.Player.STATE_ENDED,
                mediaItemCount = 1,
            )
        )
        assertFalse(
            com.varun.obsidian.core.playback.shouldAttachDspSession(
                bitPerfectMode = true,
                sessionId = 2961,
                playbackState = androidx.media3.common.Player.STATE_READY,
                mediaItemCount = 1,
            )
        )
        assertTrue(
            com.varun.obsidian.core.playback.shouldAttachDspSession(
                bitPerfectMode = false,
                sessionId = 2961,
                playbackState = androidx.media3.common.Player.STATE_READY,
                mediaItemCount = 1,
            )
        )
        assertTrue(
            com.varun.obsidian.core.playback.shouldAttachDspSession(
                bitPerfectMode = false,
                sessionId = 2961,
                playbackState = androidx.media3.common.Player.STATE_IDLE,
                mediaItemCount = 1,
                forcePreparingSession = true,
            )
        )
    }

    private fun createFakeDspContext(): android.content.Context {
        val memory = mutableMapOf<String, Any>()
        var editorProxy: android.content.SharedPreferences.Editor? = null
        editorProxy = java.lang.reflect.Proxy.newProxyInstance(
            android.content.SharedPreferences.Editor::class.java.classLoader,
            arrayOf(android.content.SharedPreferences.Editor::class.java)
        ) { _, method, args ->
            when (method.name) {
                "putBoolean" -> { memory[args[0] as String] = args[1] as Boolean; editorProxy }
                "putString" -> { memory[args[0] as String] = args[1] as String; editorProxy }
                "putInt" -> { memory[args[0] as String] = args[1] as Int; editorProxy }
                "putFloat" -> { memory[args[0] as String] = args[1] as Float; editorProxy }
                "apply", "commit" -> true
                else -> editorProxy
            }
        } as android.content.SharedPreferences.Editor

        val prefs = java.lang.reflect.Proxy.newProxyInstance(
            android.content.SharedPreferences::class.java.classLoader,
            arrayOf(android.content.SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getBoolean" -> memory[args[0] as String] as? Boolean ?: (args[1] as Boolean)
                "getString" -> memory[args[0] as String] as? String ?: (args[1] as? String)
                "getInt" -> memory[args[0] as String] as? Int ?: (args[1] as Int)
                "getFloat" -> memory[args[0] as String] as? Float ?: (args[1] as Float)
                "edit" -> editorProxy
                else -> null
            }
        } as android.content.SharedPreferences

        return object : android.content.ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): android.content.SharedPreferences = prefs
            override fun getApplicationContext(): android.content.Context = this
        }
    }
}
