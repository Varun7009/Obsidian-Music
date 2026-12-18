package com.varun.obsidian.core.artwork

import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Normalized [0f..1f] contour polylines extracted from an album cover bitmap.
 * Each entry in [polylines] is a flattened array [x0, y0, x1, y1, ...] to avoid
 * per-point object boxing and enable zero-allocation Canvas drawing via PathMeasure.
 */
@Immutable
data class ContourPathData(
    val polylines: List<FloatArray>,
    val aspectRatio: Float = 1f,
    val isFallback: Boolean = false
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ContourPathData) return false
        if (isFallback != other.isFallback || aspectRatio != other.aspectRatio || polylines.size != other.polylines.size) return false
        for (i in polylines.indices) {
            if (!polylines[i].contentEquals(other.polylines[i])) return false
        }
        return true
    }

    override fun hashCode(): Int {
        var result = isFallback.hashCode()
        result = 31 * result + aspectRatio.hashCode()
        for (p in polylines) {
            result = 31 * result + p.contentHashCode()
        }
        return result
    }
}

/**
 * Extracts primary structural vector contours from album art bitmaps off the main thread.
 * Uses downscaled luminance -> 3x3 Gaussian blur -> Sobel gradient + Non-Maximum Suppression
 * -> adaptive hysteresis -> bidirectional 8-connected chaining -> Ramer-Douglas-Peucker simplification.
 */
object ArtworkContourExtractor {

    private const val ANALYSIS_SIZE = 180
    private const val INK_MAX_DIM = 480
    private const val MIN_POLYLINE_POINTS = 6
    private const val MIN_KEEP_CONTOURS = 4
    private const val MAX_KEEP_CONTOURS = 68
    private const val RDP_EPSILON_PX = 0.55f
    private const val MIN_GRADIENT_FLOOR = 9f

    private val cache = LruCache<String, ContourPathData>(64)
    private val inkSketchCache = LruCache<String, Bitmap>(16)

    fun trimMemory(aggressive: Boolean) {
        if (aggressive) {
            inkSketchCache.evictAll()
            cache.trimToSize(cache.maxSize() / 2)
        } else {
            inkSketchCache.trimToSize(inkSketchCache.maxSize() / 2)
        }
    }

    /** Graceful geometric contour fallback while bitmap loads or when artwork is absent/flat. */
    fun fallbackContours(): ContourPathData = cachedFallback

    private val cachedFallback: ContourPathData by lazy {
        val paths = ArrayList<FloatArray>(10)
        // Inset architectural frame arcs / corner brackets
        paths.add(floatArrayOf(0.08f, 0.24f, 0.08f, 0.08f, 0.24f, 0.08f))
        paths.add(floatArrayOf(0.76f, 0.08f, 0.92f, 0.08f, 0.92f, 0.24f))
        paths.add(floatArrayOf(0.92f, 0.76f, 0.92f, 0.92f, 0.76f, 0.92f))
        paths.add(floatArrayOf(0.24f, 0.92f, 0.08f, 0.92f, 0.08f, 0.76f))
        // Subtle diagonal sweep & focal vinyl/diamond ring contours
        paths.add(floatArrayOf(0.16f, 0.72f, 0.38f, 0.50f, 0.62f, 0.28f, 0.84f, 0.18f))
        paths.add(floatArrayOf(0.22f, 0.22f, 0.44f, 0.44f))
        paths.add(floatArrayOf(0.56f, 0.56f, 0.78f, 0.78f))
        // Centered focal circle (two mirrored arcs for smooth dual-direction draw)
        val upperArc = FloatArray(17 * 2)
        val lowerArc = FloatArray(17 * 2)
        val r = 0.22f
        for (i in 0..16) {
            val a1 = PI + (PI * i / 16.0)
            upperArc[i * 2] = (0.5 + r * cos(a1)).toFloat()
            upperArc[i * 2 + 1] = (0.5 + r * sin(a1)).toFloat()
            val a2 = PI * i / 16.0
            lowerArc[i * 2] = (0.5 + r * cos(a2)).toFloat()
            lowerArc[i * 2 + 1] = (0.5 + r * sin(a2)).toFloat()
        }
        paths.add(upperArc)
        paths.add(lowerArc)
        // Inner horizon underline
        paths.add(floatArrayOf(0.28f, 0.82f, 0.50f, 0.82f, 0.72f, 0.82f))
        ContourPathData(polylines = paths, isFallback = true)
    }

    fun getCached(cacheKey: String): ContourPathData? =
        if (cacheKey.isBlank()) null else cache.get(cacheKey)

    fun getCachedInkSketch(cacheKey: String): Bitmap? =
        if (cacheKey.isBlank()) null else inkSketchCache.get(cacheKey)?.takeUnless { it.isRecycled }

    suspend fun extractInkSketchOrCached(cacheKey: String, bitmap: Bitmap?): Bitmap? {
        getCachedInkSketch(cacheKey)?.let { return it }
        if (bitmap == null || bitmap.isRecycled || bitmap.width <= 1 || bitmap.height <= 1) {
            return null
        }

        val generated = withContext(Dispatchers.Default) {
            val sized = readSizedRgbGrids(bitmap, INK_MAX_DIM) ?: return@withContext null
            currentCoroutineContext().ensureActive()
            val pixels = renderXdogInkSketchPixels(sized.r, sized.g, sized.b, sized.width, sized.height)
            currentCoroutineContext().ensureActive()
            Bitmap.createBitmap(pixels, sized.width, sized.height, Bitmap.Config.ARGB_8888)
        } ?: return null

        if (cacheKey.isNotBlank()) {
            inkSketchCache.put(cacheKey, generated)
        }
        return generated
    }

    private class SizedRgbGrids(
        val r: FloatArray,
        val g: FloatArray,
        val b: FloatArray,
        val width: Int,
        val height: Int
    )

    private fun readSizedRgbGrids(source: Bitmap, maxDim: Int): SizedRgbGrids? {
        var softCopy: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            val usableSource = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                source.config == Bitmap.Config.HARDWARE
            ) {
                softCopy = source.copy(Bitmap.Config.ARGB_8888, false)
                softCopy ?: return null
            } else {
                source
            }

            val srcW = usableSource.width.coerceAtLeast(1)
            val srcH = usableSource.height.coerceAtLeast(1)
            val scale = min(maxDim.toFloat() / srcW, maxDim.toFloat() / srcH).coerceAtMost(1f)
            val dstW = (srcW * scale).toInt().coerceAtLeast(8)
            val dstH = (srcH * scale).toInt().coerceAtLeast(8)

            scaled = if (dstW == srcW && dstH == srcH) {
                usableSource
            } else {
                Bitmap.createScaledBitmap(usableSource, dstW, dstH, true)
            }

            val pixels = IntArray(dstW * dstH)
            scaled.getPixels(pixels, 0, dstW, 0, 0, dstW, dstH)
            val rArr = FloatArray(dstW * dstH)
            val gArr = FloatArray(dstW * dstH)
            val bArr = FloatArray(dstW * dstH)
            for (i in pixels.indices) {
                val c = pixels[i]
                rArr[i] = ((c ushr 16) and 0xFF).toFloat()
                gArr[i] = ((c ushr 8) and 0xFF).toFloat()
                bArr[i] = (c and 0xFF).toFloat()
            }
            SizedRgbGrids(rArr, gArr, bArr, dstW, dstH)
        } catch (_: Throwable) {
            null
        } finally {
            if (scaled != null && scaled !== softCopy && scaled !== source && !scaled.isRecycled) {
                scaled.recycle()
            }
            if (softCopy != null && softCopy !== source && !softCopy.isRecycled) {
                softCopy.recycle()
            }
        }
    }

    /**
     * Generates a high-depth XDoG + RGB Sobel Pen-and-Ink illustration pixel buffer.
     * Combines two-scale Difference of Gaussians, color-boundary edge sharpening, S-curve tonal
     * contrast, and subtle risograph stipple grain so every album detail renders sharply.
     */
    @VisibleForTesting
    internal fun renderXdogInkSketchPixels(
        rIn: FloatArray,
        gIn: FloatArray,
        bIn: FloatArray,
        width: Int,
        height: Int
    ): IntArray {
        val count = width * height
        if (width < 4 || height < 4 || rIn.size < count || gIn.size < count || bIn.size < count) {
            return IntArray(max(1, count)) { 0xFF101218.toInt() }
        }

        val lum = FloatArray(count)
        for (i in 0 until count) {
            lum[i] = 0.299f * rIn[i] + 0.587f * gIn[i] + 0.114f * bIn[i]
        }

        // Separable blur passes (Fine sigma ~0.85, Coarse sigma ~1.85) for XDoG ink depth
        val fineH = FloatArray(count)
        val fine = FloatArray(count)
        val coarseH = FloatArray(count)
        val coarse = FloatArray(count)

        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val xm1 = row + (x - 1).coerceAtLeast(0)
                val x0 = row + x
                val xp1 = row + (x + 1).coerceAtMost(width - 1)
                fineH[x0] = 0.25f * lum[xm1] + 0.50f * lum[x0] + 0.25f * lum[xp1]

                val xm3 = row + (x - 3).coerceAtLeast(0)
                val xm2 = row + (x - 2).coerceAtLeast(0)
                val xp2 = row + (x + 2).coerceAtMost(width - 1)
                val xp3 = row + (x + 3).coerceAtMost(width - 1)
                coarseH[x0] = (
                    lum[xm3] + 6f * lum[xm2] + 15f * lum[xm1] + 20f * lum[x0] +
                        15f * lum[xp1] + 6f * lum[xp2] + lum[xp3]
                    ) * (1f / 64f)
            }
        }

        for (y in 0 until height) {
            val ym3 = (y - 3).coerceAtLeast(0) * width
            val ym2 = (y - 2).coerceAtLeast(0) * width
            val ym1 = (y - 1).coerceAtLeast(0) * width
            val y0 = y * width
            val yp1 = (y + 1).coerceAtMost(height - 1) * width
            val yp2 = (y + 2).coerceAtMost(height - 1) * width
            val yp3 = (y + 3).coerceAtMost(height - 1) * width
            for (x in 0 until width) {
                fine[y0 + x] = 0.25f * fineH[ym1 + x] + 0.50f * fineH[y0 + x] + 0.25f * fineH[yp1 + x]
                coarse[y0 + x] = (
                    coarseH[ym3 + x] + 6f * coarseH[ym2 + x] + 15f * coarseH[ym1 + x] + 20f * coarseH[y0 + x] +
                        15f * coarseH[yp1 + x] + 6f * coarseH[yp2 + x] + coarseH[yp3 + x]
                    ) * (1f / 64f)
            }
        }

        val outPixels = IntArray(count)
        for (y in 0 until height) {
            val ym1 = (y - 1).coerceAtLeast(0) * width
            val y0 = y * width
            val yp1 = (y + 1).coerceAtMost(height - 1) * width
            for (x in 0 until width) {
                val xm1 = (x - 1).coerceAtLeast(0)
                val xp1 = (x + 1).coerceAtMost(width - 1)
                val i = y0 + x

                val gxR = (-rIn[ym1 + xm1] + rIn[ym1 + xp1]) + (-2f * rIn[y0 + xm1] + 2f * rIn[y0 + xp1]) + (-rIn[yp1 + xm1] + rIn[yp1 + xp1])
                val gyR = (-rIn[ym1 + xm1] - 2f * rIn[ym1 + x] - rIn[ym1 + xp1]) + (rIn[yp1 + xm1] + 2f * rIn[yp1 + x] + rIn[yp1 + xp1])
                val gxG = (-gIn[ym1 + xm1] + gIn[ym1 + xp1]) + (-2f * gIn[y0 + xm1] + 2f * gIn[y0 + xp1]) + (-gIn[yp1 + xm1] + gIn[yp1 + xp1])
                val gyG = (-gIn[ym1 + xm1] - 2f * gIn[ym1 + x] - gIn[ym1 + xp1]) + (gIn[yp1 + xm1] + 2f * gIn[yp1 + x] + gIn[yp1 + xp1])
                val gxB = (-bIn[ym1 + xm1] + bIn[ym1 + xp1]) + (-2f * bIn[y0 + xm1] + 2f * bIn[y0 + xp1]) + (-bIn[yp1 + xm1] + bIn[yp1 + xp1])
                val gyB = (-bIn[ym1 + xm1] - 2f * bIn[ym1 + x] - bIn[ym1 + xp1]) + (bIn[yp1 + xm1] + 2f * bIn[yp1 + x] + bIn[yp1 + xp1])

                val maxSq = max(gxR * gxR + gyR * gyR, max(gxG * gxG + gyG * gyG, gxB * gxB + gyB * gyB))
                val sobelEdge = kotlin.math.sqrt(maxSq)

                // Classic ColorDodge graphite tone + multi-weight RGB contour + diagonal shadow hatching
                val lNorm = (lum[i] / 255f).coerceIn(0f, 1f)
                val blurWideNorm = (coarse[i] / 255f).coerceIn(0f, 1f)
                val dodgeRaw = (lNorm / (blurWideNorm + 0.035f)).coerceIn(0f, 1.35f) / 1.05f
                val dodgeTone = kotlin.math.sqrt(dodgeRaw.coerceIn(0f, 1f)) * dodgeRaw.coerceIn(0f, 1f)

                val dog = fine[i] - 0.965f * coarse[i]
                val fineEdge = ((sobelEdge - 14f) / 95f).coerceIn(0f, 0.90f)
                val dogEdge = if (dog < -1.0f) ((-dog - 1.0f) / 10f).coerceIn(0f, 0.85f) else 0f
                val strokeWeight = max(fineEdge, dogEdge)

                val shadowAmt = ((0.58f - lNorm) / 0.52f).coerceIn(0f, 1f)
                val deepShadow = ((0.32f - lNorm) / 0.30f).coerceIn(0f, 1f)
                val h1 = 0.5f + 0.5f * sin(((x + y) * 1.15f + sin(x * 0.08f) * 1.4f).toDouble()).toFloat()
                val h2 = 0.5f + 0.5f * sin(((x - y) * 1.25f + cos(y * 0.08f) * 1.4f).toDouble()).toFloat()
                val hatch1 = if (h1 < 0.68f) ((0.68f - h1) / 0.50f).coerceIn(0f, 1f) else 0f
                val hatch2 = if (h2 < 0.72f) ((0.72f - h2) / 0.50f).coerceIn(0f, 1f) else 0f
                val hatch = shadowAmt * hatch1 * 0.42f + deepShadow * hatch2 * 0.36f

                val graphite = (1f - dodgeTone * (1f - strokeWeight) + hatch).coerceIn(0f, 0.95f)
                val paper = (1f - graphite).coerceIn(0.04f, 0.97f)
                val rOut = (27 + (paper * 217f).toInt()).coerceIn(0, 255)
                val gOut = (29 + (paper * 214f).toInt()).coerceIn(0, 255)
                val bOut = (37 + (paper * 202f).toInt()).coerceIn(0, 255)
                outPixels[i] = (0xFF shl 24) or (rOut shl 16) or (gOut shl 8) or bOut
            }
        }
        return outPixels
    }

    suspend fun extractOrCached(cacheKey: String, bitmap: Bitmap?): ContourPathData {
        if (cacheKey.isNotBlank()) {
            cache.get(cacheKey)?.let { return it }
        }
        if (bitmap == null || bitmap.isRecycled || bitmap.width <= 1 || bitmap.height <= 1) {
            return cachedFallback
        }

        val srcAspect = (bitmap.width.toFloat() / bitmap.height.toFloat().coerceAtLeast(1f)).coerceIn(0.25f, 4f)
        val extracted = withContext(Dispatchers.Default) {
            val rgb = readRgbGrids(bitmap, ANALYSIS_SIZE) ?: return@withContext cachedFallback
            currentCoroutineContext().ensureActive()
            val result = extractContoursFromRgb(rgb[0], rgb[1], rgb[2], ANALYSIS_SIZE, ANALYSIS_SIZE, srcAspect)
            if (result.polylines.size < MIN_KEEP_CONTOURS) cachedFallback else result
        }

        if (cacheKey.isNotBlank() && !extracted.isFallback) {
            cache.put(cacheKey, extracted)
        }
        return extracted
    }

    private fun readRgbGrids(source: Bitmap, size: Int): Array<FloatArray>? {
        var softCopy: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            val usableSource = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                source.config == Bitmap.Config.HARDWARE
            ) {
                softCopy = source.copy(Bitmap.Config.ARGB_8888, false)
                softCopy ?: return null
            } else {
                source
            }

            scaled = if (usableSource.width == size && usableSource.height == size) {
                usableSource
            } else {
                Bitmap.createScaledBitmap(usableSource, size, size, true)
            }

            val pixels = IntArray(size * size)
            scaled.getPixels(pixels, 0, size, 0, 0, size, size)
            val rArr = FloatArray(size * size)
            val gArr = FloatArray(size * size)
            val bArr = FloatArray(size * size)
            for (i in pixels.indices) {
                val c = pixels[i]
                rArr[i] = ((c ushr 16) and 0xFF).toFloat()
                gArr[i] = ((c ushr 8) and 0xFF).toFloat()
                bArr[i] = (c and 0xFF).toFloat()
            }
            arrayOf(rArr, gArr, bArr)
        } catch (_: Throwable) {
            null
        } finally {
            if (scaled != null && scaled !== softCopy && scaled !== source && !scaled.isRecycled) {
                scaled.recycle()
            }
            if (softCopy != null && softCopy !== source && !softCopy.isRecycled) {
                softCopy.recycle()
            }
        }
    }

    @VisibleForTesting
    internal fun extractContoursFromLuminance(
        lum: FloatArray,
        width: Int,
        height: Int,
        aspectRatio: Float = 1f
    ): ContourPathData = extractContoursFromRgb(lum, lum, lum, width, height, aspectRatio)

    @VisibleForTesting
    internal fun extractContoursFromRgb(
        rIn: FloatArray,
        gIn: FloatArray,
        bIn: FloatArray,
        width: Int,
        height: Int,
        aspectRatio: Float = 1f
    ): ContourPathData {
        val count = width * height
        if (width < 8 || height < 8 || rIn.size < count || gIn.size < count || bIn.size < count) {
            return cachedFallback
        }

        // 1. Light detail-preserving 5-tap smoothing per channel: keeps facial features, type, and hair crisp
        val sR = FloatArray(count)
        val sG = FloatArray(count)
        val sB = FloatArray(count)
        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val i = row + x
                sR[i] = (rIn[i - width] + rIn[i - 1] + 8f * rIn[i] + rIn[i + 1] + rIn[i + width]) / 12f
                sG[i] = (gIn[i - width] + gIn[i - 1] + 8f * gIn[i] + gIn[i + 1] + gIn[i + width]) / 12f
                sB[i] = (bIn[i - width] + bIn[i - 1] + 8f * bIn[i] + bIn[i + 1] + bIn[i + width]) / 12f
            }
        }

        // 2. Color + Luminance Sobel gradients: picks strongest RGB channel edge so isoluminant color boundaries sketch accurately
        val mag = FloatArray(count)
        val dir = ByteArray(count)
        var maxMag = 0f
        var nonZero = 0

        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val i = row + x

                val gxR = (-sR[i - width - 1] + sR[i - width + 1]) + (-2f * sR[i - 1] + 2f * sR[i + 1]) + (-sR[i + width - 1] + sR[i + width + 1])
                val gyR = (-sR[i - width - 1] - 2f * sR[i - width] - sR[i - width + 1]) + (sR[i + width - 1] + 2f * sR[i + width] + sR[i + width + 1])
                val mR = gxR * gxR + gyR * gyR

                val gxG = (-sG[i - width - 1] + sG[i - width + 1]) + (-2f * sG[i - 1] + 2f * sG[i + 1]) + (-sG[i + width - 1] + sG[i + width + 1])
                val gyG = (-sG[i - width - 1] - 2f * sG[i - width] - sG[i - width + 1]) + (sG[i + width - 1] + 2f * sG[i + width] + sG[i + width + 1])
                val mG = gxG * gxG + gyG * gyG

                val gxB = (-sB[i - width - 1] + sB[i - width + 1]) + (-2f * sB[i - 1] + 2f * sB[i + 1]) + (-sB[i + width - 1] + sB[i + width + 1])
                val gyB = (-sB[i - width - 1] - 2f * sB[i - width] - sB[i - width + 1]) + (sB[i + width - 1] + 2f * sB[i + width] + sB[i + width + 1])
                val mB = gxB * gxB + gyB * gyB

                val domGx: Float
                val domGy: Float
                val m: Float
                if (mR >= mG && mR >= mB) {
                    domGx = gxR; domGy = gyR; m = kotlin.math.sqrt(mR)
                } else if (mG >= mB) {
                    domGx = gxG; domGy = gyG; m = kotlin.math.sqrt(mG)
                } else {
                    domGx = gxB; domGy = gyB; m = kotlin.math.sqrt(mB)
                }

                mag[i] = m
                if (m > 4f) {
                    nonZero++
                    if (m > maxMag) maxMag = m
                }

                var angle = atan2(domGy, domGx) * (180f / PI.toFloat())
                if (angle < 0f) angle += 180f
                dir[i] = when {
                    angle < 22.5f || angle >= 157.5f -> 0
                    angle < 67.5f -> 1
                    angle < 112.5f -> 2
                    else -> 3
                }
            }
        }

        if (nonZero == 0 || maxMag < MIN_GRADIENT_FLOOR) {
            return cachedFallback
        }

        // 3. Non-Maximum Suppression (NMS) along gradient direction
        val nms = FloatArray(count)
        var maxNms = 0f
        var nmsSum = 0f
        var nmsCount = 0

        for (y in 2 until height - 2) {
            val row = y * width
            for (x in 2 until width - 2) {
                val i = row + x
                val m = mag[i]
                if (m < MIN_GRADIENT_FLOOR) continue

                val isPeak = when (dir[i].toInt()) {
                    0 -> m >= mag[i - 1] && m >= mag[i + 1]
                    1 -> m >= mag[i - width + 1] && m >= mag[i + width - 1]
                    2 -> m >= mag[i - width] && m >= mag[i + width]
                    else -> m >= mag[i - width - 1] && m >= mag[i + width + 1]
                }
                if (isPeak) {
                    nms[i] = m
                    nmsSum += m
                    nmsCount++
                    if (m > maxNms) maxNms = m
                }
            }
        }

        if (nmsCount < MIN_POLYLINE_POINTS) {
            return cachedFallback
        }

        // Histogram-percentile adaptive hysteresis: works uniformly on dark covers, portraits, and bold graphics
        val bins = 64
        val hist = IntArray(bins)
        val invMax = if (maxNms > 1e-3f) (bins - 1) / maxNms else 0f
        for (v in nms) {
            if (v >= MIN_GRADIENT_FLOOR) {
                val b = (v * invMax).toInt().coerceIn(0, bins - 1)
                hist[b]++
            }
        }
        val highTargetCount = (nmsCount * 0.70f).toInt()
        val lowTargetCount = (nmsCount * 0.36f).toInt()
        var cum = 0
        var highThresh = maxNms * 0.32f
        var lowThresh = MIN_GRADIENT_FLOOR
        var foundLow = false
        for (b in 0 until bins) {
            cum += hist[b]
            val binVal = (b + 0.5f) * (maxNms / bins)
            if (!foundLow && cum >= lowTargetCount) {
                lowThresh = max(MIN_GRADIENT_FLOOR, binVal)
                foundLow = true
            }
            if (cum >= highTargetCount) {
                highThresh = max(14f, binVal)
                break
            }
        }
        lowThresh = min(lowThresh, highThresh * 0.55f).coerceAtLeast(MIN_GRADIENT_FLOOR)

        // 4. True Canny BFS Hysteresis: connect every weak edge chain reachable from a strong seed
        val edgeMap = ByteArray(count)
        val strongSeeds = ArrayList<Int>(nmsCount / 2 + 8)
        for (i in nms.indices) {
            val v = nms[i]
            if (v >= highThresh) {
                edgeMap[i] = 2
                strongSeeds.add(i)
            } else if (v >= lowThresh) {
                edgeMap[i] = 1
            }
        }
        if (strongSeeds.isEmpty()) return cachedFallback

        val dx8 = intArrayOf(1, 1, 0, -1, -1, -1, 0, 1)
        val dy8 = intArrayOf(0, 1, 1, 1, 0, -1, -1, -1)
        val bfsQueue = IntArray(count)
        var head = 0
        var tail = 0
        for (s in strongSeeds) bfsQueue[tail++] = s
        while (head < tail) {
            val cur = bfsQueue[head++]
            val cx = cur % width
            val cy = cur / width
            for (k in 0..7) {
                val nx = cx + dx8[k]
                val ny = cy + dy8[k]
                if (nx <= 0 || nx >= width - 1 || ny <= 0 || ny >= height - 1) continue
                val nIdx = ny * width + nx
                if (edgeMap[nIdx] == 1.toByte()) {
                    edgeMap[nIdx] = 2
                    bfsQueue[tail++] = nIdx
                }
            }
        }

        // Sort seeds descending by gradient magnitude so strongest outer features lead
        strongSeeds.sortByDescending { nms[it] }

        // 5. Bidirectional 8-connected chaining across verified strong edges + tight RDP
        val visited = BooleanArray(count)
        val candidates = ArrayList<ScoredPolyline>(64)

        fun traceArm(startX: Int, startY: Int, initDx: Int, initDy: Int, outX: IntArray, outY: IntArray): Int {
            var cx = startX
            var cy = startY
            var prevDx = initDx
            var prevDy = initDy
            var len = 0
            while (len < outX.size) {
                var bestIdx = -1
                var bestScore = Float.NEGATIVE_INFINITY
                for (k in 0..7) {
                    val nx = cx + dx8[k]
                    val ny = cy + dy8[k]
                    if (nx <= 0 || nx >= width - 1 || ny <= 0 || ny >= height - 1) continue
                    val nIdx = ny * width + nx
                    if (visited[nIdx] || edgeMap[nIdx] != 2.toByte()) continue
                    val dot = dx8[k] * prevDx + dy8[k] * prevDy
                    val turnBias = if (prevDx == 0 && prevDy == 0) 0f else dot * 28f
                    val score = nms[nIdx] + turnBias
                    if (score > bestScore) {
                        bestScore = score
                        bestIdx = nIdx
                    }
                }
                if (bestIdx == -1) break
                visited[bestIdx] = true
                val nx = bestIdx % width
                val ny = bestIdx / width
                prevDx = nx - cx
                prevDy = ny - cy
                cx = nx
                cy = ny
                outX[len] = cx
                outY[len] = cy
                len++
            }
            return len
        }

        val forwardX = IntArray(width * 3)
        val forwardY = IntArray(width * 3)
        val backwardX = IntArray(width * 3)
        val backwardY = IntArray(width * 3)

        for (seedIdx in strongSeeds) {
            if (visited[seedIdx]) continue
            visited[seedIdx] = true
            val sx = seedIdx % width
            val sy = seedIdx / width

            val fLen = traceArm(sx, sy, 0, 0, forwardX, forwardY)
            val initBackDx = if (fLen > 0) -(forwardX[0] - sx) else 0
            val initBackDy = if (fLen > 0) -(forwardY[0] - sy) else 0
            val bLen = traceArm(sx, sy, initBackDx, initBackDy, backwardX, backwardY)

            val totalPts = bLen + 1 + fLen
            if (totalPts < MIN_POLYLINE_POINTS) continue

            val xs = FloatArray(totalPts)
            val ys = FloatArray(totalPts)
            var cursor = 0
            for (i in bLen - 1 downTo 0) {
                xs[cursor] = backwardX[i].toFloat()
                ys[cursor] = backwardY[i].toFloat()
                cursor++
            }
            xs[cursor] = sx.toFloat()
            ys[cursor] = sy.toFloat()
            cursor++
            for (i in 0 until fLen) {
                xs[cursor] = forwardX[i].toFloat()
                ys[cursor] = forwardY[i].toFloat()
                cursor++
            }

            // Compute saliency before simplification: length + gradient + perimeter preference
            var energy = 0f
            var radialSpread = 0f
            val halfW = width * 0.5f
            val halfH = height * 0.5f
            for (p in 0 until totalPts) {
                val ix = xs[p].toInt().coerceIn(0, width - 1)
                val iy = ys[p].toInt().coerceIn(0, height - 1)
                energy += nms[iy * width + ix]
                radialSpread += abs(xs[p] - halfW) / halfW + abs(ys[p] - halfH) / halfH
            }

            val simplified = simplifyRdp(xs, ys, totalPts, RDP_EPSILON_PX, width.toFloat(), height.toFloat())
            if (simplified.size < 4) continue // at least 2 points (4 floats)

            val arcLen = computeNormalizedArcLength(simplified)
            val spanDiag = computeNormalizedSpanDiagonal(simplified)
            if (arcLen < 0.042f || spanDiag < 0.036f) continue

            val avgEnergy = energy / totalPts
            val outerWeight = 1f + (radialSpread / totalPts) * 0.25f
            val score = (totalPts * 4.5f + avgEnergy) * outerWeight
            candidates.add(ScoredPolyline(simplified, score, arcLen))
        }

        if (candidates.size < MIN_KEEP_CONTOURS) {
            return cachedFallback
        }

        candidates.sortByDescending { it.score }
        val limit = min(MAX_KEEP_CONTOURS, candidates.size)
        val topKept = candidates.subList(0, limit).sortedByDescending { it.arcLength }
        val result = ArrayList<FloatArray>(limit)
        for (i in 0 until limit) {
            result.add(topKept[i].normalizedPoints)
        }
        return ContourPathData(polylines = result, aspectRatio = aspectRatio, isFallback = false)
    }

    private data class ScoredPolyline(
        val normalizedPoints: FloatArray,
        val score: Float,
        val arcLength: Float
    )

    private fun computeNormalizedArcLength(pts: FloatArray): Float {
        var total = 0f
        var i = 2
        while (i < pts.size) {
            total += hypot(pts[i] - pts[i - 2], pts[i + 1] - pts[i - 1])
            i += 2
        }
        return total
    }

    private fun computeNormalizedSpanDiagonal(pts: FloatArray): Float {
        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var i = 0
        while (i < pts.size) {
            val x = pts[i]
            val y = pts[i + 1]
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            i += 2
        }
        return hypot(maxX - minX, maxY - minY)
    }

    private fun simplifyRdp(
        xs: FloatArray,
        ys: FloatArray,
        count: Int,
        epsilon: Float,
        normW: Float,
        normH: Float
    ): FloatArray {
        val keep = BooleanArray(count)
        keep[0] = true
        keep[count - 1] = true

        // Iterative stack prevents recursion depth issues on long perimeter chains
        val stackStart = IntArray(count)
        val stackEnd = IntArray(count)
        var sp = 0
        stackStart[sp] = 0
        stackEnd[sp] = count - 1
        sp++

        while (sp > 0) {
            sp--
            val start = stackStart[sp]
            val end = stackEnd[sp]
            if (end - start <= 1) continue

            val ax = xs[start]
            val ay = ys[start]
            val bx = xs[end]
            val by = ys[end]
            val dx = bx - ax
            val dy = by - ay
            val segLen = hypot(dx, dy)

            var maxDist = -1f
            var index = -1
            for (i in start + 1 until end) {
                val dist = if (segLen < 1e-4f) {
                    hypot(xs[i] - ax, ys[i] - ay)
                } else {
                    abs(dy * xs[i] - dx * ys[i] + bx * ay - by * ax) / segLen
                }
                if (dist > maxDist) {
                    maxDist = dist
                    index = i
                }
            }
            if (maxDist > epsilon && index != -1) {
                keep[index] = true
                stackStart[sp] = start
                stackEnd[sp] = index
                sp++
                stackStart[sp] = index
                stackEnd[sp] = end
                sp++
            }
        }

        var kept = 0
        for (b in keep) if (b) kept++
        val out = FloatArray(kept * 2)
        var j = 0
        val maxX = (normW - 1f).coerceAtLeast(1f)
        val maxY = (normH - 1f).coerceAtLeast(1f)
        for (i in 0 until count) {
            if (keep[i]) {
                out[j++] = (xs[i] / maxX).coerceIn(0f, 1f)
                out[j++] = (ys[i] / maxY).coerceIn(0f, 1f)
            }
        }
        return out
    }
}
