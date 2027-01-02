package com.varun.obsidian.features.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PipelineDspStatusTest {
    private val on = PipelineDspStatus(
        bitPerfect = false,
        masterEnabled = true,
        attached = true,
        attachFailed = false,
        presetName = "Flat",
        peqEnabled = true,
        peqBandsOn = 1,
    )

    @Test
    fun runningEqualizerIsNotCalledBypassed() {
        assertEquals("Active (Studio Dynamics)", on.masterLabel)
        assertEquals("Flat (15-Band)", on.equalizerLabel)
        assertEquals("Enabled (1 band on)", on.parametricLabel)
        assertEquals("Enabled (3 bands on)", on.copy(peqBandsOn = 3).parametricLabel)
        assertEquals("Enabled (No bands on)", on.copy(peqBandsOn = 0).parametricLabel)
        assertEquals("Disabled", on.copy(peqEnabled = false).parametricLabel)
    }

    @Test
    fun masterSwitchAndBitPerfectBypassEverything() {
        val off = on.copy(masterEnabled = false)
        assertEquals("Bypassed (Direct)", off.masterLabel)
        val bitPerfect = on.copy(bitPerfect = true)
        assertEquals("Bypassed (Bit-Perfect)", bitPerfect.masterLabel)
        for (status in listOf(off, bitPerfect)) {
            assertEquals("Bypassed", status.equalizerLabel)
            assertEquals("Bypassed", status.parametricLabel)
        }
    }

    @Test
    fun effectThatIsNotRunningIsNotCalledActive() {
        assertEquals("Enabled (Waiting for audio)", on.copy(attached = false).masterLabel)
        val failed = on.copy(attached = false, attachFailed = true)
        assertEquals("Effect unavailable", failed.masterLabel)
        assertEquals("Unavailable", failed.equalizerLabel)
        assertEquals("Unavailable", failed.parametricLabel)
        assertEquals("Unavailable", failed.dbfbLabel("Mode1", enabled = true))
        assertEquals("Unavailable", failed.analogBassLabel(enabled = true))
        val waiting = on.copy(attached = false)
        assertEquals("Mode1 (Waiting for audio)", waiting.dbfbLabel("Mode1", enabled = true))
        assertEquals("Enabled (Waiting for audio)", waiting.analogBassLabel(enabled = true))
        assertEquals("Disabled", waiting.dbfbLabel("Mode1", enabled = false))
        assertEquals("Disabled", waiting.analogBassLabel(enabled = false))
    }

    @Test
    fun soundChangedByTheEqualizerIsNeverCalledBitExact() {
        fun exact(dsp: PipelineDspStatus, lossless: Boolean = true, other: Boolean = false) =
            isPipelineBitExact(lossless, outputExact = true, dsp = dsp, otherEffectsActive = other)
        assertFalse(exact(on))
        assertFalse(exact(on.copy(peqEnabled = false)))
        assertTrue(exact(on.copy(masterEnabled = false)))
        assertTrue(exact(on.copy(bitPerfect = true)))
        assertFalse(isPipelineBitExact(true, outputExact = false, dsp = on.copy(bitPerfect = true), otherEffectsActive = false))
        assertFalse(exact(on.copy(masterEnabled = false), other = true))
        assertFalse(exact(on.copy(masterEnabled = false), lossless = false))
        assertFalse(isPipelineBitExact(true, outputExact = false, dsp = on.copy(masterEnabled = false), otherEffectsActive = false))
    }

    @Test
    fun exactnessLabelOnlyNamesEffectsThatAreOn() {
        val off = on.copy(masterEnabled = false)
        val waiting = on.copy(attached = false)
        val failed = on.copy(attached = false, attachFailed = true)
        fun label(
            exact: Boolean = false,
            lossless: Boolean = true,
            dsp: PipelineDspStatus = off,
            fx: Boolean = false,
            other: Boolean = fx,
        ) = bitExactnessLabel(exact, lossless, dsp, fx, other)
        assertEquals("Bit-Exact (Unaltered PCM)", label(exact = true))
        assertEquals("Enhanced (32-bit Float JadOO DSP + 8D/Reverb)", label(dsp = on, fx = true))
        assertEquals("Enhanced (32-bit Float JadOO DSP)", label(dsp = on))
        assertEquals("Enhanced (32-bit Float 8D/Reverb)", label(fx = true))
        assertEquals("Enhanced (32-bit Float)", label(other = true))
        assertEquals("Not Bit-Exact (Lossy Source)", label(lossless = false))
        assertEquals("Unaltered by EQ (Effect unavailable)", label(dsp = failed))
        assertEquals("Waiting for audio (EQ enabled)", label(dsp = waiting))
        assertEquals("Not Bit-Exact (Converted for Output)", label())
    }
}
