package com.varun.obsidian.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.Dp

/**
 * Obsidian Global Motion System
 *
 * All animations MUST use one of these tokens.
 * Never use tween() or spring() with inline numeric constants.
 *
 * Spring naming:
 *   Snap    — near-instant. Use for on/off state toggles.
 *   Bouncy  — has overshoot. Use for expanding elements, card presses.
 *   Smooth  — natural deceleration. Use for layout transitions.
 *   Gentle  — slow and calm. Use for background color/opacity changes.
 */
object ObsidianMotion {

    // ── Float Springs ─────────────────────────────────────────────────────────
    val SpringSnap = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness    = Spring.StiffnessHigh
    )
    val SpringBouncy = spring<Float>(
        dampingRatio = 0.5f,
        stiffness    = Spring.StiffnessMediumLow
    )
    val SpringSmooth = spring<Float>(
        dampingRatio = Spring.DampingRatioLowBouncy,
        stiffness    = Spring.StiffnessMedium
    )
    val SpringGentle = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness    = Spring.StiffnessLow
    )

    // ── Dp Springs ────────────────────────────────────────────────────────────
    val SpringSnapDp = spring<Dp>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness    = Spring.StiffnessHigh
    )
    val SpringBouncyDp = spring<Dp>(
        dampingRatio = 0.5f,
        stiffness    = Spring.StiffnessMediumLow
    )
    val SpringSmoothDp = spring<Dp>(
        dampingRatio = Spring.DampingRatioLowBouncy,
        stiffness    = Spring.StiffnessMedium
    )

    // ── Int Springs ───────────────────────────────────────────────────────────
    val SpringSnapInt = spring<Int>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness    = Spring.StiffnessHigh
    )
    val SpringBouncyInt = spring<Int>(
        dampingRatio = 0.5f,
        stiffness    = Spring.StiffnessMediumLow
    )

    // ── Tweens ────────────────────────────────────────────────────────────────
    /** 150ms — tiny feedback: color toggles, icon tint. */
    val TweenFast: TweenSpec<Float> = tween(150, easing = FastOutSlowInEasing)

    /** 250ms — standard UI response: fades, minor transitions. */
    val TweenMedium: TweenSpec<Float> = tween(250, easing = FastOutSlowInEasing)

    /** 350ms — prominent transitions: screen content changes. */
    val TweenSlow: TweenSpec<Float> = tween(350, easing = FastOutSlowInEasing)

    /** 400ms — hero transitions: screen-level changes. */
    val TweenHero: TweenSpec<Float> = tween(400, easing = FastOutSlowInEasing)

    // ── Stagger Delays ────────────────────────────────────────────────────────
    const val StaggerBaseMs: Long = 30L
    const val StaggerMaxMs: Long  = 300L

    fun staggerDelayFor(index: Int): Long =
        (index * StaggerBaseMs).coerceAtMost(StaggerMaxMs)

    // ── Screen Transition Durations (ms) ─────────────────────────────────────
    const val ScreenEnterMs = 320
    const val ScreenExitMs  = 280
    const val PlayerEnterMs = 380
    const val PlayerExitMs  = 320
}
