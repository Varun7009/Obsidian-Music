package com.varun.obsidian.features.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueListLogicTest {

    @Test
    fun buildQueueSectionEntries_generatesUniqueStableKeysForDuplicatesAndMoves() {
        val queue = listOf("cur", "dup", "unique", "dup", "tail")
        val nextUpBeforeMove = buildQueueSectionEntries(queue, 1 until queue.size) { it }
        assertEquals(
            listOf("dup#0", "unique#0", "dup#1", "tail#0"),
            nextUpBeforeMove.map { it.first }
        )

        // When timeline indices shift after reorder/removal, keys stay invariant per occurrence
        val afterSwap = listOf("cur", "unique", "dup", "dup", "tail")
        val nextUpAfterSwap = buildQueueSectionEntries(afterSwap, 1 until afterSwap.size) { it }
        assertEquals(
            listOf("unique#0", "dup#0", "dup#1", "tail#0"),
            nextUpAfterSwap.map { it.first }
        )
    }

    @Test
    fun findQueueSwapStep_usesRealItemMidpointsAndCancelsStrideFromOffset() {
        val keys = listOf("a#0", "b#0", "c#0")
        val bounds = mapOf(
            "a#0" to (0f to 180f),
            "b#0" to (204f to 180f),   // 24px gap -> stride = 204
            "c#0" to (408f to 180f)
        )

        // Dragging item 0 ("a#0", size 180, center at 90 + dragDeltaY) past item 1 center (204 + 90 = 294)
        assertNull(
            findQueueSwapStep(
                draggedOffset = 0f,
                draggedSize = 180f,
                dragDeltaY = 180f,
                currentPos = 0,
                itemKeys = keys,
                visibleBounds = bounds
            )
        )

        val stepDown = findQueueSwapStep(
            draggedOffset = 0f,
            draggedSize = 180f,
            dragDeltaY = 220f, // visual center = 310 > 294
            currentPos = 0,
            itemKeys = keys,
            visibleBounds = bounds
        )!!
        assertEquals(1, stepDown.first)
        assertEquals(220f - 204f, stepDown.second, 1e-3f)

        // Dragging item 1 upward past item 0 center (90)
        val stepUp = findQueueSwapStep(
            draggedOffset = 204f,
            draggedSize = 180f,
            dragDeltaY = -220f, // visual center = 204 + 90 - 220 = 74 < 90
            currentPos = 1,
            itemKeys = keys,
            visibleBounds = bounds
        )!!
        assertEquals(0, stepUp.first)
        assertEquals(-220f + 204f, stepUp.second, 1e-3f)
    }

    @Test
    fun computeQueueEdgeScrollFactor_scrollsProportionalToEdgeDepthWhenAllowed() {
        assertEquals(
            0f,
            computeQueueEdgeScrollFactor(pointerY = 400f, listHeight = 1000f, edgeZonePx = 150f, canScrollUp = true, canScrollDown = true),
            1e-4f
        )
        assertEquals(
            -1f,
            computeQueueEdgeScrollFactor(pointerY = 0f, listHeight = 1000f, edgeZonePx = 150f, canScrollUp = true, canScrollDown = true),
            1e-4f
        )
        assertEquals(
            0f,
            computeQueueEdgeScrollFactor(pointerY = 0f, listHeight = 1000f, edgeZonePx = 150f, canScrollUp = false, canScrollDown = true),
            1e-4f
        )
        val downMid = computeQueueEdgeScrollFactor(
            pointerY = 925f,
            listHeight = 1000f,
            edgeZonePx = 150f,
            canScrollUp = true,
            canScrollDown = true
        )
        assertTrue(downMid in 0.49f..0.51f)

        // Finger dragged above LazyColumn viewport into Queue header still auto-scrolls up at full speed
        assertEquals(
            -1f,
            computeQueueEdgeScrollFactor(pointerY = -36f, listHeight = 1000f, edgeZonePx = 150f, canScrollUp = true, canScrollDown = true),
            1e-4f
        )
        // Finger dragged below LazyColumn viewport still auto-scrolls down at full speed
        assertEquals(
            1f,
            computeQueueEdgeScrollFactor(pointerY = 1040f, listHeight = 1000f, edgeZonePx = 150f, canScrollUp = true, canScrollDown = true),
            1e-4f
        )
        // Uninitialized pointer coordinate never triggers scroll
        assertEquals(
            0f,
            computeQueueEdgeScrollFactor(pointerY = Float.NaN, listHeight = 1000f, edgeZonePx = 150f, canScrollUp = true, canScrollDown = true),
            1e-4f
        )
    }

    @Test
    fun findQueueSwapStep_ignoresStalePreLayoutBoundsToPreventPingPong() {
        val keys = listOf("b#0", "a#0", "c#0")
        // Stale bounds from before swap where "a#0" still has offset 0 and "b#0" has offset 204
        val staleBounds = mapOf(
            "a#0" to (0f to 180f),
            "b#0" to (204f to 180f),
            "c#0" to (408f to 180f)
        )
        assertNull(
            findQueueSwapStep(
                draggedOffset = 0f,
                draggedSize = 180f,
                dragDeltaY = -5f, // slight upward drag should NOT compare against stale prev ("b#0" at 204 > 0)
                currentPos = 1,
                itemKeys = keys,
                visibleBounds = staleBounds
            )
        )
        assertNull(
            findQueueSwapStep(
                draggedOffset = 204f,
                draggedSize = 180f,
                dragDeltaY = 5f, // slight downward drag should NOT compare against stale next ("a#0" at 0 < 204)
                currentPos = 0,
                itemKeys = keys,
                visibleBounds = staleBounds
            )
        )
    }
}
