package com.varun.obsidian.core.playback

import androidx.media3.common.Player
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.data.repository.AudioStreamRepository.StreamFailureReason
import com.varun.obsidian.core.network.BasicDownloader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class SlowInternetPlaybackPolicyTest {

    @Test
    fun losslessUpgradeWaitsUntilActuallyPlayingAndNotBuffering() {
        assertFalse(shouldStartLosslessUpgradeNow(isPlaying = false, playbackState = Player.STATE_BUFFERING, isLocal = false, isBackgroundPaused = false))
        assertFalse(shouldStartLosslessUpgradeNow(isPlaying = false, playbackState = Player.STATE_READY, isLocal = false, isBackgroundPaused = false))
        assertFalse(shouldStartLosslessUpgradeNow(isPlaying = true, playbackState = Player.STATE_BUFFERING, isLocal = false, isBackgroundPaused = false))
        assertFalse(shouldStartLosslessUpgradeNow(isPlaying = true, playbackState = Player.STATE_IDLE, isLocal = false, isBackgroundPaused = false))
        assertFalse(shouldStartLosslessUpgradeNow(isPlaying = true, playbackState = Player.STATE_READY, isLocal = true, isBackgroundPaused = false))
        assertFalse(shouldStartLosslessUpgradeNow(isPlaying = true, playbackState = Player.STATE_READY, isLocal = false, isBackgroundPaused = true))
        assertTrue(shouldStartLosslessUpgradeNow(isPlaying = true, playbackState = Player.STATE_READY, isLocal = false, isBackgroundPaused = false))
    }

    @Test
    fun prewarmRequiresSmoothPlaybackBufferAheadAndNoPauseCooldown() {
        // Not playing or still buffering -> never prewarm.
        assertFalse(shouldPrewarmNextTrackNow(isPlaying = false, playbackState = Player.STATE_READY, bufferedPositionMs = 30_000L, currentPositionMs = 0L, durationMs = 180_000L, isBackgroundPaused = false))
        assertFalse(shouldPrewarmNextTrackNow(isPlaying = true, playbackState = Player.STATE_BUFFERING, bufferedPositionMs = 30_000L, currentPositionMs = 0L, durationMs = 180_000L, isBackgroundPaused = false))
        // Playing, but not enough buffered ahead yet -> wait.
        assertFalse(shouldPrewarmNextTrackNow(isPlaying = true, playbackState = Player.STATE_READY, bufferedPositionMs = 8_000L, currentPositionMs = 2_000L, durationMs = 180_000L, isBackgroundPaused = false))
        // Background paused (provider rate limit / network failure cooldown) -> skip.
        assertFalse(shouldPrewarmNextTrackNow(isPlaying = true, playbackState = Player.STATE_READY, bufferedPositionMs = 40_000L, currentPositionMs = 2_000L, durationMs = 180_000L, isBackgroundPaused = true))
        // Playing smoothly with >= 12s buffered ahead -> polite prewarm allowed.
        assertTrue(shouldPrewarmNextTrackNow(isPlaying = true, playbackState = Player.STATE_READY, bufferedPositionMs = 20_000L, currentPositionMs = 5_000L, durationMs = 180_000L, isBackgroundPaused = false))
        // Buffered to near end of track -> allowed even when < 12s remain.
        assertTrue(shouldPrewarmNextTrackNow(isPlaying = true, playbackState = Player.STATE_READY, bufferedPositionMs = 179_000L, currentPositionMs = 175_000L, durationMs = 180_000L, isBackgroundPaused = false))
    }

    @Test
    fun fallbackAndTimeoutContractEnforced() {
        assertEquals(3, AudioStreamRepository.MAX_NEWPIPE_FALLBACK_ATTEMPTS)
        assertEquals(1_000L, AudioStreamRepository.NEWPIPE_RETRY_DELAY_MS)
        assertEquals(120_000L, AudioStreamRepository.USER_RESOLVE_TIMEOUT_MS)
        assertEquals(120_000L, SLOW_INTERNET_STREAM_RESOLVE_TIMEOUT_MS)
        assertEquals(10 * 60_000L, AudioStreamRepository.PERMANENT_BLOCK_TTL_MS)
        assertTrue(AudioStreamRepository.failureBlockTtlMs(StreamFailureReason.NETWORK_TIMEOUT) <= 5_000L)
        assertTrue(AudioStreamRepository.failureBlockTtlMs(StreamFailureReason.OFFLINE) <= 5_000L)
    }

    @Test
    fun failureClassificationDistinguishesOfflineTimeoutRateLimitAndBot() {
        assertEquals(StreamFailureReason.OFFLINE, AudioStreamRepository.classifyYouTubeError(UnknownHostException("Unable to resolve host")))
        assertEquals(StreamFailureReason.NETWORK_TIMEOUT, AudioStreamRepository.classifyYouTubeError(SocketTimeoutException("Read timed out")))
        assertEquals(StreamFailureReason.NETWORK_TIMEOUT, AudioStreamRepository.classifyYouTubeError(ConnectException("Failed to connect")))
        assertEquals(StreamFailureReason.NETWORK_TIMEOUT, AudioStreamRepository.classifyYouTubeError(SocketException("Connection reset")))
        assertEquals(StreamFailureReason.NETWORK_TIMEOUT, AudioStreamRepository.classifyYouTubeError(InterruptedIOException("timeout")))
        assertEquals(StreamFailureReason.NETWORK_TIMEOUT, AudioStreamRepository.classifyYouTubeError(IOException("Stream resolution timed out")))
        assertEquals(StreamFailureReason.RATE_LIMITED, AudioStreamRepository.classifyYouTubeError(BasicDownloader.RateLimitedException(null, "https://www.youtube.com/watch?v=test")))
        assertEquals(StreamFailureReason.BOT_VERIFICATION, AudioStreamRepository.classifyYouTubeError(RuntimeException("Sign in to confirm you're not a bot")))
        assertEquals(StreamFailureReason.REGIONAL, AudioStreamRepository.classifyPlayability("UNPLAYABLE", "The uploader has not made this video available in your country"))
        assertEquals(StreamFailureReason.AGE_RESTRICTED, AudioStreamRepository.classifyPlayability("LOGIN_REQUIRED", "This video is age-restricted"))

        assertTrue(AudioStreamRepository.isNetworkFailure(StreamFailureReason.OFFLINE))
        assertTrue(AudioStreamRepository.isNetworkFailure(StreamFailureReason.NETWORK_TIMEOUT))
        assertFalse(AudioStreamRepository.isNetworkFailure(StreamFailureReason.BOT_VERIFICATION))
        assertFalse(AudioStreamRepository.isNetworkFailure(StreamFailureReason.RATE_LIMITED))
    }

    @Test
    fun timeoutAndOfflineMessagesStayDistinctFromVerification() {
        val timeoutMsg = AudioStreamRepository.formatUserMessageFor(
            reason = StreamFailureReason.NETWORK_TIMEOUT,
            isSignedIn = true,
            needsRelogin = false,
            remainingWaitMs = 0L,
        )
        val offlineMsg = AudioStreamRepository.formatUserMessageFor(
            reason = StreamFailureReason.OFFLINE,
            isSignedIn = true,
            needsRelogin = false,
            remainingWaitMs = 0L,
        )
        assertFalse(timeoutMsg.contains("temporarily paused", ignoreCase = true))
        assertFalse(offlineMsg.contains("temporarily paused", ignoreCase = true))
        assertNotEquals(StreamFailureReason.BOT_VERIFICATION.userMessage, timeoutMsg)
        assertNotEquals(StreamFailureReason.BOT_VERIFICATION.userMessage, offlineMsg)
    }
}
