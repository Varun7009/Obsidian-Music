package com.varun.obsidian.core.ui

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class BackdropTest {
    @Test fun hardwareGating() {
        (24..30).forEach { assertFalse(nativeBackdrop(it, true, true)) }
        assertFalse(nativeBackdrop(34, false, true))
        assertFalse(nativeBackdrop(31, true, false))
        assertTrue(nativeBackdrop(31, true, true))
        assertTrue(nativeBackdrop(36, true, true))
    }

    @Test fun previewPreservesAspectAndBoundsMemory() {
        assertEquals(IntSize.Zero, previewSize(0, 600))
        assertEquals(IntSize(72, 144), previewSize(1440, 2880))
        assertEquals(IntSize(144, 72), previewSize(2880, 1440))
        assertEquals(IntSize(144, 1), previewSize(4000, 1))
        assertEquals(IntSize(32, 64), previewSize(32, 64))
    }
}
