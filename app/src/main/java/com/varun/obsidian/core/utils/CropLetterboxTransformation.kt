package com.varun.obsidian.core.utils

import android.graphics.Bitmap
import android.os.Build
import coil.size.Size
import coil.transform.Transformation

class CropLetterboxTransformation : Transformation {
    override val cacheKey: String = "com.varun.obsidian.core.utils.CropLetterboxTransformation"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val width = input.width
        val height = input.height
        if (width <= 10 || height <= 10) return input

        // Fast-path: 4K square album artwork (1:1 ratio) does not have letterboxing.
        // Return original input immediately for zero latency and zero memory allocations.
        if (kotlin.math.abs(width - height) <= (width * 0.02f)) {
            return input
        }

        // Hardware bitmaps cannot be read via getPixel(). Create a temporary readable software copy if needed.
        // (Bitmap.Config.HARDWARE only exists on API 26+; below that this branch is unreachable.)
        // OWNERSHIP RULE: `input` is owned by Coil and NEVER recycled here — a shared/cached
        // bitmap recycled mid-decode is the classic source of "RGB garbage" frames downstream.
        val readableBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && input.config == Bitmap.Config.HARDWARE) {
            try {
                input.copy(Bitmap.Config.ARGB_8888, false) ?: return input
            } catch (_: Exception) {
                return input
            }
        } else {
            input
        }

        try {
            // Check if a row of pixels at y is essentially a black letterbox band
            fun isBlackRow(y: Int): Boolean {
                val sampleXs = intArrayOf(
                    (width * 0.05f).toInt(),
                    (width * 0.20f).toInt(),
                    (width * 0.50f).toInt(),
                    (width * 0.80f).toInt(),
                    (width * 0.95f).toInt()
                )
                for (x in sampleXs) {
                    val pixel = readableBitmap.getPixel(x.coerceIn(0, width - 1), y)
                    val r = (pixel shr 16) and 0xFF
                    val g = (pixel shr 8) and 0xFF
                    val b = pixel and 0xFF
                    // Allow compression noise up to 30 (common in YouTube JPEG letterboxes)
                    if (r > 30 || g > 30 || b > 30) return false
                }
                return true
            }

            // Check if a column of pixels at x is essentially a black pillarbox band
            fun isBlackColumn(x: Int): Boolean {
                val sampleYs = intArrayOf(
                    (height * 0.05f).toInt(),
                    (height * 0.20f).toInt(),
                    (height * 0.50f).toInt(),
                    (height * 0.80f).toInt(),
                    (height * 0.95f).toInt()
                )
                for (y in sampleYs) {
                    val pixel = readableBitmap.getPixel(x, y.coerceIn(0, height - 1))
                    val r = (pixel shr 16) and 0xFF
                    val g = (pixel shr 8) and 0xFF
                    val b = pixel and 0xFF
                    if (r > 30 || g > 30 || b > 30) return false
                }
                return true
            }

            // Letterbox on 4:3 (e.g. 480x360 for 16:9 content) is ~12.5% on top and ~12.5% on bottom (45px each)
            // Scan up to 26% from top
            val maxScanY = (height * 0.26f).toInt()
            var topBlack = 0
            for (y in 0 until maxScanY) {
                if (isBlackRow(y)) {
                    topBlack++
                } else {
                    break
                }
            }

            // Scan up to 26% from bottom
            var bottomBlack = 0
            for (y in (height - 1) downTo (height - maxScanY)) {
                if (isBlackRow(y)) {
                    bottomBlack++
                } else {
                    break
                }
            }

            // Pillarbox check: scan up to 26% from left & right
            val maxScanX = (width * 0.26f).toInt()
            var leftBlack = 0
            for (x in 0 until maxScanX) {
                if (isBlackColumn(x)) {
                    leftBlack++
                } else {
                    break
                }
            }
            var rightBlack = 0
            for (x in (width - 1) downTo (width - maxScanX)) {
                if (isBlackColumn(x)) {
                    rightBlack++
                } else {
                    break
                }
            }

            val minBarY = (height * 0.025f).toInt().coerceAtLeast(3)
            val minBarX = (width * 0.025f).toInt().coerceAtLeast(3)

            val cropTop = if (topBlack >= minBarY && bottomBlack >= minBarY) topBlack else 0
            val cropBottom = if (topBlack >= minBarY && bottomBlack >= minBarY) bottomBlack else 0

            val cropLeft = if (leftBlack >= minBarX && rightBlack >= minBarX) leftBlack else 0
            val cropRight = if (leftBlack >= minBarX && rightBlack >= minBarX) rightBlack else 0

            if (cropTop > 0 || cropBottom > 0 || cropLeft > 0 || cropRight > 0) {
                val newWidth = width - cropLeft - cropRight
                val newHeight = height - cropTop - cropBottom
                if (newWidth > 0 && newHeight > 0) {
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && input.config == Bitmap.Config.HARDWARE) {
                            val cropped = Bitmap.createBitmap(readableBitmap, cropLeft, cropTop, newWidth, newHeight)
                            return cropped.copy(Bitmap.Config.ARGB_8888, false) ?: cropped
                        } else {
                            return Bitmap.createBitmap(input, cropLeft, cropTop, newWidth, newHeight)
                        }
                    } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {
            // Graceful fallback to input bitmap if any inspection fails
        } finally {
            // GLITCH FIX: recycle ONLY the temporary software copy, and only when it is provably
            // not `input` (Coil owns `input`; recycling a shared/cached bitmap mid-pipeline is
            // what produced RGB-garbage frames downstream). The temp copy is never aliased into
            // the return value: cropped results are created via Bitmap.createBitmap, which copies.
            if (readableBitmap !== input && !readableBitmap.isRecycled) {
                try {
                    readableBitmap.recycle()
                } catch (_: Exception) {
                }
            }
        }

        return input
    }

    override fun equals(other: Any?): Boolean = other is CropLetterboxTransformation
    override fun hashCode(): Int = cacheKey.hashCode()
}
