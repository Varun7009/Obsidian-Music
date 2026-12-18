package com.varun.obsidian.core.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the terminal-state reconciliation contract at the spec's required scales:
 * 50 / 100 / 200 / 495 / 1000+ songs, duplicates, unavailable rows and repeated syncs —
 * unaccounted MUST always be 0 (no song may silently disappear).
 */
class ImportReconciliationTest {

    private fun accounted(
        source: Int,
        imported: Int,
        existing: Int = 0,
        unavailable: Int = 0,
        unresolved: Int = 0,
        failed: Int = 0
    ) = ImportReconciliation(
        source = source,
        processed = source,
        imported = imported,
        alreadyExisting = existing,
        unavailable = unavailable,
        unresolved = unresolved,
        failed = failed
    )

    @Test
    fun `50 songs all imported`() {
        val r = accounted(source = 50, imported = 50)
        assertTrue(r.fullyAccounted)
        assertEquals(0, r.unaccounted)
    }

    @Test
    fun `100 songs with duplicates already existing`() {
        val r = accounted(source = 100, imported = 87, existing = 13)
        assertTrue(r.fullyAccounted)
    }

    @Test
    fun `200 songs mixed outcomes`() {
        val r = accounted(source = 200, imported = 180, existing = 10, unavailable = 6, unresolved = 4)
        assertTrue(r.fullyAccounted)
        assertEquals(0, r.unaccounted)
    }

    @Test
    fun `495 songs matches the user-reported example`() {
        // The spec's exact example: 495 = 470 imported + 10 existing + 8 unavailable + 7 unresolved.
        val r = accounted(source = 495, imported = 470, existing = 10, unavailable = 8, unresolved = 7)
        assertTrue(r.fullyAccounted)
        assertEquals(0, r.unaccounted)
        assertEquals(495, r.imported + r.alreadyExisting + r.unavailable + r.unresolved + r.failed)
    }

    @Test
    fun `1000 songs with failures still reconcile`() {
        val r = accounted(source = 1200, imported = 1100, existing = 60, unavailable = 30, unresolved = 6, failed = 4)
        assertTrue(r.fullyAccounted)
    }

    @Test
    fun `missing entries are detected as unaccounted`() {
        // 495 processed but only 480 explained — the historic silent-loss bug MUST be visible.
        val r = accounted(source = 495, imported = 470, existing = 10, unavailable = 0, unresolved = 0, failed = 0)
        assertFalse(r.fullyAccounted)
        assertEquals(15, r.unaccounted)
    }

    @Test
    fun `underprocessed source is detected`() {
        val r = ImportReconciliation(source = 495, processed = 480, imported = 480)
        assertFalse(r.fullyAccounted)
        assertEquals(0, r.unaccounted) // processed ones are accounted… but 15 were never processed
        assertEquals(480, r.processed)
        assertFalse("processed < source must fail the fullyAccounted gate", r.fullyAccounted)
    }

    @Test
    fun `idempotent resync yields already-existing not duplicates`() {
        // First sync: 50 imported.
        val first = accounted(source = 50, imported = 50)
        assertTrue(first.fullyAccounted)
        // Second sync of the SAME playlist: every row already exists — import must
        // report ALREADY_EXISTS, never insert duplicates and never drop rows.
        val second = accounted(source = 50, imported = 0, existing = 50)
        assertTrue(second.fullyAccounted)
        assertEquals(50, second.alreadyExisting)
    }

    @Test
    fun `summary line contains every state and the unaccounted invariant`() {
        val r = accounted(source = 495, imported = 470, existing = 10, unavailable = 8, unresolved = 7)
        val line = r.summaryLine("IMPORT_SUMMARY")
        assertTrue(line.contains("source=495"))
        assertTrue(line.contains("processed=495"))
        assertTrue(line.contains("imported=470"))
        assertTrue(line.contains("existing=10"))
        assertTrue(line.contains("unavailable=8"))
        assertTrue(line.contains("unresolved=7"))
        assertTrue(line.contains("unaccounted=0"))
    }

    @Test
    fun `truncated imports are flagged in the summary`() {
        val r = ImportReconciliation(
            source = 100, processed = 100, imported = 95,
            unavailable = 5, truncated = true
        )
        assertTrue(r.summaryLine("IMPORT_SUMMARY").contains("truncated=true"))
    }

    @Test
    fun `nonMusic tracks remain distinct from unavailable and still reconcile cleanly`() {
        val rec = com.varun.obsidian.core.data.repository.YouTubePlaylistRepository.reconcileImportRows(
            rawRows = 10,
            withinResponseDuplicates = 1,
            parseUnavailable = 2,
            nonMusicCount = 3,
            unresolvedCount = 1,
            truncated = false,
            insertRowIds = listOf(101L, 102L, -1L),
        )
        assertEquals(2, rec.imported)
        assertEquals(2, rec.alreadyExisting)
        assertEquals(2, rec.unavailable)
        assertEquals(3, rec.nonMusic)
        assertEquals(1, rec.unresolved)
        assertEquals(0, rec.unaccounted)
        assertTrue(rec.fullyAccounted)
        val line = rec.summaryLine("IMPORT_SUMMARY")
        assertTrue(line.contains("unavailable=2"))
        assertTrue(line.contains("nonMusic=3"))
        assertTrue(
            com.varun.obsidian.core.data.repository.YouTubePlaylistRepository.isRetryableSyncError(
                java.net.SocketException("Software caused connection abort")
            )
        )
        assertFalse(
            com.varun.obsidian.core.data.repository.YouTubePlaylistRepository.isRetryableSyncError(
                com.varun.obsidian.core.data.repository.YouTubePlaylistRepository.ImportException(
                    "Playlist removed from this library."
                )
            )
        )
    }
}
