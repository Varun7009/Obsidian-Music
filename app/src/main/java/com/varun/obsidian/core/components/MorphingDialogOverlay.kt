package com.varun.obsidian.core.components

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.platform.LocalDensity
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import com.varun.obsidian.core.ui.backdropEffect
import dev.chrisbanes.haze.HazeState

fun LayoutCoordinates.rectInRoot(): Rect = Rect(positionInRoot(), size.toSize())

enum class LiquidAnchorEdge {
    TOP_END,
    TOP_START,
    BOTTOM_CENTER,
}

internal data class LiquidBoundsSpec(
    val rect: Rect,
    val cornerRadiusPx: Float,
)

internal fun computeLiquidPopupBounds(
    source: Rect,
    target: Rect,
    origin: Offset,
    frame: NotificationFrame,
    anchorEdge: LiquidAnchorEdge,
    rtl: Boolean,
    maxCornerRadiusPx: Float,
): LiquidBoundsSpec {
    val w = lerp(source.width, target.width, frame.width).coerceAtLeast(source.width * 0.75f)
    val h = lerp(source.height, target.height, frame.height).coerceAtLeast(source.height * 0.75f)
    val clampedH = frame.height.coerceIn(0f, 1f)
    val (x, y) = when (anchorEdge) {
        LiquidAnchorEdge.TOP_END -> {
            val rawX = if (rtl) lerp(source.left, target.left, frame.width) + source.width * frame.driftX
            else lerp(source.right, target.right, frame.width) - w - source.width * frame.driftX
            val rawY = lerp(source.top, target.top, clampedH) + source.height * frame.driftY
            rawX to rawY
        }
        LiquidAnchorEdge.TOP_START -> {
            val rawX = if (rtl) lerp(source.right, target.right, frame.width) - w - source.width * frame.driftX
            else lerp(source.left, target.left, frame.width) + source.width * frame.driftX
            val rawY = lerp(source.top, target.top, clampedH) + source.height * frame.driftY
            rawX to rawY
        }
        LiquidAnchorEdge.BOTTOM_CENTER -> {
            val dirSign = if (source.center.x >= target.center.x) -1f else 1f
            val rawX = lerp(source.center.x, target.center.x, frame.width) - w / 2f +
                dirSign * source.width * frame.driftX * 0.5f
            val rawY = lerp(source.bottom, target.bottom, clampedH) - h - source.height * frame.driftY
            rawX to rawY
        }
    }
    val rect = Rect(Offset(x, y) - origin, Size(w, h))
    val radius = minOf(w / 2f, h / 2f, maxCornerRadiusPx)
    return LiquidBoundsSpec(rect = rect, cornerRadiusPx = radius)
}

// Clip a stationary panel instead of rescaling glyphs and remeasuring the list.
private class PanelClip(val rect: Rect, val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rounded(RoundRect(rect, CornerRadius(radius)))
}

@Composable
internal fun MorphingDialogOverlay(
    isExpanded: Boolean,
    onDismissRequest: () -> Unit,
    collapsedPaddingTop: Dp,
    collapsedPaddingEnd: Dp,
    panelColor: Color,
    collapsedContent: @Composable () -> Unit,
    expandedContent: @Composable () -> Unit,
) {
    var frame by remember { mutableStateOf(notificationFrame(0f, true)) }
    var mounted by remember { mutableStateOf(false) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var bell by remember { mutableStateOf(Rect.Zero) }
    var panel by remember { mutableStateOf(Rect.Zero) }

    BackHandler(enabled = isExpanded, onBack = onDismissRequest)
    LaunchedEffect(isExpanded) {
        if (!isExpanded && !mounted) return@LaunchedEffect
        mounted = true
        val from = frame
        val duration = notificationDuration(isExpanded)
        animate(0f, duration.toFloat(), animationSpec = tween(duration, easing = LinearEasing)) { ms, _ ->
            frame = notificationFrame(ms, isExpanded, from)
        }
        mounted = isExpanded
    }

    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
        if (mounted || isExpanded) {
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer { alpha = frame.width.coerceIn(0f, 1f) }
                    .background(Color.Black.copy(alpha = 0.6f))
                    .pointerInput(isExpanded) { detectTapGestures { if (isExpanded) onDismissRequest() } }
            )
            val landscape = LocalConfiguration.current.run { screenWidthDp > screenHeightDp }
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            val margins = if (landscape) {
                Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp, vertical = 12.dp)
            } else {
                Modifier.padding(start = 16.dp, top = 72.dp, end = 16.dp, bottom = 24.dp)
            }
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    val f = frame
                    val target = panel
                    val source = bell
                    alpha = if (target.isEmpty || source.isEmpty) 0f else 1f
                    if (alpha > 0f) {
                        val spec = computeLiquidPopupBounds(
                            source = source,
                            target = target,
                            origin = origin,
                            frame = f,
                            anchorEdge = LiquidAnchorEdge.TOP_END,
                            rtl = rtl,
                            maxCornerRadiusPx = 28.dp.toPx(),
                        )
                        shape = PanelClip(spec.rect, spec.cornerRadiusPx)
                        clip = true
                        shadowElevation = 24.dp.toPx() * f.width.coerceIn(0f, 1f)
                    }
                }.background(panelColor).then(margins),
                contentAlignment = Alignment.TopCenter
            ) {
                Box(
                    Modifier.onGloballyPositioned { panel = it.rectInRoot() }
                        .pointerInput(Unit) { detectTapGestures { } }
                        .graphicsLayer {
                            val focus = frame.focus
                            alpha = focus
                            // Android 7-11 retain the same fade without a CPU blur of the list.
                            val radius = 12.dp.toPx() * (1f - focus)
                            renderEffect = if (Build.VERSION.SDK_INT >= 31 && focus > 0f && radius > 0.01f)
                                BlurEffect(radius, radius, TileMode.Decal) else null
                        }
                ) { expandedContent() }
            }
        }

        val bellVisible by remember { derivedStateOf { frame.bell > 0f } }
        Box(
            Modifier.align(Alignment.TopEnd)
                .zIndex(if (bellVisible || !isExpanded) 1f else -1f)
                .padding(top = collapsedPaddingTop, end = collapsedPaddingEnd)
        ) {
            Box(
                Modifier.onGloballyPositioned { bell = it.rectInRoot() }
                    .graphicsLayer { alpha = frame.bell }
            ) { collapsedContent() }
        }
    }
}

/**
 * Full-screen Liquid morph overlay for externally anchored trigger buttons (player `+`, Queue, 3-dot).
 * Shares [notificationFrame] curves, continuous interruption carryover, stationary [PanelClip],
 * and API 31+ [BlurEffect] text reveal without duplicating physics tables.
 */
@Composable
internal fun LiquidPopupOverlay(
    visible: Boolean,
    sourceBounds: Rect,
    anchorEdge: LiquidAnchorEdge,
    onDismissRequest: () -> Unit,
    hazeState: HazeState? = null,
    containerColor: Color? = null,
    borderColor: Color? = Color.White.copy(alpha = 0.15f),
    maxCornerRadius: Dp = 32.dp,
    onTriggerAlphaChanged: ((Float) -> Unit)? = null,
    triggerContent: (@Composable () -> Unit)? = null,
    betweenScrimAndCard: (@Composable () -> Unit)? = null,
    onOverlayMountedChanged: ((Boolean) -> Unit)? = null,
    drawScrim: Boolean = true,
    onScrimAlphaChanged: ((Float) -> Unit)? = null,
    overlayZIndex: Float = 24f,
    expandedContent: @Composable (availableHeightDp: Float) -> Unit,
) {
    var frame by remember { mutableStateOf(notificationFrame(0f, true)) }
    var mounted by remember { mutableStateOf(false) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var panel by remember { mutableStateOf(Rect.Zero) }

    var triggerAlpha by remember { mutableStateOf(0f) }
    var closingPanel by remember { mutableStateOf(Rect.Zero) }
    val currentTriggerCallback by rememberUpdatedState(onTriggerAlphaChanged)
    val currentScrimAlphaCallback by rememberUpdatedState(onScrimAlphaChanged)
    val targetPanel = if (!visible && !closingPanel.isEmpty) closingPanel else panel
    val overlayOwnsTrigger = (mounted || visible) && !targetPanel.isEmpty && !sourceBounds.isEmpty
    val handoffComplete = !visible && overlayOwnsTrigger && triggerAlpha > 0f
    SideEffect {
        currentTriggerCallback?.invoke(
            when {
                !overlayOwnsTrigger -> 1f
                handoffComplete -> 1f
                else -> triggerAlpha
            }
        )
        currentScrimAlphaCallback?.invoke(if (mounted || visible) frame.width.coerceIn(0f, 1f) else 0f)
    }
    BackHandler(enabled = visible, onBack = onDismissRequest)
    // The caller can create a new lambda every recomposition. That is not
    // the end of the morph and must never make the real trigger reappear.
    DisposableEffect(Unit) {
        onDispose {
            currentTriggerCallback?.invoke(1f)
            currentScrimAlphaCallback?.invoke(0f)
        }
    }
    LaunchedEffect(visible) {
        if (!visible && !mounted) return@LaunchedEffect
        closingPanel = if (visible) Rect.Zero else panel
        mounted = true
        val from = PopupMorphSample(frame, triggerAlpha)
        val duration = notificationDuration(visible)
        animate(0f, duration.toFloat(), animationSpec = tween(duration, easing = LinearEasing)) { ms, _ ->
            val sample = popupMorphSample(ms, visible, from)
            frame = sample.frame
            triggerAlpha = sample.triggerAlpha
        }
        if (!visible) {
            panel = Rect.Zero
            closingPanel = Rect.Zero
            triggerAlpha = 0f
        }
        mounted = visible
    }

    if (mounted || visible) {
        val currentMountedCallback by rememberUpdatedState(onOverlayMountedChanged)
        DisposableEffect(Unit) {
            currentMountedCallback?.invoke(true)
            onDispose { currentMountedCallback?.invoke(false) }
        }
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val density = LocalDensity.current
        val scrimMaxAlpha = if (hazeState != null) 0.45f else 0.60f
        // Keep HazeStyle blur constant so Compose never rebuilds GPU blur shaders mid-morph;
        // glass surface tint interpolates in Draw Phase between the real pill and dialog glass.
        val unifiedGlassStyle = remember {
            HazeStyle(
                blurRadius = 24.dp,
                backgroundColor = Color.Transparent,
                tint = HazeTint(Color.Transparent),
                noiseFactor = 0f,
            )
        }
        // Match the exact composite fill of PlayerScreen's whiteGlassEffect buttons
        // (Color.Black 0.30 + Color.Black 0.26 = Color.Black 0.482) so closing never flashes white.
        val pillStartFill = Color.Black.copy(alpha = 0.482f)
        val dialogEndFill = containerColor ?: if (hazeState != null) {
            Color(0xFF0F1117).copy(alpha = 0.44f)
        } else {
            Color(0xFF1E2028).copy(alpha = 0.92f)
        }
        Box(Modifier.fillMaxSize().zIndex(overlayZIndex).onGloballyPositioned { origin = it.positionInRoot() }) {
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer { alpha = if (drawScrim) frame.width.coerceIn(0f, 1f) else 1f }
                    .then(
                        if (drawScrim) {
                            Modifier.background(Color.Black.copy(alpha = scrimMaxAlpha))
                        } else {
                            Modifier
                        }
                    )
                    .then(
                        if (visible) {
                            Modifier.pointerInput(Unit) { detectTapGestures { onDismissRequest() } }
                        } else {
                            Modifier
                        }
                    )
            )
            val surfaceModifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val f = frame
                    val target = targetPanel
                    val source = sourceBounds
                    val openFraction = f.width.coerceIn(0f, 1f)
                    alpha = when {
                        target.isEmpty || source.isEmpty -> 0f
                        handoffComplete -> 0f
                        else -> 1f - triggerAlpha
                    }
                    if (alpha > 0f) {
                        val spec = computeLiquidPopupBounds(
                            source = source,
                            target = target,
                            origin = origin,
                            frame = f,
                            anchorEdge = anchorEdge,
                            rtl = rtl,
                            maxCornerRadiusPx = maxCornerRadius.toPx(),
                        )
                        shape = PanelClip(spec.rect, spec.cornerRadiusPx)
                        clip = true
                        shadowElevation = 24.dp.toPx() * openFraction * openFraction
                    }
                }
                .then(
                    if (containerColor == null && hazeState != null) {
                        Modifier.backdropEffect(state = hazeState, style = unifiedGlassStyle)
                    } else {
                        Modifier
                    }
                )
                .drawWithContent {
                    val target = targetPanel
                    val source = sourceBounds
                    if (!target.isEmpty && !source.isEmpty) {
                        val openFraction = frame.width.coerceIn(0f, 1f)
                        val spec = computeLiquidPopupBounds(
                            source = source,
                            target = target,
                            origin = origin,
                            frame = frame,
                            anchorEdge = anchorEdge,
                            rtl = rtl,
                            maxCornerRadiusPx = maxCornerRadius.toPx(),
                        )
                        val r = CornerRadius(spec.cornerRadiusPx, spec.cornerRadiusPx)
                        val animatedFill = lerpColor(pillStartFill, dialogEndFill, openFraction)
                        drawRoundRect(
                            color = animatedFill,
                            topLeft = spec.rect.topLeft,
                            size = spec.rect.size,
                            cornerRadius = r,
                        )
                        drawContent()
                        if (borderColor != null && openFraction > 0.04f) {
                            val strokeColor = lerpColor(
                                Color.Transparent,
                                if (containerColor == null && hazeState != null) Color.White.copy(alpha = 0.16f) else borderColor,
                                openFraction,
                            ).let { it.copy(alpha = it.alpha * (openFraction / 0.15f).coerceIn(0f, 1f)) }
                            drawRoundRect(
                                color = strokeColor,
                                topLeft = spec.rect.topLeft,
                                size = spec.rect.size,
                                cornerRadius = r,
                                style = Stroke(width = 1.dp.toPx()),
                            )
                        }
                    } else {
                        drawContent()
                    }
                }

            if (betweenScrimAndCard != null) {
                Box(Modifier.fillMaxSize().zIndex(0.5f)) {
                    betweenScrimAndCard()
                }
            }

            BoxWithConstraints(
                modifier = Modifier.zIndex(1f).then(surfaceModifier).safeDrawingPadding().imePadding(),
                contentAlignment = Alignment.Center,
            ) {
                val availableHeightDp = maxHeight.value
                Box(
                    Modifier.onGloballyPositioned { panel = it.rectInRoot() }
                        .pointerInput(Unit) { detectTapGestures { } }
                        .graphicsLayer {
                            val focus = frame.focus
                            alpha = focus
                            val radius = 12.dp.toPx() * (1f - focus)
                            renderEffect = if (Build.VERSION.SDK_INT >= 31 && focus > 0f && radius > 0.01f)
                                BlurEffect(radius, radius, TileMode.Decal) else null
                        }
                ) {
                    expandedContent(availableHeightDp)
                }
            }

            if (triggerContent != null && overlayOwnsTrigger && !handoffComplete && frame.bell > 0f) {
                Box(
                    modifier = Modifier
                        .zIndex(2f)
                        .graphicsLayer {
                            val spec = computeLiquidPopupBounds(
                                source = sourceBounds,
                                target = targetPanel,
                                origin = origin,
                                frame = frame,
                                anchorEdge = anchorEdge,
                                rtl = rtl,
                                maxCornerRadiusPx = maxCornerRadius.toPx(),
                            )
                            translationX = spec.rect.center.x - sourceBounds.width / 2f
                            translationY = spec.rect.center.y - sourceBounds.height / 2f
                            alpha = frame.bell * (1f - triggerAlpha)
                        }
                        .size(with(density) { sourceBounds.width.toDp() }, with(density) { sourceBounds.height.toDp() }),
                    contentAlignment = Alignment.Center,
                ) {
                    triggerContent()
                }
            }
        }
    }
}
