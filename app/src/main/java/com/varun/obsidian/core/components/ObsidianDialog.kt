package com.varun.obsidian.core.components

import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.Dp
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add

import androidx.compose.ui.draw.blur

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.lerp

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import dev.chrisbanes.haze.HazeState

internal data class DialogLayoutMetrics(
    val maxHeightDp: Float,
    val isCompact: Boolean,
    val cardPadHorizontalDp: Float,
    val cardPadVerticalDp: Float,
    val titleFontSizeSp: Float,
    val titleBottomPadDp: Float,
    val contentBottomPadDp: Float
)

internal fun computeDialogLayoutMetrics(
    availableHeightDp: Float,
    hasMessageOrContent: Boolean,
    showButtons: Boolean
): DialogLayoutMetrics {
    val isCompact = availableHeightDp < 290f
    return DialogLayoutMetrics(
        maxHeightDp = (availableHeightDp * 0.94f).coerceAtLeast(100f),
        isCompact = isCompact,
        cardPadHorizontalDp = if (isCompact) 20f else 24f,
        cardPadVerticalDp = if (isCompact) 12f else 24f,
        titleFontSizeSp = if (isCompact) 17f else 20f,
        titleBottomPadDp = if (isCompact) 6f else if (hasMessageOrContent) 12f else 24f,
        contentBottomPadDp = if (!showButtons) 0f else if (isCompact) 6f else 24f
    )
}

@OptIn(ExperimentalAnimationApi::class)
@Composable
fun ObsidianDialog(
    onDismissRequest: () -> Unit,
    title: String? = null,
    message: String? = null,
    confirmText: String = "Confirm",
    dismissText: String = "Cancel",
    onConfirm: () -> Unit = {},
    isDestructive: Boolean = false,
    cancelButtonRed: Boolean = false,
    showButtons: Boolean = true,
    visible: Boolean = true,
    modifier: Modifier = Modifier.fillMaxWidth(0.85f),
    originOffset: Offset? = null,
    useDialogWindow: Boolean = true,
    hazeState: HazeState? = null,
    containerColor: Color? = null,
    borderColor: Color? = Color.White.copy(alpha = 0.15f),
    disableInternalAnimation: Boolean = false,
    scrollableContent: Boolean = false,
    liquidSourceBounds: androidx.compose.ui.geometry.Rect? = null,
    liquidAnchorEdge: LiquidAnchorEdge = LiquidAnchorEdge.BOTTOM_CENTER,
    onLiquidTriggerAlpha: ((Float) -> Unit)? = null,
    liquidTriggerContent: (@Composable () -> Unit)? = null,
    content: @Composable (ColumnScope.() -> Unit)? = null
) {
    var isVisible by remember { mutableStateOf(false) }
    LaunchedEffect(visible) { isVisible = visible }
    val config = LocalConfiguration.current
    val isLandscape = config.screenWidthDp > config.screenHeightDp

    // Inner dialog card composable supporting dynamic corner radius, blur, and alpha
    val dialogInnerCard: @Composable (
        blurRadius: Float,
        contentScale: Float,
        cornerRadius: androidx.compose.ui.unit.Dp,
        contentAlpha: Float,
        availableHeightDp: Float,
        drawCardSurface: Boolean,
    ) -> Unit = { blurRadius, contentScale, cornerRadius, contentAlpha, availableHeightDp, drawCardSurface ->
        val cardShape = RoundedCornerShape(cornerRadius)
        val metrics = computeDialogLayoutMetrics(
            availableHeightDp = availableHeightDp,
            hasMessageOrContent = message != null || content != null,
            showButtons = showButtons
        )
        Box(
            modifier = modifier
                .then(if (isLandscape) Modifier.widthIn(max = 520.dp) else Modifier)
                .heightIn(max = metrics.maxHeightDp.dp)
                .then(
                    if (drawCardSurface) {
                        Modifier
                            .graphicsLayer {
                                scaleX = contentScale
                                scaleY = contentScale
                                alpha = contentAlpha
                            }
                            .clip(cardShape)
                            .then(
                                if (containerColor != null) {
                                    Modifier
                                        .background(containerColor)
                                        .then(if (borderColor != null) Modifier.border(1.dp, borderColor, cardShape) else Modifier)
                                } else if (hazeState != null && !useDialogWindow) {
                                    Modifier.obsidianGlassEffect(hazeState, cardShape, 80.dp)
                                } else {
                                    Modifier
                                        .background(Color(0xFF1E2028).copy(alpha = 0.92f))
                                        .then(if (borderColor != null) Modifier.border(1.dp, borderColor, cardShape) else Modifier)
                                }
                            )
                    } else {
                        Modifier
                    }
                )
                .padding(horizontal = metrics.cardPadHorizontalDp.dp, vertical = metrics.cardPadVerticalDp.dp)
                .animateContentSize(animationSpec = spring(dampingRatio = 0.8f, stiffness = 300f))
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (drawCardSurface) {
                            Modifier.graphicsLayer {
                                alpha = contentAlpha
                                if (blurRadius > 0.1f && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                                    renderEffect = android.graphics.RenderEffect.createBlurEffect(
                                        blurRadius, blurRadius, android.graphics.Shader.TileMode.CLAMP
                                    ).asComposeRenderEffect()
                                }
                            }
                        } else {
                            Modifier
                        }
                    )
            ) {
                if (title != null) {
                    androidx.compose.animation.AnimatedContent(
                        targetState = title,
                        transitionSpec = { androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(300)) togetherWith androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(300)) },
                        label = "dialogTitle"
                    ) { targetTitle ->
                        Text(
                            text = targetTitle,
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = metrics.titleFontSizeSp.sp
                        ),
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(bottom = metrics.titleBottomPadDp.dp)
                    )
                    }
                }
                
                if (message != null) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 15.sp,
                            lineHeight = 22.sp
                        ),
                        color = Color.White.copy(alpha = 0.7f),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(bottom = if (metrics.isCompact) 10.dp else 24.dp)
                    )
                }

                if (content != null) {
                    Column(modifier = Modifier
                        .padding(bottom = metrics.contentBottomPadDp.dp)
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .then(if (scrollableContent) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                    ) {
                        content()
                    }
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = showButtons,
                    enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(300)) + androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(300)),
                    exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(300)) + androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(300))
                ) {
                    val buttonHeightModifier = if (metrics.isCompact) Modifier.heightIn(max = 38.dp) else Modifier
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        if (cancelButtonRed) {
                            io.github.alexzhirkevich.cupertino.CupertinoButton(
                                onClick = onDismissRequest,
                                modifier = buttonHeightModifier.background(Color(0xFFFF453A), RoundedCornerShape(12.dp)),
                                colors = io.github.alexzhirkevich.cupertino.CupertinoButtonDefaults.plainButtonColors()
                            ) {
                                Text(
                                    text = dismissText,
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                                    color = Color.Black
                                )
                            }
                        } else {
                            io.github.alexzhirkevich.cupertino.CupertinoButton(
                                onClick = onDismissRequest,
                                modifier = buttonHeightModifier,
                                colors = io.github.alexzhirkevich.cupertino.CupertinoButtonDefaults.plainButtonColors()
                            ) {
                                Text(
                                    text = dismissText,
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                                    color = if (containerColor == Color.Black) Color.White.copy(alpha = 0.72f) else Color.Unspecified
                                )
                            }
                        }
                        io.github.alexzhirkevich.cupertino.CupertinoButton(
                            onClick = {
                                onConfirm()
                                onDismissRequest()
                            },
                            modifier = buttonHeightModifier,
                            colors = io.github.alexzhirkevich.cupertino.CupertinoButtonDefaults.plainButtonColors()
                        ) {
                            Text(
                                text = confirmText,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = if (isDestructive) Color(0xFFFF453A) else Color.White
                            )
                        }
                    }
                }
            }
        }
    }

    if (useDialogWindow) {
        var isDialogWindowPresent by remember { mutableStateOf(visible) }
        LaunchedEffect(visible) {
            if (visible) isDialogWindowPresent = true
            else {
                kotlinx.coroutines.delay(350)
                isDialogWindowPresent = false
            }
        }
        
        if (isDialogWindowPresent) {
            val view = LocalView.current
            androidx.compose.runtime.SideEffect {
                val window = (view.parent as? DialogWindowProvider)?.window
                if (window != null) {
                    window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                        window.setBackgroundBlurRadius(80)
                    }
                }
            }
            Dialog(
                onDismissRequest = onDismissRequest,
                properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .safeDrawingPadding()
                        .imePadding()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = visible,
                            onClick = onDismissRequest
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    val availableHeightDp = maxHeight.value
                    Box(
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {}
                        )
                    ) {
                        AnimatedVisibility(
                            visible = isVisible,
                            enter = fadeIn(tween(280)),
                            exit = fadeOut(tween(220))
                        ) {
                            val blurRadius by this@AnimatedVisibility.transition.animateFloat(
                                transitionSpec = { spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow) },
                                label = "BlurRadius"
                            ) { state -> if (state == EnterExitState.Visible) 0f else 20f }

                            val contentScale by this@AnimatedVisibility.transition.animateFloat(
                                transitionSpec = { spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMediumLow) },
                                label = "Scale"
                            ) { state -> if (state == EnterExitState.Visible) 1f else 0.90f }

                            val contentAlpha by this@AnimatedVisibility.transition.animateFloat(
                                transitionSpec = {
                                    if (targetState == EnterExitState.Visible) tween(280, easing = FastOutSlowInEasing)
                                    else tween(200, easing = FastOutLinearInEasing)
                                },
                                label = "Alpha"
                            ) { state -> if (state == EnterExitState.Visible) 1f else 0f }

                            dialogInnerCard(blurRadius, contentScale, 32.dp, contentAlpha, availableHeightDp, true)
                        }
                    }
                }
            }
        }
    } else if (liquidSourceBounds != null && !liquidSourceBounds.isEmpty) {
        LiquidPopupOverlay(
            visible = visible,
            sourceBounds = liquidSourceBounds,
            anchorEdge = liquidAnchorEdge,
            onDismissRequest = onDismissRequest,
            hazeState = hazeState,
            containerColor = containerColor,
            borderColor = borderColor,
            maxCornerRadius = 32.dp,
            onTriggerAlphaChanged = onLiquidTriggerAlpha,
            triggerContent = liquidTriggerContent,
        ) { availableHeightDp ->
            dialogInnerCard(0f, 1f, 32.dp, 1f, availableHeightDp, false)
        }
    } else {
        // Full-screen overlay with dim backdrop & smooth iOS spring animations
        AnimatedVisibility(
            visible = isVisible,
            enter = fadeIn(tween(280)),
            exit = fadeOut(tween(220))
        ) {
            val blurRadius by this@AnimatedVisibility.transition.animateFloat(
                transitionSpec = { spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow) },
                label = "BlurRadius"
            ) { state -> if (state == EnterExitState.Visible) 0f else 20f }

            val contentScale by this@AnimatedVisibility.transition.animateFloat(
                transitionSpec = { spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMediumLow) },
                label = "Scale"
            ) { state -> if (state == EnterExitState.Visible) 1f else 0.90f }

            val contentAlpha by this@AnimatedVisibility.transition.animateFloat(
                transitionSpec = {
                    if (targetState == EnterExitState.Visible) tween(280, easing = FastOutSlowInEasing)
                    else tween(200, easing = FastOutLinearInEasing)
                },
                label = "Alpha"
            ) { state -> if (state == EnterExitState.Visible) 1f else 0f }

            val targetBackdropAlpha = if (hazeState != null) 0.35f else 0.55f
            val backdropAlpha by this@AnimatedVisibility.transition.animateFloat(
                transitionSpec = {
                    if (targetState == EnterExitState.Visible) tween(280, easing = LinearOutSlowInEasing)
                    else tween(220, easing = FastOutLinearInEasing)
                },
                label = "BackdropAlpha"
            ) { state -> if (state == EnterExitState.Visible) targetBackdropAlpha else 0f }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = visible,
                        onClick = onDismissRequest
                    ),
                contentAlignment = Alignment.Center
            ) {
                // Dim backdrop
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = backdropAlpha))
                )

                // Popup container
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .safeDrawingPadding()
                        .imePadding(),
                    contentAlignment = Alignment.Center
                ) {
                    val availableHeightDp = maxHeight.value
                    Box(
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {}
                        )
                    ) {
                        dialogInnerCard(blurRadius, contentScale, 32.dp, contentAlpha, availableHeightDp, true)
                    }
                }
            }
        }
    }
}
