package com.varun.obsidian.core.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SketchArtworkTransitionMathTest {

    @Test
    fun `mix progress maps monotonically through all four stages without skipping any knot`() {
        assertEquals(0f, SketchTransitionTimeline.stageMsFromMixProgress(0f), 0.01f)
        assertEquals(SketchTransitionTimeline.STAGE1_END_MS, SketchTransitionTimeline.stageMsFromMixProgress(0.24f), 0.5f)
        assertEquals(SketchTransitionTimeline.STAGE2_END_MS, SketchTransitionTimeline.stageMsFromMixProgress(0.48f), 0.5f)
        assertEquals(SketchTransitionTimeline.STAGE3_END_MS, SketchTransitionTimeline.stageMsFromMixProgress(0.72f), 0.5f)
        assertEquals(SketchTransitionTimeline.STAGE4_HOLD_END_MS, SketchTransitionTimeline.stageMsFromMixProgress(0.77f), 0.5f)
        assertEquals(SketchTransitionTimeline.MASTER_DURATION_MS.toFloat(), SketchTransitionTimeline.stageMsFromMixProgress(1f), 0.5f)
    }

    @Test
    fun `mix progress clamps out of bounds and stays strictly non-decreasing across full range`() {
        assertEquals(0f, SketchTransitionTimeline.stageMsFromMixProgress(-0.5f), 0.01f)
        assertEquals(
            SketchTransitionTimeline.MASTER_DURATION_MS.toFloat(),
            SketchTransitionTimeline.stageMsFromMixProgress(1.5f),
            0.01f
        )

        var prev = -1f
        for (i in 0..200) {
            val p = i / 200f
            val ms = SketchTransitionTimeline.stageMsFromMixProgress(p)
            assertTrue("Expected non-decreasing ms at $p: $prev -> $ms", ms >= prev)
            assertTrue("Expected finite ms at $p", ms.isFinite())
            prev = ms
        }
    }

    @Test
    fun `progressFractionFromMix aligns cleanly with normalized wall timeline`() {
        assertEquals(0f, SketchTransitionTimeline.progressFractionFromMix(0f), 0.0001f)
        assertEquals(
            SketchTransitionTimeline.STAGE2_FRACTION,
            SketchTransitionTimeline.progressFractionFromMix(0.48f),
            0.001f
        )
        assertEquals(1f, SketchTransitionTimeline.progressFractionFromMix(1f), 0.0001f)

        // Shatter maps AutoMix/Crossfade progress linearly 1:1 without 4-stage pauses
        assertEquals(
            0f,
            SketchTransitionTimeline.progressFractionFromMix(0f, com.varun.obsidian.core.data.local.TrackTransitionStyle.SHATTER),
            0.0001f,
        )
        assertEquals(
            0.48f,
            SketchTransitionTimeline.progressFractionFromMix(0.48f, com.varun.obsidian.core.data.local.TrackTransitionStyle.SHATTER),
            0.0001f,
        )
        assertEquals(
            1f,
            SketchTransitionTimeline.progressFractionFromMix(1.3f, com.varun.obsidian.core.data.local.TrackTransitionStyle.SHATTER),
            0.0001f,
        )
    }

    @Test
    fun `resolveAdoptedMixFraction prevents rewind or double replay when live mix catches up`() {
        // Already 30% into Stages 1..4 on the same incoming track while mix starts at 0% -> never rewinds
        assertEquals(
            0.30f,
            SketchTransitionTimeline.resolveAdoptedMixFraction(
                currentWallFraction = 0.30f,
                incomingMixFraction = 0f,
                isSameTrackTransitionInFlight = true,
            ),
            0.0001f,
        )
        // Once live mix overtakes current wall fraction, follows mix smoothly forward
        val lateMix = SketchTransitionTimeline.resolveAdoptedMixFraction(
            currentWallFraction = 0.30f,
            incomingMixFraction = 0.72f,
            isSameTrackTransitionInFlight = true,
        )
        assertTrue("Expected mix > 0.30f, got $lateMix", lateMix > 0.65f)

        // Different track or settled session adopts mix progress directly
        assertEquals(
            0f,
            SketchTransitionTimeline.resolveAdoptedMixFraction(
                currentWallFraction = 0.30f,
                incomingMixFraction = 0f,
                isSameTrackTransitionInFlight = false,
            ),
            0.0001f,
        )
    }

    @Test
    fun `shared sketch transition session initializes settled and resets mid-flight state cleanly`() {
        val session = SketchTransitionSession()
        assertEquals(1f, session.wallProgress, 0.0001f)

        session.hasInitialized = true
        session.outgoingSlot = TransitionSlotSnapshot("track_a", "https://a.jpg", "Track A")
        session.incomingSlot = TransitionSlotSnapshot("track_b", "https://b.jpg", "Track B")
        session.wallProgressState.floatValue = 0.44f
        session.stagedTrackKey = "track_b"
        session.stagedExternalMixActive = true
        session.isMixLatched = true

        assertTrue(session.isTransitionActive)
        assertEquals(0.44f, session.wallProgress, 0.0001f)

        session.reset()
        assertTrue(!session.isTransitionActive)
        assertEquals(1f, session.wallProgress, 0.0001f)
        assertEquals("", session.stagedTrackKey)
        assertTrue(!session.isMixLatched)
    }
}
