package com.varun.obsidian.features.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * High-performance image processor for Home Screen Widgets.
 * Implements:
 * 1. Multi-Stop Progressive Blur (sharp in center 0.3..0.7, blurred at top/bottom edges).
 * 2. Full-bleed frosted blur backdrop for compact and ambient layouts.
 */
object WidgetImageProcessor {

    suspend fun loadArtworkBitmap(context: Context, uriString: String?, targetSizePx: Int = 500): Bitmap? {
        if (uriString.isNullOrBlank()) return null
        return withContext(Dispatchers.IO) {
            runCatching {
                // Upgrade to master Ultra HD URL (2048px source) like in-app player
                val ultraUrl = com.varun.obsidian.core.utils.ArtworkUtils.getUltraArtworkUrl(uriString) ?: uriString
                val loader = context.imageLoader
                val request = ImageRequest.Builder(context)
                    .data(Uri.parse(ultraUrl))
                    .size(targetSizePx, targetSizePx)
                    .allowHardware(false) // Must be software bitmap for RemoteViews and Canvas compositing
                    .build()
                val primaryResult = (loader.execute(request) as? SuccessResult)?.drawable
                val resolvedDrawable = primaryResult ?: run {
                    val localFallback = com.varun.obsidian.core.data.repository.DownloadRepository.resolveLocalArtworkFallback(uriString)
                        ?: com.varun.obsidian.core.data.repository.DownloadRepository.resolveLocalArtworkFallback(ultraUrl)
                    localFallback?.let {
                        val fallbackReq = ImageRequest.Builder(context)
                            .data(Uri.parse(it))
                            .size(targetSizePx, targetSizePx)
                            .allowHardware(false)
                            .build()
                        (loader.execute(fallbackReq) as? SuccessResult)?.drawable
                    }
                }
                (resolvedDrawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.let {
                    it.copy(Bitmap.Config.ARGB_8888, true)
                }
            }.getOrNull()
        }
    }

    /**
     * Creates a full-bleed blurred backdrop for widgets.
     */
    fun createFullBlurredBackground(source: Bitmap, targetWidth: Int = 240, targetHeight: Int = 240): Bitmap {
        val scaled = Bitmap.createScaledBitmap(source, 100, (100f * targetHeight / targetWidth).toInt().coerceAtLeast(1), true)
        val blurred = fastBlur(scaled, 22)
        return Bitmap.createScaledBitmap(blurred, targetWidth, targetHeight, true)
    }

    /**
     * Creates a circular-cropped artwork for pill/strip widgets (4x1).
     */
    fun createCircularArtwork(source: Bitmap, targetSizePx: Int = 200): Bitmap {
        val size = targetSizePx.coerceAtLeast(1)
        val cropped = cropToAspectRatio(source, size, size)
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val radius = size / 2f
        canvas.drawCircle(radius, radius, radius, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(cropped, 0f, 0f, paint)
        return output
    }

    /**
     * Creates a crystal-clear, 4K HD artwork card for widgets (zero blur).
     * Shows the full-fidelity, sharp artwork as seen in the app,
     * with a subtle bottom gradient scrim so track title, artist and controls
     * remain perfectly legible over any background.
     */
    fun createMultiStopProgressiveBlurCard(
        source: Bitmap,
        targetWidth: Int = 500,
        targetHeight: Int = 500,
        cornerRadiusPx: Float = 0f,
    ): Bitmap {
        val width = targetWidth.coerceAtLeast(1)
        val height = targetHeight.coerceAtLeast(1)

        // 1. Center crop sharp source to target dimensions with anti-aliasing
        val sharp = cropToAspectRatio(source, width, height)

        // 2. Composite sharp artwork with a subtle bottom readability gradient
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)

        // Draw 100% unblurred, crystal-clear sharp artwork
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(sharp, 0f, 0f, paint)

        // Subtle bottom gradient scrim (transparent from top down to 48%, then smooth dark gradient at bottom)
        val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, height * 0.48f,
                0f, height.toFloat(),
                intArrayOf(
                    0x00000000,
                    0x33000000,
                    0x99000000.toInt()
                ),
                floatArrayOf(0.0f, 0.4f, 1.0f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, height * 0.48f, width.toFloat(), height.toFloat(), scrimPaint)

        if (cornerRadiusPx <= 0f) {
            return result
        }

        // 3. Optional corner clipping if explicitly requested
        val roundedResult = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val roundedCanvas = Canvas(roundedResult)
        val clipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        val rect = RectF(0f, 0f, width.toFloat(), height.toFloat())
        roundedCanvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, clipPaint)

        val finalPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        }
        roundedCanvas.drawBitmap(result, 0f, 0f, finalPaint)

        return roundedResult
    }

    /**
     * Multi-stop blur distribution entry matching Compose's BlurStop(fraction, radius).
     * Stops are sorted by [fraction] (0f..1f) and interpolated smoothly along the gradient axis.
     */
    data class WidgetBlurStop(
        val fraction: Float,
        val radiusDp: Float,
    )

    internal val FOUR_BY_TWO_ELEMENTS_BLUR_STOPS: List<WidgetBlurStop> = listOf(
        WidgetBlurStop(fraction = 0.00f, radiusDp = 0f),
        WidgetBlurStop(fraction = 0.48f, radiusDp = 0f),
        WidgetBlurStop(fraction = 0.56f, radiusDp = 6f),
        WidgetBlurStop(fraction = 0.68f, radiusDp = 15f),
        WidgetBlurStop(fraction = 0.84f, radiusDp = 22f),
        WidgetBlurStop(fraction = 1.00f, radiusDp = 24f),
    )

    internal val TWO_BY_TWO_ELEMENTS_BLUR_STOPS: List<WidgetBlurStop> = listOf(
        WidgetBlurStop(fraction = 0.00f, radiusDp = 0f),
        WidgetBlurStop(fraction = 0.38f, radiusDp = 0f),
        WidgetBlurStop(fraction = 0.48f, radiusDp = 6f),
        WidgetBlurStop(fraction = 0.62f, radiusDp = 15f),
        WidgetBlurStop(fraction = 0.80f, radiusDp = 22f),
        WidgetBlurStop(fraction = 1.00f, radiusDp = 24f),
    )

    internal val TALL_ELEMENTS_BLUR_STOPS: List<WidgetBlurStop> = listOf(
        WidgetBlurStop(fraction = 0.00f, radiusDp = 0f),
        WidgetBlurStop(fraction = 0.58f, radiusDp = 0f),
        WidgetBlurStop(fraction = 0.66f, radiusDp = 6f),
        WidgetBlurStop(fraction = 0.76f, radiusDp = 15f),
        WidgetBlurStop(fraction = 0.88f, radiusDp = 22f),
        WidgetBlurStop(fraction = 1.00f, radiusDp = 24f),
    )

    internal enum class BlurAxis { VERTICAL, HORIZONTAL }

    internal val LARGE_ELEMENTS_BLUR_STOPS: List<WidgetBlurStop> = listOf(
        WidgetBlurStop(fraction = 0.00f, radiusDp = 0f),
        WidgetBlurStop(fraction = 0.56f, radiusDp = 0f),
        WidgetBlurStop(fraction = 0.64f, radiusDp = 6f),
        WidgetBlurStop(fraction = 0.74f, radiusDp = 15f),
        WidgetBlurStop(fraction = 0.86f, radiusDp = 22f),
        WidgetBlurStop(fraction = 1.00f, radiusDp = 24f),
    )

    internal val PILL_4X1_ELEMENTS_BLUR_STOPS: List<WidgetBlurStop> = listOf(
        WidgetBlurStop(fraction = 0.00f, radiusDp = 0f),
        WidgetBlurStop(fraction = 0.13f, radiusDp = 0f),
        WidgetBlurStop(fraction = 0.21f, radiusDp = 8f),
        WidgetBlurStop(fraction = 0.34f, radiusDp = 18f),
        WidgetBlurStop(fraction = 0.55f, radiusDp = 22f),
        WidgetBlurStop(fraction = 1.00f, radiusDp = 24f),
    )

    internal fun sortBlurStops(stops: List<WidgetBlurStop>): List<WidgetBlurStop> =
        stops.map {
            WidgetBlurStop(
                fraction = it.fraction.coerceIn(0f, 1f),
                radiusDp = it.radiusDp.coerceAtLeast(0f),
            )
        }.sortedBy { it.fraction }

    internal fun interpolateBlurRadiusDp(fraction: Float, stops: List<WidgetBlurStop>): Float {
        if (stops.isEmpty()) return 0f
        val sorted = sortBlurStops(stops)
        val f = fraction.coerceIn(0f, 1f)
        if (f <= sorted.first().fraction) return sorted.first().radiusDp
        if (f >= sorted.last().fraction) return sorted.last().radiusDp
        for (i in 0 until sorted.lastIndex) {
            val a = sorted[i]
            val b = sorted[i + 1]
            if (f <= b.fraction) {
                val span = b.fraction - a.fraction
                if (span <= 1e-6f) return b.radiusDp
                val t = ((f - a.fraction) / span).coerceIn(0f, 1f)
                return a.radiusDp + (b.radiusDp - a.radiusDp) * t
            }
        }
        return sorted.last().radiusDp
    }

    /**
     * Renders a 2:1 HD artwork card exclusively for the 4x2 widget with multi-stop vertical blur
     * restricted to the bottom elements region (title, artist, prev, play/pause, next),
     * leaving the upper artwork completely sharp.
     */
    fun create4x2ElementsBlurCard(
        source: Bitmap,
        targetWidth: Int = 640,
        targetHeight: Int = 320,
        stops: List<WidgetBlurStop> = FOUR_BY_TWO_ELEMENTS_BLUR_STOPS,
    ): Bitmap = createMultiStopElementsBlurCard(source, targetWidth, targetHeight, stops)

    internal fun createMultiStopElementsBlurCard(
        source: Bitmap,
        targetWidth: Int = 640,
        targetHeight: Int = 320,
        stops: List<WidgetBlurStop> = FOUR_BY_TWO_ELEMENTS_BLUR_STOPS,
        axis: BlurAxis = BlurAxis.VERTICAL,
        cornerRadiusPx: Float = 0f,
    ): Bitmap {
        val width = targetWidth.coerceAtLeast(1)
        val height = targetHeight.coerceAtLeast(1)
        val sortedStops = sortBlurStops(stops)
        val maxRadiusDp = sortedStops.maxOfOrNull { it.radiusDp }?.coerceAtLeast(1f) ?: 1f

        val sharp = cropToAspectRatio(source, width, height)

        // Two pre-filtered blur octaves enable silky multi-stop transitions with zero banding
        val midW = (width / 2).coerceAtLeast(16)
        val midH = (height / 2).coerceAtLeast(16)
        val midSmall = Bitmap.createScaledBitmap(sharp, midW, midH, true)
        val midBlur = Bitmap.createScaledBitmap(fastBlur(midSmall, 8), width, height, true)

        val deepW = (width / 4).coerceAtLeast(16)
        val deepH = (height / 4).coerceAtLeast(16)
        val deepSmall = Bitmap.createScaledBitmap(sharp, deepW, deepH, true)
        val deepBlur = Bitmap.createScaledBitmap(fastBlur(deepSmall, 11), width, height, true)

        val totalPixels = width * height
        val sharpPx = IntArray(totalPixels)
        val midPx = IntArray(totalPixels)
        val deepPx = IntArray(totalPixels)
        val outPx = IntArray(totalPixels)
        sharp.getPixels(sharpPx, 0, width, 0, 0, width, height)
        midBlur.getPixels(midPx, 0, width, 0, 0, width, height)
        deepBlur.getPixels(deepPx, 0, width, 0, 0, width, height)

        val axisLen = if (axis == BlurAxis.VERTICAL) height else width
        val axisMax = (axisLen - 1).coerceAtLeast(1).toFloat()
        val isSharpAt = BooleanArray(axisLen)
        val useUpperAt = BooleanArray(axisLen)
        val blendAt = IntArray(axisLen)
        val keepAt = IntArray(axisLen)
        val tintRAt = IntArray(axisLen)
        val tintGAt = IntArray(axisLen)
        val tintBAt = IntArray(axisLen)
        val sheenAt = IntArray(axisLen)

        for (p in 0 until axisLen) {
            val radiusDp = interpolateBlurRadiusDp(p.toFloat() / axisMax, sortedStops)
            if (radiusDp <= 0.01f) {
                isSharpAt[p] = true
                continue
            }
            val norm = (radiusDp / maxRadiusDp).coerceIn(0f, 1f)
            val upper = norm > 0.40f
            useUpperAt[p] = upper
            val blend = if (upper) ((norm - 0.40f) / 0.60f).coerceIn(0f, 1f) else (norm / 0.40f).coerceIn(0f, 1f)
            blendAt[p] = (blend * 256f).toInt().coerceIn(0, 256)
            val tintStrength = (norm * norm * 0.46f + norm * 0.14f).coerceIn(0f, 0.56f)
            keepAt[p] = ((1f - tintStrength) * 256f).toInt().coerceIn(0, 256)
            tintRAt[p] = (10 * tintStrength).toInt()
            tintGAt[p] = (12 * tintStrength).toInt()
            tintBAt[p] = (18 * tintStrength).toInt()
            sheenAt[p] = if (norm in 0.08f..0.42f) {
                (kotlin.math.sin(((norm - 0.08f) / 0.34f) * kotlin.math.PI) * 10.0).toInt()
            } else 0
        }

        for (y in 0 until height) {
            val rowOffset = y * width
            if (axis == BlurAxis.VERTICAL && isSharpAt[y]) {
                System.arraycopy(sharpPx, rowOffset, outPx, rowOffset, width)
                continue
            }
            for (x in 0 until width) {
                val axisPos = if (axis == BlurAxis.VERTICAL) y else x
                val idx = rowOffset + x
                if (isSharpAt[axisPos]) {
                    outPx[idx] = sharpPx[idx]
                    continue
                }
                val fromArr = if (useUpperAt[axisPos]) midPx else sharpPx
                val toArr = if (useUpperAt[axisPos]) deepPx else midPx
                val blendInt = blendAt[axisPos]
                val invBlendInt = 256 - blendInt
                val c0 = fromArr[idx]
                val c1 = toArr[idx]
                val r = (((c0 shr 16 and 0xff) * invBlendInt + (c1 shr 16 and 0xff) * blendInt) shr 8)
                val g = (((c0 shr 8 and 0xff) * invBlendInt + (c1 shr 8 and 0xff) * blendInt) shr 8)
                val b = (((c0 and 0xff) * invBlendInt + (c1 and 0xff) * blendInt) shr 8)

                val keepInt = keepAt[axisPos]
                val sheen = sheenAt[axisPos]
                val fr = (((r * keepInt) shr 8) + tintRAt[axisPos] + sheen).coerceIn(0, 255)
                val fg = (((g * keepInt) shr 8) + tintGAt[axisPos] + sheen).coerceIn(0, 255)
                val fb = (((b * keepInt) shr 8) + tintBAt[axisPos] + sheen).coerceIn(0, 255)
                outPx[idx] = (0xff shl 24) or (fr shl 16) or (fg shl 8) or fb
            }
        }

        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        result.setPixels(outPx, 0, width, 0, 0, width, height)
        if (cornerRadiusPx <= 0f) return result

        val rounded = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val roundedCanvas = Canvas(rounded)
        val clipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        roundedCanvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), cornerRadiusPx, cornerRadiusPx, clipPaint)
        val finalPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        }
        roundedCanvas.drawBitmap(result, 0f, 0f, finalPaint)
        return rounded
    }

    private fun cropToAspectRatio(source: Bitmap, targetW: Int, targetH: Int): Bitmap {
        val srcW = source.width
        val srcH = source.height
        val targetAspect = targetW.toFloat() / targetH
        val srcAspect = srcW.toFloat() / srcH

        val cropW: Int
        val cropH: Int
        if (srcAspect > targetAspect) {
            cropH = srcH
            cropW = (srcH * targetAspect).toInt()
        } else {
            cropW = srcW
            cropH = (srcW / targetAspect).toInt()
        }
        val left = ((srcW - cropW) / 2).coerceAtLeast(0)
        val top = ((srcH - cropH) / 2).coerceAtLeast(0)
        val cropped = Bitmap.createBitmap(source, left, top, cropW, cropH)
        return Bitmap.createScaledBitmap(cropped, targetW, targetH, true)
    }

    /**
     * Fast, lightweight stack blur algorithm in pure Kotlin.
     */
    private fun fastBlur(sentBitmap: Bitmap, radius: Int): Bitmap {
        val bitmap = sentBitmap.copy(Bitmap.Config.ARGB_8888, true)
        if (radius < 1) return bitmap

        val w = bitmap.width
        val h = bitmap.height
        val pix = IntArray(w * h)
        bitmap.getPixels(pix, 0, w, 0, 0, w, h)

        val wm = w - 1
        val hm = h - 1
        val wh = w * h
        val div = radius + radius + 1

        val r = IntArray(wh)
        val g = IntArray(wh)
        val b = IntArray(wh)
        var rsum: Int; var gsum: Int; var bsum: Int
        var x: Int; var y: Int; var i: Int; var p: Int; var yp: Int; var yi: Int; var yw: Int
        val vmin = IntArray(Math.max(w, h))

        var divsum = (div + 1) shr 1
        divsum *= divsum
        val dv = IntArray(256 * divsum)
        for (idx in 0 until 256 * divsum) {
            dv[idx] = idx / divsum
        }

        yw = 0
        yi = 0

        val stack = Array(div) { IntArray(3) }
        var stackpointer: Int
        var stackstart: Int
        var sir: IntArray
        var rbs: Int
        val r1 = radius + 1
        var routsum: Int; var goutsum: Int; var boutsum: Int
        var rinsum: Int; var ginsum: Int; var binsum: Int

        for (yIdx in 0 until h) {
            rinsum = 0; ginsum = 0; binsum = 0
            routsum = 0; goutsum = 0; boutsum = 0
            rsum = 0; gsum = 0; bsum = 0
            for (idx in -radius..radius) {
                p = pix[yi + Math.min(wm, Math.max(idx, 0))]
                sir = stack[idx + radius]
                sir[0] = (p and 0xff0000) shr 16
                sir[1] = (p and 0x00ff00) shr 8
                sir[2] = p and 0x0000ff
                rbs = r1 - Math.abs(idx)
                rsum += sir[0] * rbs
                gsum += sir[1] * rbs
                bsum += sir[2] * rbs
                if (idx > 0) {
                    rinsum += sir[0]
                    ginsum += sir[1]
                    binsum += sir[2]
                } else {
                    routsum += sir[0]
                    goutsum += sir[1]
                    boutsum += sir[2]
                }
            }
            stackpointer = radius

            for (xIdx in 0 until w) {
                r[yi] = dv[rsum]
                g[yi] = dv[gsum]
                b[yi] = dv[bsum]

                rsum -= routsum
                gsum -= goutsum
                bsum -= boutsum

                stackstart = stackpointer - radius + div
                sir = stack[stackstart % div]

                routsum -= sir[0]
                goutsum -= sir[1]
                boutsum -= sir[2]

                if (yIdx == 0) {
                    vmin[xIdx] = Math.min(xIdx + radius + 1, wm)
                }
                p = pix[yw + vmin[xIdx]]

                sir[0] = (p and 0xff0000) shr 16
                sir[1] = (p and 0x00ff00) shr 8
                sir[2] = p and 0x0000ff

                rinsum += sir[0]
                ginsum += sir[1]
                binsum += sir[2]

                rsum += rinsum
                gsum += ginsum
                bsum += binsum

                stackpointer = (stackpointer + 1) % div
                sir = stack[stackpointer % div]

                routsum += sir[0]
                goutsum += sir[1]
                boutsum += sir[2]

                rinsum -= sir[0]
                ginsum -= sir[1]
                binsum -= sir[2]

                yi++
            }
            yw += w
        }

        for (xIdx in 0 until w) {
            rinsum = 0; ginsum = 0; binsum = 0
            routsum = 0; goutsum = 0; boutsum = 0
            rsum = 0; gsum = 0; bsum = 0
            yp = -radius * w
            for (idx in -radius..radius) {
                yi = Math.max(0, yp) + xIdx
                sir = stack[idx + radius]
                sir[0] = r[yi]
                sir[1] = g[yi]
                sir[2] = b[yi]
                rbs = r1 - Math.abs(idx)
                rsum += r[yi] * rbs
                gsum += g[yi] * rbs
                bsum += b[yi] * rbs
                if (idx > 0) {
                    rinsum += sir[0]
                    ginsum += sir[1]
                    binsum += sir[2]
                } else {
                    routsum += sir[0]
                    goutsum += sir[1]
                    boutsum += sir[2]
                }
                if (idx < hm) {
                    yp += w
                }
            }
            yi = xIdx
            stackpointer = radius
            for (yIdx in 0 until h) {
                pix[yi] = (0xff000000.toInt() or (dv[rsum] shl 16) or (dv[gsum] shl 8) or dv[bsum])
                rsum -= routsum
                gsum -= goutsum
                bsum -= boutsum

                stackstart = stackpointer - radius + div
                sir = stack[stackstart % div]

                routsum -= sir[0]
                goutsum -= sir[1]
                boutsum -= sir[2]

                if (xIdx == 0) {
                    vmin[yIdx] = Math.min(yIdx + r1, hm) * w
                }
                p = xIdx + vmin[yIdx]

                sir[0] = r[p]
                sir[1] = g[p]
                sir[2] = b[p]

                rinsum += sir[0]
                ginsum += sir[1]
                binsum += sir[2]

                rsum += rinsum
                gsum += ginsum
                bsum += binsum

                stackpointer = (stackpointer + 1) % div
                sir = stack[stackpointer]

                routsum += sir[0]
                goutsum += sir[1]
                boutsum += sir[2]

                rinsum -= sir[0]
                ginsum -= sir[1]
                binsum -= sir[2]

                yi += w
            }
        }

        bitmap.setPixels(pix, 0, w, 0, 0, w, h)
        return bitmap
    }
}
