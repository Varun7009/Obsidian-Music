package com.varun.obsidian.core.components

import android.graphics.BlurMaskFilter
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Thread-safe cache for Skia [BlurMaskFilter] instances to avoid continuous native allocations
 * during draw passes.
 */
object BlurMaskFilterCache {
    private val cache = ConcurrentHashMap<Int, BlurMaskFilter>()

    fun get(radius: Float, style: BlurMaskFilter.Blur = BlurMaskFilter.Blur.NORMAL): BlurMaskFilter {
        val safeRadius = if (radius.isFinite() && radius >= 0.5f) radius else 0.5f
        // Quantize radius to nearest 0.5 to keep cache size bounded while visually indistinguishable
        val quantizedHalfInt = (safeRadius * 2f).roundToInt()
        val key = (quantizedHalfInt shl 2) or (style.ordinal and 0x3)
        return cache.computeIfAbsent(key) {
            val finalRadius = (quantizedHalfInt / 2f).coerceAtLeast(0.5f)
            BlurMaskFilter(finalRadius, style)
        }
    }
}
