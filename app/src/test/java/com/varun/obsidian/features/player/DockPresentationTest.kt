package com.varun.obsidian.features.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DockPresentationTest {
    @Test
    fun correctGeometryForStackedCompactAndClassicModes() {
        assertEquals(MiniPlayerEntryMode.PILL_FULL_WIDTH, dockEntryMode(false, true, false, false))
        assertEquals(MiniPlayerEntryMode.CIRCLE, dockEntryMode(false, true, false, true))
        assertEquals(MiniPlayerEntryMode.CIRCLE, dockEntryMode(true, true, false, false))
        assertEquals(MiniPlayerEntryMode.PILL_WITH_TABS, dockEntryMode(true, true, true, false))
        assertEquals(MiniPlayerEntryMode.PILL_FULL_WIDTH, dockEntryMode(true, false, true, false))
    }

    @Test
    fun verticalScrollCompactsWithHysteresisAndHorizontalTravelNeverChangesIt() {
        val intent = DockScrollIntent(36f, 24f)
        assertNull(intent.update(42f, -20f, 0f, compact = false))
        assertNull(intent.update(0f, -20f, 0f, compact = false))
        assertEquals(true, intent.update(0f, -17f, 0f, compact = false))
        assertNull(intent.update(10f, 8f, 0f, compact = true))
        assertNull(intent.update(0f, 15f, 0f, compact = true))
        assertEquals(false, intent.update(0f, 10f, 0f, compact = true))
    }

    @Test
    fun oldTravelDoesNotAccumulateAcrossReverseGestureAndTopRestores() {
        val intent = DockScrollIntent(36f, 24f)
        assertNull(intent.update(0f, -30f, 0f, compact = false))
        assertNull(intent.update(0f, 6f, 0f, compact = false))
        assertNull(intent.update(0f, -8f, 0f, compact = false))
        assertEquals(false, intent.update(0f, 0f, 1f, compact = true))
    }
}
