package com.varun.obsidian.core.ui

import com.varun.obsidian.theme.ObsidianChrome
import com.varun.obsidian.theme.LocalMiniPlayerDetailTint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.Window
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import com.varun.obsidian.features.player.fluid.canvas.StackBlur
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.roundToInt

internal class FrozenPlayerGlass {
    data class Frame(val image: ImageBitmap, val origin: Offset, val dimensions: IntSize)
    var frame by mutableStateOf<Frame?>(null)
}

internal val LocalFrozenPlayerGlass = compositionLocalOf<FrozenPlayerGlass?> { null }

private data class GlassCaptureArea(val windowOrigin: Offset, val rootOrigin: Offset, val size: IntSize)

private tailrec fun Context.glassWindow(): Window? = when (this) {
    is Activity -> window
    is ContextWrapper -> baseContext.glassWindow()
    else -> null
}

/** Prepare a small, in-memory sample of this window before motion, not a second Compose render pass. */
internal fun Modifier.frozenPlayerGlassSource(
    holder: FrozenPlayerGlass,
    captureAllowed: Boolean,
    captureAllowedNow: () -> Boolean,
): Modifier = composed {
    val view = LocalView.current
    val window = remember(view) { view.context.glassWindow() }
    val allowed by rememberUpdatedState(captureAllowedNow)
    var area by remember { mutableStateOf<GlassCaptureArea?>(null) }
    LaunchedEffect(holder, window, area, captureAllowed) {
        if (Build.VERSION.SDK_INT < 26 || window == null || !captureAllowed) return@LaunchedEffect
        val bounds = area ?: return@LaunchedEffect
        // A second idle sample allows artwork that loads after the initial layout to appear.
        for (pause in listOf(480L, 1250L)) {
            delay(pause)
            if (!allowed() || !view.isAttachedToWindow) break
            val target = previewSize(bounds.size.width, bounds.size.height)
            val left = bounds.windowOrigin.x.roundToInt().coerceAtLeast(0)
            val top = bounds.windowOrigin.y.roundToInt().coerceAtLeast(0)
            val right = (left + bounds.size.width).coerceAtMost(window.decorView.width)
            // Keep dock icons and track text out of the blur sample.
            val bottom = (top + (bounds.size.height * 0.88f).roundToInt()).coerceAtMost(window.decorView.height)
            if (target == IntSize.Zero || right <= left || bottom <= top) break
            val sample = copyGlassWindow(window, Rect(left, top, right, bottom), target) ?: continue
            val blurred = withContext(Dispatchers.Default) {
                try {
                    StackBlur.blur(sample, radius = 3).asImageBitmap()
                } finally {
                    sample.recycle()
                }
            }
            if (allowed()) holder.frame = FrozenPlayerGlass.Frame(blurred, bounds.rootOrigin, bounds.size)
        }
    }
    onGloballyPositioned { coords ->
        if (captureAllowed && allowed()) {
            area = GlassCaptureArea(coords.positionInWindow(), coords.positionInRoot(), coords.size)
        }
    }
}

@androidx.annotation.RequiresApi(26)
private suspend fun copyGlassWindow(window: Window, region: Rect, size: IntSize): Bitmap? =
    suspendCancellableCoroutine { continuation ->
        val pixels = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(window, region, pixels, { result ->
                if (result == PixelCopy.SUCCESS) {
                    continuation.resume(pixels) { _, bitmap, _ -> bitmap.recycle() }
                } else {
                    pixels.recycle()
                    Log.d("FrozenPlayerGlass", "Backdrop sample unavailable: $result")
                    if (continuation.isActive) continuation.resume(null)
                }
            }, Handler(Looper.getMainLooper()))
        } catch (e: IllegalArgumentException) {
            pixels.recycle()
            Log.d("FrozenPlayerGlass", "No drawn window available for backdrop sampling")
            if (continuation.isActive) continuation.resume(null)
        }
    }

/** The moving surface draws a cached texture and tint; it does not run a blur shader. */
internal fun Modifier.frozenPlayerGlassSurface(
    strength: () -> Float,
    imageOpacity: Float,
    lightSurface: () -> Boolean = { false },
): Modifier = composed {
    val holder = LocalFrozenPlayerGlass.current
    val lightTint = LocalMiniPlayerDetailTint.current.takeUnless { it == Color.Unspecified } ?: ObsidianChrome.lightBase
    var origin by remember { mutableStateOf(Offset.Zero) }
    onGloballyPositioned { origin = it.positionInRoot() }
        .drawWithCache {
            val fallback = Brush.verticalGradient(
                0f to Color(0xFF3B4352),
                0.58f to Color(0xFF27303D),
                1f to Color(0xFF151921),
            )
            val paleFallback = Brush.verticalGradient(0f to lightTint, 1f to androidx.compose.ui.graphics.lerp(lightTint, Color.Black, 0.035f))
            onDrawWithContent {
                val isLight = lightSurface()
                val t = strength().coerceIn(0f, 1f)
                drawRect(if (isLight) lightTint else Color.Black)
                if (t > 0.001f) {
                    drawRect(brush = if (isLight) paleFallback else fallback, alpha = 0.78f * t)
                    holder?.frame?.let { frame ->
                        clipRect {
                            drawImage(
                                image = frame.image,
                                dstOffset = (frame.origin - origin).round(),
                                dstSize = frame.dimensions,
                                alpha = imageOpacity * t * if (isLight) 0.28f else 1f,
                                filterQuality = FilterQuality.Low,
                            )
                        }
                    }
                    val rim = 1.dp.toPx()
                    if (size.height < 90.dp.toPx()) {
                        drawLine((if (isLight) Color.Black else Color.White).copy(alpha = 0.08f * t), Offset(0f, rim), Offset(size.width, rim), rim)
                    }
                }
                drawContent()
            }
        }
}
