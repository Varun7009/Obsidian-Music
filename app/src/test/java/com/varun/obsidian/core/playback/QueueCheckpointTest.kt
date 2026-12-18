package com.varun.obsidian.core.playback

import org.junit.Assert.*
import org.junit.Test

class QueueCheckpointTest {
    @Test fun lateCheckpointCannotReplaceAnActiveOrNewerSession() {
        assertTrue(canRestoreQueue(true, 0, 2, 2))
        assertFalse(canRestoreQueue(false, 0, 2, 2))
        assertFalse(canRestoreQueue(true, 1, 2, 2))
        assertFalse(canRestoreQueue(true, 0, 2, 3))
    }

    @Test fun restorePreservesManualSlotsAndSourceRanksAfterRemoval() {
        val rows = listOf(
            SavedEntry("dup2", "duplicate01", "T", "A", "", 4),
            SavedEntry("manual", "duplicate01", "T", "A", "", -1, manual = true),
            SavedEntry("dup1", "duplicate01", "T", "A", "", 1),
            SavedEntry("radio:1", "radioitem01", "R", "A", "", -1)
        )
        val queue = SavedQueue("REMOTE_PLAYLIST", "abc", true, rows)
        assertEquals(listOf(2, 0), queue.sourceIndices())
        assertEquals(1, queue.indexOfEntry("manual"))
        assertEquals(2, queue.indexOfEntry("dup1"))
        assertEquals(-1, queue.copy(entries = rows + rows.first()).indexOfEntry("dup2"))
        assertEquals(-1, queue.indexOfEntry(null))
    }
}
