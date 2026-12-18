package com.varun.obsidian.core.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Determinism tests for the single authoritative timing model. Pins the semantics the synced
 * lyrics UIs depend on: speed-scaled extrapolation, seek re-anchoring, pause freeze, stale-
 * emission immunity and clamp behavior.
 */
class AnchorClockTest {

    private class FakeClock(var nowNanos: Long = 0L) {
        fun advanceMs(ms: Long) { nowNanos += ms * 1_000_000L }
    }

    @Test
    fun paused_returnsAnchorPosition_regardlessOfElapsedTime() {
        val fake = FakeClock()
        val clock = AnchorClock { fake.nowNanos }
        clock.reAnchor(positionMs = 42_000L, speed = 1.0f, playing = false)

        fake.advanceMs(10_000)
        assertEquals(42_000L, clock.positionAt(fake.nowNanos))
    }

    @Test
    fun playing_extrapolatesAtRealSpeed() {
        val fake = FakeClock()
        val clock = AnchorClock { fake.nowNanos }
        clock.reAnchor(positionMs = 10_000L, speed = 1.0f, playing = true)

        fake.advanceMs(500)
        assertEquals(10_500L, clock.positionAt(fake.nowNanos))
    }

    @Test
    fun playing_atTwoX_extrapolatesDoubled() {
        val fake = FakeClock()
        val clock = AnchorClock { fake.nowNanos }
        clock.reAnchor(positionMs = 10_000L, speed = 2.0f, playing = true)

        fake.advanceMs(500)
        assertEquals(11_000L, clock.positionAt(fake.nowNanos))
    }

    @Test
    fun seek_reAnchorImmediatelyMovesPosition() {
        val fake = FakeClock()
        val clock = AnchorClock { fake.nowNanos }
        clock.reAnchor(positionMs = 10_000L, speed = 1.0f, playing = true)

        // Simulate a seek discontinuity arriving as a fresh anchor.
        clock.reAnchor(positionMs = 80_000L, speed = 1.0f, playing = true)
        assertEquals(80_000L, clock.positionAt(fake.nowNanos))

        fake.advanceMs(250)
        assertEquals(80_250L, clock.positionAt(fake.nowNanos))
    }

    @Test
    fun resume_continuesFromActualPlayerPosition_notFrozenExtrapolation() {
        val fake = FakeClock()
        val clock = AnchorClock { fake.nowNanos }
        clock.reAnchor(positionMs = 30_000L, speed = 1.0f, playing = true)

        // Paused: user seeks backwards while paused.
        clock.reAnchor(positionMs = 20_000L, speed = 1.0f, playing = false)
        fake.advanceMs(5_000)
        assertEquals(20_000L, clock.positionAt(fake.nowNanos))

        // Resume: anchored at the actual player position — no wall-clock compensation for the
        // paused interval may leak in.
        clock.reAnchor(positionMs = 20_000L, speed = 1.0f, playing = true)
        fake.advanceMs(1_000)
        assertEquals(21_000L, clock.positionAt(fake.nowNanos))
    }

    @Test
    fun elapsed_clampedToPreventAbsurdJumps() {
        val fake = FakeClock()
        val clock = AnchorClock { fake.nowNanos }
        clock.reAnchor(positionMs = 10_000L, speed = 1.0f, playing = true)

        // Simulate a huge stall/GC pause: extrapolation must clamp, not jump 10 minutes ahead.
        fake.advanceMs(600_000)
        val pos = clock.positionAt(fake.nowNanos)
        assertTrue("position jumped to $pos", pos <= 10_000L + 1_000L)
    }

    @Test
    fun beforeFirstAnchor_returnsZero() {
        val fake = FakeClock()
        val clock = AnchorClock { fake.nowNanos }
        fake.advanceMs(1_000)
        assertEquals(0L, clock.positionAt(fake.nowNanos))
        assertFalse(clock.isPlaying)
    }

    @Test
    fun nonPositiveSpeed_fallsBackToUnitSpeed() {
        val fake = FakeClock()
        val clock = AnchorClock { fake.nowNanos }
        clock.reAnchor(positionMs = 10_000L, speed = 0f, playing = true)

        fake.advanceMs(500)
        assertEquals(10_500L, clock.positionAt(fake.nowNanos))
    }

    @Test
    fun negativeAnchorPosition_clampedToZero() {
        val fake = FakeClock()
        val clock = AnchorClock { fake.nowNanos }
        clock.reAnchor(positionMs = -5_000L, speed = 1.0f, playing = true)
        assertEquals(0L, clock.positionAt(fake.nowNanos))
    }
}
