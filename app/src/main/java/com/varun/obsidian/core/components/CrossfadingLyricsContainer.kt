package com.varun.obsidian.core.components

import android.os.Build
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * Renders two alternating lyric slots (Ping-Pong double buffer) during crossfade transitions.
 * Eliminates spatial collision, layout recalculation flicker, and scroll resets.
 * The active song is never moved from its slot mid-playback.
 */
@Composable
fun CrossfadingLyricsContainer(
    isTransitioning: Boolean,
    progress: Float,
    activeSlot: Int = 0,
    slot0Content: @Composable () -> Unit,
    slot1Content: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    val screenWidthPx = with(LocalDensity.current) { screenWidth.toPx() }
    val density = LocalDensity.current

    val p = if (isTransitioning) progress.coerceIn(0f, 1f) else 1f
    val easedP = FastOutSlowInEasing.transform(p)

    // Outgoing kinematics: drifts left, recedes in scale, tilts away in 3D, blurs heavily, and fades
    val outgoingTx = -easedP * (screenWidthPx * 0.5f)
    val outgoingScale = 1f - (0.15f * easedP)
    val outgoingRotY = -15f * easedP
    val outgoingAlpha = if (isTransitioning) (1f - (easedP * 1.5f)).coerceIn(0f, 1f) else 0f
    val outgoingBlur = (easedP * 24f).coerceIn(0f, 24f)

    // Incoming kinematics: drifts in from right, emerges in scale, tilts forward in 3D, unblurs, and fades in
    val incomingTx = if (isTransitioning) (1f - easedP) * (screenWidthPx * 0.5f) else 0f
    val incomingScale = if (isTransitioning) 0.85f + (0.15f * easedP) else 1f
    val incomingRotY = if (isTransitioning) 15f * (1f - easedP) else 0f
    val incomingAlpha = if (isTransitioning) ((easedP - 0.1f) / 0.9f).coerceIn(0f, 1f) else 1f
    val incomingBlur = if (isTransitioning) ((1f - easedP) * 24f).coerceIn(0f, 24f) else 0f

    // Determine which slot is outgoing and which is incoming based on activeSlot
    val slot0IsOutgoing = (activeSlot == 0)

    val slot0Alpha = if (isTransitioning) {
        if (slot0IsOutgoing) outgoingAlpha else incomingAlpha
    } else {
        if (activeSlot == 0) 1f else 0f
    }
    val slot0Tx = if (isTransitioning) {
        if (slot0IsOutgoing) outgoingTx else incomingTx
    } else 0f
    val slot0Scale = if (isTransitioning) {
        if (slot0IsOutgoing) outgoingScale else incomingScale
    } else 1f
    val slot0RotY = if (isTransitioning) {
        if (slot0IsOutgoing) outgoingRotY else incomingRotY
    } else 0f
    val slot0Blur = if (isTransitioning) {
        if (slot0IsOutgoing) outgoingBlur else incomingBlur
    } else 0f

    val slot1Alpha = if (isTransitioning) {
        if (slot0IsOutgoing) incomingAlpha else outgoingAlpha
    } else {
        if (activeSlot == 1) 1f else 0f
    }
    val slot1Tx = if (isTransitioning) {
        if (slot0IsOutgoing) incomingTx else outgoingTx
    } else 0f
    val slot1Scale = if (isTransitioning) {
        if (slot0IsOutgoing) incomingScale else outgoingScale
    } else 1f
    val slot1RotY = if (isTransitioning) {
        if (slot0IsOutgoing) incomingRotY else outgoingRotY
    } else 0f
    val slot1Blur = if (isTransitioning) {
        if (slot0IsOutgoing) incomingBlur else outgoingBlur
    } else 0f

    val showSlot0 = isTransitioning || activeSlot == 0 || slot0Alpha > 0.005f
    val showSlot1 = isTransitioning || activeSlot == 1 || slot1Alpha > 0.005f

    Box(modifier = modifier.fillMaxSize()) {
        // Slot 0 Layer
        if (showSlot0) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = slot0Tx
                        scaleX = slot0Scale
                        scaleY = slot0Scale
                        rotationY = slot0RotY
                        cameraDistance = 12f * density.density
                        alpha = slot0Alpha
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && slot0Blur > 0.5f) {
                            renderEffect = BlurEffect(
                                radiusX = slot0Blur,
                                radiusY = slot0Blur,
                                edgeTreatment = TileMode.Decal
                            )
                        }
                    }
            ) {
                slot0Content()
            }
        }

        // Slot 1 Layer
        if (showSlot1) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = slot1Tx
                        scaleX = slot1Scale
                        scaleY = slot1Scale
                        rotationY = slot1RotY
                        cameraDistance = 12f * density.density
                        alpha = slot1Alpha
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && slot1Blur > 0.5f) {
                            renderEffect = BlurEffect(
                                radiusX = slot1Blur,
                                radiusY = slot1Blur,
                                edgeTreatment = TileMode.Decal
                            )
                        }
                    }
            ) {
                slot1Content()
            }
        }
    }
}

/**
 * Backward compatibility overload for legacy outgoing/incoming callers.
 * incomingContent remains the permanent continuous layer, while outgoingContent dissolves away.
 */
@Composable
fun CrossfadingLyricsContainer(
    isTransitioning: Boolean,
    progress: Float,
    outgoingContent: @Composable () -> Unit,
    incomingContent: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    val screenWidthPx = with(LocalDensity.current) { screenWidth.toPx() }
    val density = LocalDensity.current

    val p = if (isTransitioning) progress.coerceIn(0f, 1f) else 1f
    val easedP = FastOutSlowInEasing.transform(p)

    val outgoingTx = -easedP * (screenWidthPx * 0.5f)
    val outgoingScale = 1f - (0.15f * easedP)
    val outgoingRotY = -15f * easedP
    val outgoingAlpha = if (isTransitioning) (1f - (easedP * 1.5f)).coerceIn(0f, 1f) else 0f
    val outgoingBlur = (easedP * 24f).coerceIn(0f, 24f)

    val incomingTx = if (isTransitioning) (1f - easedP) * (screenWidthPx * 0.5f) else 0f
    val incomingScale = if (isTransitioning) 0.85f + (0.15f * easedP) else 1f
    val incomingRotY = if (isTransitioning) 15f * (1f - easedP) else 0f
    val incomingAlpha = if (isTransitioning) ((easedP - 0.1f) / 0.9f).coerceIn(0f, 1f) else 1f
    val incomingBlur = if (isTransitioning) ((1f - easedP) * 24f).coerceIn(0f, 24f) else 0f

    Box(modifier = modifier.fillMaxSize()) {
        if (isTransitioning && outgoingAlpha > 0.005f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = outgoingTx
                        scaleX = outgoingScale
                        scaleY = outgoingScale
                        rotationY = outgoingRotY
                        cameraDistance = 12f * density.density
                        alpha = outgoingAlpha
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && outgoingBlur > 0.5f) {
                            renderEffect = BlurEffect(
                                radiusX = outgoingBlur,
                                radiusY = outgoingBlur,
                                edgeTreatment = TileMode.Decal
                            )
                        }
                    }
            ) {
                outgoingContent()
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = incomingTx
                    scaleX = incomingScale
                    scaleY = incomingScale
                    rotationY = incomingRotY
                    cameraDistance = 12f * density.density
                    alpha = incomingAlpha
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && incomingBlur > 0.5f) {
                        renderEffect = BlurEffect(
                            radiusX = incomingBlur,
                            radiusY = incomingBlur,
                            edgeTreatment = TileMode.Decal
                        )
                    }
                }
        ) {
            incomingContent()
        }
    }
}

