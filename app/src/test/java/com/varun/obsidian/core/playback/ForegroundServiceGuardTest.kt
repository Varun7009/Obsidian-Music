package com.varun.obsidian.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundServiceGuardTest {

    @Test
    fun lateRadioResultsRespectPauseAndQueueChanges() {
        assertTrue(shouldResumeRadio(true, true, 7, 8))
        assertFalse(shouldResumeRadio(true, false, 7, 8))
        assertFalse(shouldResumeRadio(false, true, 7, 8))
        assertFalse(shouldResumeRadio(true, true, 4, 8))
        assertFalse(shouldResumeRadio(true, true, -1, 0))
    }

    @Test
    fun longRadioSessionsKeepCurrentAndUpcomingTracksAndBoundHistory() {
        var first = 0
        var end = 10
        repeat(100_000) { current ->
            if (shouldTriggerRadioPrefetch(true, false, current - first, end - first)) {
                first += radioHistoryToRemove(current - first, false, false, false)
                end += 10
            }
            assertTrue(current in first until end)
            assertTrue(current - first <= 150)
            assertTrue(end - first <= 162)
        }
        assertEquals(0, radioHistoryToRemove(500, true, false, false))
        assertEquals(0, radioHistoryToRemove(500, false, true, false))
        assertEquals(0, radioHistoryToRemove(500, false, false, true))
    }


    @Test
    fun delayedArtworkCannotPromoteStoppedOrReplacedPlayback() {
        assertTrue(isCurrentNotificationArtwork("a", "a", true, true))
        assertTrue(isCurrentNotificationArtwork("a", "a", false, false))
        assertFalse(isCurrentNotificationArtwork("a", "b", true, true))
        assertFalse(isCurrentNotificationArtwork("a", null, true, true))
        assertFalse(isCurrentNotificationArtwork("a", "a", true, false))
        assertFalse(isCurrentNotificationArtwork("a", "a", false, true))
        assertFalse(isCurrentNotificationArtwork(null, null, false, false))
    }

    @Test
    fun suppressedException_returnsFallbackAndRunsOnSuppressed() {
        var suppressedHandled = false
        val simulated = IllegalStateException("startForegroundService() not allowed due to mAllowStartForeground false")

        val result = runWithForegroundGuard(
            shouldSuppress = { it is IllegalStateException && it.message?.contains("mAllowStartForeground") == true },
            onSuppressed = { suppressedHandled = true },
            fallback = { null },
            block = { throw simulated }
        )

        assertNull(result)
        assertTrue(suppressedHandled)
    }

    @Test
    fun otherIllegalStateException_rethrowsWithoutRunningFallback() {
        var suppressedHandled = false
        val unexpected = IllegalStateException("unrelated state error")

        var caught: IllegalStateException? = null
        try {
            runWithForegroundGuard(
                shouldSuppress = { false },
                onSuppressed = { suppressedHandled = true },
                fallback = { Unit },
                block = { throw unexpected }
            )
        } catch (e: IllegalStateException) {
            caught = e
        }

        assertEquals(unexpected, caught)
        assertFalse(suppressedHandled)
    }

    @Test
    fun nonThrowingAction_returnsBlockValueWithoutFallback() {
        var suppressedHandled = false
        val result = runWithForegroundGuard(
            shouldSuppress = { true },
            onSuppressed = { suppressedHandled = true },
            fallback = { "fallback" },
            block = { "ok" }
        )

        assertEquals("ok", result)
        assertFalse(suppressedHandled)
    }

    @Test
    fun headsetTracker_avoidsEpochElapsedAndDeduplicatesSameMillisecondEvents() {
        val tracker = HeadsetConnectionTracker(minEventGapMs = 750L)

        // Initial connect without prior disconnect -> null elapsed (never Unix epoch ~1.79e12 ms) & no auto-resume
        val initial = tracker.onConnected(nowElapsedMs = 50_000L)
        assertFalse(initial.isDuplicate)
        assertNull(initial.elapsedMs)
        assertFalse(initial.shouldAutoResume)

        // Simultaneous second connect callback in the same millisecond is suppressed
        val duplicate = tracker.onConnected(nowElapsedMs = 50_000L)
        assertTrue(duplicate.isDuplicate)

        // Real disconnect -> reconnect 2s later -> valid monotonic elapsedMs and auto-resume once
        assertTrue(tracker.onDisconnected(wasPlaying = true, nowElapsedMs = 60_000L))
        assertFalse(tracker.onDisconnected(wasPlaying = true, nowElapsedMs = 60_010L))

        val reconnect = tracker.onConnected(nowElapsedMs = 62_000L)
        assertFalse(reconnect.isDuplicate)
        assertTrue(reconnect.wasPlayingBeforeDisconnect)
        assertEquals(2_000L, reconnect.elapsedMs)
        assertTrue(reconnect.shouldAutoResume)

        val duplicateReconnect = tracker.onConnected(nowElapsedMs = 62_005L)
        assertTrue(duplicateReconnect.isDuplicate)
    }

    @Test
    fun shouldHoldPlaybackLocks_releasesOnErrorEndedIdleAndPausedBuffering() {
        assertTrue(shouldHoldPlaybackLocks(isPlaying = true, playWhenReady = true, playbackState = 3, hasError = false))
        assertTrue(shouldHoldPlaybackLocks(isPlaying = false, playWhenReady = true, playbackState = 2, hasError = false))

        // Error or ended/idle states must release locks even if playWhenReady remains true
        assertFalse(shouldHoldPlaybackLocks(isPlaying = false, playWhenReady = true, playbackState = 4, hasError = false))
        assertFalse(shouldHoldPlaybackLocks(isPlaying = false, playWhenReady = true, playbackState = 1, hasError = false))
        assertFalse(shouldHoldPlaybackLocks(isPlaying = true, playWhenReady = true, playbackState = 3, hasError = true))
        assertFalse(shouldHoldPlaybackLocks(isPlaying = false, playWhenReady = false, playbackState = 2, hasError = false))
    }

    @Test
    fun lockDebounce_preventsSubSecondWakeLockThrashingDuringStalls() {
        // Brief AudioTrack device stall (playWhenReady=true, STATE_READY) keeps lock active
        assertTrue(shouldHoldPlaybackLocks(isPlaying = false, playWhenReady = true, playbackState = 3, hasError = false))

        // 611ms / 769ms transient off-window must wait for 1500ms debounce before releasing
        assertFalse(shouldReleaseLocksAfterDebounce(holdNow = false, releaseRequestedAtMs = 10_000L, nowElapsedMs = 10_611L))
        assertFalse(shouldReleaseLocksAfterDebounce(holdNow = false, releaseRequestedAtMs = 10_000L, nowElapsedMs = 10_769L))
        assertTrue(shouldReleaseLocksAfterDebounce(holdNow = false, releaseRequestedAtMs = 10_000L, nowElapsedMs = 11_500L))
        assertFalse(shouldReleaseLocksAfterDebounce(holdNow = true, releaseRequestedAtMs = 10_000L, nowElapsedMs = 12_000L))
    }

    @Test
    fun shouldRenewWakeLock_renewsBeforeOneHourExpiryWhileHolding() {
        val interval = 15 * 60 * 1000L
        // Initial acquisition or if somehow not held
        assertTrue(shouldRenewWakeLock(holdLocks = true, isHeld = false, lastRenewedElapsedMs = -1L, nowElapsedMs = 1000L, renewIntervalMs = interval))
        assertTrue(shouldRenewWakeLock(holdLocks = true, isHeld = false, lastRenewedElapsedMs = 500L, nowElapsedMs = 1000L, renewIntervalMs = interval))

        // Held and within interval -> do not spam PowerManager
        assertFalse(shouldRenewWakeLock(holdLocks = true, isHeld = true, lastRenewedElapsedMs = 10_000L, nowElapsedMs = 10_000L + interval - 1L, renewIntervalMs = interval))

        // Held and reached renewal interval (15 min, well before 60 min timeout) -> renew
        assertTrue(shouldRenewWakeLock(holdLocks = true, isHeld = true, lastRenewedElapsedMs = 10_000L, nowElapsedMs = 10_000L + interval, renewIntervalMs = interval))

        // Stopped/errored -> never renew
        assertFalse(shouldRenewWakeLock(holdLocks = false, isHeld = false, lastRenewedElapsedMs = -1L, nowElapsedMs = 100_000L, renewIntervalMs = interval))
    }

    @Test
    fun selectBufferingStallAction_routesAlternativeToYouTubeAndCapsRetries() {
        assertEquals(
            BufferingStallAction.REFRESH_STREAM,
            selectBufferingStallAction(isAlternativeSource = true, isLocalFile = false, mediaId = "vid1", stallRecoveriesOnTrack = 0)
        )
        assertEquals(
            BufferingStallAction.FALLBACK_TO_YOUTUBE,
            selectBufferingStallAction(isAlternativeSource = true, isLocalFile = false, mediaId = "vid1", stallRecoveriesOnTrack = 1)
        )
        assertEquals(
            BufferingStallAction.REFRESH_STREAM,
            selectBufferingStallAction(isAlternativeSource = false, isLocalFile = false, mediaId = "vid1", stallRecoveriesOnTrack = 1)
        )
        assertEquals(
            BufferingStallAction.NONE,
            selectBufferingStallAction(isAlternativeSource = false, isLocalFile = false, mediaId = "vid1", stallRecoveriesOnTrack = 2)
        )
        assertEquals(
            BufferingStallAction.NONE,
            selectBufferingStallAction(isAlternativeSource = false, isLocalFile = true, mediaId = "vid1", stallRecoveriesOnTrack = 0)
        )
    }

    @Test
    fun advanceOnlyConfirmedUnavailableItemsWithVisibleNoticeAndBoundedSkips() {
        assertFalse(shouldAdvanceQueueAfterTrackError(true, false, 0))
        assertFalse(shouldAdvanceQueueAfterTrackError(false, true, 0))
        assertTrue(shouldAdvanceQueueAfterTrackError(true, true, 0))
        assertTrue(shouldAdvanceQueueAfterTrackError(true, true, 1))
        assertFalse(shouldAdvanceQueueAfterTrackError(true, true, 2))
    }

    @Test
    fun staleStartupCannotPromotePausedEmptyOrFailedPlayback() {
        assertTrue(needsPlaybackForeground(true, true, 2))
        assertTrue(needsPlaybackForeground(true, true, 3))
        assertFalse(needsPlaybackForeground(true, true, 1))
        assertFalse(needsPlaybackForeground(true, true, 4))
        assertFalse(needsPlaybackForeground(false, true, 3))
        assertFalse(needsPlaybackForeground(true, false, 2))
    }

    @Test
    fun retryBudgetIsSharedAcrossStallsAndErrorsButNotDuplicateOccurrences() {
        val state = StreamRetryState()
        assertTrue(state.onError("entry1").shouldRetry)
        assertTrue(state.onError("entry1", forceFreshOnError = true).shouldRetry)
        assertTrue(state.onError("entry1").shouldRetry)
        assertFalse(state.onError("entry1").shouldRetry)
        assertTrue(state.onError("entry2").shouldRetry)
        assertFalse(state.onError("entry1").shouldRetry)
    }

    @Test
    fun boundedLruMap_evictsLeastRecentlyUsedEntriesAtCapacity() {
        val map = boundedLruMap<String, Int>(maxEntries = 3)
        map["a"] = 1
        map["b"] = 2
        map["c"] = 3
        // Touch "a" so "b" becomes least recently used
        assertEquals(1, map["a"])
        map["d"] = 4

        assertEquals(3, map.size)
        assertNull(map["b"])
        assertEquals(1, map["a"])
        assertEquals(3, map["c"])
        assertEquals(4, map["d"])
    }

    @Test
    fun shouldTriggerRadioPrefetch_triggersWithRunwayAndGuardsBoundedSessions() {
        assertTrue(shouldTriggerRadioPrefetch(radioModeActive = true, isLoading = false, currentIndex = 8, totalItems = 10))
        assertTrue(shouldTriggerRadioPrefetch(radioModeActive = true, isLoading = false, currentIndex = 9, totalItems = 10))
        assertFalse(shouldTriggerRadioPrefetch(radioModeActive = true, isLoading = false, currentIndex = 7, totalItems = 10))
        assertFalse(shouldTriggerRadioPrefetch(radioModeActive = true, isLoading = true, currentIndex = 9, totalItems = 10))
        assertFalse(shouldTriggerRadioPrefetch(radioModeActive = false, isLoading = false, currentIndex = 9, totalItems = 10))
    }

    @Test
    fun standbyEndHold_skipsPauseHoldAfterStandbyRetryAndKeepsLocksDuringTransition() {
        // Fresh unfailed standby can pause-hold momentarily if not ready yet
        assertTrue(
            CrossfadeEngine.shouldHoldActiveAtEndForStandby(
                isTimingReady = true,
                isStandbyReady = false,
                nextMediaId = "vid_next",
                failedStandbyRetryId = null,
                failedStandbyRetryCount = 0,
                failedStandbyExhaustedId = null,
                hasStandbyError = false,
            )
        )
        // Standby already failed once (e.g. HTTP 503) -> NEVER freeze active playback at end of track
        assertFalse(
            CrossfadeEngine.shouldHoldActiveAtEndForStandby(
                isTimingReady = true,
                isStandbyReady = false,
                nextMediaId = "vid_next",
                failedStandbyRetryId = "vid_next",
                failedStandbyRetryCount = 1,
                failedStandbyExhaustedId = null,
                hasStandbyError = false,
            )
        )
        // Locks stay held while crossfade/end-hold transition is active even if player reports ENDED/paused
        assertTrue(
            shouldHoldPlaybackLocks(
                isPlaying = false,
                playWhenReady = false,
                playbackState = 4,
                hasError = false,
                isTransitionActive = true,
            )
        )
    }

    @Test
    fun bufferingWatchdogTimeoutMs_rescuesStalledAltSourcesWithoutPrematureEjection() {
        assertEquals(14_000L, bufferingWatchdogTimeoutMs(isAlternativeSource = true))
        assertEquals(14_000L, bufferingWatchdogTimeoutMs(isAlternativeSource = false))
    }

    @Test
    fun startCommandDisposition_acknowledgesIdleOrMediaButtonForegroundStartsSafely() {
        assertEquals(
            ForegroundStartDisposition.STOP_IDLE,
            resolveStartCommandDisposition(
                hasSession = false,
                isOngoing = false,
                hasItem = false,
                playWhenReady = false,
                playbackState = 1,
                action = android.content.Intent.ACTION_MEDIA_BUTTON,
            )
        )
        assertEquals(
            ForegroundStartDisposition.KEEP_ACTIVE,
            resolveStartCommandDisposition(
                hasSession = true,
                isOngoing = true,
                hasItem = true,
                playWhenReady = true,
                playbackState = 3,
                action = null,
            )
        )
        assertEquals(
            ForegroundStartDisposition.PROMOTE_PLAYBACK,
            resolveStartCommandDisposition(
                hasSession = true,
                isOngoing = false,
                hasItem = true,
                playWhenReady = true,
                playbackState = 2,
                action = null,
            )
        )
        assertEquals(
            ForegroundStartDisposition.DEFER_MEDIA_BUTTON,
            resolveStartCommandDisposition(
                hasSession = true,
                isOngoing = false,
                hasItem = false,
                playWhenReady = false,
                playbackState = 1,
                action = android.content.Intent.ACTION_MEDIA_BUTTON,
            )
        )
        assertEquals(
            ForegroundStartDisposition.STOP_IDLE,
            resolveStartCommandDisposition(
                hasSession = true,
                isOngoing = false,
                hasItem = false,
                playWhenReady = false,
                playbackState = 1,
                action = null,
            )
        )
    }

    @Test
    fun bufferingWatchdog_defersWhileInitialResolveIsInFlightAndMediaButtonReceiverExists() {
        assertTrue(
            shouldDeferWatchdogDuringResolve(
                currentPosMs = 0L,
                bufferedPosMs = 0L,
                watchedId = "YfqJktv2nuA",
                activeResolveMediaId = "YfqJktv2nuA",
            )
        )
        assertFalse(
            shouldDeferWatchdogDuringResolve(
                currentPosMs = 0L,
                bufferedPosMs = 0L,
                watchedId = "YfqJktv2nuA",
                activeResolveMediaId = null,
            )
        )
        assertFalse(
            shouldDeferWatchdogDuringResolve(
                currentPosMs = 15_000L,
                bufferedPosMs = 16_000L,
                watchedId = "YfqJktv2nuA",
                activeResolveMediaId = "YfqJktv2nuA",
            )
        )
        assertEquals(
            "androidx.media3.session.MediaButtonReceiver",
            androidx.media3.session.MediaButtonReceiver::class.java.name,
        )
    }

    @Test
    fun serviceToastThrottle_suppressesErrorCascadeAndDuplicateQualityBursts() {
        val throttle = ServiceToastThrottle(sameMessageWindowMs = 8_000L, errorBurstWindowMs = 3_500L)
        assertTrue(throttle.shouldShow("Track failed.", isError = true, nowMs = 1_000L))
        // Different error inside 3.5s cascade window is suppressed
        assertFalse(throttle.shouldShow("Another error.", isError = true, nowMs = 2_500L))
        // Identical error after 3.5s but inside 8s dedup window is still suppressed
        assertFalse(throttle.shouldShow("Track failed.", isError = true, nowMs = 5_000L))
        // Different error after 3.5s burst window is allowed
        assertTrue(throttle.shouldShow("Network unreachable.", isError = true, nowMs = 5_000L))
        // Intentional non-error quality feedback with updated message replaces immediately, but identical 15ms duplicate is dropped
        assertTrue(throttle.shouldShow("Upgraded to FLAC", isError = false, nowMs = 5_100L))
        assertFalse(throttle.shouldShow("Upgraded to FLAC", isError = false, nowMs = 5_115L))
        assertTrue(throttle.shouldShow("Switched to Original Audio", isError = false, nowMs = 5_200L))
    }

    @Test
    fun crossfadeEngine_defersStandbyAllocationUntilTransitionOrHotSwapNeeded() {
        assertFalse(CrossfadeEngine.SHOULD_INIT_STANDBY_EAGERLY)
        assertFalse(
            CrossfadeEngine.shouldPrepareStandbyForWindow(
                isTransitionEnabled = false,
                isPlayingOrHolding = true,
                durationMs = 180_000L,
                positionMs = 165_000L,
                hasNextItem = true,
            )
        )
        assertFalse(
            CrossfadeEngine.shouldPrepareStandbyForWindow(
                isTransitionEnabled = true,
                isPlayingOrHolding = true,
                durationMs = 180_000L,
                positionMs = 175_000L,
                hasNextItem = false,
            )
        )
    }

    @Test
    fun headsetAutoResume_notCancelledByOwnProgrammaticDisconnectPause() {
        val tracker = HeadsetConnectionTracker(minEventGapMs = 750L)
        assertTrue(tracker.onDisconnected(wasPlaying = true, nowElapsedMs = 10_000L))

        // Programmatic player.pause() inside handleHeadsetDisconnected fires USER_REQUEST
        // synchronously — must NOT clear wasPlayingBeforeDisconnect.
        val userRequestReason = androidx.media3.common.Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
        assertFalse(
            HeadsetConnectionTracker.shouldClearAutoResumeOnPlayWhenReadyChange(
                reason = userRequestReason,
                isProgrammaticHeadsetPause = true,
            )
        )
        assertTrue(
            HeadsetConnectionTracker.shouldClearAutoResumeOnPlayWhenReadyChange(
                reason = userRequestReason,
                isProgrammaticHeadsetPause = false,
            )
        )

        val resumeDecision = tracker.onConnected(nowElapsedMs = 12_500L)
        assertTrue(resumeDecision.wasPlayingBeforeDisconnect)
        assertTrue(resumeDecision.shouldAutoResume)
    }
}
