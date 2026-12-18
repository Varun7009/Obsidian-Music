package com.varun.obsidian.core.sources

import com.varun.obsidian.core.audio.AudioBlock
import com.varun.obsidian.core.audio.SpatialAudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying quality upgrading, monotonic quality locking,
 * and software Float32 Spatial Audio processing.
 */
class QualityUpgradeParityTest {

    @Test
    fun testUpgradedUriAppendsMarkerAndIncrementsGenerations() {
        val baseUri = "youtube://watch?v=dQw4w9WgXcQ"
        val firstUpgrade = QualityUpgrade.upgradedUri(baseUri)
        assertEquals("youtube://watch?v=dQw4w9WgXcQ&q=hifi", firstUpgrade)

        val secondUpgrade = QualityUpgrade.upgradedUri(firstUpgrade)
        assertEquals("youtube://watch?v=dQw4w9WgXcQ&q=hifi-2", secondUpgrade)

        val thirdUpgrade = QualityUpgrade.upgradedUri(secondUpgrade)
        assertEquals("youtube://watch?v=dQw4w9WgXcQ&q=hifi-3", thirdUpgrade)
    }

    @Test
    fun testMonotonicWorthSwappingPreventsLossyDowngrades() {
        val standardOpus = StreamFormat(codec = "opus", isLossless = false, kbps = 160)
        val highAac = StreamFormat(codec = "aac", isLossless = false, kbps = 320)
        val lossless16 = StreamFormat(codec = "flac", isLossless = true, bitDepth = 16, sampleRateHz = 44100)
        val hiRes24 = StreamFormat(codec = "flac", isLossless = true, bitDepth = 24, sampleRateHz = 96000)

        // Standard can upgrade to High, Lossless, or Hi-Res
        assertTrue(SourceResolver.worthSwapping(highAac, standardOpus))
        assertTrue(SourceResolver.worthSwapping(lossless16, standardOpus))
        assertTrue(SourceResolver.worthSwapping(hiRes24, standardOpus))

        // High can upgrade to Lossless or Hi-Res, but not Standard
        assertTrue(SourceResolver.worthSwapping(lossless16, highAac))
        assertTrue(SourceResolver.worthSwapping(hiRes24, highAac))
        assertFalse(SourceResolver.worthSwapping(standardOpus, highAac))

        // Lossless can upgrade to Hi-Res, but NEVER to lossy High or Standard
        assertTrue(SourceResolver.worthSwapping(hiRes24, lossless16))
        assertFalse(SourceResolver.worthSwapping(highAac, lossless16))
        assertFalse(SourceResolver.worthSwapping(standardOpus, lossless16))

        // Hi-Res can NEVER downgrade to 16-bit Lossless, High, or Standard
        assertFalse(SourceResolver.worthSwapping(lossless16, hiRes24))
        assertFalse(SourceResolver.worthSwapping(highAac, hiRes24))
        assertFalse(SourceResolver.worthSwapping(standardOpus, hiRes24))
    }

    @Test
    fun testSettledForLessAndCouldStillUpgradeLocksMonotonically() {
        val target = TrackMatcher.Target(title = "Test Song", artist = "Test Artist", durationSec = 200)
        val hiRes = StreamFormat(codec = "flac", isLossless = true, bitDepth = 24, sampleRateHz = 96000)

        // When already at Hi-Res, settledForLess immediately returns false (no unnecessary search)
        assertFalse(QualityUpgrade.settledForLess("song123", target, playing = hiRes))

        // When null URI passed, couldStillUpgrade returns false
        assertFalse(QualityUpgrade.couldStillUpgrade("song123", null))
    }

    @Test
    fun testNerdStatsIgnoresStandbyAndPreloadStreams() {
        NerdStats.clear()
        NerdStats.setActiveMediaId("song_active")

        val activeFormat = StreamFormat(codec = "opus", isLossless = false, kbps = 160)
        NerdStats.onSourceStream("song_active", activeFormat, "Active YouTube")

        assertEquals("Active YouTube", NerdStats.current.value?.sourceName)
        assertEquals(160, NerdStats.current.value?.bitrateKbps)
        assertFalse(NerdStats.current.value?.isLossless == true)

        // Standby track preloading (song_standby) MUST NOT pollute active NerdStats
        val standbyFormat = StreamFormat(codec = "opus", isLossless = false, kbps = 160)
        NerdStats.onSourceStream("song_standby", standbyFormat, "Standby Preload")

        assertEquals("Active YouTube", NerdStats.current.value?.sourceName)

        // Upgrade active track to Hi-Res Lossless
        val hiResFormat = StreamFormat(codec = "flac", isLossless = true, bitDepth = 24, sampleRateHz = 96000)
        NerdStats.onSourceStream("song_active", hiResFormat, "Qobuz Hi-Res")

        assertEquals("Qobuz Hi-Res", NerdStats.current.value?.sourceName)
        assertTrue(NerdStats.current.value?.isHiRes == true)

        // Standby player format changes or next track preloads MUST NOT overwrite active Hi-Res
        NerdStats.onSourceStream("song_standby_2", standbyFormat, "Standby YouTube")
        assertEquals("Qobuz Hi-Res", NerdStats.current.value?.sourceName)
        assertTrue(NerdStats.current.value?.isHiRes == true)

        NerdStats.clear()
    }

    @Test
    fun testSpatialAudioProcessorPreservesSignalIntegrity() {
        val processor = SpatialAudioProcessor().apply {
            configure(44100, 2)
            enabled = true
        }

        // Test with stereo 100-sample block
        val block = AudioBlock(channelCount = 2, capacityFrames = 100).apply {
            reset(100)
            for (i in 0 until 200) {
                samples[i] = (i % 20) / 20.0f
            }
        }

        processor.process(block)

        // Verify no NaNs or Infinities
        for (i in 0 until block.sampleCount) {
            assertFalse("Sample $i should not be NaN", block.samples[i].isNaN())
            assertFalse("Sample $i should not be Infinite", block.samples[i].isInfinite())
        }
    }

    @Test
    fun testUpgradeServeDeduplicationAndFailedHotSwapRollback() {
        val urlA = "https://aac.saavncdn.com/023/streamA_320.mp4"
        val urlB = "https://aac.saavncdn.com/229/streamB_320.mp4"
        // Identical URL within 15s burst must suppress repeat UPGRADE_SERVE log
        assertTrue(com.varun.obsidian.core.data.repository.AudioStreamRepository.shouldLogUpgradeServe(null, null, urlA, 1_000L))
        assertFalse(com.varun.obsidian.core.data.repository.AudioStreamRepository.shouldLogUpgradeServe(urlA, 1_000L, urlA, 1_250L))
        assertFalse(com.varun.obsidian.core.data.repository.AudioStreamRepository.shouldLogUpgradeServe(urlA, 1_000L, urlA, 15_999L))
        // Different URL or cooldown elapsed must log again
        assertTrue(com.varun.obsidian.core.data.repository.AudioStreamRepository.shouldLogUpgradeServe(urlA, 1_000L, urlB, 1_250L))
        assertTrue(com.varun.obsidian.core.data.repository.AudioStreamRepository.shouldLogUpgradeServe(urlA, 1_000L, urlA, 16_000L))

        // Failed hot-swap rollback removes only the matching unapplied upgrade stream
        QualityUpgrade.clear()
        val failedStream = SourceStream(url = urlA, format = StreamFormat(codec = "aac", kbps = 320, isLossless = false))
        QualityUpgrade.force("track1", failedStream)
        QualityUpgrade.shelve("track1", failedStream)
        QualityUpgrade.clearUnappliedUpgrade("track1", urlA)
        assertEquals(null, QualityUpgrade.forcedStream("track1"))
        assertEquals(null, QualityUpgrade.shelvedFor("track1"))

        val workingStream = SourceStream(url = urlB, format = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44100, isLossless = true))
        QualityUpgrade.force("track2", workingStream)
        QualityUpgrade.clearUnappliedUpgrade("track2", urlA)
        assertEquals(workingStream, QualityUpgrade.forcedStream("track2"))
        QualityUpgrade.clear()
    }

    @Test
    fun testCompletedUpgradeScanVerdictSuppressesDuplicateResolutionsUntilSourcesChangeOrForgot() {
        QualityUpgrade.clear()
        val fpA = "jiosaavn|Lossless(wantsDolbyAtmos=false)"
        val fpB = "jiosaavn,qobuz|Lossless(wantsDolbyAtmos=false)"
        val t0 = 5_000_000L

        assertFalse(QualityUpgrade.hasRecentScanVerdict("4EWoIFZ6dWY", nowMs = t0, fingerprint = fpA))
        QualityUpgrade.recordCompletedScan("4EWoIFZ6dWY", nowMs = t0, fingerprint = fpA)
        assertTrue(QualityUpgrade.hasRecentScanVerdict("4EWoIFZ6dWY", nowMs = t0 + 60_000L, fingerprint = fpA))
        // Enabling a new addon changes fingerprint -> allows fresh scan
        assertFalse(QualityUpgrade.hasRecentScanVerdict("4EWoIFZ6dWY", nowMs = t0 + 60_000L, fingerprint = fpB))
        // Explicit askByHand or forget clears cached verdict
        QualityUpgrade.askByHand("4EWoIFZ6dWY")
        assertFalse(QualityUpgrade.hasRecentScanVerdict("4EWoIFZ6dWY", nowMs = t0 + 60_000L, fingerprint = fpA))
        QualityUpgrade.clear()
    }

    @Test
    fun testHifiUriMarkerDoesNotMisclassifyPlayingAacAsLosslessFlac() {
        val hifiTaggedAacUri = "youtube://watch?v=kr0fr6RCLDo&q=hifi"
        val playingAacSnap = NerdStats.Snapshot(
            mimeType = "audio/mp4a-latm",
            bitrateKbps = 320,
            sampleRateHz = 44100,
            channels = 2,
            bitDepth = 16,
            claimed = StreamFormat(codec = "aac", kbps = 320, isLossless = false)
        )
        val inferred = com.varun.obsidian.core.playback.inferCurrentPlayingFormat(
            currentQuality = null,
            curUri = hifiTaggedAacUri,
            nerd = playingAacSnap
        )
        assertFalse("q=hifi URI playing AAC 320kbps must NOT pretend to be lossless", inferred.isLossless == true)

        val incomingFlac = StreamFormat(
            codec = "flac",
            bitDepth = 16,
            sampleRateHz = 44100,
            kbps = 977,
            isLossless = true
        )
        assertTrue(
            "Lossless FLAC 977kbps must upgrade cleanly over q=hifi AAC 320kbps",
            SourceResolver.isBetterQuality(incomingFlac, inferred)
        )
    }

    @Test
    fun testFailedUpgradeScanDoesNotPermanentlyLockTrackAndForgetClearsLocks() = kotlinx.coroutines.runBlocking {
        QualityUpgrade.clear()
        SourceRegistry.setConfigsForTest(
            listOf(
                SourceConfig(
                    id = "offline_addon",
                    kind = SourceKind.ADDON,
                    label = "Offline Test Addon",
                    baseUrl = "http://127.0.0.1:1",
                    enabled = true
                )
            )
        )
        try {
            val target = TrackMatcher.Target(title = "Transient Track", artist = "Artist", durationSec = 210)
            val standardOpus = StreamFormat(codec = "opus", isLossless = false, kbps = 160)

            assertTrue(QualityUpgrade.settledForLess("transient_track", target, playing = standardOpus))
            // When no upgrade stream is returned (null), lookAgain must NOT add track to permanent asked lockout
            val result = QualityUpgrade.lookAgain("transient_track", playingDurationSec = 210)
            assertEquals(null, result)

            // Short transient backoff expires in ~30s instead of 10 minutes
            val later = System.currentTimeMillis() + 35_000L
            assertFalse(QualityUpgrade.hasRecentScanVerdict("transient_track", nowMs = later))

            // onPlaybackStarted(rendition = null) + clear must reset lock so replays can retry upgrades cleanly
            QualityUpgrade.onPlaybackStarted("transient_track", rendition = null)
            QualityUpgrade.clear("transient_track")
            assertTrue(QualityUpgrade.settledForLess("transient_track", target, playing = standardOpus))
        } finally {
            QualityUpgrade.clear()
            SourceRegistry.setConfigsForTest(emptyList())
        }
    }

    @Test
    fun testDirectYouTubeFallbackUriIsPerPlaybackAndDoesNotPoisonFreshTarget() {
        val original = "youtube://watch?v=abc123&n=Song&a=Artist&q=hifi"
        val fallbackUri = com.varun.obsidian.core.playback.PlaybackFallback.directYouTubeSourceUri(original)
        assertTrue(fallbackUri.contains("direct=1"))
        assertFalse(fallbackUri.contains("q=hifi"))

        // Fallback URI only makes the fallback request direct; an un-poisoned shared Target stays false
        val cleanTarget = TrackMatcher.Target(title = "Song", artist = "Artist")
        assertFalse(cleanTarget.isDirectYouTube)

        // Clearing upgrade state after fallback lets subsequent clean replays check for upgrades again
        QualityUpgrade.clear()
        SourceRegistry.setConfigsForTest(
            listOf(
                SourceConfig(
                    id = "addon_retry",
                    kind = SourceKind.ADDON,
                    label = "Retry Addon",
                    baseUrl = "http://127.0.0.1:1",
                    enabled = true
                )
            )
        )
        try {
            QualityUpgrade.clear("abc123")
            val standardOpus = StreamFormat(codec = "opus", isLossless = false, kbps = 160)
            assertTrue(QualityUpgrade.settledForLess("abc123", cleanTarget, playing = standardOpus))
        } finally {
            QualityUpgrade.clear()
            SourceRegistry.setConfigsForTest(emptyList())
        }
    }

    private class StubSource(
        override val configId: String,
        override val kind: SourceKind = SourceKind.ADDON,
        override val displayName: String = configId,
    ) : MusicSource {
        override suspend fun health(): SourceHealth = SourceHealth.Ok()
        override suspend fun search(query: String, limit: Int, waitForAll: Boolean, request: StreamRequest?): List<SourceCandidate> = emptyList()
        override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? = null
    }

    @Test
    fun testResolveBestUpgradeStream_runsInParallelAndShortCircuitsOnHiRes() = kotlinx.coroutines.runBlocking {
        val slowSource = StubSource("slow_stalled")
        val aacSource = StubSource("fast_aac", SourceKind.JIOSAAVN)
        val hiresSource = StubSource("addon_hires")

        val playingOpus = StreamFormat(codec = "opus", kbps = 160, isLossless = false)
        val highAac = SourceStream(
            url = "https://example.com/320.m4a",
            format = StreamFormat(codec = "aac", kbps = 320, isLossless = false),
            sourceConfigId = aacSource.configId
        )
        val hiResFlac = SourceStream(
            url = "https://example.com/24_96.flac",
            format = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96_000, kbps = 2900, isLossless = true),
            sourceConfigId = hiresSource.configId
        )

        val startMs = System.currentTimeMillis()
        val winner = SourceResolver.resolveBestUpgradeStream(
            candidateSources = listOf(slowSource, aacSource, hiresSource),
            playing = playingOpus,
            wantsDolby = false,
            perSourceBudgetMs = 5_000L,
        ) { src ->
            when (src.configId) {
                "slow_stalled" -> {
                    kotlinx.coroutines.delay(4_500L)
                    null
                }
                "fast_aac" -> {
                    kotlinx.coroutines.delay(20L)
                    highAac
                }
                "addon_hires" -> {
                    kotlinx.coroutines.delay(80L)
                    hiResFlac
                }
                else -> null
            }
        }
        val elapsedMs = System.currentTimeMillis() - startMs

        assertEquals(hiResFlac, winner)
        assertTrue("Expected short-circuit before slow source completed; took ${elapsedMs}ms", elapsedMs < 2_000L)
    }

    @Test
    fun testShelvedUpgradeRemainsAvailableForTrackTransitionHandoff() {
        QualityUpgrade.clear()
        val hiResStream = SourceStream(
            url = "https://example.com/track_next.flac",
            format = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96_000, kbps = 2800, isLossless = true),
            sourceConfigId = "addon_1"
        )
        try {
            // Simulate standby lookup shelving an upgrade while the previous song was still active
            QualityUpgrade.shelve("track_next", hiResStream)
            // Automatic track transition reads shelvedFor("track_next") and applies it
            assertEquals(hiResStream, QualityUpgrade.shelvedFor("track_next"))
            // Unshelve clears once consumed or abandoned
            QualityUpgrade.unshelve("track_next")
            assertEquals(null, QualityUpgrade.shelvedFor("track_next"))
        } finally {
            QualityUpgrade.clear()
        }
    }

    @Test
    fun testClearUnappliedUpgradeAndFreshAttemptAllowPreviousAndRepeatRescanWithoutDroppingForcedLossless() {
        QualityUpgrade.clear()
        SourceRegistry.setConfigsForTest(
            listOf(
                SourceConfig(
                    id = "addon_test",
                    kind = SourceKind.ADDON,
                    label = "Test Addon",
                    baseUrl = "http://127.0.0.1:1",
                    enabled = true
                )
            )
        )
        try {
            val target = TrackMatcher.Target(title = "Replay Song", artist = "Artist", durationSec = 200)
            val standardOpus = StreamFormat(codec = "opus", isLossless = false, kbps = 160)
            val losslessStream = SourceStream(
                url = "https://example.com/replay.flac",
                format = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44100, isLossless = true),
                sourceConfigId = "addon_test"
            )

            // 1. Unapplied upgrade (e.g. standby audition timed out): clearUnappliedUpgrade must NOT leave 10m scannedVerdict or asked lock
            QualityUpgrade.recordCompletedScan("track_unapplied", nowMs = System.currentTimeMillis())
            QualityUpgrade.force("track_unapplied", losslessStream)
            QualityUpgrade.shelve("track_unapplied", losslessStream)
            QualityUpgrade.clearUnappliedUpgrade("track_unapplied", losslessStream.url)
            assertFalse(QualityUpgrade.hasRecentScanVerdict("track_unapplied"))
            assertTrue(QualityUpgrade.settledForLess("track_unapplied", target, playing = standardOpus))

            // 2. Standard track that hit refused / scannedVerdict resets cleanly on fresh start (Previous / Next / Repeat)
            QualityUpgrade.refuseUpgrades("track_standard")
            QualityUpgrade.recordCompletedScan("track_standard", nowMs = System.currentTimeMillis())
            assertFalse(QualityUpgrade.settledForLess("track_standard", target, playing = standardOpus))
            QualityUpgrade.prepareFreshPlaybackAttempt("track_standard")
            assertFalse(QualityUpgrade.hasRecentScanVerdict("track_standard"))
            assertTrue(QualityUpgrade.settledForLess("track_standard", target, playing = standardOpus))

            // 3. Previously upgraded Lossless track retains forcedStream across fresh starts
            QualityUpgrade.force("track_lossless", losslessStream)
            QualityUpgrade.prepareFreshPlaybackAttempt("track_lossless")
            assertEquals(losslessStream, QualityUpgrade.forcedStream("track_lossless"))

            // 4. Standby hot-swap auditioning isolates unconfirmed upgrade metadata until confirmed or cleared
            assertFalse(QualityUpgrade.isAuditioning("track_audition"))
            QualityUpgrade.beginAudition("track_audition")
            assertTrue(QualityUpgrade.isAuditioning("track_audition"))
            QualityUpgrade.endAudition("track_audition")
            assertFalse(QualityUpgrade.isAuditioning("track_audition"))

            // 5. Load handoff (getStream -> onMediaItemTransition ~1.7s later) must NOT wipe a <5s completed scan,
            // while later starts (>=5s) or explicit restarts (preserveScanNewerThanMs = 0) still rescan cleanly.
            val scanTime = System.currentTimeMillis() - 1_700L
            QualityUpgrade.recordCompletedScan("track_handoff", nowMs = scanTime)
            QualityUpgrade.prepareFreshPlaybackAttempt(
                "track_handoff",
                preserveScanNewerThanMs = QualityUpgrade.LOAD_HANDOFF_DEDUP_MS,
                nowMs = scanTime + 1_700L,
            )
            assertTrue(QualityUpgrade.hasRecentScanVerdict("track_handoff", nowMs = scanTime + 1_700L))
            assertFalse(QualityUpgrade.settledForLess("track_handoff", target, playing = standardOpus))

            QualityUpgrade.prepareFreshPlaybackAttempt(
                "track_handoff",
                preserveScanNewerThanMs = QualityUpgrade.LOAD_HANDOFF_DEDUP_MS,
                nowMs = scanTime + 6_000L,
            )
            assertFalse(QualityUpgrade.hasRecentScanVerdict("track_handoff", nowMs = scanTime + 6_000L))
            assertTrue(QualityUpgrade.settledForLess("track_handoff", target, playing = standardOpus))
        } finally {
            QualityUpgrade.clear()
            SourceRegistry.setConfigsForTest(emptyList())
        }
    }

    @Test
    fun testLookAgainDoesNotPrematurelyLockFollowUpBeforeConfirmation() = kotlinx.coroutines.runBlocking {
        QualityUpgrade.clear()
        SourceRegistry.setConfigsForTest(
            listOf(
                SourceConfig(
                    id = "addon_test",
                    kind = SourceKind.ADDON,
                    label = "Test Addon",
                    baseUrl = "http://127.0.0.1:1",
                    enabled = true
                )
            )
        )
        val previousCallback = QualityUpgrade.onStreamUpgraded
        try {
            val deferredStream = kotlinx.coroutines.CompletableDeferred<SourceStream?>()
            val delivered = kotlinx.coroutines.CompletableDeferred<SourceStream>()
            QualityUpgrade.onStreamUpgraded = { id, stream ->
                if (id == "track_premature") delivered.complete(stream)
            }
            val target = TrackMatcher.Target(title = "Lockout Regression Song", artist = "Artist", durationSec = 200)
            val standardOpus = StreamFormat(codec = "opus", isLossless = false, kbps = 160)

            assertTrue(
                QualityUpgrade.settledForLess(
                    mediaId = "track_premature",
                    target = target,
                    inFlight = deferredStream,
                    playing = standardOpus,
                )
            )
            val resolvedHigh = SourceStream(
                url = "https://example.com/high.m4a",
                format = StreamFormat(codec = "aac", kbps = 320, isLossless = false),
                durationSec = 200,
                sourceConfigId = "addon_test",
            )
            deferredStream.complete(resolvedHigh)
            val result = kotlinx.coroutines.withTimeout(3_000L) { delivered.await() }
            assertEquals(resolvedHigh.url, result.url)

            // Must NOT be locked out by premature asked/scannedVerdict after a non-lossless step
            assertFalse(QualityUpgrade.hasRecentScanVerdict("track_premature"))

            // Confirming a Hi-Res stream locks it properly
            val hiRes = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96000, isLossless = true)
            QualityUpgrade.confirmUpgradeApplied("track_premature", hiRes)
            assertTrue(QualityUpgrade.hasRecentScanVerdict("track_premature"))
        } finally {
            QualityUpgrade.onStreamUpgraded = previousCallback
            QualityUpgrade.clear()
            SourceRegistry.setConfigsForTest(emptyList())
        }
    }

    @Test
    fun testSettledForLessForcesUpgradeForReturnPlaybackWhenUserSkippedAway() = kotlinx.coroutines.runBlocking {
        QualityUpgrade.clear()
        SourceRegistry.setConfigsForTest(
            listOf(
                SourceConfig(
                    id = "addon_test",
                    kind = SourceKind.ADDON,
                    label = "Test Addon",
                    baseUrl = "http://127.0.0.1:1",
                    enabled = true
                )
            )
        )
        val previousCallback = QualityUpgrade.onStreamUpgraded
        try {
            val deferredStream = kotlinx.coroutines.CompletableDeferred<SourceStream?>()
            val callbackFired = kotlinx.coroutines.CompletableDeferred<Unit>()
            // Simulate user having skipped to another track so UI/service ignores onStreamUpgraded
            QualityUpgrade.onStreamUpgraded = { _, _ -> callbackFired.complete(Unit) }

            val target = TrackMatcher.Target(title = "Skipped Atmos Song", artist = "Artist", durationSec = 200)
            val standardOpus = StreamFormat(codec = "opus", isLossless = false, kbps = 160)
            assertTrue(
                QualityUpgrade.settledForLess(
                    mediaId = "track_skipped_away",
                    target = target,
                    inFlight = deferredStream,
                    playing = standardOpus,
                )
            )

            val hiResStream = SourceStream(
                url = "https://example.com/hires.flac",
                format = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96000, kbps = 2800, isLossless = true),
                durationSec = 200,
                sourceConfigId = "addon_test",
            )
            deferredStream.complete(hiResStream)
            kotlinx.coroutines.withTimeout(3_000L) { callbackFired.await() }

            // Even after unshelving, forcedStream must still retain the stream for when user skips back
            assertEquals(hiResStream, QualityUpgrade.forcedStream("track_skipped_away"))
            QualityUpgrade.unshelve("track_skipped_away")
            assertEquals(hiResStream, QualityUpgrade.forcedStream("track_skipped_away"))

            // cancelStaleSearches keeps prev/current/next window IDs while cancelling distant IDs
            QualityUpgrade.cancelStaleSearches(setOf("track_skipped_away", "current_track"))
            assertEquals(hiResStream, QualityUpgrade.forcedStream("track_skipped_away"))
        } finally {
            QualityUpgrade.onStreamUpgraded = previousCallback
            QualityUpgrade.clear()
            SourceRegistry.setConfigsForTest(emptyList())
        }
    }

    @Test
    fun testSettledForLessAttachesToInFlightPrewarmAndPrewarmOutcomeNotifiesActiveTrack() = kotlinx.coroutines.runBlocking {
        QualityUpgrade.clear()
        SourceRegistry.setConfigsForTest(
            listOf(
                SourceConfig(
                    id = "addon_test",
                    kind = SourceKind.ADDON,
                    label = "Test Addon",
                    baseUrl = "http://127.0.0.1:1",
                    enabled = true
                )
            )
        )
        val previousCallback = QualityUpgrade.onStreamUpgraded
        try {
            val prewarmDeferred = kotlinx.coroutines.CompletableDeferred<SourceStream?>()
            val delivered = kotlinx.coroutines.CompletableDeferred<SourceStream>()
            QualityUpgrade.onStreamUpgraded = { id, stream ->
                if (id == "track_prewarm_attach") delivered.complete(stream)
            }
            QualityUpgrade.registerPrewarmJobForTest("track_prewarm_attach", prewarmDeferred)

            val target = TrackMatcher.Target(title = "Prewarmed Song", artist = "Artist", durationSec = 200)
            val standardOpus = StreamFormat(codec = "opus", isLossless = false, kbps = 160)
            // settledForLess with inFlight=null must attach to the active prewarm job instead of spawning duplicate work
            assertTrue(QualityUpgrade.settledForLess("track_prewarm_attach", target, playing = standardOpus))

            val hiRes = SourceStream(
                url = "https://example.com/prewarmed_hires.flac",
                format = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96000, kbps = 2800, isLossless = true),
                durationSec = 200,
                sourceConfigId = "addon_test",
            )
            prewarmDeferred.complete(hiRes)
            assertEquals(hiRes, kotlinx.coroutines.withTimeout(3_000L) { delivered.await() })

            // Also verify handlePrewarmOutcome notifies when no settledForLess job is pending
            val standaloneDelivered = kotlinx.coroutines.CompletableDeferred<SourceStream>()
            QualityUpgrade.onStreamUpgraded = { id, stream ->
                if (id == "track_prewarm_standalone") standaloneDelivered.complete(stream)
            }
            QualityUpgrade.handlePrewarmOutcome("track_prewarm_standalone", hiRes)
            assertEquals(hiRes, kotlinx.coroutines.withTimeout(3_000L) { standaloneDelivered.await() })
            assertEquals(hiRes, QualityUpgrade.forcedStream("track_prewarm_standalone"))

            // Serving directly on track open clears shelved while keeping forcedStream intact (avoids self-hot-swap)
            QualityUpgrade.markServedDirectly("track_prewarm_standalone", hiRes)
            assertEquals(null, QualityUpgrade.shelvedFor("track_prewarm_standalone"))
            assertEquals(hiRes, QualityUpgrade.forcedStream("track_prewarm_standalone"))
        } finally {
            QualityUpgrade.onStreamUpgraded = previousCallback
            QualityUpgrade.clear()
            SourceRegistry.setConfigsForTest(emptyList())
        }
    }

    @Test
    fun testUpgradedUriStripsDirectAndFallbackFlagsForManualReupgrade() {
        assertEquals(
            "youtube://watch?v=dQw4w9WgXcQ&q=hifi",
            QualityUpgrade.upgradedUri("youtube://watch?v=dQw4w9WgXcQ&direct=1")
        )
        assertEquals(
            "youtube://dQw4w9WgXcQ?q=hifi",
            QualityUpgrade.upgradedUri("youtube://dQw4w9WgXcQ?direct=1")
        )
        assertEquals(
            "youtube://watch?v=dQw4w9WgXcQ&q=hifi",
            QualityUpgrade.upgradedUri("youtube://watch?v=dQw4w9WgXcQ&fallback=1")
        )
    }

    @Test
    fun testManualAskByHandOverridesRefusalAndRefuseUpgradesBlocksAutoUpgrade() {
        QualityUpgrade.clear()
        SourceRegistry.setConfigsForTest(
            listOf(
                SourceConfig(
                    id = "addon_test",
                    kind = SourceKind.ADDON,
                    label = "Test Addon",
                    baseUrl = "http://127.0.0.1:1",
                    enabled = true
                )
            )
        )
        val target = TrackMatcher.Target(title = "Manual Song", artist = "Artist", durationSec = 180)
        val opus = StreamFormat(codec = "opus", isLossless = false, kbps = 160)
        try {
            // Manual request sets handAsked and permits re-upgrade even if previously refused
            QualityUpgrade.refuseUpgrades("manual_track_1")
            assertFalse(QualityUpgrade.settledForLess("manual_track_1", target, playing = opus))

            QualityUpgrade.askByHand("manual_track_1")
            assertTrue(QualityUpgrade.isHandAsked("manual_track_1"))
            assertTrue(QualityUpgrade.settledForLess("manual_track_1", target, playing = opus))

            // Switching back to Original Audio refuses auto-upgrades and clears handAsked
            QualityUpgrade.forget("manual_track_1")
            QualityUpgrade.refuseUpgrades("manual_track_1")
            assertFalse(QualityUpgrade.isHandAsked("manual_track_1"))
            assertFalse(QualityUpgrade.settledForLess("manual_track_1", target, playing = opus))
        } finally {
            QualityUpgrade.clear()
            SourceRegistry.setConfigsForTest(emptyList())
        }
    }

    @Test
    fun testUpgradingQualityRacingStateSpansScanThroughSwapApplyWithNoStandardFlicker() = kotlinx.coroutines.runBlocking {
        QualityUpgrade.clear()
        NerdStats.clear()
        SourceResolver.clearCooldownsForTest()
        SourceRegistry.setConfigsForTest(
            listOf(
                SourceConfig(
                    id = "addon_test",
                    kind = SourceKind.ADDON,
                    label = "Test Addon",
                    baseUrl = "http://127.0.0.1:1",
                    enabled = true
                )
            )
        )
        val previousCallback = QualityUpgrade.onStreamUpgraded
        try {
            val deferredStream = kotlinx.coroutines.CompletableDeferred<SourceStream?>()
            val handoffToken = kotlinx.coroutines.CompletableDeferred<Long>()
            QualityUpgrade.onStreamUpgraded = { id, _ ->
                if (id == "race_track") {
                    handoffToken.complete(QualityUpgrade.beginApplying(id))
                }
            }
            val target = TrackMatcher.Target(title = "Race Track", artist = "Artist", durationSec = 200)
            val standardOpus = StreamFormat(codec = "opus", isLossless = false, kbps = 160)

            assertTrue(
                QualityUpgrade.settledForLess(
                    mediaId = "race_track",
                    target = target,
                    inFlight = deferredStream,
                    playing = standardOpus,
                )
            )
            assertTrue("Scanning start must add track to racingLossless", "race_track" in NerdStats.racingLossless.value)

            val flac = SourceStream(
                url = "https://apiv2.monochrome.st/listen/123?q=lossless",
                format = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44100, kbps = 900, isLossless = true),
                durationSec = 200,
                sourceConfigId = "addon_test",
            )
            deferredStream.complete(flac)
            val tok1 = kotlinx.coroutines.withTimeout(3_000L) { handoffToken.await() }
            kotlinx.coroutines.delay(50L)

            // Search finished & handed off: UI MUST still show "Upgrading Quality" until apply completes!
            assertTrue(
                "racingLossless must remain active during standby swap after scan returns",
                "race_track" in NerdStats.racingLossless.value
            )

            // Newer apply token supersedes older token cleanly
            val tok2 = QualityUpgrade.beginApplying("race_track")
            QualityUpgrade.endApplying("race_track", tok1)
            assertTrue(
                "Stale apply token end must NOT clear newer active apply state",
                "race_track" in NerdStats.racingLossless.value
            )

            QualityUpgrade.endApplying("race_track", tok2)
            assertFalse("racingLossless must clear cleanly once apply finishes", "race_track" in NerdStats.racingLossless.value)

            // Negative prewarm outcome & HIGH tier prewarm acceptance + settings reset
            val highAac = SourceStream(
                url = "https://apiv2.monochrome.st/listen/456?q=high",
                format = StreamFormat(codec = "aac", kbps = 320, isLossless = false),
                durationSec = 200,
                sourceConfigId = "monochrome",
            )
            QualityUpgrade.handlePrewarmOutcome("prewarm_high_track", highAac)
            assertEquals(highAac, QualityUpgrade.forcedStream("prewarm_high_track"))
            assertTrue(QualityUpgrade.hasRecentScanVerdict("prewarm_high_track"))
            QualityUpgrade.handlePrewarmOutcome("prewarm_miss_track", null)
            assertTrue(QualityUpgrade.hasRecentScanVerdict("prewarm_miss_track"))

            QualityUpgrade.recordCompletedScan("scan_reset_track")
            assertTrue(QualityUpgrade.hasRecentScanVerdict("scan_reset_track"))
            QualityUpgrade.onUpgradeSettingsChanged()
            assertFalse(QualityUpgrade.hasRecentScanVerdict("scan_reset_track"))

            SourceResolver.reportHostHttpFailure("https://apiv2.monochrome.st/listen/1?q=lossless", 503)
            assertTrue(SourceResolver.isStreamUrlOrHostCooledDown("https://apiv2.monochrome.st/listen/1?q=lossless"))
            SourceResolver.clearHostCooldown("monochrome.st")
            assertFalse(SourceResolver.isStreamUrlOrHostCooledDown("https://apiv2.monochrome.st/listen/1?q=lossless"))

            // Album/playlist browseIds must never trigger background QualityUpgrade searches
            assertTrue(com.varun.obsidian.core.data.repository.AudioStreamRepository.isCollectionBrowseId("MPREb_mDrIEgl7bws"))
            assertTrue(com.varun.obsidian.core.data.repository.AudioStreamRepository.isCollectionBrowseId("VLPL1234567890"))
            assertFalse(com.varun.obsidian.core.data.repository.AudioStreamRepository.isCollectionBrowseId("dQw4w9WgXcQ"))
            QualityUpgrade.prewarmNext("MPREb_mDrIEgl7bws", TrackMatcher.Target(title = "Album", artist = "Artist"))
            assertFalse(QualityUpgrade.isPending("MPREb_mDrIEgl7bws"))
            assertFalse(
                QualityUpgrade.settledForLess(
                    mediaId = "MPREb_mDrIEgl7bws",
                    target = TrackMatcher.Target(title = "Album", artist = "Artist"),
                    playing = null,
                )
            )
        } finally {
            QualityUpgrade.onStreamUpgraded = previousCallback
            QualityUpgrade.clear()
            NerdStats.clear()
            SourceResolver.clearCooldownsForTest()
            SourceRegistry.setConfigsForTest(emptyList())
        }
    }
}
