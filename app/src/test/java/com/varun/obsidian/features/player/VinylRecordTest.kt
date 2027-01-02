package com.varun.obsidian.features.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VinylRecordTest {

    @Test
    fun spinAdvancesAtConfiguredSpeed() {
        assertEquals(VINYL_SPIN_DEG_PER_SEC * 0.05f, advanceVinylSpin(0f, 0.05f), 1e-4f)
    }

    @Test
    fun spinWrapsAt360() {
        val next = advanceVinylSpin(359.5f, 0.05f)
        assertTrue("expected wrapped angle, got $next", next in 0f..360f)
        assertEquals((359.5f + VINYL_SPIN_DEG_PER_SEC * 0.05f) % 360f, next, 1e-4f)
    }

    @Test
    fun spinIgnoresFrameStallsAndClockGoingBackwards() {
        // A 2 s hitch (app backgrounded, GC) must not make the record jump ahead.
        assertEquals(VINYL_SPIN_DEG_PER_SEC * 0.1f, advanceVinylSpin(0f, 2f), 1e-4f)
        assertEquals(10f, advanceVinylSpin(10f, -0.5f), 1e-4f)
    }

    @Test
    fun tonearmRestsOffTheRecordAndPlaysOnTheGrooves() {
        assertEquals(TONEARM_REST_DEG, tonearmAngle(0f), 1e-4f)
        assertEquals(TONEARM_REST_DEG + TONEARM_PLAY_SWEEP_DEG, tonearmAngle(1f), 1e-4f)
        // Overshooting animation values stay inside the safe sweep.
        assertEquals(tonearmAngle(1f), tonearmAngle(1.3f), 1e-4f)
        assertEquals(tonearmAngle(0f), tonearmAngle(-0.2f), 1e-4f)
    }

    @Test
    fun labelSitsInsideTheGrooves() {
        val labelRadiusOverRecordRadius = (VINYL_LABEL_FRACTION / 2f) / VINYL_RADIUS_FRACTION
        // Grooves start at 0.595 r; the label must end before them.
        assertTrue(labelRadiusOverRecordRadius < 0.595f)
    }
}
