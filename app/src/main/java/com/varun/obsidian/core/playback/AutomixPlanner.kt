package com.varun.obsidian.core.playback

import com.varun.obsidian.core.audio.AutomixPerformanceMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Result of planning an AutoMix transition for an outgoing/incoming track pair.
 */
data class AutomixPlan(
    val shouldStart: Boolean = false,
    val fadeDurationMs: Long = 8_000L,
    val incomingCueTimeMs: Long = 400L,
    val transitionStartMs: Long = 0L,
    val transitionEndMs: Long = 0L,
    val markerVisible: Boolean = false,
    val blocked: Boolean = false,
    val reason: String = "",
    val transitionStyle: TransitionStyle = TransitionStyle.EQUAL_POWER,
    val filterVariant: FilterTransitionVariant = FilterTransitionVariant.SWEEP,
    val bassSwap: Boolean = false,
    val bassSwapFraction: Double = 0.7,
    val filterSweep: Double = 0.0,
    val vocalOverlap: Double = 0.0,
    val incomingPlaybackRate: Double = 1.0,
    val outgoingPlaybackRate: Double = 1.0,
    val beatSeconds: Double = 0.0,
    val echoSeconds: Double = 0.0,
    val phaseLock: Boolean = false,
    val isRealMix: Boolean = false,
    val transitionPlan: TransitionPlan? = null,
)

/**
 * Dynamic DJ-style transition planner backing Obsidian's TransitionPlanner & TransitionPolicy.
 *
 * Rather than using a static manual crossfade slider, AutoMix dynamically calculates:
 * 1. The optimal mix-out point and duration based on track length and energy structure.
 * 2. Cueing of the incoming track past leading dead-air silence.
 * 3. Equal-power logarithmic and styled DJ fader curves.
 * 4. 4th-order filter sweeps, bass swap, and echo duration parameters.
 * 5. Headroom trim to avoid digital clipping when both faders sum > 1.0.
 * 6. Thread-pool concurrency controlled by [AutomixPerformanceMode].
 */
class AutomixPlanner {

    private val currentMode = AtomicReference(AutomixPerformanceMode.BALANCED)
    private var analysisExecutor = Executors.newFixedThreadPool(currentMode.get().inferenceThreads)
    var analysisDispatcher: CoroutineDispatcher = analysisExecutor.asCoroutineDispatcher()
        private set

    fun setPerformanceMode(mode: AutomixPerformanceMode) {
        val old = currentMode.getAndSet(mode)
        if (old != mode) {
            try {
                analysisExecutor.shutdown()
            } catch (_: Exception) {}
            analysisExecutor = Executors.newFixedThreadPool(mode.inferenceThreads)
            analysisDispatcher = analysisExecutor.asCoroutineDispatcher()
        }
    }

    fun release() {
        try {
            analysisExecutor.shutdown()
        } catch (_: Exception) {}
    }

    /**
     * Plans the AutoMix transition between the currently playing track and the standby incoming track.
     */
    fun planTransition(
        durationMs: Long,
        positionMs: Long,
        currentTrackId: String?,
        nextTrackId: String?,
        analysisEnabled: Boolean = true,
        customTransitionSec: Int = 8,
        currentAnalysis: TrackAnalysis? = null,
        nextAnalysis: TrackAnalysis? = null,
        currentTrackInfo: TransitionTrackInfo? = null,
        nextTrackInfo: TransitionTrackInfo? = null,
        albumSequential: Boolean = false,
        advanced: Boolean = true,
    ): AutomixPlan {
        if (durationMs <= 0L) {
            return AutomixPlan(blocked = true, reason = "no-duration")
        }

        // Adaptively scale transition for short tracks (<45s) instead of hard-blocking
        if (!analysisEnabled) {
            val fadeMs = (customTransitionSec * 1000L).coerceIn(1_000L, MAX_MANUAL_FADE_MS)
                .coerceAtMost((durationMs / 2).coerceAtLeast(1L))
            val start = durationMs - fadeMs
            return AutomixPlan(
                shouldStart = positionMs in start until durationMs,
                fadeDurationMs = fadeMs,
                incomingCueTimeMs = 0L,
                transitionStartMs = start,
                transitionEndMs = durationMs,
                markerVisible = true,
                reason = "manual-crossfade"
            )
        }

        if (durationMs < MIN_SMART_DURATION_MS) {
            val shortFade = minOf(3000L, (durationMs / 4).coerceAtLeast(1000L))
            val transitionStart = (durationMs - shortFade).coerceAtLeast(0L)
            val shouldStart = positionMs in transitionStart until durationMs
            return AutomixPlan(
                shouldStart = shouldStart,
                fadeDurationMs = shortFade,
                incomingCueTimeMs = 0L,
                transitionStartMs = transitionStart,
                transitionEndMs = durationMs,
                markerVisible = true,
                blocked = false,
                reason = "short-track-adaptive-blend",
                transitionStyle = TransitionStyle.DJ_FILTER,
                filterSweep = 0.8,
                filterVariant = FilterTransitionVariant.SWEEP,
                bassSwap = true,
                bassSwapFraction = 0.5,
                beatSeconds = 0.5,
                isRealMix = true,
            )
        }

        val curAnalysis = currentAnalysis ?: TrackAnalysis()
        val nxtAnalysis = nextAnalysis ?: TrackAnalysis()

        val hasRichAnalysis = (curAnalysis.status == TrackAnalysis.STATUS_READY || curAnalysis.downbeats.isNotEmpty() || curAnalysis.isUsable) &&
            (nxtAnalysis.status == TrackAnalysis.STATUS_READY || nxtAnalysis.downbeats.isNotEmpty() || nxtAnalysis.isUsable) &&
            (curAnalysis.duration > 0.0 || curAnalysis.bpm > 0.0) &&
            (nxtAnalysis.duration > 0.0 || nxtAnalysis.bpm > 0.0)

        if (!hasRichAnalysis) {
            // Heuristic fallback: longer songs (>4m) get 9s blend; standard songs 8s; pop 6.5s
            val fadeMs = when {
                durationMs > 240_000L -> 9_000L
                durationMs > 120_000L -> 8_000L
                else -> 6_500L
            }.coerceIn(MIN_FADE_MS, MAX_FADE_MS)

            val transitionStart = (durationMs - fadeMs).coerceAtLeast(0L)
            val shouldStart = positionMs in transitionStart until durationMs

            return AutomixPlan(
                shouldStart = shouldStart,
                fadeDurationMs = fadeMs,
                incomingCueTimeMs = INCOMING_CUE_MS,
                transitionStartMs = transitionStart,
                transitionEndMs = durationMs,
                markerVisible = true,
                blocked = false,
                reason = "automix-planned",
                transitionStyle = TransitionStyle.DJ_FILTER,
                filterSweep = 1.0,
                filterVariant = FilterTransitionVariant.SWEEP,
                bassSwap = true,
                bassSwapFraction = 0.5,
                beatSeconds = 0.5,
                isRealMix = true
            )
        }

        val curTrack = currentTrackInfo ?: TransitionTrackInfo(
            id = currentTrackId ?: "",
            durationMs = durationMs
        )
        val nxtTrack = nextTrackInfo ?: TransitionTrackInfo(
            id = nextTrackId ?: "",
            durationMs = if (nxtAnalysis.duration > 0) (nxtAnalysis.duration * 1000).toLong() else 180_000L
        )

        val plan = com.varun.obsidian.core.playback.planTransition(
            analysis = curAnalysis,
            nextAnalysis = nxtAnalysis,
            currentTrack = curTrack,
            nextTrack = nxtTrack,
            currentTime = positionMs / 1000.0,
            duration = durationMs / 1000.0,
            fadeSeconds = 8.0,
            minFadeSeconds = 4.0,
            mode = CrossfadeMode.SMART,
            albumSequential = albumSequential,
            advanced = advanced
        )

        if (plan.blocked) {
            val fallbackFadeMs = minOf(6000L, maxOf(2000L, durationMs / 4))
            val transitionStart = (durationMs - fallbackFadeMs).coerceAtLeast(0L)
            val shouldStart = positionMs in transitionStart until durationMs
            return AutomixPlan(
                shouldStart = shouldStart,
                fadeDurationMs = fallbackFadeMs,
                incomingCueTimeMs = INCOMING_CUE_MS,
                transitionStartMs = transitionStart,
                transitionEndMs = durationMs,
                markerVisible = true,
                blocked = false,
                reason = "automix-fallback-${plan.reason}",
                transitionStyle = TransitionStyle.DJ_FILTER,
                filterSweep = 1.0,
                filterVariant = FilterTransitionVariant.SWEEP,
                bassSwap = true,
                bassSwapFraction = 0.5,
                beatSeconds = 0.5,
                isRealMix = true,
                transitionPlan = plan
            )
        }

        val fadeMs = (plan.fadeSeconds * 1000).roundToLong().coerceIn(MIN_FADE_MS, MAX_FADE_MS)
        val cueMs = (plan.incomingCueTime * 1000).roundToLong()
        val rawStartMs = (plan.transitionStart * 1000).roundToLong()
        val endMs = (plan.transitionEnd * 1000).roundToLong()
        val maxLeadMs = maxOf(fadeMs + 4_000L, 18_000L)
        val startMs = maxOf(rawStartMs, durationMs - maxLeadMs).coerceAtMost(durationMs - fadeMs)
        val shouldStart = positionMs in startMs until durationMs
        val isReal = plan.transitionStyle == TransitionStyle.DJ_BLEND ||
            plan.transitionStyle == TransitionStyle.DJ_FILTER ||
            cueMs > 0L ||
            plan.incomingPlaybackRate != 1.0 ||
            plan.outgoingPlaybackRate != 1.0

        return AutomixPlan(
            shouldStart = shouldStart,
            fadeDurationMs = fadeMs,
            incomingCueTimeMs = cueMs,
            transitionStartMs = startMs,
            transitionEndMs = endMs.coerceIn(startMs + 1L, durationMs),
            markerVisible = plan.markerVisible,
            blocked = false,
            reason = plan.reason,
            transitionStyle = plan.transitionStyle,
            filterVariant = plan.filterVariant,
            bassSwap = plan.bassSwap,
            bassSwapFraction = plan.bassSwapFraction,
            filterSweep = plan.filterSweep,
            vocalOverlap = plan.vocalOverlap,
            incomingPlaybackRate = plan.incomingPlaybackRate,
            outgoingPlaybackRate = plan.outgoingPlaybackRate,
            beatSeconds = plan.beatSeconds,
            echoSeconds = plan.echoSeconds,
            phaseLock = plan.phaseLock,
            isRealMix = isReal,
            transitionPlan = plan
        )
    }

    companion object {
        const val MIN_SMART_DURATION_MS = 45_000L
        const val MIN_FADE_MS = 4_000L
        const val MAX_FADE_MS = 12_000L
        const val MAX_MANUAL_FADE_MS = 30_000L
        const val INCOMING_CUE_MS = 450L // Skip digital lead-in dead air

        const val FILTER_RISE_SHAPE = 0.8f
        const val FILTER_FALL_SHAPE = 1.6f
        const val VOCAL_SAFE_RISE_SHAPE = 1.65f
        const val VOCAL_SAFE_FALL_SHAPE = 0.65f
        const val ECHO_RIDE_RISE_SHAPE = 0.7f
        const val ECHO_RIDE_FALL_SHAPE = 1.35f

        /**
         * Equal-power crossfade curve for outgoing track: preserves acoustic sound pressure
         * without the volume dip common in linear crossfades.
         */
        fun calculateOutgoingGain(progress: Float): Float {
            val clamped = progress.coerceIn(0f, 1f)
            return cos(clamped * (PI.toFloat() / 2f)).coerceIn(0f, 1f)
        }

        /**
         * Equal-power crossfade curve for incoming track.
         */
        fun calculateIncomingGain(progress: Float): Float {
            val clamped = progress.coerceIn(0f, 1f)
            return sin(clamped * (PI.toFloat() / 2f)).coerceIn(0f, 1f)
        }

        /**
         * Styled DJ rise gain for incoming deck.
         */
        fun mixRise(
            progress: Float,
            style: TransitionStyle = TransitionStyle.EQUAL_POWER,
            filterVariant: FilterTransitionVariant = FilterTransitionVariant.SWEEP,
            bassSwap: Boolean = false,
            swapAt: Float = 0.7f,
            filterSwapAt: Float = 0.5f,
            vocalOverlap: Float = 0f,
            advanced: Boolean = true,
        ): Float {
            val p = progress.coerceIn(0f, 1f)
            if (!advanced) return calculateIncomingGain(p)
            val styled = when (style) {
                TransitionStyle.DJ_BLEND ->
                    if (bassSwap && swapAt > 0.001f) held(calculateIncomingGain(p), calculateIncomingGain((p / swapAt).coerceIn(0f, 1f)), 1f - vocalOverlap)
                    else calculateIncomingGain(p)
                TransitionStyle.DJ_FILTER -> when (filterVariant) {
                    FilterTransitionVariant.BASS_HANDOFF ->
                        if (filterSwapAt > 0.001f) calculateIncomingGain((p / filterSwapAt).coerceIn(0f, 1f))
                        else calculateIncomingGain(p)
                    FilterTransitionVariant.ECHO_RIDE ->
                        calculateIncomingGain(p.toDouble().pow(ECHO_RIDE_RISE_SHAPE.toDouble()).toFloat())
                    FilterTransitionVariant.SWEEP ->
                        calculateIncomingGain(p.toDouble().pow(FILTER_RISE_SHAPE.toDouble()).toFloat())
                }
                else -> calculateIncomingGain(p)
            }
            val vocalSafe = calculateIncomingGain(p.toDouble().pow(VOCAL_SAFE_RISE_SHAPE.toDouble()).toFloat())
            val clash = vocalOverlap.coerceIn(0f, 1f)
            return styled + (vocalSafe - styled) * clash
        }

        /**
         * Styled DJ fall gain for outgoing deck.
         */
        fun mixFall(
            progress: Float,
            style: TransitionStyle = TransitionStyle.EQUAL_POWER,
            filterVariant: FilterTransitionVariant = FilterTransitionVariant.SWEEP,
            bassSwap: Boolean = false,
            swapAt: Float = 0.7f,
            filterSwapAt: Float = 0.5f,
            vocalOverlap: Float = 0f,
            echo: Boolean = false,
            advanced: Boolean = true,
        ): Float {
            val p = progress.coerceIn(0f, 1f)
            if (!advanced) return calculateOutgoingGain(p)
            if (echo) return 1f
            val styled = when (style) {
                TransitionStyle.DJ_BLEND -> {
                    if (!bassSwap) {
                        calculateOutgoingGain(p)
                    } else {
                        val dj = if (p <= swapAt) 1f else calculateOutgoingGain(((p - swapAt) / (1f - swapAt).coerceAtLeast(0.001f)).coerceIn(0f, 1f))
                        held(calculateOutgoingGain(p), dj, 1f - vocalOverlap)
                    }
                }
                TransitionStyle.DJ_FILTER -> when (filterVariant) {
                    FilterTransitionVariant.BASS_HANDOFF -> {
                        if (p <= filterSwapAt) 1f
                        else calculateOutgoingGain(((p - filterSwapAt) / (1f - filterSwapAt).coerceAtLeast(0.001f)).coerceIn(0f, 1f))
                    }
                    FilterTransitionVariant.ECHO_RIDE ->
                        calculateOutgoingGain(p.toDouble().pow(ECHO_RIDE_FALL_SHAPE.toDouble()).toFloat())
                    FilterTransitionVariant.SWEEP ->
                        calculateOutgoingGain(p.toDouble().pow(FILTER_FALL_SHAPE.toDouble()).toFloat())
                }
                else -> calculateOutgoingGain(p)
            }
            val vocalSafe = calculateOutgoingGain(p.toDouble().pow(VOCAL_SAFE_FALL_SHAPE.toDouble()).toFloat())
            val clash = vocalOverlap.coerceIn(0f, 1f)
            return styled + (vocalSafe - styled) * clash
        }

        private fun held(plain: Float, dj: Float, holdFaders: Float): Float =
            plain + (dj - plain) * holdFaders.coerceIn(0f, 1f)

        /**
         * Headroom trim formula: prevents digital clipping when both faders sum > 1.0.
         */
        fun headroomFor(incomingGain: Float, outgoingGain: Float): Float {
            val sum = incomingGain + outgoingGain
            return if (sum <= 1f) 1f else 1f / sqrt(sum)
        }
    }
}
