package com.varun.obsidian.core.ui

import android.os.Build
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.round
import com.varun.obsidian.features.player.fluid.canvas.StackBlur
import dev.chrisbanes.haze.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.WeakHashMap
import kotlin.math.roundToInt

internal fun nativeBackdrop(sdk: Int, hardware: Boolean, enabled: Boolean) =
    sdk >= 31 && hardware && enabled

internal fun previewSize(width: Int, height: Int, maxDimension: Int = 144): IntSize {
    if (width <= 0 || height <= 0) return IntSize.Zero
    val scale = minOf(1f, maxDimension.toFloat() / maxOf(width, height))
    return IntSize((width * scale).roundToInt().coerceAtLeast(1),
        (height * scale).roundToInt().coerceAtLeast(1))
}

@Composable
private fun nativeBackdrop() = nativeBackdrop(
    Build.VERSION.SDK_INT, LocalView.current.isHardwareAccelerated, HazeDefaults.blurEnabled()
)

private class Preview(val z: Float) {
    var origin by mutableStateOf(Offset.Unspecified)
    var dimensions by mutableStateOf(IntSize.Zero)
    var image by mutableStateOf<ImageBitmap?>(null)
}

private class Backdrop {
    val previews = mutableStateListOf<Preview>()
    var readers by mutableIntStateOf(0)
}

// Main-thread only. No screen, view, or captured layer is retained by this map.
private val backdrops = WeakHashMap<HazeState, Backdrop>()

// One downsampled image per dirty source, shared by every control above it.
// Read back only the small layer. StackBlur and bitmap copies run off the UI thread.
internal fun Modifier.backdropSource(
    state: HazeState,
    zIndex: Float = 0f,
    retainPreview: Boolean = false,
    previewRefreshMs: Long = 120L,
    previewAllowed: () -> Boolean = { true },
): Modifier = composed {
    val native = nativeBackdrop()
    val primary = if (native) this.hazeSource(state, zIndex = zIndex) else this
    if (native && !retainPreview) return@composed primary
    val backdrop = remember(state) { backdrops.getOrPut(state) { Backdrop() } }
    val preview = remember(state, zIndex) { Preview(zIndex) }
    val source = rememberGraphicsLayer()
    val small = rememberGraphicsLayer()
    val dirty = remember(preview) { Channel<Unit>(Channel.CONFLATED) }
    DisposableEffect(preview) {
        backdrop.previews.add(preview)
        backdrop.previews.sortBy { it.z }
        onDispose {
            backdrop.previews.remove(preview)
            dirty.close()
        }
    }
    LaunchedEffect(preview) {
        for (signal in dirty) {
            if (backdrop.readers == 0 || small.size == IntSize.Zero || !previewAllowed()) continue
            try {
                val pixels = small.toImageBitmap()
                preview.image = withContext(Dispatchers.Default) {
                    StackBlur.blur(pixels.asAndroidBitmap(), if (retainPreview) 2 else 3).asImageBitmap()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                // Some software surfaces cannot be read back. Keep the opaque glass base.
                // A temporarily unreadable surface can recover on a later draw.
                if (!retainPreview) {
                    preview.image = null
                    break
                }
            }
            delay(120)
        }
    }
    val lastCapture = remember(preview) { longArrayOf(0L) }
    primary.onGloballyPositioned {
        preview.origin = it.positionOnScreen()
        preview.dimensions = it.size
    }.drawWithContent {
        val target = previewSize(
            size.width.roundToInt(), size.height.roundToInt(),
            maxDimension = if (retainPreview) 216 else 144,
        )
        val now = android.os.SystemClock.uptimeMillis()
        if (backdrop.readers == 0 || target == IntSize.Zero ||
            !previewAllowed() || (retainPreview && now - lastCapture[0] < previewRefreshMs)
        ) {
            drawContent()
        } else {
            lastCapture[0] = now
            source.record { this@drawWithContent.drawContent() }
            drawLayer(source)
            val sx = target.width / size.width
            val sy = target.height / size.height
            small.record(size = target) {
                scale(sx, sy, Offset.Zero) { drawLayer(source) }
            }
            dirty.trySend(Unit)
        }
    }
}

@OptIn(ExperimentalHazeApi::class)
internal fun Modifier.backdropEffect(
    state: HazeState,
    style: HazeStyle,
    useStyleFallback: Boolean = false,
    block: (HazeEffectScope.() -> Unit)? = null,
): Modifier = composed {
    if (nativeBackdrop()) return@composed this.hazeEffect(state, style) {
        if (!useStyleFallback) fallbackTint = HazeTint(Color(0xE61A1C24))
        block?.invoke(this)
    }
    val backdrop = remember(state) { backdrops.getOrPut(state) { Backdrop() } }
    DisposableEffect(backdrop) {
        backdrop.readers++
        onDispose { backdrop.readers-- }
    }
    var origin by remember { mutableStateOf(Offset.Unspecified) }
    onGloballyPositioned { origin = it.positionOnScreen() }
        .drawWithContent {
            clipRect {
                if (useStyleFallback) {
                    val base = style.backgroundColor.takeIf { it != Color.Unspecified } ?: Color.White.copy(alpha = 0.15f)
                    var sampled = false
                    val at = origin
                    if (at.isSpecified) {
                        for (frame in backdrop.previews) {
                            val image = frame.image ?: continue
                            val from = frame.origin
                            val dimensions = frame.dimensions
                            if (!from.isSpecified || dimensions == IntSize.Zero) continue
                            val local = from - at
                            if (local.x >= size.width || local.y >= size.height ||
                                local.x + dimensions.width <= 0f || local.y + dimensions.height <= 0f
                            ) continue
                            sampled = true
                            drawImage(
                                image = image,
                                dstOffset = local.round(),
                                dstSize = dimensions,
                                filterQuality = androidx.compose.ui.graphics.FilterQuality.Low,
                            )
                        }
                    }
                    if (!sampled) drawRect(base)
                    for (tint in style.tints) {
                        if (tint.color != Color.Unspecified && tint.color.alpha > 0f) {
                            drawRect(tint.color)
                        }
                    }
                } else {
                    drawRect(Color(0xF01A1C24))
                    if (origin.isSpecified) {
                        for (frame in backdrop.previews) {
                            val image = frame.image ?: continue
                            if (!frame.origin.isSpecified || frame.dimensions == IntSize.Zero) continue
                            drawImage(image, dstOffset = (frame.origin - origin).round(), dstSize = frame.dimensions)
                        }
                    }
                    drawRect(Color(0x700F1117))
                }
            }
            drawContent()
        }
}

/** Foreground frosted button: draw cached pixels, then tint, then the arrow.
 * Deliberately independent of Haze's live-effect availability and draw ordering.
 */
internal fun Modifier.detailBackdropPreview(
    state: HazeState,
    fallback: Color = Color(0x88303946),
): Modifier = composed {
    val backdrop = remember(state) { backdrops.getOrPut(state) { Backdrop() } }
    DisposableEffect(backdrop) {
        backdrop.readers++
        onDispose { backdrop.readers-- }
    }
    var origin by remember { mutableStateOf(Offset.Unspecified) }
    onGloballyPositioned { origin = it.positionOnScreen() }
        .drawWithContent {
            var sampled = false
            val at = origin
            if (at.isSpecified) {
                clipRect {
                    for (frame in backdrop.previews) {
                        val pixels = frame.image ?: continue
                        val from = frame.origin
                        val dimensions = frame.dimensions
                        if (!from.isSpecified || dimensions == IntSize.Zero) continue
                        val local = from - at
                        if (local.x >= size.width || local.y >= size.height ||
                            local.x + dimensions.width <= 0f || local.y + dimensions.height <= 0f
                        ) continue
                        sampled = true
                        drawImage(
                            image = pixels,
                            dstOffset = local.round(),
                            dstSize = dimensions,
                            filterQuality = androidx.compose.ui.graphics.FilterQuality.Low,
                        )
                    }
                }
            }
            // Show the actual blur with no tint; use the neutral face only before a sample arrives.
            if (!sampled) drawRect(fallback)
            drawContent()
        }
}