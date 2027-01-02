package com.varun.obsidian.core.playback

import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.sources.YouTubeInnertubeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException

class YouTubeRestrictionAndBotCooldownTest {

    private class SignInConfirmNotBotException(message: String) : Exception(message)

    @Test
    fun isValidYouTubeVideoId_rejectsPlaylistAndBrowseTokensSuchAsVLLM() {
        assertTrue(AudioStreamRepository.isValidYouTubeVideoId("XVveECQmiAk"))
        assertTrue(AudioStreamRepository.isValidYouTubeVideoId("YZRzi-xr_1M"))
        assertTrue(AudioStreamRepository.isValidYouTubeVideoId("tmQWt6q2LBw"))

        assertFalse(AudioStreamRepository.isValidYouTubeVideoId("VLLM"))
        assertFalse(AudioStreamRepository.isValidYouTubeVideoId("FEmusic_home"))
        assertFalse(AudioStreamRepository.isValidYouTubeVideoId("PLccfy5R_q-2NFqDJJex7boPp54MnX_7Q4"))
        assertFalse(AudioStreamRepository.isValidYouTubeVideoId("content://media/external/audio/media/1"))
        assertFalse(AudioStreamRepository.isValidYouTubeVideoId(""))
        assertFalse(AudioStreamRepository.isValidYouTubeVideoId(null))
    }

    @Test
    fun innertubeResolver_rejectsVllmWithoutNetworkCall_andPreservesBlockedMetadata() {
        assertNull(YouTubeInnertubeResolver.resolve("VLLM"))

        val json = """
            {
              "playabilityStatus": {
                "status": "LOGIN_REQUIRED",
                "reason": "Sign in to confirm you're not a bot"
              },
              "videoDetails": {
                "title": "Blocked Track",
                "author": "Some Artist",
                "lengthSeconds": "215"
              }
            }
        """.trimIndent()
        assertNull(YouTubeInnertubeResolver.parsePlayerResponse(json))
        val parsed = YouTubeInnertubeResolver.parseBlockedMetadata(json)
        assertNotNull(parsed)
        assertEquals("Blocked Track", parsed!!.title)
        assertEquals("Some Artist", parsed.artist)
        assertEquals(215, parsed.durationSec)
        assertTrue(parsed.candidates.isEmpty())
        assertEquals("LOGIN_REQUIRED", parsed.blockedStatus)
        assertEquals(
            AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION,
            AudioStreamRepository.classifyPlayability(parsed.blockedStatus, parsed.blockedReason),
        )
    }

    @Test
    fun classifyYouTubeError_mapsBotPremiumAgeAndPrivateRestrictions() {
        assertEquals(
            AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION,
            AudioStreamRepository.classifyYouTubeError(
                SignInConfirmNotBotException("YouTube probably temporarily blocked anonymous watch access")
            ),
        )
        assertEquals(
            AudioStreamRepository.StreamFailureReason.MUSIC_PREMIUM,
            AudioStreamRepository.classifyYouTubeError(
                YoutubeMusicPremiumContentException(RuntimeException("This video is a YouTube Music Premium video"))
            ),
        )
        assertEquals(
            AudioStreamRepository.StreamFailureReason.AGE_RESTRICTED,
            AudioStreamRepository.classifyYouTubeError(
                AgeRestrictedContentException("This age-restricted video cannot be watched anonymously")
            ),
        )
        assertEquals(
            AudioStreamRepository.StreamFailureReason.PRIVATE,
            AudioStreamRepository.classifyYouTubeError(
                PrivateContentException("This video is private")
            ),
        )
        assertEquals(
            AudioStreamRepository.StreamFailureReason.PRIVATE,
            AudioStreamRepository.classifyYouTubeError(
                ContentNotAvailableException("Got error UNPLAYABLE: \"This video is not available\"")
            ),
        )
    }

    @Test
    fun genericPlayerFailureIsNotPrivateAndRegionOrLoginDenialsStayExplicit() {
        assertNull(AudioStreamRepository.classifyPlayability("ERROR", "Temporary server message"))
        assertNull(AudioStreamRepository.classifyPlayability("ERROR", "Temporarily unavailable"))
        assertEquals(AudioStreamRepository.StreamFailureReason.PRIVATE,
            AudioStreamRepository.classifyPlayability("UNPLAYABLE", "This video is not available"))
        assertEquals(AudioStreamRepository.StreamFailureReason.REGIONAL,
            AudioStreamRepository.classifyPlayability("UNPLAYABLE", "Not available in your country"))
        assertEquals(AudioStreamRepository.StreamFailureReason.LOGIN_REQUIRED,
            AudioStreamRepository.classifyPlayability("LOGIN_REQUIRED", "Please sign in"))
        assertTrue(AudioStreamRepository.StreamFailureReason.EXTRACT_COOLDOWN.isCooldownOnly)
        assertTrue(AudioStreamRepository.StreamFailureReason.EXTRACT_COOLDOWN.allowsAlternative)
        assertTrue(AudioStreamRepository.StreamFailureReason.REGIONAL.allowsAlternative)
        assertTrue(AudioStreamRepository.StreamFailureReason.RATE_LIMITED.allowsAlternative)
        assertTrue(AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION.allowsAlternative)
        assertTrue(AudioStreamRepository.StreamFailureReason.AGE_RESTRICTED.allowsAlternative)
        assertTrue(AudioStreamRepository.StreamFailureReason.MUSIC_PREMIUM.allowsAlternative)
    }

    @Test
    fun streamRetryState_markExhaustedHaltsImmediatelyOnPermanentRestriction() {
        val state = StreamRetryState(maxRetries = 3)
        state.markExhausted("tmQWt6q2LBw")
        assertTrue(state.isExhausted("tmQWt6q2LBw"))

        val followUp = state.onError("tmQWt6q2LBw", forceFreshOnError = false)
        assertFalse(followUp.shouldRetry)
        assertFalse(followUp.justExhausted)

        // Manual retry clears exhausted flag and signals caller to clear per-track failures
        assertTrue(state.onUserPlayRequested("tmQWt6q2LBw"))
        assertFalse(state.isExhausted("tmQWt6q2LBw"))
    }

    @Test
    fun streamRetryState_preservesExhaustedLocalSafUriAcrossTrackSwitches() {
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/Way%20Too%20Many.mp3"
        val state = StreamRetryState(maxRetries = 3)
        repeat(4) { state.onError(safUri, forceFreshOnError = true) }
        assertTrue(state.isExhausted(safUri))

        // Switching to another track and returning must NOT reset exhaustion for broken local file
        state.onTrackChanged("otherTrackId")
        state.onTrackChanged(safUri)
        val reattempt = state.onError(safUri, forceFreshOnError = true)
        assertFalse("Already exhausted local SAF URI must not loop 3 more retries", reattempt.shouldRetry)
        assertFalse(AudioStreamRepository.StreamFailureReason.LOCAL_UNAVAILABLE.allowsAlternative)

        // Only explicit user retry unlocks it
        assertTrue(state.onUserPlayRequested(safUri))
        assertFalse(state.isExhausted(safUri))
    }

    @Test
    fun innertubeVisitorData_coalescesConcurrentCallersOutsideLock() {
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger(0)

        val resolver = YouTubeInnertubeResolver.fetchOrReuseVisitorDataWith { _ ->
            calls.incrementAndGet()
            started.countDown()
            release.await(2, java.util.concurrent.TimeUnit.SECONDS)
            "visitor-token-zz"
        }

        val executor = java.util.concurrent.Executors.newFixedThreadPool(3)
        try {
            val f1 = executor.submit<String?> { resolver("ZZ") }
            assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS))
            val f2 = executor.submit<String?> { resolver("ZZ") }
            val f3 = executor.submit<String?> { resolver("ZZ") }
            Thread.sleep(60)
            release.countDown()

            assertEquals("visitor-token-zz", f1.get(3, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("visitor-token-zz", f2.get(3, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("visitor-token-zz", f3.get(3, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(1, calls.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun htmlOrIncompleteResponsesDoNotProveContentIsPrivate() {
        val shortsError = org.schabi.newpipe.extractor.exceptions.ParsingException(
            "Got HTML document, expected JSON response (latest url was: \"https://youtubei.googleapis.com/youtubei/v1/reel/reel_item_watch?id=AMCwYdTJ_PE\")"
        )
        assertNull(AudioStreamRepository.classifyYouTubeError(shortsError))
        assertNull(AudioStreamRepository.classifyYouTubeError(ContentNotAvailableException("Unexpected end of input")))
        assertNull(AudioStreamRepository.classifyPlayability("UNPLAYABLE", null))
        assertNull(AudioStreamRepository.classifyPlayability("ERROR", "Robotics playlist"))
        assertEquals(AudioStreamRepository.StreamFailureReason.REGIONAL,
            AudioStreamRepository.classifyPlayability("UNPLAYABLE", "This video is not available in your country"))
        assertTrue(isConfirmedUnavailableReason(AudioStreamRepository.StreamFailureReason.PRIVATE))
        assertTrue(isConfirmedUnavailableReason(AudioStreamRepository.StreamFailureReason.AGE_RESTRICTED))
        assertTrue(isConfirmedUnavailableReason(AudioStreamRepository.StreamFailureReason.MUSIC_PREMIUM))
        assertTrue(isConfirmedUnavailableReason(AudioStreamRepository.StreamFailureReason.LOCAL_UNAVAILABLE))
        assertFalse(isConfirmedUnavailableReason(AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION))
        assertFalse(isConfirmedUnavailableReason(AudioStreamRepository.StreamFailureReason.EXTRACT_COOLDOWN))
        assertFalse(isConfirmedUnavailableReason(null))
    }

    @Test
    fun streamRetryKey_blocksRequeuedMediaIdStormUntilCooldownOrUserPlay() {
        var nowMs = 1_000L
        val state = StreamRetryState(maxRetries = 3, exhaustedCooldownMs = 120_000L, clockMs = { nowMs })
        val key1 = resolveStreamRetryKey("uvXtC13GlxQ", "queue-entry-1")
        val key2 = resolveStreamRetryKey("uvXtC13GlxQ", "queue-entry-2")
        assertEquals(key1, key2)

        repeat(4) { state.onError(key1) }
        assertTrue(state.isExhausted(key2))
        assertFalse(state.onError(key2).shouldRetry)

        nowMs += 120_000L
        assertFalse(state.isExhausted(key2))
        assertTrue(state.onError(key2).shouldRetry)
    }

    @Test
    fun temporaryBotAndRateLimitUseShortCooldownInsteadOfFiveMinuteLockout() {
        assertEquals(
            AudioStreamRepository.BOT_COOLDOWN_MS,
            AudioStreamRepository.failureBlockTtlMs(AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION),
        )
        assertEquals(
            AudioStreamRepository.BOT_COOLDOWN_MS,
            AudioStreamRepository.failureBlockTtlMs(AudioStreamRepository.StreamFailureReason.RATE_LIMITED),
        )
        assertEquals(
            AudioStreamRepository.NETWORK_COOLDOWN_MS,
            AudioStreamRepository.failureBlockTtlMs(AudioStreamRepository.StreamFailureReason.EXTRACT_COOLDOWN),
        )
        assertEquals(
            AudioStreamRepository.PERMANENT_BLOCK_TTL_MS,
            AudioStreamRepository.failureBlockTtlMs(AudioStreamRepository.StreamFailureReason.PRIVATE),
        )
    }
}
