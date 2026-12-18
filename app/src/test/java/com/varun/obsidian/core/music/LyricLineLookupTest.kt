package com.varun.obsidian.core.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract tests for the deterministic timestamp→line mapping shared by every synced lyrics UI:
 * latest line with startTimeMs <= P wins, -1 before the first line, skip predicates never
 * participate, and per-frame lookups are pure binary searches over a prebuilt array.
 */
class LyricLineLookupTest {

    private fun line(start: Long, text: String = "L$start") = LyricLine(
        startTimeMs = start,
        endTimeMs = start + 3_000L,
        text = text
    )

    @Test
    fun beforeFirstLine_returnsMinusOne() {
        val lookup = LyricLineLookup(listOf(line(10_000), line(20_000)), startTimeMsOf = { it.startTimeMs })
        assertEquals(-1, lookup.activeIndexAt(9_999))
    }

    @Test
    fun exactlyAtTimestamp_selectsThatLine() {
        val lookup = LyricLineLookup(listOf(line(10_000), line(20_000)), startTimeMsOf = { it.startTimeMs })
        assertEquals(0, lookup.activeIndexAt(10_000))
    }

    @Test
    fun betweenLines_selectsLatestStarted() {
        val lookup = LyricLineLookup(listOf(line(10_000), line(20_000), line(30_000)), startTimeMsOf = { it.startTimeMs })
        assertEquals(1, lookup.activeIndexAt(25_000))
    }

    @Test
    fun afterLastLine_selectsLastLine() {
        val lookup = LyricLineLookup(listOf(line(10_000), line(20_000)), startTimeMsOf = { it.startTimeMs })
        assertEquals(1, lookup.activeIndexAt(999_999))
    }

    @Test
    fun rapidSeek_landsOnExactTargetLine() {
        val lines = (1..50).map { line(it * 1_000L) }
        val lookup = LyricLineLookup(lines, startTimeMsOf = { it.startTimeMs })
        assertEquals(24, lookup.activeIndexAt(25_000))
        assertEquals(49, lookup.activeIndexAt(50_000))
        assertEquals(-1, lookup.activeIndexAt(500))
    }

    @Test
    fun duplicateTimestamps_laterIndexWins_tiesBrokenByListOrder() {
        val lookup = LyricLineLookup(listOf(line(10_000, "A"), line(10_000, "B")), startTimeMsOf = { it.startTimeMs })
        assertEquals(1, lookup.activeIndexAt(10_000))
    }

    @Test
    fun skipPredicate_excludedLinesNeverSelected() {
        val lines = listOf(
            line(10_000, "lead1"),
            line(11_000, "bg").let { it.copy(isBackground = true) },
            line(20_000, "lead2")
        )
        val lookup = LyricLineLookup(lines, { it.startTimeMs }, { it.isBackground })
        // Position inside the bg line's window resolves to the LAST LEAD line, not the bg line.
        assertEquals(0, lookup.activeIndexAt(12_000))
        assertEquals(2, lookup.activeIndexAt(20_500))
    }

    @Test
    fun allLinesSkipped_returnsMinusOne() {
        val lines = listOf(line(10_000).let { it.copy(isBackground = true) })
        val lookup = LyricLineLookup(lines, { it.startTimeMs }, { it.isBackground })
        assertEquals(-1, lookup.activeIndexAt(50_000))
    }

    @Test
    fun unsortedInput_stillResolvesLatestStartedLine() {
        // The parser sorts, but the contract must not silently depend on caller ordering.
        val lookup = LyricLineLookup(listOf(line(20_000), line(10_000)), startTimeMsOf = { it.startTimeMs })
        val result = lookup.activeIndexAt(15_000)
        assertTrue("expected index 1 (10s line), got $result", result == 1)
    }
}
