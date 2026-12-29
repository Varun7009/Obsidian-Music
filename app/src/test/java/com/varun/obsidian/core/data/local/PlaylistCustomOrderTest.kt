package com.varun.obsidian.core.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistCustomOrderTest {

    @Test
    fun appliesRequestedOrder() {
        assertEquals(listOf(3L, 1L, 2L), customOrder(listOf(1L, 2L, 3L), listOf(3L, 1L, 2L)))
    }

    @Test
    fun rowsAddedWhileEditingGoLastInTheirCurrentOrder() {
        assertEquals(
            listOf(2L, 1L, 4L, 5L),
            customOrder(current = listOf(1L, 4L, 2L, 5L), requested = listOf(2L, 1L))
        )
    }

    @Test
    fun rowsRemovedWhileEditingAreDropped() {
        assertEquals(listOf(3L, 1L), customOrder(current = listOf(1L, 3L), requested = listOf(3L, 2L, 1L)))
    }

    @Test
    fun duplicateIdsInRequestAreIgnored() {
        assertEquals(listOf(2L, 1L), customOrder(current = listOf(1L, 2L), requested = listOf(2L, 2L, 1L)))
    }

    @Test
    fun emptyRequestKeepsCurrentOrder() {
        assertEquals(listOf(1L, 2L, 3L), customOrder(listOf(1L, 2L, 3L), emptyList()))
    }

    // --- Syncing a playlist the user reordered ---

    private fun row(id: Long, video: String, occurrence: Int, position: Int) =
        PlaylistTrackEntity(id, 1, video, video, "artist", "", occurrence = occurrence, sourcePosition = position)

    /** Displayed order after a sync: the snapshot plus phone-added rows, sorted by position. */
    private fun syncedOrder(current: List<PlaylistTrackEntity>, incoming: List<String>): List<String> {
        val source = incoming.map { row(0, it, 1, 0) }
        val (snapshot, localPositions) = customSyncOrder(current, orderedSnapshot(1L, current, source))
        val locals = current.filter { it.occurrence == 0 && snapshot.none { s -> s.id == it.id } }
            .map { it.copy(sourcePosition = localPositions[it.id] ?: it.sourcePosition) }
        return (snapshot + locals).sortedBy { it.sourcePosition }.map { it.videoId }
    }

    @Test
    fun syncKeepsUserOrderDropsRemovedAndAppendsNewSongs() {
        // User order: C, local L, A, B. The provider now has A, C, D (B removed, D new).
        val current = listOf(
            row(3, "C", 1, 0), row(4, "L", 0, 1), row(1, "A", 1, 2), row(2, "B", 1, 3)
        )
        assertEquals(listOf("C", "L", "A", "D"), syncedOrder(current, listOf("A", "C", "D")))
    }

    @Test
    fun syncKeepsSnapshotListOrderSoCallersCanMatchIncomingTracks() {
        val current = listOf(row(3, "C", 1, 0), row(1, "A", 1, 1))
        val source = listOf("A", "C", "D").map { row(0, it, 1, 0) }
        val (snapshot, _) = customSyncOrder(current, orderedSnapshot(1L, current, source))
        assertEquals(listOf("A", "C", "D"), snapshot.map { it.videoId })
        assertEquals(listOf(1, 0, 2), snapshot.map { it.sourcePosition })
    }

    @Test
    fun phoneAddedSongsMoveUpWhenSongsAboveThemAreRemoved() {
        val current = listOf(row(2, "B", 1, 0), row(4, "L", 0, 1), row(1, "A", 1, 2))
        val source = listOf(row(0, "A", 1, 0))
        val (_, localPositions) = customSyncOrder(current, orderedSnapshot(1L, current, source))
        assertEquals(mapOf(4L to 0), localPositions)
        assertEquals(listOf("L", "A"), syncedOrder(current, listOf("A")))
    }

    @Test
    fun duplicateSongsKeepTheirOwnPlaces() {
        // The same song twice, arranged apart by the user: X(2nd copy), Y, X(1st copy).
        val current = listOf(row(6, "X", 2, 0), row(7, "Y", 1, 1), row(5, "X", 1, 2))
        val source = listOf("X", "Y", "X").map { row(0, it, 1, 0) }
        val (snapshot, _) = customSyncOrder(current, orderedSnapshot(1L, current, source))
        assertEquals(listOf(5L to 2, 7L to 1, 6L to 0), snapshot.map { it.id to it.sourcePosition })
    }

    @Test
    fun unchangedSourceKeepsEveryPosition() {
        val current = listOf(row(2, "B", 1, 0), row(1, "A", 1, 1))
        val source = listOf("A", "B").map { row(0, it, 1, 0) }
        val (snapshot, localPositions) = customSyncOrder(current, orderedSnapshot(1L, current, source))
        assertEquals(current.sortedBy { it.id }, snapshot.sortedBy { it.id })
        assertEquals(emptyMap<Long, Int>(), localPositions)
    }

    // --- Restoring the source order ---

    @Test
    fun restoreSendsPhoneAddedSongsBackToTheEnd() {
        // User order: local L first, then A. Restoring keeps A in the snapshot and moves L to the end.
        val current = listOf(row(4, "L", 0, 0), row(1, "A", 1, 1))
        val snapshot = orderedSnapshot(1L, current, listOf(row(0, "A", 1, 0)))
        assertEquals(mapOf(4L to Int.MAX_VALUE), restoredLocalPositions(current, snapshot))
    }

    @Test
    fun restoreLeavesRowsAlreadyAtTheEndAndSourceRowsAlone() {
        val current = listOf(row(1, "A", 1, 0), row(4, "L", 0, Int.MAX_VALUE))
        val snapshot = orderedSnapshot(1L, current, listOf(row(0, "A", 1, 0)))
        assertEquals(emptyMap<Long, Int>(), restoredLocalPositions(current, snapshot))
    }
}
