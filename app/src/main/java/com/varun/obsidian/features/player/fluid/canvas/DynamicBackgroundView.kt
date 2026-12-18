package com.varun.obsidian.features.player.fluid.canvas

import android.graphics.Bitmap
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Place this behind all other content using a Box/Stack layout.
 *
 * @param coverArtBitmap The album cover art to derive the background from.
 * @param blurIntensity Background blur intensity 0–100 (default 60).
 * @param animate When false the per-frame rotation loop is suspended, so the
 *   background stops waking the CPU/GPU while it is not visible (e.g. the now
 *   playing sheet is collapsed to the mini player).
 */
@Composable
fun DynamicBackgroundView(
    coverArtBitmap: Bitmap?,
    modifier: Modifier = Modifier,
    blurIntensity: Int = 60,
    animate: Boolean = true,
) {
    val bgRenderer = remember { DynamicBackgroundRenderer() }
    
    // Use a state to trigger a redraw once setImage is done
    var textureUpdateTrigger by remember { mutableIntStateOf(0) }

    var rotationAngle by remember { mutableFloatStateOf(0f) }

    val transitionProgress = remember { Animatable(1.0f) }
    
    // Prepare the blurred texture when the cover art changes
    LaunchedEffect(coverArtBitmap, blurIntensity) {
        coverArtBitmap?.let { bmp ->
            withContext(Dispatchers.Default) {
                bgRenderer.setImage(bmp, bmp.generationId.toString() + "_blur$blurIntensity", blurIntensity)
            }
            // Mutate Compose snapshot state strictly on the main dispatcher
            textureUpdateTrigger++
            transitionProgress.snapTo(0.0f)
            transitionProgress.animateTo(
                targetValue = 1.0f,
                animationSpec = tween(1000, easing = LinearEasing)
            )
        }
    }

    DisposableEffect(Unit) {
        onDispose { bgRenderer.release() }
    }

    // Continuous animation loop for smooth, non-periodic rotation. Gated on
    // [animate] so a collapsed/hidden background doesn't burn battery redrawing
    // every frame, and driven by the real frame delta so the rotation runs at a
    // constant ROTATION_SPEED rad/s regardless of the panel's refresh rate.
    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        var lastFrameNanos = 0L
        while (true) {
            withFrameNanos { frameTimeNanos ->
                if (lastFrameNanos != 0L) {
                    val deltaSeconds = (frameTimeNanos - lastFrameNanos) / 1_000_000_000f
                    rotationAngle += deltaSeconds * DynamicBackgroundRenderer.ROTATION_SPEED
                }
                lastFrameNanos = frameTimeNanos
            }
        }
    }

    // The redraw is triggered by both rotationAngle and textureUpdateTrigger
    Canvas(modifier = modifier.fillMaxSize()) {
        val trigger = textureUpdateTrigger // Observe trigger
        val progress = transitionProgress.value // Observe progress
        if (bgRenderer.hasTexture()) {
            drawIntoCanvas { canvas ->
                bgRenderer.draw(canvas.nativeCanvas, size.width, size.height, rotationAngle, progress)
            }
        }
        // Once the cross-fade fully settled, the previous texture will never be drawn again —
        // release it so recycled bitmaps never linger as drawable state (glitch prevention).
        if (progress >= 1f) bgRenderer.pruneSettledTexture()
    }
}
