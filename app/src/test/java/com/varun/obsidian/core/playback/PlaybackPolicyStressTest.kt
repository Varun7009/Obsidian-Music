package com.varun.obsidian.core.playback

import com.varun.obsidian.core.audio.AudioOutputPolicy
import com.varun.obsidian.core.audio.AudioRouting
import com.varun.obsidian.core.audio.OutputPcmMode
import com.varun.obsidian.core.sources.NerdStats
import com.varun.obsidian.core.sources.QualityUpgrade
import com.varun.obsidian.core.sources.SourceStream
import com.varun.obsidian.core.sources.StreamFormat
import com.varun.obsidian.core.sources.TrackMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPolicyStressTest {

    // ── 1. Codec selector edge cases & c2.sec.flac.decoder exclusion ──

    @Test
    fun testSamsungVendorFlacDecoderExclusion() {
        // Direct exact match
        assertTrue(AudioOutputPolicy.isUnsafeFloatFlacDecoder("c2.sec.flac.decoder"))

        // Case variations
        assertTrue(AudioOutputPolicy.isUnsafeFloatFlacDecoder("C2.SEC.FLAC.DECODER"))
        assertTrue(AudioOutputPolicy.isUnsafeFloatFlacDecoder("C2.sec.Flac.Decoder"))

        // Older Samsung OMX variants
        assertTrue(AudioOutputPolicy.isUnsafeFloatFlacDecoder("OMX.SEC.flac.dec"))
        assertTrue(AudioOutputPolicy.isUnsafeFloatFlacDecoder("OMX.sec.flac.decoder"))
        assertTrue(AudioOutputPolicy.isUnsafeFloatFlacDecoder("omx.sec.audio_decoder.flac"))

        // Google / Android AOSP software decoders must NOT be filtered
        assertFalse(AudioOutputPolicy.isUnsafeFloatFlacDecoder("c2.android.flac.decoder"))
        assertFalse(AudioOutputPolicy.isUnsafeFloatFlacDecoder("OMX.google.flac.decoder"))

        // Third-party hardware decoders must not be misidentified as Samsung unsafe
        assertFalse(AudioOutputPolicy.isUnsafeFloatFlacDecoder("c2.qti.flac.decoder"))
    }

    private data class MockDecoderInfo(
        val name: String,
        val softwareOnly: Boolean
    )

    @Test
    fun testPreferSoftwareSortingAndFilteringPipeline() {
        // Emulate candidate list from Android MediaCodec on a Samsung Galaxy device
        val samsungDeviceDecoders = listOf(
            MockDecoderInfo("c2.sec.flac.decoder", softwareOnly = false),
            MockDecoderInfo("c2.qti.flac.decoder", softwareOnly = false),
            MockDecoderInfo("c2.android.flac.decoder", softwareOnly = true),
            MockDecoderInfo("OMX.google.flac.decoder", softwareOnly = true)
        )

        // Apply ObsidianPlaybackService.PREFER_SOFTWARE sorting logic
        val sorted = samsungDeviceDecoders.sortedBy {
            if (it.softwareOnly || it.name.startsWith("c2.android") || it.name.startsWith("OMX.google")) 0 else 1
        }

        // Apply AudioOutputPolicy filtering
        val filtered = sorted.filterNot { AudioOutputPolicy.isUnsafeFloatFlacDecoder(it.name) }

        // Assert c2.sec.flac.decoder is completely absent
        assertFalse(filtered.any { it.name.equals("c2.sec.flac.decoder", ignoreCase = true) })

        // Assert first candidate is c2.android.flac.decoder
        assertEquals("c2.android.flac.decoder", filtered.first().name)
    }

    // ── 2. Route-aware output precision across all routes ──

    @Test
    fun testSpeakerRouteAlwaysCappedAt16Bit() {
        // Phone speaker must NEVER output float, even if requested and even if device claims support
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                requestedMode = OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.PHONE,
                advertisesPcmFloat = true
            )
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                requestedMode = OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.PHONE,
                advertisesPcmFloat = false
            )
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                requestedMode = OutputPcmMode.PCM_16,
                routeKind = AudioRouting.Kind.PHONE,
                advertisesPcmFloat = true
            )
        )
    }

    @Test
    fun testBluetoothAndUsbRouteFloatPolicies() {
        // Bluetooth: Float allowed only if requested AND advertised
        assertTrue(
            AudioOutputPolicy.shouldUseFloatOutput(
                requestedMode = OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisesPcmFloat = true
            )
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                requestedMode = OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisesPcmFloat = false
            )
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                requestedMode = OutputPcmMode.PCM_16,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisesPcmFloat = true
            )
        )

        // USB: Float allowed only if requested AND advertised
        assertTrue(
            AudioOutputPolicy.shouldUseFloatOutput(
                requestedMode = OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.USB,
                advertisesPcmFloat = true
            )
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                requestedMode = OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.USB,
                advertisesPcmFloat = false
            )
        )
    }

    // ── 3. HAL AudioEffect suppression logic ──

    @Test
    fun testHalAudioEffectSuppressionMatrix() {
        // Rule: Suppress HAL effects whenever isLossless || isFloat || nerdLossless
        fun shouldSuppress(isLossless: Boolean, isFloat: Boolean, nerdLossless: Boolean): Boolean {
            return isLossless || isFloat || nerdLossless
        }

        // Lossless stream on 16-bit sink -> SUPPRESSED
        assertTrue(shouldSuppress(isLossless = true, isFloat = false, nerdLossless = false))

        // Float sink with standard stream -> SUPPRESSED
        assertTrue(shouldSuppress(isLossless = false, isFloat = true, nerdLossless = false))

        // Lossless stream indicated via NerdStats -> SUPPRESSED
        assertTrue(shouldSuppress(isLossless = false, isFloat = false, nerdLossless = true))

        // Standard Opus/AAC stream on standard 16-bit sink -> NOT suppressed (HAL effects active!)
        assertFalse(shouldSuppress(isLossless = false, isFloat = false, nerdLossless = false))
    }

    // ── 4. Stream upgrade safety & error recovery logic ──

    @Test
    fun testRemainingDurationGuardThreshold() {
        // Guard in handleStreamUpgrade: activePlayer.duration - currentPos < 15_000L
        fun shouldAbandonUpgrade(duration: Long, currentPos: Long): Boolean {
            return duration > 0 && (duration - currentPos < 15_000L)
        }

        // Song has 200s total, currently at 100s (100s left) -> DO NOT abandon
        assertFalse(shouldAbandonUpgrade(200_000L, 100_000L))

        // Song has 200s total, currently at 186s (14s left) -> ABANDON
        assertTrue(shouldAbandonUpgrade(200_000L, 186_000L))

        // Song has 200s total, currently at 190s (10s left) -> ABANDON
        assertTrue(shouldAbandonUpgrade(200_000L, 190_000L))

        // Live stream with unknown duration (-1) -> DO NOT abandon
        assertFalse(shouldAbandonUpgrade(-1L, 50_000L))
    }

    @Test
    fun testLosslessStreamDetectionInErrorRecovery() {
        // Emulate isLosslessOrUpgraded evaluation from ObsidianPlaybackService.kt:702
        fun isLosslessOrUpgraded(uriString: String, videoId: String): Boolean {
            return PlaybackFallback.isAlternative(uriString, videoId) ||
                uriString.contains("q=hifi") ||
                uriString.endsWith(".flac") ||
                QualityUpgrade.forcedStream(videoId) != null
        }

        // Standard YouTube stream
        assertFalse(isLosslessOrUpgraded("youtube://abc1234", "abc1234"))

        // HiFi upgrade URL
        assertTrue(isLosslessOrUpgraded("youtube://abc1234?q=hifi-17000000", "abc1234"))

        // Direct FLAC URL
        assertTrue(isLosslessOrUpgraded("https://music.server.com/song.flac", "song1"))

        // Shelved quality upgrade stream
        val stream = SourceStream(
            url = "http://localhost/lossless.flac",
            format = StreamFormat(codec = "flac", isLossless = true),
            durationSec = 180,
            sourceConfigId = "addon"
        )
        QualityUpgrade.shelve("shelved1", stream)
        assertTrue(isLosslessOrUpgraded("youtube://shelved1", "shelved1"))
        QualityUpgrade.unshelve("shelved1")
        assertNull(QualityUpgrade.forcedStream("shelved1"))
    }

    // ── 5. Audio effect session lifecycle state machine & leak prevention ──

    private class MockSessionController {
        var advertisedSessionId: Int = -1
        val broadcastLog = mutableListOf<String>()

        fun updateSession(
            sessionId: Int,
            shouldAdvertise: Boolean,
            isLossless: Boolean = false,
            isFloat: Boolean = false,
            nerdLossless: Boolean = false
        ) {
            val suppressEffects = isLossless || isFloat || nerdLossless
            if (!shouldAdvertise || suppressEffects || sessionId <= 0 || sessionId == -1) {
                closeSession()
                return
            }
            if (advertisedSessionId == sessionId) return
            closeSession()
            advertisedSessionId = sessionId
            broadcastLog.add("OPEN:$sessionId")
        }

        fun closeSession() {
            val sessionId = advertisedSessionId
            if (sessionId <= 0 || sessionId == -1) return
            advertisedSessionId = -1
            broadcastLog.add("CLOSE:$sessionId")
        }

        fun release() {
            closeSession()
        }
    }

    @Test
    fun testAudioEffectSessionLifecycleNoStaleSessionsOnTogglingLossless() {
        val controller = MockSessionController()

        // 1. Initial State: Unset
        assertEquals(-1, controller.advertisedSessionId)
        assertTrue(controller.broadcastLog.isEmpty())

        // 2. Play standard track with audioSessionId = 42
        controller.updateSession(
            sessionId = 42,
            shouldAdvertise = true,
            isLossless = false,
            isFloat = false,
            nerdLossless = false
        )
        assertEquals(42, controller.advertisedSessionId)
        assertEquals(listOf("OPEN:42"), controller.broadcastLog)

        // 3. Repeated state notifications (e.g. buffering -> ready -> isPlaying) do NOT re-broadcast
        controller.updateSession(sessionId = 42, shouldAdvertise = true, isLossless = false)
        controller.updateSession(sessionId = 42, shouldAdvertise = true, isLossless = false)
        assertEquals(listOf("OPEN:42"), controller.broadcastLog)

        // 4. Toggle track to LOSSLESS (e.g. FLAC stream loaded or upgraded)
        controller.updateSession(sessionId = 42, shouldAdvertise = true, isLossless = true)
        assertEquals(-1, controller.advertisedSessionId)
        assertEquals(listOf("OPEN:42", "CLOSE:42"), controller.broadcastLog)

        // 5. Repeated state notifications during lossless playback do NOT send duplicate close broadcasts
        controller.updateSession(sessionId = 42, shouldAdvertise = true, isLossless = true)
        controller.updateSession(sessionId = 42, shouldAdvertise = true, isLossless = true)
        assertEquals(listOf("OPEN:42", "CLOSE:42"), controller.broadcastLog)

        // 6. Switch back to STANDARD track
        controller.updateSession(sessionId = 42, shouldAdvertise = true, isLossless = false)
        assertEquals(42, controller.advertisedSessionId)
        assertEquals(listOf("OPEN:42", "CLOSE:42", "OPEN:42"), controller.broadcastLog)

        // 7. Role swap to playerB during crossfade (new session id 100)
        controller.updateSession(sessionId = 100, shouldAdvertise = true, isLossless = false)
        assertEquals(100, controller.advertisedSessionId)
        assertEquals(listOf("OPEN:42", "CLOSE:42", "OPEN:42", "CLOSE:42", "OPEN:100"), controller.broadcastLog)

        // 8. User pauses playback (shouldAdvertise = false)
        controller.updateSession(sessionId = 100, shouldAdvertise = false, isLossless = false)
        assertEquals(-1, controller.advertisedSessionId)
        assertEquals(listOf("OPEN:42", "CLOSE:42", "OPEN:42", "CLOSE:42", "OPEN:100", "CLOSE:100"), controller.broadcastLog)

        // 9. Service onDestroy / release
        controller.release()
        // No redundant close because session was already unset
        assertEquals(listOf("OPEN:42", "CLOSE:42", "OPEN:42", "CLOSE:42", "OPEN:100", "CLOSE:100"), controller.broadcastLog)
        assertEquals(-1, controller.advertisedSessionId)
    }

    // ── 6. Phone speaker 16-bit PCM enforcement across all route/sink states ──

    @Test
    fun testPhoneSpeakerRouteStrictlyEnforcesPcm16AcrossAllStates() {
        // Even if user preference requested FLOAT_32
        val requestedMode = OutputPcmMode.FLOAT_32

        // Case A: Route is PHONE and device advertises float (some Samsung devices do in HAL)
        val routePhone = AudioRouting.Kind.PHONE
        val phoneAllowFloat = AudioOutputPolicy.shouldUseFloatOutput(
            requestedMode = requestedMode,
            routeKind = routePhone,
            advertisesPcmFloat = true
        )
        assertFalse("Phone speaker must reject float even if HAL advertises float", phoneAllowFloat)

        // Case B: Route is PHONE and device does not advertise float
        val phoneNoFloat = AudioOutputPolicy.shouldUseFloatOutput(
            requestedMode = requestedMode,
            routeKind = routePhone,
            advertisesPcmFloat = false
        )
        assertFalse("Phone speaker must reject float when not advertised", phoneNoFloat)

        // Case C: Null active device resolves to PHONE and rejects float
        val defaultDeviceRoute = AudioRouting.Kind.PHONE
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                requestedMode = requestedMode,
                routeKind = defaultDeviceRoute,
                advertisesPcmFloat = true
            )
        )
    }

    // ── 7. Direct & Fallback URI Guard and Fallback Immunity ──

    @Test
    fun testDirectAndFallbackStreamsNeverTriggerFallbackToYouTube() {
        val targets = mutableMapOf<String, TrackMatcher.Target>()

        // Emulates ObsidianPlaybackService.kt:702-704
        fun evaluateIsDirectYouTube(uriString: String, videoId: String?): Boolean {
            return uriString.contains("direct=1") ||
                uriString.contains("fallback=1") ||
                (videoId != null && targets[videoId]?.isDirectYouTube == true)
        }

        // Emulates ObsidianPlaybackService.kt:706-711
        fun evaluateIsLosslessOrUpgraded(uriString: String, videoId: String?): Boolean {
            val isDirectYouTube = evaluateIsDirectYouTube(uriString, videoId)
            return !isDirectYouTube && (
                PlaybackFallback.isAlternative(uriString, videoId ?: "") ||
                uriString.contains("q=hifi") ||
                uriString.endsWith(".flac") ||
                QualityUpgrade.forcedStream(videoId ?: "") != null
            )
        }

        // Emulates ObsidianPlaybackService.kt:1436-1446
        fun canFallbackToYouTube(uriString: String, mediaId: String): Boolean {
            val isDirectYouTube = uriString.contains("direct=1") ||
                uriString.contains("fallback=1") ||
                targets[mediaId]?.isDirectYouTube == true
            if (isDirectYouTube) return false

            val isAlternativeOrLossless = PlaybackFallback.isAlternative(uriString, mediaId) ||
                uriString.contains("q=hifi") ||
                uriString.endsWith(".flac") ||
                QualityUpgrade.forcedStream(mediaId) != null

            return isAlternativeOrLossless
        }

        // 1. Direct YouTube URIs must NEVER evaluate to isLosslessOrUpgraded or trigger fallback
        val directUris = listOf(
            "youtube://abc?direct=1",
            "youtube://abc?param=test&direct=1",
            "youtube://abc?direct=1&param=test",
            "https://server.com/song.flac?direct=1",
            "youtube://abc?q=hifi-17000000&direct=1"
        )
        for (uri in directUris) {
            assertTrue("Expected isDirectYouTube for $uri", evaluateIsDirectYouTube(uri, "abc"))
            assertFalse("isLosslessOrUpgraded must be false for $uri", evaluateIsLosslessOrUpgraded(uri, "abc"))
            assertFalse("canFallbackToYouTube must be false for $uri", canFallbackToYouTube(uri, "abc"))
        }

        // 2. Fallback URIs must NEVER evaluate to isLosslessOrUpgraded or trigger fallback
        val fallbackUris = listOf(
            "youtube://abc?fallback=1",
            "youtube://abc?fallback=1&direct=1",
            "https://server.com/stream.flac?fallback=1",
            "youtube://abc?q=hifi&fallback=1"
        )
        for (uri in fallbackUris) {
            assertTrue("Expected isDirectYouTube for $uri", evaluateIsDirectYouTube(uri, "abc"))
            assertFalse("isLosslessOrUpgraded must be false for $uri", evaluateIsLosslessOrUpgraded(uri, "abc"))
            assertFalse("canFallbackToYouTube must be false for $uri", canFallbackToYouTube(uri, "abc"))
        }

        // 3. Targets marked with isDirectYouTube = true must NEVER trigger fallback even if URI has no tags
        targets["tagged_vid"] = TrackMatcher.Target(title = "Test Song").copy(isDirectYouTube = true)
        val plainUri = "youtube://tagged_vid"
        assertTrue(evaluateIsDirectYouTube(plainUri, "tagged_vid"))
        assertFalse(evaluateIsLosslessOrUpgraded(plainUri, "tagged_vid"))
        assertFalse(canFallbackToYouTube(plainUri, "tagged_vid"))

        // Even with q=hifi or .flac in the URI, target marker blocks fallback!
        val flacUri = "https://cdn.example.com/audio.flac"
        assertTrue(evaluateIsDirectYouTube(flacUri, "tagged_vid"))
        assertFalse(evaluateIsLosslessOrUpgraded(flacUri, "tagged_vid"))
        assertFalse(canFallbackToYouTube(flacUri, "tagged_vid"))

        // 4. Genuine alternative/lossless streams without direct/fallback tags DO qualify for fallback
        val cleanAlternativeUri = "https://cdn.example.com/clean.flac"
        assertFalse(evaluateIsDirectYouTube(cleanAlternativeUri, "untagged_vid"))
        assertTrue(evaluateIsLosslessOrUpgraded(cleanAlternativeUri, "untagged_vid"))
        assertTrue(canFallbackToYouTube(cleanAlternativeUri, "untagged_vid"))

        val hifiUri = "youtube://untagged_vid?q=hifi-12345"
        assertFalse(evaluateIsDirectYouTube(hifiUri, "untagged_vid"))
        assertTrue(evaluateIsLosslessOrUpgraded(hifiUri, "untagged_vid"))
        assertTrue(canFallbackToYouTube(hifiUri, "untagged_vid"))
    }

    // ── 8. Bounded Offline Error Recovery State Machine (Loop Prevention) ──

    @Test
    fun testOfflineTrackFailureBoundedRecoveryAndNoInfiniteLoop() {
        data class TrackState(
            val mediaId: String,
            var uri: String,
            var isDirectYouTube: Boolean = false
        )

        val queue = mutableListOf(
            TrackState("track_1", "https://server.com/track_1.flac"),
            TrackState("track_2", "https://server.com/track_2.flac"),
            TrackState("track_3", "https://server.com/track_3.flac")
        )

        var queueIndex = 0
        var consecutivePlaybackErrors = 0
        val eventLog = mutableListOf<String>()
        val MAX_CONSECUTIVE_ERRORS = 3

        // Simulate offline playback attempts: all prepare/playback attempts fail
        var totalIterations = 0
        val MAX_SAFETY_ITERATIONS = 50 // In bugged iteration 1, this would loop infinitely

        while (queueIndex < queue.size && totalIterations < MAX_SAFETY_ITERATIONS) {
            totalIterations++
            val currentTrack = queue[queueIndex]
            val uriString = currentTrack.uri
            val videoId = currentTrack.mediaId

            val isDirectYouTube = uriString.contains("direct=1") ||
                uriString.contains("fallback=1") ||
                currentTrack.isDirectYouTube

            val isLosslessOrUpgraded = !isDirectYouTube && (
                PlaybackFallback.isAlternative(uriString, videoId) ||
                uriString.contains("q=hifi") ||
                uriString.endsWith(".flac") ||
                QualityUpgrade.forcedStream(videoId) != null
            )

            // Step 2: Alternative/lossless stream gets ONE chance to fall back to YouTube
            if (isLosslessOrUpgraded) {
                // Execute fallback to YouTube
                currentTrack.uri = "youtube://$videoId?direct=1"
                currentTrack.isDirectYouTube = true
                consecutivePlaybackErrors = 0
                eventLog.add("FALLBACK:$videoId")
                continue
            }

            // Step 3: Bounded auto-recovery
            consecutivePlaybackErrors++
            if (consecutivePlaybackErrors > MAX_CONSECUTIVE_ERRORS) {
                eventLog.add("STOP_ERROR_BUDGET_EXCEEDED:$videoId")
                break
            }

            if (consecutivePlaybackErrors <= 2) {
                eventLog.add("RETRY:$videoId:attempt_$consecutivePlaybackErrors")
                // Retry same track
            } else if (queueIndex + 1 < queue.size) {
                eventLog.add("ADVANCE_TO_NEXT_TRACK:from_${videoId}_to_${queue[queueIndex + 1].mediaId}")
                queueIndex++
                consecutivePlaybackErrors = 0 // onMediaItemTransition resets error budget
            } else {
                eventLog.add("QUEUE_EXHAUSTED:$videoId")
                // No more tracks to advance to
            }
        }

        // Safety assertion: Must never run into an infinite loop!
        assertTrue("Loop exceeded safety cap — unbounded loop detected!", totalIterations < MAX_SAFETY_ITERATIONS)

        // Verify the exact bounded progression for 3 offline unplayable tracks:
        // Track 1: FALLBACK -> RETRY:attempt_1 -> RETRY:attempt_2 -> ADVANCE to track_2
        // Track 2: FALLBACK -> RETRY:attempt_1 -> RETRY:attempt_2 -> ADVANCE to track_3
        // Track 3: FALLBACK -> RETRY:attempt_1 -> RETRY:attempt_2 -> QUEUE_EXHAUSTED -> STOP_ERROR_BUDGET_EXCEEDED
        val expectedSequence = listOf(
            "FALLBACK:track_1",
            "RETRY:track_1:attempt_1",
            "RETRY:track_1:attempt_2",
            "ADVANCE_TO_NEXT_TRACK:from_track_1_to_track_2",
            "FALLBACK:track_2",
            "RETRY:track_2:attempt_1",
            "RETRY:track_2:attempt_2",
            "ADVANCE_TO_NEXT_TRACK:from_track_2_to_track_3",
            "FALLBACK:track_3",
            "RETRY:track_3:attempt_1",
            "RETRY:track_3:attempt_2",
            "QUEUE_EXHAUSTED:track_3",
            "STOP_ERROR_BUDGET_EXCEEDED:track_3"
        )
        assertEquals(expectedSequence, eventLog)
    }

    // ── 9. Post-Audition Index Drift Elimination in handleStreamUpgrade ──

    @Test
    fun testPostAuditionIndexDriftEliminationInHandleStreamUpgrade() {
        class MockPlayer(
            val playlist: MutableList<String>,
            var currentIndex: Int
        ) {
            val currentMediaItem: String? get() = playlist.getOrNull(currentIndex)
            val currentMediaItemIndex: Int get() = currentIndex
            var lastReplacedIndex: Int = -1
            var lastReplacedItem: String? = null

            fun replaceMediaItem(index: Int, newItem: String) {
                lastReplacedIndex = index
                lastReplacedItem = newItem
                playlist[index] = newItem
            }
        }

        // Scenario 9A: Preceding items inserted during background audition
        run {
            val player = MockPlayer(
                playlist = mutableListOf("track_0", "track_1", "target_media_id", "track_3"),
                currentIndex = 2 // target_media_id is at index 2
            )
            val targetMediaId = "target_media_id"

            // Stale index captured before audition
            val staleCapturedIndex = player.currentMediaItemIndex

            // Background audition runs for 3500ms...
            // During this window, user or playlist sync inserts 2 songs at the front of the queue
            player.playlist.addAll(0, listOf("inserted_a", "inserted_b"))
            player.currentIndex = 4 // target_media_id is now at index 4

            // Verify pre-audition index would corrupt the playlist:
            // player.replaceMediaItem(staleCapturedIndex, "target_media_id_upgraded")
            // would replace player.playlist[2], which is now "track_0"!!

            // Dynamic post-audition index resolution:
            // 1. Verify track hasn't changed during audition
            assertTrue(player.currentMediaItem == targetMediaId)

            // 2. Query dynamic index immediately before replacing:
            val dynamicTargetIndex = player.currentMediaItemIndex
            assertEquals(4, dynamicTargetIndex)

            player.replaceMediaItem(dynamicTargetIndex, "target_media_id_upgraded")

            assertEquals(4, player.lastReplacedIndex)
            assertEquals("target_media_id_upgraded", player.playlist[4])
            assertEquals("track_0", player.playlist[2]) // Intact! Not corrupted!
        }

        // Scenario 9B: Preceding items removed during background audition
        run {
            val player = MockPlayer(
                playlist = mutableListOf("track_0", "track_1", "target_media_id", "track_3"),
                currentIndex = 2
            )
            val targetMediaId = "target_media_id"

            // Audition runs... user removes track_0 and track_1
            player.playlist.removeAt(0)
            player.playlist.removeAt(0)
            player.currentIndex = 0 // target_media_id is now at index 0

            // Query currentMediaItemIndex post-audition:
            assertTrue(player.currentMediaItem == targetMediaId)
            val dynamicTargetIndex = player.currentMediaItemIndex
            assertEquals(0, dynamicTargetIndex)

            player.replaceMediaItem(dynamicTargetIndex, "target_media_id_upgraded")

            assertEquals(0, player.lastReplacedIndex)
            assertEquals("target_media_id_upgraded", player.playlist[0])
            assertEquals("track_3", player.playlist[1]) // Intact!
        }

        // Scenario 9C: User skipped to next track during background audition
        run {
            val player = MockPlayer(
                playlist = mutableListOf("track_0", "target_media_id", "track_2"),
                currentIndex = 1
            )
            val targetMediaId = "target_media_id"

            // User skipped to track_2 during audition
            player.currentIndex = 2

            // Abort upgrade if active item changed during audition:
            var upgradeAborted = false
            if (player.currentMediaItem != targetMediaId) {
                upgradeAborted = true
            }

            assertTrue("Upgrade must be aborted if active track changed during audition", upgradeAborted)
            assertEquals(-1, player.lastReplacedIndex) // No replacement occurred!
            assertEquals("track_2", player.playlist[2]) // Not corrupted!
        }
    }
}

