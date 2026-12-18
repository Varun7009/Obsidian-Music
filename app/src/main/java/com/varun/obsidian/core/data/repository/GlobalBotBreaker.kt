package com.varun.obsidian.core.data.repository

/**
 * Half-open global circuit breaker for YouTube bot verification and rate-limit responses.
 *
 * - Opens only after two distinct videos fail with [AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION]
 *   or [AudioStreamRepository.StreamFailureReason.RATE_LIMITED] within the count window.
 * - Escalates cooldowns across open cycles: 30s -> 2m -> 10m.
 * - Transitions to half-open once the cooldown expires, holding background prewarm/Automix
 *   while allowing a single user-initiated resolve probe to test recovery.
 * - Grants one fallback NewPipe attempt per breaker window when InnerTube reports a bot check.
 */
internal class GlobalBotBreaker(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    enum class State { CLOSED, OPEN, HALF_OPEN }

    sealed interface Permission {
        data class Allowed(val isHalfOpenProbe: Boolean) : Permission
        data class Blocked(
            val reason: AudioStreamRepository.StreamFailureReason,
            val remainingMs: Long,
        ) : Permission
    }

    companion object {
        internal val BACKOFF_DURATIONS_MS = longArrayOf(30_000L, 120_000L, 600_000L)
        internal const val FAILURE_COUNT_WINDOW_MS = 5 * 60_000L

        internal fun formatRemainingWait(remainingMs: Long): String {
            if (remainingMs <= 0L) return "shortly"
            val totalSeconds = ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
            if (totalSeconds < 60L) return "${totalSeconds}s"
            val minutes = totalSeconds / 60L
            val seconds = totalSeconds % 60L
            return if (seconds == 0L) "${minutes}m" else "${minutes}m ${seconds}s"
        }

        private fun isBreakerReason(reason: AudioStreamRepository.StreamFailureReason): Boolean =
            reason == AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION ||
                reason == AudioStreamRepository.StreamFailureReason.RATE_LIMITED
    }

    private var stage: Int = 0
    private var cooldownUntilMs: Long = 0L
    private var activeReason: AudioStreamRepository.StreamFailureReason =
        AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION
    private var firstFailureAtMs: Long = 0L
    private val triggerVideoIds = LinkedHashSet<String>()
    private var halfOpenProbeInFlight: Boolean = false
    private var halfOpenProbeVideoId: String? = null
    private var windowEpoch: Long = 0L
    private var newpipeBotFallbackUsedEpoch: Long = -1L

    @Synchronized
    fun state(): State {
        if (stage == 0) return State.CLOSED
        return if (clockMs() < cooldownUntilMs) State.OPEN else State.HALF_OPEN
    }

    @Synchronized
    fun stage(): Int = stage

    @Synchronized
    fun remainingWaitMs(): Long {
        if (stage == 0) return 0L
        return (cooldownUntilMs - clockMs()).coerceAtLeast(0L)
    }

    @Synchronized
    fun activeOpenReason(): AudioStreamRepository.StreamFailureReason? {
        if (stage == 0) return null
        return if (clockMs() < cooldownUntilMs) activeReason else null
    }

    /** True whenever OPEN or HALF_OPEN, so background prewarm and Automix standby wait for probe recovery. */
    @Synchronized
    fun isBackgroundPaused(): Boolean = stage > 0

    @Synchronized
    fun acquirePermission(videoId: String, isUserInitiated: Boolean): Permission {
        val now = clockMs()
        if (stage == 0) {
            return Permission.Allowed(isHalfOpenProbe = false)
        }
        val remaining = cooldownUntilMs - now
        if (remaining > 0L) {
            return Permission.Blocked(activeReason, remaining)
        }
        if (!isUserInitiated) {
            return Permission.Blocked(activeReason, 0L)
        }
        if (halfOpenProbeInFlight) {
            // Allow same-track callers to join the already-running half-open single-flight probe.
            if (halfOpenProbeVideoId == videoId) {
                return Permission.Allowed(isHalfOpenProbe = false)
            }
            return Permission.Blocked(activeReason, 0L)
        }
        halfOpenProbeInFlight = true
        halfOpenProbeVideoId = videoId
        return Permission.Allowed(isHalfOpenProbe = true)
    }

    @Synchronized
    fun tryConsumeNewPipeBotFallback(): Boolean {
        if (newpipeBotFallbackUsedEpoch == windowEpoch) return false
        newpipeBotFallbackUsedEpoch = windowEpoch
        return true
    }

    @Synchronized
    fun recordFailure(
        videoId: String,
        reason: AudioStreamRepository.StreamFailureReason,
        fromHalfOpenProbe: Boolean,
    ) {
        if (!isBreakerReason(reason)) {
            if (fromHalfOpenProbe) {
                halfOpenProbeInFlight = false
                halfOpenProbeVideoId = null
            }
            return
        }
        val now = clockMs()
        activeReason = reason

        if (fromHalfOpenProbe || (stage > 0 && now >= cooldownUntilMs)) {
            val nextStage = (stage + 1).coerceAtMost(BACKOFF_DURATIONS_MS.size)
            stage = nextStage
            cooldownUntilMs = now + BACKOFF_DURATIONS_MS[nextStage - 1]
            halfOpenProbeInFlight = false
            halfOpenProbeVideoId = null
            triggerVideoIds.clear()
            firstFailureAtMs = 0L
            windowEpoch++
            return
        }

        if (stage > 0 && now < cooldownUntilMs) {
            return
        }

        if (firstFailureAtMs == 0L || now - firstFailureAtMs > FAILURE_COUNT_WINDOW_MS) {
            triggerVideoIds.clear()
            firstFailureAtMs = now
        }
        if (videoId.isNotBlank()) {
            triggerVideoIds.add(videoId)
        }
        if (triggerVideoIds.size >= 2) {
            stage = 1
            cooldownUntilMs = now + BACKOFF_DURATIONS_MS[0]
            triggerVideoIds.clear()
            firstFailureAtMs = 0L
            halfOpenProbeInFlight = false
            halfOpenProbeVideoId = null
            windowEpoch++
        }
    }

    @Synchronized
    fun releaseHalfOpenProbeIfUnresolved() {
        halfOpenProbeInFlight = false
        halfOpenProbeVideoId = null
    }

    @Synchronized
    fun recordSuccess() {
        val hadState = stage > 0 || triggerVideoIds.isNotEmpty() || halfOpenProbeInFlight || newpipeBotFallbackUsedEpoch >= 0L
        stage = 0
        cooldownUntilMs = 0L
        firstFailureAtMs = 0L
        triggerVideoIds.clear()
        halfOpenProbeInFlight = false
        halfOpenProbeVideoId = null
        newpipeBotFallbackUsedEpoch = -1L
        if (hadState) {
            windowEpoch++
        }
    }

    @Synchronized
    fun reset() {
        stage = 0
        cooldownUntilMs = 0L
        firstFailureAtMs = 0L
        triggerVideoIds.clear()
        halfOpenProbeInFlight = false
        halfOpenProbeVideoId = null
        newpipeBotFallbackUsedEpoch = -1L
        windowEpoch++
    }
}
