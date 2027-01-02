package com.varun.obsidian.core.social.listentogether

import kotlin.math.max

/**
 * Estimates the offset between the room server's wall clock and this device's monotonic clock
 * using ping/pong RTT samples, weighting fast samples higher to avoid congestion skew.
 */
internal class ServerClock(
    private val elapsedRealtime: () -> Long,
) {
    private val lock = Any()
    private var serverOffsetMs: Double? = null
    private var bestRoundTripMs: Long = Long.MAX_VALUE

    fun reset() = synchronized(lock) {
        serverOffsetMs = null
        bestRoundTripMs = Long.MAX_VALUE
    }

    /**
     * Records a pong response. Returns true only for the first accepted sample.
     */
    fun recordPong(
        clientTime: Long,
        serverReceiveTime: Long,
        serverSendTime: Long,
    ): Boolean = synchronized(lock) {
        val receivedAt = elapsedRealtime()
        if (clientTime <= 0L || clientTime > receivedAt || receivedAt - clientTime > MAX_SAMPLE_AGE_MS) {
            return@synchronized false
        }
        if (serverReceiveTime <= 0L || serverSendTime < serverReceiveTime) {
            return@synchronized false
        }

        val roundTrip = receivedAt - clientTime
        val serverProcessing = serverSendTime - serverReceiveTime
        val networkRoundTrip = max(0L, roundTrip - serverProcessing)
        val sampleOffset = serverSendTime + networkRoundTrip / 2.0 - receivedAt
        val previousOffset = serverOffsetMs

        val previousBest = bestRoundTripMs
        if (networkRoundTrip < bestRoundTripMs) bestRoundTripMs = networkRoundTrip
        val weight = when {
            previousOffset == null -> 1.0
            // When a much cleaner RTT sample arrives early on, snap harder so initial jitter clears fast
            networkRoundTrip + DRAMATIC_IMPROVEMENT_MS < previousBest -> 0.65
            networkRoundTrip <= bestRoundTripMs + GOOD_SAMPLE_MARGIN_MS -> 0.25
            else -> 0.05
        }
        serverOffsetMs = previousOffset?.let { it + weight * (sampleOffset - it) } ?: sampleOffset
        previousOffset == null
    }

    fun now(): Long? = synchronized(lock) {
        serverOffsetMs?.let { (elapsedRealtime() + it).toLong() }
    }

    fun positionAt(
        position: Long,
        effectiveAtServerTime: Long?,
        isPlaying: Boolean,
    ): Long {
        if (!isPlaying || effectiveAtServerTime == null || effectiveAtServerTime <= 0L) return position
        val serverNow = now() ?: return position
        return position + max(0L, serverNow - effectiveAtServerTime)
    }

    private companion object {
        const val MAX_SAMPLE_AGE_MS = 60_000L
        const val GOOD_SAMPLE_MARGIN_MS = 50L
        const val DRAMATIC_IMPROVEMENT_MS = 40L
    }
}
