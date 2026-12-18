package com.varun.obsidian.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.dp

/**
 * GLOBAL UI MOTION SYSTEM
 * This file contains the single source of truth for all motion and animations in the app.
 * Adheres to the "jelly-fluid" motion language inspired by iOS Dynamic Island live activities.
 */
object AnimationTokens {
    // -------------------------------------------------------------------------
    // Core Springs
    // -------------------------------------------------------------------------
    
    /**
     * Jelly spring: used for standard element entrances, morphs, scale resets.
     * Soft, bouncy, fluid.
     */
    val JellySpring = spring<Float>(dampingRatio = 0.55f, stiffness = 300f)
    val JellySpringOffset = spring<androidx.compose.ui.unit.IntOffset>(dampingRatio = 0.55f, stiffness = 300f)
    val JellySpringDp = spring<androidx.compose.ui.unit.Dp>(dampingRatio = 0.55f, stiffness = 300f)
    val JellySpringSize = spring<androidx.compose.ui.unit.IntSize>(dampingRatio = 0.55f, stiffness = 300f)

    /**
     * Soft spring: used for small taps (press-down) and subtle reactions.
     */
    val SoftSpring = spring<Float>(dampingRatio = 0.75f, stiffness = 400f)

    /**
     * Snappy spring: used for progress, seek bars, toggles, sliders, EQ visualizers.
     */
    val SnappySpring = spring<Float>(dampingRatio = 0.65f, stiffness = 600f)

    // -------------------------------------------------------------------------
    // Tweens & Easing (Fallback for non-spring like color/alpha/blur)
    // -------------------------------------------------------------------------
    
    const val StandardDurationMs = 550
    const val FastDurationMs = 300
    const val ColorDurationMs = 400

    val StandardEasing = FastOutSlowInEasing // CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

    fun <T> standardTween() = tween<T>(
        durationMillis = StandardDurationMs,
        easing = StandardEasing
    )

    fun <T> fastTween() = tween<T>(
        durationMillis = FastDurationMs,
        easing = StandardEasing
    )

    // -------------------------------------------------------------------------
    // Specific specs
    // -------------------------------------------------------------------------

    // Blur In Text
    val TextBlurInRadiusStart = 16.dp
    val TextBlurInRadiusEnd = 0.dp
    const val TextScaleStart = 0.92f
    const val TextScaleEnd = 1f
    
    // Card Entrance
    const val CardEntranceScaleStart = 0.85f
    const val CardEntranceScaleEnd = 1f
    val CardEntranceOffsetStart = 12.dp
    
    // Tap Feedback
    const val TapSquishScaleDown = 0.92f
    
    // Colors and Radii
    val CardCornerRadius = 26.dp // Between 24-28dp
}
