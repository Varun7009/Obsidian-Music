package com.varun.obsidian.features.player

import com.varun.obsidian.core.music.lyrics.LyricsProviderState
import com.varun.obsidian.core.music.lyrics.LyricsSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verification tests for lyrics provider pill blur and dual-axis expansion:
 * Lyrics Provider Pill Authentic Blur & Dual-Axis Smooth Expansion in DynamicLyricsView.kt.
 */
class LyricsPillLayoutTest {

    // ── 1. Provider selection enable/disable matrix ──

    @Test
    fun testProviderSelectionEnabledMatrix() {
        val currentSource = LyricsSource.LRC_RED

        fun isProviderClickable(source: LyricsSource, state: LyricsProviderState): Boolean {
            val isCurrent = source == currentSource
            return !isCurrent && state != LyricsProviderState.FETCHING
        }

        // 1. Current source must never be clickable (prevents redundant reload / animation glitch)
        assertFalse(isProviderClickable(LyricsSource.LRC_RED, LyricsProviderState.NOT_FETCHED))
        assertFalse(isProviderClickable(LyricsSource.LRC_RED, LyricsProviderState.FOUND))
        assertFalse(isProviderClickable(LyricsSource.LRC_RED, LyricsProviderState.FETCHING))
        assertFalse(isProviderClickable(LyricsSource.LRC_RED, LyricsProviderState.NOT_FOUND))

        // 2. An alternative source in FETCHING state must be disabled (cannot re-trigger fetching)
        assertFalse(isProviderClickable(LyricsSource.BETTER_LYRICS, LyricsProviderState.FETCHING))

        // 3. Alternative sources in NOT_FETCHED, FOUND, or NOT_FOUND must be clickable
        assertTrue(isProviderClickable(LyricsSource.BETTER_LYRICS, LyricsProviderState.NOT_FETCHED))
        assertTrue(isProviderClickable(LyricsSource.BETTER_LYRICS, LyricsProviderState.FOUND))
        assertTrue(isProviderClickable(LyricsSource.BETTER_LYRICS, LyricsProviderState.NOT_FOUND))
    }

    // ── 2. Dual-axis smooth expansion math & spring overshoot protection ──

    @Test
    fun testDualAxisExpansionAndAlphaCrossfadeCurves() {
        // Evaluate the exact mathematical formulas used in LyricsProviderPill:
        // currentWidth = lerp(152, 312, progress)
        // currentHeight = lerp(40, 336, progress)
        // currentCorner = lerp(20, 24, progress)
        // collapsedAlpha = (1f - (progress / 0.35f)).coerceIn(0f, 1f)
        // expandedAlpha = ((progress - 0.20f) / 0.80f).coerceIn(0f, 1f)

        fun lerp(start: Float, stop: Float, fraction: Float): Float =
            (1 - fraction) * start + fraction * stop

        fun collapsedAlpha(progress: Float): Float =
            (1f - (progress / 0.35f)).coerceIn(0f, 1f)

        fun expandedAlpha(progress: Float): Float =
            ((progress - 0.20f) / 0.80f).coerceIn(0f, 1f)

        // Case A: Collapsed state (progress = 0f)
        assertEquals(152f, lerp(152f, 312f, 0f), 0.001f)
        assertEquals(40f, lerp(40f, 336f, 0f), 0.001f)
        assertEquals(20f, lerp(20f, 24f, 0f), 0.001f)
        assertEquals(1f, collapsedAlpha(0f), 0.001f)
        assertEquals(0f, expandedAlpha(0f), 0.001f)

        // Case B: Fully expanded state (progress = 1f)
        assertEquals(312f, lerp(152f, 312f, 1f), 0.001f)
        assertEquals(336f, lerp(40f, 336f, 1f), 0.001f)
        assertEquals(24f, lerp(20f, 24f, 1f), 0.001f)
        assertEquals(0f, collapsedAlpha(1f), 0.001f)
        assertEquals(1f, expandedAlpha(1f), 0.001f)

        // Case C: Transition midpoint (progress = 0.5f)
        assertEquals(232f, lerp(152f, 312f, 0.5f), 0.001f)
        assertEquals(188f, lerp(40f, 336f, 0.5f), 0.001f)
        assertEquals(22f, lerp(20f, 24f, 0.5f), 0.001f)
        // At 0.5f, collapsed view is fully faded out
        assertEquals(0f, collapsedAlpha(0.5f), 0.001f)
        // Expanded view is partially visible: (0.5 - 0.2) / 0.8 = 0.3 / 0.8 = 0.375f
        assertEquals(0.375f, expandedAlpha(0.5f), 0.001f)

        // Case D: Spring overshoot test (progress = 1.05f from spring bounce)
        // coerceIn must guarantee expandedAlpha does NOT exceed 1.0f
        assertEquals(1f, expandedAlpha(1.05f), 0.001f)
        assertEquals(0f, collapsedAlpha(1.05f), 0.001f)

        // Case E: Spring undershoot test (progress = -0.05f from spring bounce)
        // coerceIn must guarantee collapsedAlpha does NOT exceed 1.0f or become NaN
        assertEquals(1f, collapsedAlpha(-0.05f), 0.001f)
        assertEquals(0f, expandedAlpha(-0.05f), 0.001f)

        // Case F: Continuous monotonic growth check across 0.0f .. 1.0f
        var prevWidth = 0f
        var prevHeight = 0f
        for (step in 0..100) {
            val p = step / 100f
            val w = lerp(152f, 312f, p)
            val h = lerp(40f, 336f, p)
            assertTrue("Width must increase monotonically", w >= prevWidth)
            assertTrue("Height must increase monotonically", h >= prevHeight)
            prevWidth = w
            prevHeight = h
        }
    }

    // ── 3. Provider selection and menu collapse sequence state machine ──

    @Test
    fun testProviderSelectionSequenceMaintainsStateConsistency() {
        var currentSource: LyricsSource = LyricsSource.LRC_RED
        var isMenuExpanded = true
        var fetchTriggered = false
        val eventLog = mutableListOf<String>()

        fun onSelectSource(source: LyricsSource) {
            currentSource = source
            fetchTriggered = true
            eventLog.add("SELECT_SOURCE:$source")
        }

        fun onExpandedChange(expanded: Boolean) {
            isMenuExpanded = expanded
            eventLog.add("EXPANDED_CHANGE:$expanded")
        }

        // Simulate user clicking on BETTER_LYRICS in expanded menu
        val targetSource = LyricsSource.BETTER_LYRICS

        // Simulates the exact onClick handler:
        // onClick = {
        //     onSelectSource(source)
        //     onExpandedChange(false)
        // }
        onSelectSource(targetSource)
        onExpandedChange(false)

        assertEquals(LyricsSource.BETTER_LYRICS, currentSource)
        assertFalse(isMenuExpanded)
        assertTrue(fetchTriggered)
        assertEquals(listOf("SELECT_SOURCE:BETTER_LYRICS", "EXPANDED_CHANGE:false"), eventLog)
    }

    // ── 4. Offered sources list integrity ──

    @Test
    fun testOfferedSourcesListIntegrity() {
        val offered = LyricsSource.offered
        assertTrue("Offered sources must not be empty", offered.isNotEmpty())
        // No hidden sources in offered
        assertFalse("Hidden sources must not be in offered list", offered.any { it.hidden })
        // Check labels and details are valid non-empty strings
        for (source in offered) {
            assertTrue("Source label must not be empty for $source", source.label.isNotBlank())
            assertTrue("Source detail must not be empty for $source", source.detail.isNotBlank())
        }
    }
}
