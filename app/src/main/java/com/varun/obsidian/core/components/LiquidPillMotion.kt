package com.varun.obsidian.core.components

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign

/**
 * High-performance, physics-driven motion state for the bottom tab bar liquid highlight pill.
 *
 * Implements a semi-implicit Euler integration loop running via [withFrameNanos].
 * Features:
 * - Hold & Drag Lift: Pill elevates and inflates past resting bounds on touch.
 * - Dynamic Fluid Deformation: Acceleration and velocity squash/stretch (width * (1 + deviation), height * (1 - deviation)).
 * - Handover & Deflation: Releases lift upon landing at target tab and smoothly crossfades to resting pill.
 */
@Stable
class LiquidPillMotion(
    private val scope: CoroutineScope,
    initialIndex: Int
) {
    /** Current rendered position in tab coordinates (0.0 to itemCount - 1). */
    var position by mutableFloatStateOf(initialIndex.toFloat())
        private set

    /** Width inflation factor: 0.0 at rest, overshoots to ~1.0 when lifted. */
    var liftX by mutableFloatStateOf(0f)
        private set

    /** Height inflation factor: 0.0 at rest, overshoots to ~1.0 when lifted. */
    var liftY by mutableFloatStateOf(0f)
        private set

    /** Liquid glass presence: 1.0 when lifted, fades to 0.0 on settling. */
    var liquidPresence by mutableFloatStateOf(0f)
        private set

    /** Dynamic velocity/acceleration deformation: stretches along travel axis. */
    var deviation by mutableFloatStateOf(0f)
        private set

    /** True when motion has completely settled at rest. */
    var isAtRest by mutableStateOf(true)
        private set

    /** Target tab index. */
    var index: Int = initialIndex
        private set

    var stepDp: Float = 0f

    // Internal physics state
    private var travelPos = initialIndex.toDouble()
    private var travelVel = 0.0
    private var travelTarget = travelPos
    private var travelFrom = travelPos
    private var travelActive = false

    private var lifted = false
    private var liftXPos = 0.0
    private var liftXVel = 0.0
    private var liftYPos = 0.0
    private var liftYVel = 0.0
    private var liftPos = 0.0
    private var liftVel = 0.0

    private var dragging = false
    private var dragTarget = 0.0
    private var dragFollow = 0.0

    private var travelSign = 0.0
    private var travelSignEased = 0.0
    private var handover = 1.0
    private var squash = 0.0
    private val squashModel = LiquidSquashModel()

    private var running = false

    fun animateTo(next: Int) {
        if (next == index && !travelActive && !dragging) return
        index = next
        travelActive = true
        lifted = true
        travelFrom = travelPos
        travelTarget = next.toDouble()
        travelSign = signOfTravel(travelTarget - travelFrom)
        isAtRest = false
        start()
    }

    fun snapTo(target: Int) {
        index = target
        travelPos = target.toDouble()
        travelTarget = travelPos
        travelFrom = travelPos
        travelVel = 0.0
        travelActive = false
        dragging = false
        lifted = false
        liftXPos = 0.0; liftXVel = 0.0
        liftYPos = 0.0; liftYVel = 0.0
        liftPos = 0.0; liftVel = 0.0
        handover = 1.0
        squash = 0.0
        squashModel.stop()
        travelSign = 0.0
        travelSignEased = 0.0
        publish()
        isAtRest = true
    }

    fun startDrag() {
        dragging = true
        travelActive = false
        lifted = true
        travelSign = 0.0
        dragFollow = travelPos
        dragTarget = travelPos
        travelVel = 0.0
        isAtRest = false
        start()
    }

    fun dragTo(targetFraction: Float) {
        if (dragging) {
            dragTarget = targetFraction.toDouble()
        }
    }

    fun release(next: Int, initialVelocityTabsPerSec: Float = 0f) {
        if (!dragging) return
        val from = dragFollow
        dragging = false
        index = next
        travelActive = true
        travelPos = from
        travelVel = initialVelocityTabsPerSec.toDouble()
        travelFrom = from
        travelTarget = next.toDouble()
        travelSign = signOfTravel(travelTarget - travelFrom)
        start()
    }

    private fun start() {
        if (running) return
        running = true
        scope.launch {
            var last = -1L
            try {
                while (true) {
                    val now = withFrameNanos { it }
                    val dt = if (last < 0L) 0.0 else ((now - last) / 1e9).coerceIn(0.001, 0.05)
                    last = now
                    if (!tick(dt, now / 1e9)) break
                }
            } finally {
                running = false
            }
        }
    }

    private fun tick(dt: Double, now: Double): Boolean {
        // 1. Travel spring
        var travelSettled = true
        if (travelActive) {
            val r = springStep(travelPos, travelVel, travelTarget, dt, TRAVEL_STIFFNESS, TRAVEL_DAMPING)
            travelPos = r.first
            travelVel = r.second
            travelSettled = abs(travelPos - travelTarget) < 0.003 && abs(travelVel) < 0.05
            if (travelSettled) {
                travelPos = travelTarget
                travelVel = 0.0
            }
        }

        // 2. Drag follow smoothing (exponential lag)
        if (dragging) {
            dragFollow += (dragTarget - dragFollow) * (1.0 - exp(-dt / FOLLOW_TAU))
        }

        // 3. Lift management (hold during travel/drag, release on landing)
        if (!dragging && (travelSettled || travelProgress() >= HANDOVER_START)) {
            lifted = false
        }
        val liftTarget = if (lifted) 1.0 else 0.0
        stepLift(liftXPos, liftXVel, liftTarget, dt, LIFT_STIFFNESS, LIFT_DAMPING_X).let {
            liftXPos = it.first; liftXVel = it.second
        }
        stepLift(liftYPos, liftYVel, liftTarget, dt, LIFT_STIFFNESS, LIFT_DAMPING_Y).let {
            liftYPos = it.first; liftYVel = it.second
        }
        stepLift(liftPos, liftVel, liftTarget, dt, MATERIAL_STIFFNESS, MATERIAL_DAMPING).let {
            liftPos = it.first; liftVel = it.second
        }
        val liftSettled = !lifted && liftXPos == 0.0 && liftYPos == 0.0 && liftPos == 0.0

        if (travelActive && travelSettled && liftSettled && !dragging) {
            travelActive = false
        }

        // 4. Sample position for squash/stretch
        val curPos = if (dragging) dragFollow else travelPos
        val effectiveStep = if (stepDp > 0f) stepDp else 80f
        if (!squashModel.isTracking) squashModel.start()
        squash = squashModel.track(curPos * effectiveStep, now, dt)
        if (travelSignEased == 0.0) {
            travelSignEased = travelSign
        } else if (travelSignEased != travelSign) {
            travelSignEased += (travelSign - travelSignEased) * (1.0 - exp(-dt / SIGN_TAU))
            if (abs(travelSign - travelSignEased) < 0.01) travelSignEased = travelSign
        }
        val key = travelSignEased
        if (key != 0.0) {
            squash = squash * (1.0 - abs(key)) - key * abs(squash)
        }

        // 5. Handover fade
        val handoverTarget = if (lifted) 0.0 else 1.0
        val tau = if (handoverTarget > handover) HANDOVER_TAU else GLASS_RETURN_TAU
        handover += (handoverTarget - handover) * (1.0 - exp(-dt / tau))
        if (abs(handoverTarget - handover) < 0.002) handover = handoverTarget

        val settled = !travelActive && !dragging && liftSettled && abs(squash) < 0.0005 && handover >= 1.0
        if (settled) {
            squashModel.stop()
            squash = 0.0
            travelSign = 0.0
            travelSignEased = 0.0
        }

        publish()
        isAtRest = settled
        return !settled
    }

    private fun publish() {
        position = (if (dragging) dragFollow else travelPos).toFloat()
        liftX = liftXPos.toFloat()
        liftY = liftYPos.toFloat()
        deviation = squash.toFloat()
        liquidPresence = (1.0 - handover).coerceIn(0.0, 1.0).toFloat()
    }

    private fun travelProgress(): Double {
        val span = abs(travelTarget - travelFrom)
        if (span < 1e-6) return 1.0
        return (1.0 - abs(travelTarget - travelPos) / span).coerceIn(0.0, 1.0)
    }

    private fun signOfTravel(span: Double): Double = if (abs(span) < 1e-6) 0.0 else sign(span)

    companion object {
        private const val TRAVEL_STIFFNESS = 280.0
        private const val TRAVEL_DAMPING = 31.4

        private const val LIFT_STIFFNESS = 250.0
        private const val LIFT_DAMPING_X = 19.0
        private const val LIFT_DAMPING_Y = 22.1

        private const val MATERIAL_STIFFNESS = 900.0
        private const val MATERIAL_DAMPING = 60.0

        private const val HANDOVER_START = 0.90
        private const val HANDOVER_TAU = 0.09
        private const val GLASS_RETURN_TAU = 0.05
        private const val FOLLOW_TAU = 0.05
        private const val SIGN_TAU = 0.25

        fun springStep(
            x: Double,
            vel: Double,
            target: Double,
            dt: Double,
            stiffness: Double,
            damping: Double
        ): Pair<Double, Double> {
            var t = dt
            var px = x
            var pv = vel
            while (t > 0) {
                val step = if (t > 1 / 240.0) 1 / 240.0 else t
                val accel = -stiffness * (px - target) - damping * pv
                pv += accel * step
                px += pv * step
                t -= step
            }
            return px to pv
        }

        fun stepLift(
            x: Double,
            vel: Double,
            target: Double,
            dt: Double,
            stiffness: Double,
            damping: Double
        ): Pair<Double, Double> {
            val r = springStep(x, vel, target, dt, stiffness, damping)
            return if (abs(r.first - target) < 0.0008 && abs(r.second) < 0.01) target to 0.0 else r
        }
    }
}

private class LiquidSquashModel {
    private val history = ArrayList<Pair<Double, Double>>()
    var isTracking = false
        private set
    private var value = 0.0

    fun start() {
        history.clear()
        value = 0.0
        isTracking = true
    }

    fun stop() {
        isTracking = false
        history.clear()
        value = 0.0
    }

    fun track(x: Double, now: Double, dt: Double): Double {
        if (!isTracking) return value
        history.add(x to now)
        val cutoff = now - SAMPLE_WINDOW
        history.removeAll { it.second < cutoff }
        val raw = (averageAcceleration() * SENSITIVITY).coerceIn(-MAX_DEFORMATION, MAX_DEFORMATION)
        val ease = (dt / RESPONSE_TIME).coerceIn(0.0, 1.0)
        value += (raw - value) * ease
        return value
    }

    private fun averageAcceleration(): Double {
        if (history.size < 3) return 0.0
        val velocities = ArrayList<Pair<Double, Double>>(history.size)
        for (i in 1 until history.size) {
            val dt = history[i].second - history[i - 1].second
            if (dt <= 0) continue
            velocities.add(
                (history[i].first - history[i - 1].first) / dt to
                    (history[i].second + history[i - 1].second) / 2.0
            )
        }
        if (velocities.size < 2) return 0.0
        var total = 0.0
        var count = 0
        for (i in 1 until velocities.size) {
            val dt = velocities[i].second - velocities[i - 1].second
            if (dt <= 0) continue
            total += (velocities[i].first - velocities[i - 1].first) / dt
            count++
        }
        return if (count == 0) 0.0 else total / count
    }

    companion object {
        private const val SAMPLE_WINDOW = 0.3
        private const val SENSITIVITY = 0.00008
        private const val MAX_DEFORMATION = 0.14
        private const val RESPONSE_TIME = 0.16
    }
}
