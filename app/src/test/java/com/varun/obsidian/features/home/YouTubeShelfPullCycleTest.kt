package com.varun.obsidian.features.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeShelfPullCycleTest {
    private fun cycle() = YouTubeShelfPullCycle(8f, 40f, 24f)

    @Test fun upwardCloseRequiresOneFreshSettleGestureBeforeReopening() {
        val state = cycle()
        state.begin()
        state.move(0f, 44f, expanded = false)
        assertFalse(state.topDown(20f, expanded = false).open)
        assertTrue(state.topDown(20f, expanded = false).open)
        assertFalse(state.topDown(50f, expanded = true).open)
        state.end(completed = true)

        state.begin()
        assertTrue(state.move(0f, -25f, expanded = true))
        assertFalse(state.move(0f, 80f, expanded = false))
        assertFalse(state.topDown(80f, expanded = false).open)
        state.end(completed = true)

        // The restoring pull may be consumed by normal list scrolling before ever reaching top.
        state.begin()
        state.move(0f, 55f, expanded = false)
        assertFalse(state.topDown(120f, expanded = false).open)
        assertFalse(state.topDown(90f, expanded = false).open)
        state.end(completed = true)

        state.begin()
        state.move(0f, 54f, expanded = false)
        assertTrue(state.topDown(40f, expanded = false).open)
    }

    @Test fun cancellationNoPointerAndHorizontalMotionCannotOpenOrSkipSettle() {
        val state = cycle()
        assertFalse(state.topDown(90f, expanded = false).consume)
        state.begin()
        state.move(80f, 12f, expanded = false)
        assertFalse(state.topDown(90f, expanded = false).consume)
        state.end(completed = true)

        state.begin()
        assertTrue(state.move(0f, -25f, expanded = true))
        state.end(completed = true)
        state.begin()
        state.move(0f, 62f, expanded = false)
        assertFalse(state.topDown(50f, expanded = false).open)
        state.end(completed = false)
        state.begin()
        state.move(0f, 48f, expanded = false)
        assertFalse(state.topDown(100f, expanded = false).open)
    }

    @Test fun existingExpandedShelfLeavesNewDownDragForRefresh() {
        val state = cycle()
        state.begin()
        state.move(0f, 60f, expanded = true)
        assertFalse(state.topDown(60f, expanded = true).consume)
        state.reset()
        assertFalse(state.topDown(100f, expanded = false).consume)
    }
}
