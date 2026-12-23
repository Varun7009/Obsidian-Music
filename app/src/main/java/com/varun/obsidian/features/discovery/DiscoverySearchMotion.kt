package com.varun.obsidian.features.discovery

import kotlin.math.PI
import kotlin.math.sin

internal const val SEARCH_OPEN_MS = 460
internal const val SEARCH_CLOSE_MS = 320

internal fun searchPhase(time: Float, start: Float, end: Float): Float {
    val f = ((time - start) / (end - start)).coerceIn(0f, 1f)
    return f * f * (3f - 2f * f)
}

internal fun searchMidMorphBlurDp(progress: Float): Float {
    val blend = searchPhase(progress, 0.06f, 0.89f)
    return if (blend <= 0f || blend >= 1f) 0f else sin(PI * blend).toFloat() * 12f
}

/** All distances are in dp. The lens and magnifier use the same moving leading edge. */
internal data class SearchLens(val left: Float, val right: Float, val height: Float)

internal fun discoverySearchLens(width: Float, progress: Float, depth: Float): SearchLens {
    val p = progress.coerceIn(0f, 1f)
    val travel = searchPhase(p, 0.04f, 0.96f)
    // Mid-bounce rises smoothly TOWARD the user side while forming (never dips under display).
    val midLift = searchPhase(p, 0.06f, 0.44f) - searchPhase(p, 0.44f, 0.88f)
    // Minor smooth settle tuck happens only as the formed box reaches its final position.
    val arrivalSettle = searchPhase(p, 0.78f, 0.94f) - searchPhase(p, 0.94f, 1f)
    val rebound = depth.coerceIn(-1f, 0.65f)
    // Give the leading edge its own travel beyond the final inset. No layout constraint
    // can flatten the overshoot, and the back button stays in its own 48dp hit target.
    val origin = (width - 108f).coerceAtLeast(64f)
    val left = (origin + (64f - origin) * travel - 3.0f * midLift + 2.2f * arrivalSettle - 4.2f * rebound)
        .coerceAtLeast(60f)
    val right = (width - 60f + 48f * searchPhase(p, 0.10f, 0.80f) + 1.6f * midLift - 1.2f * arrivalSettle + 1.8f * rebound)
        .coerceAtMost(width - 10f)
    val height = 48f + 5.6f * midLift - 1.4f * arrivalSettle + 3.4f * rebound
    return SearchLens(left, right.coerceAtLeast(left + height), height)
}

internal fun discoverySearchCutoffPx(height: Float, titleTop: Float?, density: Float): Float =
    (titleTop?.minus(10f * density) ?: (height * 0.74f)).coerceIn(0f, height.coerceAtLeast(0f))
