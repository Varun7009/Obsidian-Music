package com.varun.obsidian.core.utils

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StatusBarVisibilityCoordinatorTest {

    @Before
    @After
    fun reset() {
        StatusBarVisibilityCoordinator.resetForTest()
    }

    @Test
    fun shouldApply_suppressesRedundantTogglesWhileAllowingStateChangesAndFocusRestore() {
        assertTrue(StatusBarVisibilityCoordinator.shouldApply(windowHash = 101, hide = true))
        assertFalse(StatusBarVisibilityCoordinator.shouldApply(windowHash = 101, hide = true))
        assertTrue(StatusBarVisibilityCoordinator.shouldApply(windowHash = 101, hide = false))
        assertFalse(StatusBarVisibilityCoordinator.shouldApply(windowHash = 101, hide = false))
        // Window focus restore / resume can re-assert when forced
        assertTrue(StatusBarVisibilityCoordinator.shouldApply(windowHash = 101, hide = false, force = true))
        // Different window instance resets deduplication boundary
        assertTrue(StatusBarVisibilityCoordinator.shouldApply(windowHash = 202, hide = false))
    }

    @Test
    fun diagnosticLogcatFilter_excludesBenignSamsungIdsTagWhileKeepingRealErrors() {
        assertFalse(
            shouldIncludeDiagnosticLogcatLine(
                "11-18 22:06:52.598 I/IDS_TAG (22842): App com.varun.obsidian.ObsidianApplication@c4bf126 has not finished training"
            )
        )
        assertTrue(
            shouldIncludeDiagnosticLogcatLine(
                "11-18 22:07:02.087 W/AudioTrack(22842): restartIfDisabled(532): disabled due to previous underrun"
            )
        )
        assertTrue(
            shouldIncludeDiagnosticLogcatLine(
                "11-18 22:07:13.372 D/ObsidianService(22842): Playback error in service"
            )
        )
    }

    @Test
    fun crashReportTtlExpiresWeekOldReportsWhileRetainingRecentCrashes() {
        val nowMs = 1_795_000_000_000L
        val recent = CrashReport(
            timestamp = nowMs - 2 * 60 * 60 * 1000L, // 2h ago
            dateFormatted = "recent",
            threadName = "main",
            exceptionClass = "java.lang.IllegalStateException",
            message = "recent",
            originFile = "Test.kt",
            originMethod = "Test.fn",
            originLine = 10,
            stackTrace = "trace",
            cause = null
        )
        val staleSevenDays = recent.copy(timestamp = nowMs - 7L * 24 * 60 * 60 * 1000L)
        val invalidZero = recent.copy(timestamp = 0L)

        assertFalse(ObsidianCrashHandler.isCrashReportExpired(recent, nowMs))
        assertTrue(ObsidianCrashHandler.isCrashReportExpired(staleSevenDays, nowMs))
        assertTrue(ObsidianCrashHandler.isCrashReportExpired(invalidZero, nowMs))

        assertTrue(ObsidianCrashHandler.isReportableExitReason(5)) // REASON_CRASH_NATIVE
        assertTrue(ObsidianCrashHandler.isReportableExitReason(6)) // REASON_ANR
        assertTrue(ObsidianCrashHandler.isReportableExitReason(3)) // REASON_LOW_MEMORY
        assertFalse(ObsidianCrashHandler.isReportableExitReason(1)) // REASON_EXIT_SELF
        assertFalse(ObsidianCrashHandler.isReportableExitReason(10)) // REASON_USER_REQUESTED
        assertTrue(ObsidianCrashHandler.formatExitReasonLabel(5, 11).contains("signal 11"))
        val oversizedTrace = (1..60).joinToString("\n") { "frame $it" }
        assertTrue(ObsidianCrashHandler.summarizeTraceText(oversizedTrace)?.lines()?.size?.let { it <= 45 } == true)
    }

    @Test
    fun diagnosticLogcatPrioritizationRetainsFaultsAndPopulatesSection7Timeline() {
        val noise = List(350) { idx -> "11-18 22:07:00.$idx D/AudioTrack(22842): setVolume(0.5)" }
        val fault1 = "11-18 22:05:01.000 E/ExoPlayerImplInternal(22842): Source error: java.io.EOFException"
        val fault2 = "11-18 22:05:02.000 W/AudioTrack(22842): restartIfDisabled(532): disabled due to previous underrun"
        val prioritized = prioritizeDiagnosticLogcatLines(listOf(fault1, fault2) + noise, maxLines = 200)
        assertTrue("High-priority EOFException must not be evicted by debug volume spam", fault1 in prioritized)
        assertTrue("High-priority underrun warning must not be evicted", fault2 in prioritized)
        assertTrue(prioritized.size <= 200)

        val crash = CrashReport(
            timestamp = 1_795_000_000_000L,
            dateFormatted = "2026-11-28 10:00:00.000",
            threadName = "main",
            exceptionClass = "java.lang.IllegalStateException",
            message = "Crash",
            originFile = "Test.kt",
            originMethod = "Test.fn",
            originLine = 1,
            stackTrace = "trace",
            cause = null
        )
        val timeline = buildTimelineEntries(events = emptyList(), lastCrash = crash, logcatLines = prioritized)
        assertTrue(timeline.any { it.contains("IllegalStateException") })
        assertTrue(timeline.any { it.contains("EOFException") })
    }

    @Test
    fun redactSensitiveMediaUrisMasksSafDirectoriesAndFilenamesInExports() {
        val rawSaf = "Playback retries exhausted for content://com.android.externalstorage.documents/tree/primary%3AMusic%2FAudio%20Media%20Converter/document/primary%3AMusic%2FAudio%20Media%20Converter%2FWay%20Too%20Many.mp3; halted cleanly"
        val cleanSaf = redactSensitiveMediaUris(rawSaf)
        assertFalse("Must redact user folder name", cleanSaf.contains("Audio%20Media%20Converter"))
        assertFalse("Must redact user filename", cleanSaf.contains("Way%20Too%20Many"))
        assertTrue("Preserves scheme and extension for triage", cleanSaf.contains("content://com.android.externalstorage.documents/<REDACTED>.mp3"))

        val rawLocal = "Failed opening file:///storage/emulated/0/Music/PrivateAlbum/SecretTrack.flac"
        val cleanLocal = redactSensitiveMediaUris(rawLocal)
        assertFalse(cleanLocal.contains("PrivateAlbum"))
        assertTrue(cleanLocal.contains("<LOCAL_PATH_REDACTED>.flac"))

        // Generic MediaStore content://media/... URIs in events, logcat, and crashes must also redact cleanly
        val rawMediaStore = "Download blocked for content://media/external_primary/audio/media/25245"
        val cleanMediaStore = redactSensitiveMediaUris(rawMediaStore)
        assertFalse(cleanMediaStore.contains("25245"))
        assertTrue(cleanMediaStore.contains("content://media/<REDACTED>"))

        // OEM W/ vendor spam must NOT displace app/audio E/ faults from the priority bucket
        assertFalse(isHighPriorityFaultLine("12-09 21:43:00.000 W/libc(1234): Access denied finding property vendor.display"))
        assertFalse(isHighPriorityFaultLine("12-09 21:43:00.000 W/Codec2Client(1234): query -- param skipped"))
        assertTrue(isHighPriorityFaultLine("12-09 21:43:00.000 W/ObsidianService(1234): Retrying stream"))
        assertTrue(isHighPriorityFaultLine("12-09 21:43:00.000 E/ExoPlayerImplInternal(1234): Source error"))
    }

    @Test
    fun shouldApply_skipsForcedFocusReassertWhenActualInsetsAlreadyMatch() {
        assertTrue(StatusBarVisibilityCoordinator.shouldApply(windowHash = 303, hide = true))
        // Dialog focus toggle triggers force=true even though real insets stayed hidden
        assertFalse(
            StatusBarVisibilityCoordinator.shouldApply(
                windowHash = 303,
                hide = true,
                force = true,
                actualStatusBarsHidden = true
            )
        )
        // System shade or external window actually revealed the bar -> re-apply even with same lastHidden
        assertTrue(
            StatusBarVisibilityCoordinator.shouldApply(
                windowHash = 303,
                hide = true,
                force = true,
                actualStatusBarsHidden = false
            )
        )
        assertEquals(0, clampAnimatedTopPaddingPx(-1.5f))
        assertEquals(0, clampAnimatedTopPaddingPx(Float.NaN))
        assertEquals(96, clampAnimatedTopPaddingPx(95.6f))
    }

    @Test
    fun resolveArtworkExpansionOnPlaybackChange_ignoresTransientBufferingAndHandlesModes() {
        // Playing in artwork mode with immersive enabled expands immediately
        assertEquals(
            true,
            com.varun.obsidian.features.player.resolveArtworkExpansionOnPlaybackChange(
                isPlaying = true,
                isBuffering = false,
                immersiveModeEnabled = true,
                isCanvasMode = false,
                isLyricsOpen = false
            )
        )
        // Transient seek/rebuffer dip while buffering must NOT collapse and bounce status bar
        assertEquals(
            null,
            com.varun.obsidian.features.player.resolveArtworkExpansionOnPlaybackChange(
                isPlaying = false,
                isBuffering = true,
                immersiveModeEnabled = true,
                isCanvasMode = false,
                isLyricsOpen = false
            )
        )
        // Settled pause schedules debounced collapse (false)
        assertEquals(
            false,
            com.varun.obsidian.features.player.resolveArtworkExpansionOnPlaybackChange(
                isPlaying = false,
                isBuffering = false,
                immersiveModeEnabled = true,
                isCanvasMode = false,
                isLyricsOpen = false
            )
        )
        // Canvas or Lyrics modes leave artwork expansion untouched
        assertEquals(
            null,
            com.varun.obsidian.features.player.resolveArtworkExpansionOnPlaybackChange(
                isPlaying = false,
                isBuffering = false,
                immersiveModeEnabled = true,
                isCanvasMode = true,
                isLyricsOpen = false
            )
        )
    }
}
