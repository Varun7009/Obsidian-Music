package com.varun.obsidian.features.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.varun.obsidian.core.components.extractMeshColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

enum class MiniPlayerEntryMode {
    CIRCLE,
    PILL_WITH_TABS,
    PILL_FULL_WIDTH
}

data class MorphedContainerGeometry(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val cornerRadiusPx: Float
)

internal val FluidMorphCurve = CubicBezierEasing(0.24f, 0.86f, 0.28f, 1.0f)
private val PullbackMorphCurve = CubicBezierEasing(0.30f, 0.92f, 0.42f, 1.0f)

internal fun lerpFloat(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction

internal fun phaseProgress(progress: Float, start: Float, end: Float): Float {
    if (end <= start) return if (progress >= end) 1f else 0f
    return ((progress - start) / (end - start)).coerceIn(0f, 1f)
}

/** Smooth continuous atmospheric dimming over [0.02..0.78] behind the lifting orb/pill. */
internal fun computeMorphBackdropDimAlpha(progress: Float): Float {
    val p = FluidMorphCurve.transform(phaseProgress(progress, 0.02f, 0.78f))
    return (p * 0.56f).coerceIn(0f, 0.56f)
}

/** Bell-shaped luminous intensity peaking mid-flight (0f at rest/settled) for optical rim & liquid wave. */
internal fun computeMorphOpticalGlowAlpha(progress: Float): Float {
    val p = progress.coerceIn(0f, 1f)
    return sin(PI.toFloat() * p).coerceIn(0f, 1f)
}

/**
 * Curved optical flight path for the mini-player circular artwork into the hero player slot,
 * creating a sweeping parabolic arc instead of a stiff straight diagonal line.
 */
internal fun computeMorphArtworkOffset(
    startX: Float,
    startY: Float,
    targetX: Float,
    targetY: Float,
    progress: Float,
    isCircleEntry: Boolean,
    arcDipPx: Float,
): Offset {
    val p = progress.coerceIn(0f, 1f)
    val axisP = FluidMorphCurve.transform(p)
    val bell = sin(PI.toFloat() * axisP).coerceIn(0f, 1f)
    val bowX = if (isCircleEntry) -arcDipPx * 0.14f * bell else arcDipPx * 0.18f * bell
    val bowY = -arcDipPx * 0.16f * bell
    return Offset(
        x = lerpFloat(startX, targetX, axisP) + bowX,
        y = lerpFloat(startY, targetY, axisP) + bowY,
    )
}

internal fun isMeasuredRectValidForScreen(
    rect: Rect?,
    screenWidthPx: Float,
    screenHeightPx: Float
): Boolean {
    if (rect == null) return false
    return rect.width > 4f &&
        rect.height > 4f &&
        rect.left >= -4f &&
        rect.top >= -4f &&
        rect.right <= screenWidthPx + 4f &&
        rect.bottom <= screenHeightPx + 4f
}

/** Keeps frosted dock Haze blur continuously active through mid-drag [0..0.48] and fades after PlayerScreen backdrop reaches full opacity [0.48..0.78]. */
internal fun computeDockGlassAlpha(progress: Float): Float {
    val enter = phaseProgress(progress, 0f, 0.06f)
    val exit = 1f - phaseProgress(progress, 0.48f, 0.78f)
    return (enter * exit).coerceIn(0f, 1f)
}

/** Ensures Circle entry always starts from a square circle rect even if bounds were sampled mid-pill-transition. */
internal fun resolveMorphStartRect(
    measured: Rect?,
    mode: MiniPlayerEntryMode,
    screenWidthPx: Float,
    screenHeightPx: Float,
    collapsedTopPx: Float,
    horizontalMarginPx: Float,
    circleSizePx: Float,
    spacingPx: Float
): Rect {
    if (isMeasuredRectValidForScreen(measured, screenWidthPx, screenHeightPx)) {
        val m = measured!!
        if (mode == MiniPlayerEntryMode.CIRCLE && m.width > m.height * 1.15f) {
            return Rect(
                left = (m.right - m.height).coerceAtLeast(0f),
                top = m.top,
                right = m.right,
                bottom = m.bottom
            )
        }
        return m
    }
    return computeMiniPlayerStartRect(
        mode = mode,
        screenWidthPx = screenWidthPx,
        collapsedTopPx = collapsedTopPx,
        horizontalMarginPx = horizontalMarginPx,
        circleSizePx = circleSizePx,
        spacingPx = spacingPx,
        dockExpandFrac = if (mode == MiniPlayerEntryMode.CIRCLE) 0f else 1f
    )
}

/** Smoothly crossfades SharedMorphControlsLayer into PlayerScreen's marquee/controls over [0.84..0.96]. */
internal fun computeMorphControlsHandoff(progress: Float): Float =
    phaseProgress(progress, 0.84f, 0.96f)

/**
 * Holds SharedMorphControlsLayer solid while PlayerScreen's aligned controls ramp up [0.84..0.96],
 * then dissolves cleanly over [0.91..0.97] so overlapping white buttons never suffer a brightness dip.
 */
internal fun computeMorphControlsDeckFadeOut(progress: Float): Float =
    (1f - phaseProgress(progress, 0.91f, 0.97f)).coerceIn(0f, 1f)

internal fun computeMiniPlayerStartRect(
    mode: MiniPlayerEntryMode,
    screenWidthPx: Float,
    collapsedTopPx: Float,
    horizontalMarginPx: Float,
    circleSizePx: Float,
    spacingPx: Float,
    dockExpandFrac: Float
): Rect {
    val totalBarWidth = (screenWidthPx - 2f * horizontalMarginPx).coerceAtLeast(circleSizePx)
    val pillWidth = (totalBarWidth - spacingPx - circleSizePx).coerceAtLeast(circleSizePx)
    val circleLeft = screenWidthPx - horizontalMarginPx - circleSizePx
    val pillLeft = horizontalMarginPx + circleSizePx + spacingPx

    return when (mode) {
        MiniPlayerEntryMode.PILL_FULL_WIDTH -> {
            Rect(
                left = horizontalMarginPx,
                top = collapsedTopPx,
                right = horizontalMarginPx + totalBarWidth,
                bottom = collapsedTopPx + circleSizePx
            )
        }
        MiniPlayerEntryMode.CIRCLE, MiniPlayerEntryMode.PILL_WITH_TABS -> {
            val f = dockExpandFrac.coerceIn(0f, 1f)
            val left = lerpFloat(circleLeft, pillLeft, f)
            val width = lerpFloat(circleSizePx, pillWidth, f)
            Rect(
                left = left,
                top = collapsedTopPx,
                right = left + width,
                bottom = collapsedTopPx + circleSizePx
            )
        }
    }
}

internal fun computeMorphedContainerGeometry(
    startRect: Rect,
    entryMode: MiniPlayerEntryMode,
    screenWidthPx: Float,
    screenHeightPx: Float,
    progress: Float
): MorphedContainerGeometry {
    val p = progress.coerceIn(0f, 1f)
    val startRadius = startRect.height * 0.5f

    return if (entryMode == MiniPlayerEntryMode.CIRCLE) {
        // Expand horizontally and vertically with the exact same FluidMorphCurve progression so the orb blooms evenly in both axes
        val axisP = FluidMorphCurve.transform(p)
        val left = lerpFloat(startRect.left, 0f, axisP)
        val top = lerpFloat(startRect.top, 0f, axisP)
        val right = lerpFloat(startRect.right, screenWidthPx, axisP)
        val bottom = lerpFloat(startRect.bottom, screenHeightPx, axisP)
        // Preserve organic liquid orb rounding smoothly until screen-edge flush
        val radiusFactor = (1f - phaseProgress(p, 0.56f, 1f)).pow(1.25f).coerceIn(0f, 1f)
        val cornerRadius = lerpFloat(0f, startRadius, radiusFactor)
        MorphedContainerGeometry(
            left = left,
            top = top,
            width = (right - left).coerceAtLeast(1f),
            height = (bottom - top).coerceAtLeast(1f),
            cornerRadiusPx = cornerRadius
        )
    } else {
        // Horizontal capsule glides cleanly to screen width while height unfolds fluidly upward
        val easedX = FluidMorphCurve.transform(phaseProgress(p, 0f, 0.82f))
        val easedY = FluidMorphCurve.transform(p)
        val left = lerpFloat(startRect.left, 0f, easedX)
        val top = lerpFloat(startRect.top, 0f, easedY)
        val right = lerpFloat(startRect.right, screenWidthPx, easedX)
        val bottom = lerpFloat(startRect.bottom, screenHeightPx, easedY)
        val radiusFactor = (1f - phaseProgress(p, 0.25f, 0.92f)).pow(1.25f).coerceIn(0f, 1f)
        val cornerRadius = lerpFloat(0f, startRadius, radiusFactor)
        MorphedContainerGeometry(
            left = left,
            top = top,
            width = (right - left).coerceAtLeast(1f),
            height = (bottom - top).coerceAtLeast(1f),
            cornerRadiusPx = cornerRadius
        )
    }
}

internal fun computeComfortableDragTravelPx(
    screenHeightPx: Float,
    density: Float,
    isLandscape: Boolean
): Float {
    val safeDensity = density.coerceAtLeast(1f)
    val minPx = (if (isLandscape) 240f else 340f) * safeDensity
    val maxPx = (if (isLandscape) 440f else 660f) * safeDensity
    val fraction = if (isLandscape) 0.80f else 0.72f
    return (screenHeightPx * fraction).coerceIn(minPx.coerceAtMost(maxPx), maxPx)
}

internal fun computeWeightedDragProgress(
    startProgress: Float,
    dragDeltaPx: Float,
    dragTravelPx: Float,
): Float {
    val safeTravel = dragTravelPx.coerceAtLeast(180f)
    val linearTarget = (startProgress + (-dragDeltaPx / safeTravel)).coerceIn(0f, 1f)
    val move = linearTarget - startProgress
    val absMove = abs(move)
    if (absMove < 1e-4f) return startProgress
    val maxSpan = if (move > 0f) (1f - startProgress) else startProgress
    if (maxSpan <= 1e-4f) return linearTarget
    // Viscous anchor resistance like Slide-to-Power-Off: heavier initially, silky glide toward commit.
    val u = (absMove / maxSpan).coerceIn(0f, 1f)
    val weightedU = u * (0.68f + 0.32f * u)
    return (startProgress + sign(move) * maxSpan * weightedU).coerceIn(0f, 1f)
}

internal fun shouldExpandOnRelease(
    progress: Float,
    velocityY: Float,
    startedExpanded: Boolean
): Boolean {
    if (velocityY < -850f) return true
    if (velocityY > 850f) return false
    return if (startedExpanded) progress > 0.68f else progress > 0.32f
}

internal fun computeMorphSettleDurationMs(
    startProgress: Float,
    targetProgress: Float,
    velocityY: Float = 0f,
): Int {
    val remaining = abs(targetProgress - startProgress).coerceIn(0f, 1f)
    if (remaining < 0.005f) return 0
    val speedBoost = (abs(velocityY) / 4800f).coerceIn(0f, 0.28f)
    return (400f * remaining * (1f - speedBoost)).roundToInt().coerceIn(220, 420)
}

@Stable
class PlayerTargetCoordinates {
    var artworkRect by mutableStateOf(Rect.Zero)
    var artworkCornerRadiusPx by mutableFloatStateOf(0f)
    var titleTopLeft by mutableStateOf(Offset.Zero)
    var titleWidthPx by mutableFloatStateOf(0f)
    var artistTopLeft by mutableStateOf(Offset.Zero)
    var controlsCenterY by mutableFloatStateOf(0f)
    var previousCenterX by mutableFloatStateOf(0f)
    var playPauseCenterX by mutableFloatStateOf(0f)
    var nextCenterX by mutableFloatStateOf(0f)
    var progressTrackRect by mutableStateOf(Rect.Zero)
}

@Stable
class PlayerMorphController {
    val expansionProgress = Animatable(0f)
    private var liveDragProgress by mutableFloatStateOf(0f)
    private var dragAnchorProgress by mutableFloatStateOf(0f)
    var isDragging by mutableStateOf(false)
    var isMiniPressed by mutableStateOf(false)
    var activeEntryMode by mutableStateOf(MiniPlayerEntryMode.CIRCLE)
    var startedExpandedOnDrag by mutableStateOf(false)
    var isCollapsingToDock by mutableStateOf(false)
        private set

    private var activeAnimJob: kotlinx.coroutines.Job? = null

    private fun morphTweenSpec(
        startProgress: Float,
        targetProgress: Float,
        velocityY: Float = 0f,
        isPullbackCancel: Boolean = false,
    ) = tween<Float>(
        durationMillis = computeMorphSettleDurationMs(startProgress, targetProgress, velocityY),
        easing = if (isPullbackCancel) PullbackMorphCurve else FluidMorphCurve,
    )

    val currentProgress: Float
        get() = if (isDragging) liveDragProgress else expansionProgress.value

    val isVisible: Boolean by derivedStateOf {
        isDragging || expansionProgress.isRunning || currentProgress > 0.002f
    }

    val isExpandedSettled: Boolean by derivedStateOf {
        !isDragging && (!expansionProgress.isRunning || currentProgress > 0.985f) && currentProgress > 0.96f
    }

    fun expand(scope: CoroutineScope, entryMode: MiniPlayerEntryMode) {
        val startVal = currentProgress
        if (!isVisible || startVal < 0.35f) {
            activeEntryMode = entryMode
        }
        val wasDragging = isDragging
        isMiniPressed = false
        isDragging = false
        isCollapsingToDock = false
        activeAnimJob?.cancel()
        activeAnimJob = scope.launch {
            if (wasDragging) expansionProgress.snapTo(startVal)
            expansionProgress.animateTo(
                targetValue = 1f,
                animationSpec = morphTweenSpec(startVal, 1f),
            )
        }
    }

    fun collapse(scope: CoroutineScope) {
        val startVal = currentProgress
        val wasDragging = isDragging
        isMiniPressed = false
        isDragging = false
        isCollapsingToDock = true
        activeAnimJob?.cancel()
        activeAnimJob = scope.launch {
            if (wasDragging) expansionProgress.snapTo(startVal)
            expansionProgress.animateTo(
                targetValue = 0f,
                animationSpec = morphTweenSpec(startVal, 0f),
            )
            isCollapsingToDock = false
        }
    }

    fun snapCollapsed(scope: CoroutineScope) {
        liveDragProgress = 0f
        isMiniPressed = false
        isDragging = false
        isCollapsingToDock = true
        activeAnimJob?.cancel()
        activeAnimJob = scope.launch {
            expansionProgress.snapTo(0f)
            isCollapsingToDock = false
        }
    }

    fun startDrag(entryMode: MiniPlayerEntryMode, fromExpanded: Boolean) {
        val startVal = currentProgress
        dragAnchorProgress = startVal
        liveDragProgress = startVal
        if (!fromExpanded && startVal < 0.35f) {
            activeEntryMode = entryMode
        }
        activeAnimJob?.cancel()
        activeAnimJob = null
        isCollapsingToDock = false
        startedExpandedOnDrag = fromExpanded
        isDragging = true
        isMiniPressed = false
    }

    fun dragByDelta(deltaFromStartPx: Float, dragTravelPx: Float) {
        liveDragProgress = computeWeightedDragProgress(
            startProgress = dragAnchorProgress,
            dragDeltaPx = deltaFromStartPx,
            dragTravelPx = dragTravelPx,
        )
    }

    fun dragTo(targetProgress: Float, @Suppress("UNUSED_PARAMETER") scope: CoroutineScope? = null) {
        liveDragProgress = targetProgress.coerceIn(0f, 1f)
    }

    fun releaseDrag(velocityY: Float, scope: CoroutineScope, @Suppress("UNUSED_PARAMETER") dragTravelPx: Float = 800f) {
        val current = if (isDragging) liveDragProgress else expansionProgress.value
        val target = if (shouldExpandOnRelease(current, velocityY, startedExpandedOnDrag)) 1f else 0f
        val isPullbackCancel = (startedExpandedOnDrag && target >= 0.5f) || (!startedExpandedOnDrag && target < 0.5f)
        isMiniPressed = false
        isCollapsingToDock = target < 0.5f
        activeAnimJob?.cancel()
        activeAnimJob = scope.launch {
            expansionProgress.snapTo(current)
            isDragging = false
            expansionProgress.animateTo(
                targetValue = target,
                animationSpec = morphTweenSpec(current, target, velocityY, isPullbackCancel = isPullbackCancel),
            )
            isCollapsingToDock = false
        }
    }
}

@Composable
fun rememberPlayerMorphController(): PlayerMorphController {
    return remember { PlayerMorphController() }
}

@Composable
fun rememberDominantAlbumColor(artworkUri: String?): Color {
    val context = LocalContext.current
    var targetColor by remember { mutableStateOf(Color(0xFF7C8CFF)) }

    LaunchedEffect(artworkUri) {
        if (!artworkUri.isNullOrBlank()) {
            val colors = extractMeshColors(context, artworkUri)
            if (colors != null && colors.isNotEmpty()) {
                targetColor = colors[0]
            }
        } else {
            targetColor = Color(0xFF7C8CFF)
        }
    }

    val animated by animateColorAsState(
        targetValue = targetColor,
        animationSpec = tween(durationMillis = 450, easing = FastOutSlowInEasing),
        label = "dominant_album_glow"
    )
    return animated
}

@Composable
fun rememberMorphAccentPair(artworkUri: String?): Pair<Color, Color> {
    val context = LocalContext.current
    var primaryTarget by remember { mutableStateOf(Color(0xFF7C8CFF)) }
    var secondaryTarget by remember { mutableStateOf(Color(0xFFB4C5FF)) }

    LaunchedEffect(artworkUri) {
        if (!artworkUri.isNullOrBlank()) {
            val colors = extractMeshColors(context, artworkUri)
            if (colors != null && colors.isNotEmpty()) {
                primaryTarget = colors[0]
                secondaryTarget = colors.getOrElse(1) { colors[0] }
            }
        } else {
            primaryTarget = Color(0xFF7C8CFF)
            secondaryTarget = Color(0xFFB4C5FF)
        }
    }

    val animatedPrimary by animateColorAsState(
        targetValue = primaryTarget,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "morph_primary_accent"
    )
    val animatedSecondary by animateColorAsState(
        targetValue = secondaryTarget,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "morph_secondary_accent"
    )
    return animatedPrimary to animatedSecondary
}
