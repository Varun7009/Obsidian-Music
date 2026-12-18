package com.varun.obsidian.core.components

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import com.varun.obsidian.core.playback.TrackTransitionDirection
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal enum class ShatterDirection {
    RIGHT_TO_LEFT,
    LEFT_TO_RIGHT,
    UP_TO_DOWN;

    companion object {
        fun fromTransitionDirection(direction: Int): ShatterDirection = when {
            direction < 0 -> LEFT_TO_RIGHT
            direction == TrackTransitionDirection.PICK_UP_TO_DOWN -> UP_TO_DOWN
            else -> RIGHT_TO_LEFT
        }
    }
}


internal object ShatterWaveMath {
    const val MIN_DURATION = 0.8f
    const val MAX_DURATION = 1.2f
    const val MAX_DELAY_PRIMARY = 0.9f
    const val MAX_DELAY_CROSS = 0.125f
    const val STRETCH = 0.145f
    // Ensures every staggered vertex of the slowest corner triangle reaches tProgress = 1.0 before end.
    const val TOTAL_DURATION = MAX_DURATION + MAX_DELAY_PRIMARY + MAX_DELAY_CROSS + (STRETCH * MAX_DURATION)
    // Complete all triangle motion by 96% so the final 4% cross-dissolves seamlessly onto the native clipped card.
    const val SETTLE_PHASE_FRACTION = 0.96f
    const val STANDALONE_DURATION_MS = 2850
    const val RAPID_DURATION_MS = 1750
    const val CAMERA_Z_FACTOR = 0.65f // Matches fov=80, camera.z=60 relative to plane width=100

    fun easeInOutCubic(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return if (x < 0.5f) {
            4f * x * x * x
        } else {
            val f = -2f * x + 2f
            1f - (f * f * f) * 0.5f
        }
    }

    fun cubicBezier(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val u = 1f - t
        val uu = u * u
        val tt = t * t
        return (uu * u * p0) + (3f * uu * t * p1) + (3f * u * tt * p2) + (tt * t * p3)
    }

    fun mapLinear(x: Float, a1: Float, a2: Float, b1: Float, b2: Float): Float {
        val span = a2 - a1
        if (abs(span) < 1e-6f) return b1
        return b1 + (x - a1) * (b2 - b1) / span
    }

    fun baseTriangleDelay(
        cx: Float,
        cy: Float,
        halfW: Float,
        halfH: Float,
        direction: ShatterDirection,
        isIncoming: Boolean,
    ): Float {
        val safeHalfW = halfW.coerceAtLeast(1e-3f)
        val safeHalfH = halfH.coerceAtLeast(1e-3f)
        val delayPrimary = when (direction) {
            ShatterDirection.RIGHT_TO_LEFT -> mapLinear(cx, +safeHalfW, -safeHalfW, 0f, MAX_DELAY_PRIMARY)
            ShatterDirection.LEFT_TO_RIGHT -> mapLinear(cx, -safeHalfW, +safeHalfW, 0f, MAX_DELAY_PRIMARY)
            ShatterDirection.UP_TO_DOWN -> mapLinear(cy, -safeHalfH, +safeHalfH, 0f, MAX_DELAY_PRIMARY)
        }.coerceIn(0f, MAX_DELAY_PRIMARY)

        val crossAbs = if (direction == ShatterDirection.UP_TO_DOWN) abs(cx) else abs(cy)
        val crossHalf = if (direction == ShatterDirection.UP_TO_DOWN) safeHalfW else safeHalfH
        val delayCross = if (isIncoming) {
            mapLinear(crossAbs, 0f, crossHalf, 0f, MAX_DELAY_CROSS)
        } else {
            mapLinear(crossAbs, 0f, crossHalf, MAX_DELAY_CROSS, 0f)
        }.coerceIn(0f, MAX_DELAY_CROSS)

        return (delayPrimary + delayCross).coerceAtLeast(0f)
    }

    fun triangleDelay(
        cx: Float,
        cy: Float,
        halfW: Float,
        halfH: Float,
        direction: ShatterDirection,
        isIncoming: Boolean,
        duration: Float,
        jitter01: Float,
    ): Float = (
        baseTriangleDelay(cx, cy, halfW, halfH, direction, isIncoming) +
            jitter01.coerceIn(0f, 1f) * STRETCH * duration
        ).coerceAtLeast(0f)
}

/** Deterministic Mulberry32 PRNG avoiding per-frame allocations. */
private class FastRng(private var state: Int) {
    fun nextFloat(): Float {
        state += 0x6D2B79F5
        var t = state
        t = (t xor (t ushr 15)) * (t or 1)
        t = t xor (t + (t xor (t ushr 7)) * (t or 61))
        val unsigned = (t xor (t ushr 14)).toLong() and 0xFFFFFFFFL
        return unsigned.toFloat() / 4294967296f
    }

    fun range(minVal: Float, maxVal: Float): Float = minVal + (maxVal - minVal) * nextFloat()

    fun spread(span: Float): Float = (nextFloat() - 0.5f) * span
}

/**
 * Independent projection + depth-binning buffers for one slide (`out` or `in`), preventing any
 * cross-slide overwrite when interleaving depth bands.
 */
internal class SlideProjectionBuffers {
    companion object {
        const val Z_SLICES = 32 // 16 behind z=0, 1 flat z=0, 16 in front z>0 (indices 0..32)
        const val FLAT_SLICE = 16
        const val HALF_SLICES = 16
    }

    var activeCount: Int = 0
    var verts = FloatArray(0)
    var texs = FloatArray(0)
    var avgZ = FloatArray(0)
    var sliceOf = IntArray(0)

    val sliceHeads = IntArray(Z_SLICES + 1)
    var nextInSlice = IntArray(0)

    fun ensureCapacity(maxTriangles: Int) {
        if (avgZ.size < maxTriangles) {
            verts = FloatArray(maxTriangles * 6)
            texs = FloatArray(maxTriangles * 6)
            avgZ = FloatArray(maxTriangles)
            sliceOf = IntArray(maxTriangles)
            nextInSlice = IntArray(maxTriangles)
        }
    }

    fun resetSlices() {
        for (i in sliceHeads.indices) sliceHeads[i] = -1
    }
}


internal class ShatterMeshBuffers(private val lowMemory: Boolean = false) {
    companion object {
        // Caps each drawVertices submission to 18,000 vertices (36,000 floats) so dense grids never overflow 16-bit HWUI buffers.
        const val MAX_TRIS_PER_DRAW = 6_000
    }

    var builtW = -1f
        private set
    var builtH = -1f
        private set
    private var previousProgress = 1f
    private var previousWaveNonce = 0L

    // Resize the projected mesh during a wave so every shard keeps its trajectory.
    fun beginFrame(
        w: Float,
        h: Float,
        direction: ShatterDirection,
        radius: Float,
        progress: Float,
        waveNonce: Long = 0L,
    ): Boolean {
        val newWave = if (waveNonce != 0L) {
            builtDirection != direction || previousWaveNonce != waveNonce
        } else {
            builtDirection != direction || progress < previousProgress
        }
        if (newWave) ensureBuilt(w, h, direction, radius)
        // A size-only redraw changes the canvas scale and crop, not the projected vertices.
        val needsProjection = newWave || progress != previousProgress
        previousProgress = progress
        previousWaveNonce = waveNonce
        return needsProjection
    }

    private var builtCols = -1
    private var builtRows = -1
    var builtCornerRadius = -1f
        private set
    private var builtCellW = 0f
    private var builtCellH = 0f
    private var builtDirection: ShatterDirection? = null

    internal var lastClipRx = -1f
    internal var lastClipRy = -1f

    private val flatClipPath = AndroidPath()
    private var flatPathW = -1f
    private var flatPathH = -1f
    private var flatPathRx = -1f
    private var flatPathRy = -1f

    fun updateFlatClipPath(meshW: Float, meshH: Float, rx: Float, ry: Float): AndroidPath {
        if (abs(meshW - flatPathW) > 0.25f ||
            abs(meshH - flatPathH) > 0.25f ||
            abs(rx - flatPathRx) > 0.25f ||
            abs(ry - flatPathRy) > 0.25f
        ) {
            flatClipPath.rewind()
            flatClipPath.addRoundRect(0f, 0f, meshW, meshH, rx, ry, AndroidPath.Direction.CW)
            flatPathW = meshW
            flatPathH = meshH
            flatPathRx = rx
            flatPathRy = ry
        }
        return flatClipPath
    }

    var triangleCount: Int = 0
        private set

    // Shared static separated-face geometry (centered at 0,0)
    private var triCx = FloatArray(0)
    private var triCy = FloatArray(0)
    private var localVx = FloatArray(0) // 3 floats per triangle
    private var localVy = FloatArray(0)

    // Outgoing ('out') per-triangle + per-vertex delay attributes
    var outDelay0 = FloatArray(0)
        private set
    var outDelay1 = FloatArray(0)
        private set
    var outDelay2 = FloatArray(0)
        private set
    var outDuration = FloatArray(0)
        private set
    private var outC0x = FloatArray(0)
    private var outC0y = FloatArray(0)
    private var outC0z = FloatArray(0)
    private var outC1x = FloatArray(0)
    private var outC1y = FloatArray(0)
    private var outC1z = FloatArray(0)
    var outBaseTex = FloatArray(0)
        private set

    // Incoming ('in') per-triangle + per-vertex delay attributes
    var inDelay0 = FloatArray(0)
        private set
    var inDelay1 = FloatArray(0)
        private set
    var inDelay2 = FloatArray(0)
        private set
    var inDuration = FloatArray(0)
        private set
    private var inC0x = FloatArray(0)
    private var inC0y = FloatArray(0)
    private var inC0z = FloatArray(0)
    private var inC1x = FloatArray(0)
    private var inC1y = FloatArray(0)
    private var inC1z = FloatArray(0)
    var inBaseTex = FloatArray(0)
        private set

    // Independent projection buffers for Outgoing and Incoming slides (never alias/overwrite!)
    val outProj = SlideProjectionBuffers()
    val inProj = SlideProjectionBuffers()

    private var emitVerts = FloatArray(0)
    private var emitTexs = FloatArray(0)

    // Cached bottom DstIn fade shader so Compose DrawScope makes zero per-frame allocations
    private var cachedFadeAlpha = -1f
    private var cachedFadeGradient: LinearGradient? = null

    fun ensureBuilt(
        width: Float,
        height: Float,
        direction: ShatterDirection,
        cornerRadiusPx: Float = 0f,
    ) {
        val minDim = min(width, height)
        val gridDim = (minDim / 10f).toInt().coerceIn(32, if (lowMemory) 44 else 64)
        val cols = if (width >= height) gridDim else max(12, (gridDim * (width / height)).toInt())
        val rows = if (height >= width) gridDim else max(12, (gridDim * (height / width)).toInt())
        val clampedRadius = cornerRadiusPx.coerceIn(0f, minDim * 0.5f)

        if (abs(width - builtW) < 1f &&
            abs(height - builtH) < 1f &&
            cols == builtCols &&
            rows == builtRows &&
            abs(clampedRadius - builtCornerRadius) < 1f &&
            direction == builtDirection
        ) {
            return
        }

        builtW = width
        builtH = height
        builtCols = cols
        builtRows = rows
        builtCornerRadius = clampedRadius
        builtDirection = direction

        val maxCount = cols * rows * 2
        if (triCx.size < maxCount) {
            triCx = FloatArray(maxCount)
            triCy = FloatArray(maxCount)
            localVx = FloatArray(maxCount * 3)
            localVy = FloatArray(maxCount * 3)

            outDelay0 = FloatArray(maxCount)
            outDelay1 = FloatArray(maxCount)
            outDelay2 = FloatArray(maxCount)
            outDuration = FloatArray(maxCount)
            outC0x = FloatArray(maxCount)
            outC0y = FloatArray(maxCount)
            outC0z = FloatArray(maxCount)
            outC1x = FloatArray(maxCount)
            outC1y = FloatArray(maxCount)
            outC1z = FloatArray(maxCount)
            outBaseTex = FloatArray(maxCount * 6)

            inDelay0 = FloatArray(maxCount)
            inDelay1 = FloatArray(maxCount)
            inDelay2 = FloatArray(maxCount)
            inDuration = FloatArray(maxCount)
            inC0x = FloatArray(maxCount)
            inC0y = FloatArray(maxCount)
            inC0z = FloatArray(maxCount)
            inC1x = FloatArray(maxCount)
            inC1y = FloatArray(maxCount)
            inC1z = FloatArray(maxCount)
            inBaseTex = FloatArray(maxCount * 6)

            outProj.ensureCapacity(maxCount)
            inProj.ensureCapacity(maxCount)
            if (emitVerts.size < MAX_TRIS_PER_DRAW * 6) {
                emitVerts = FloatArray(MAX_TRIS_PER_DRAW * 6)
                emitTexs = FloatArray(MAX_TRIS_PER_DRAW * 6)
            }
        }

        val halfW = width * 0.5f
        val halfH = height * 0.5f
        val cellW = width / cols.toFloat()
        val cellH = height / rows.toFloat()
        builtCellW = cellW
        builtCellH = cellH
        lastClipRx = -1f
        lastClipRy = -1f
        val innerW = (halfW - clampedRadius).coerceAtLeast(0f)
        val innerH = (halfH - clampedRadius).coerceAtLeast(0f)

        val outRng = FastRng(0x51A77E11)
        val inRng = FastRng(0x3B9ACA07)

        var triIdx = 0
        for (r in 0 until rows) {
            val y0 = -halfH + r * cellH
            val y1 = y0 + cellH
            for (c in 0 until cols) {
                val x0 = -halfW + c * cellW
                val x1 = x0 + cellW

                triIdx = tryAddTriangle(
                    triIdx, x0, y0, x0, y1, x1, y0,
                    width, height, halfW, halfH, minDim, clampedRadius, innerW, innerH, direction, outRng, inRng
                )
                triIdx = tryAddTriangle(
                    triIdx, x0, y1, x1, y1, x1, y0,
                    width, height, halfW, halfH, minDim, clampedRadius, innerW, innerH, direction, outRng, inRng
                )
            }
        }
        triangleCount = triIdx
    }

    private fun tryAddTriangle(
        idx: Int,
        rawAx: Float,
        rawAy: Float,
        rawBx: Float,
        rawBy: Float,
        rawCx: Float,
        rawCy: Float,
        w: Float,
        h: Float,
        halfW: Float,
        halfH: Float,
        minDim: Float,
        radius: Float,
        innerW: Float,
        innerH: Float,
        direction: ShatterDirection,
        outRng: FastRng,
        inRng: FastRng,
    ): Int {
        var ax = rawAx
        var ay = rawAy
        var bx = rawBx
        var by = rawBy
        var cx = rawCx
        var cy = rawCy

        if (radius > 1f) {
            val outA = isOutsideCorner(ax, ay, innerW, innerH, radius)
            val outB = isOutsideCorner(bx, by, innerW, innerH, radius)
            val outC = isOutsideCorner(cx, cy, innerW, innerH, radius)
            // Skip triangles fully outside the rounded card corner so settled shape matches RoundedCornerShape
            if (outA && outB && outC) return idx
            if (outA) {
                val clampedX = clampCornerX(ax, ay, innerW, innerH, radius)
                val clampedY = clampCornerY(ax, ay, innerW, innerH, radius)
                ax = clampedX
                ay = clampedY
            }
            if (outB) {
                val clampedX = clampCornerX(bx, by, innerW, innerH, radius)
                val clampedY = clampCornerY(bx, by, innerW, innerH, radius)
                bx = clampedX
                by = clampedY
            }
            if (outC) {
                val clampedX = clampCornerX(cx, cy, innerW, innerH, radius)
                val clampedY = clampCornerY(cx, cy, innerW, innerH, radius)
                cx = clampedX
                cy = clampedY
            }
        }

        val centX = (ax + bx + cx) / 3f
        val centY = (ay + by + cy) / 3f
        triCx[idx] = centX
        triCy[idx] = centY

        val vBase = idx * 3
        localVx[vBase] = ax - centX
        localVy[vBase] = ay - centY
        localVx[vBase + 1] = bx - centX
        localVy[vBase + 1] = by - centY
        localVx[vBase + 2] = cx - centX
        localVy[vBase + 2] = cy - centY

        val tBase = idx * 6
        outBaseTex[tBase] = ax + halfW
        outBaseTex[tBase + 1] = ay + halfH
        outBaseTex[tBase + 2] = bx + halfW
        outBaseTex[tBase + 3] = by + halfH
        outBaseTex[tBase + 4] = cx + halfW
        outBaseTex[tBase + 5] = cy + halfH

        inBaseTex[tBase] = outBaseTex[tBase]
        inBaseTex[tBase + 1] = outBaseTex[tBase + 1]
        inBaseTex[tBase + 2] = outBaseTex[tBase + 2]
        inBaseTex[tBase + 3] = outBaseTex[tBase + 3]
        inBaseTex[tBase + 4] = outBaseTex[tBase + 4]
        inBaseTex[tBase + 5] = outBaseTex[tBase + 5]

        
        val outDur = outRng.range(ShatterWaveMath.MIN_DURATION, ShatterWaveMath.MAX_DURATION)
        val outBaseDelay = ShatterWaveMath.baseTriangleDelay(centX, centY, halfW, halfH, direction, isIncoming = false)
        outDuration[idx] = outDur
        outDelay0[idx] = outBaseDelay + outRng.nextFloat() * ShatterWaveMath.STRETCH * outDur
        outDelay1[idx] = outBaseDelay + outRng.nextFloat() * ShatterWaveMath.STRETCH * outDur
        outDelay2[idx] = outBaseDelay + outRng.nextFloat() * ShatterWaveMath.STRETCH * outDur
        populateControlVectors(
            idx = idx,
            centX = centX,
            centY = centY,
            w = w,
            h = h,
            minDim = minDim,
            direction = direction,
            sign = +1f,
            rng = outRng,
            c0xArr = outC0x,
            c0yArr = outC0y,
            c0zArr = outC0z,
            c1xArr = outC1x,
            c1yArr = outC1y,
            c1zArr = outC1z,
        )

        // Incoming ('in') per-triangle attributes + 3 staggered per-vertex delays
        val inDur = inRng.range(ShatterWaveMath.MIN_DURATION, ShatterWaveMath.MAX_DURATION)
        val inBaseDelay = ShatterWaveMath.baseTriangleDelay(centX, centY, halfW, halfH, direction, isIncoming = true)
        inDuration[idx] = inDur
        inDelay0[idx] = inBaseDelay + inRng.nextFloat() * ShatterWaveMath.STRETCH * inDur
        inDelay1[idx] = inBaseDelay + inRng.nextFloat() * ShatterWaveMath.STRETCH * inDur
        inDelay2[idx] = inBaseDelay + inRng.nextFloat() * ShatterWaveMath.STRETCH * inDur
        populateControlVectors(
            idx = idx,
            centX = centX,
            centY = centY,
            w = w,
            h = h,
            minDim = minDim,
            direction = direction,
            sign = -1f,
            rng = inRng,
            c0xArr = inC0x,
            c0yArr = inC0y,
            c0zArr = inC0z,
            c1xArr = inC1x,
            c1yArr = inC1y,
            c1zArr = inC1z,
        )
        return idx + 1
    }

    private fun isOutsideCorner(
        x: Float,
        y: Float,
        innerW: Float,
        innerH: Float,
        rx: Float,
        ry: Float = rx,
    ): Boolean {
        val ax = abs(x)
        val ay = abs(y)
        if (ax <= innerW || ay <= innerH) return false
        val dx = (ax - innerW) / rx
        val dy = (ay - innerH) / ry
        return (dx * dx + dy * dy) > 1f
    }

    private fun clampCornerX(x: Float, y: Float, innerW: Float, innerH: Float, rx: Float, ry: Float = rx): Float {
        val dx = (abs(x) - innerW) / rx
        val dy = (abs(y) - innerH) / ry
        val dist = hypot(dx, dy).coerceAtLeast(1e-4f)
        val sx = if (x >= 0f) 1f else -1f
        return sx * (innerW + (dx / dist) * rx)
    }

    private fun clampCornerY(x: Float, y: Float, innerW: Float, innerH: Float, rx: Float, ry: Float = rx): Float {
        val dx = (abs(x) - innerW) / rx
        val dy = (abs(y) - innerH) / ry
        val dist = hypot(dx, dy).coerceAtLeast(1e-4f)
        val sy = if (y >= 0f) 1f else -1f
        return sy * (innerH + (dy / dist) * ry)
    }

    private fun populateControlVectors(
        idx: Int,
        centX: Float,
        centY: Float,
        w: Float,
        h: Float,
        minDim: Float,
        direction: ShatterDirection,
        sign: Float,
        rng: FastRng,
        c0xArr: FloatArray,
        c0yArr: FloatArray,
        c0zArr: FloatArray,
        c1xArr: FloatArray,
        c1yArr: FloatArray,
        c1zArr: FloatArray,
    ) {
        val maxDim = max(w, h)
        val zAmp = 0.22f * maxDim
        when (direction) {
            ShatterDirection.LEFT_TO_RIGHT -> {
                val sy = if (centY >= 0f) 1f else -1f
                c0xArr[idx] = sign * rng.range(0.1f, 0.3f) * 0.50f * w
                c0yArr[idx] = sign * sy * rng.range(0.1f, 0.3f) * 1.167f * minDim
                c0zArr[idx] = sign * rng.spread(zAmp)

                c1xArr[idx] = sign * rng.range(0.3f, 0.6f) * 0.50f * w
                c1yArr[idx] = sign * (-sy) * rng.range(0.3f, 0.6f) * 1.167f * minDim
                c1zArr[idx] = sign * rng.spread(zAmp)
            }

            ShatterDirection.RIGHT_TO_LEFT -> {
                val sy = if (centY >= 0f) 1f else -1f
                c0xArr[idx] = -sign * rng.range(0.1f, 0.3f) * 0.50f * w
                c0yArr[idx] = sign * sy * rng.range(0.1f, 0.3f) * 1.167f * minDim
                c0zArr[idx] = sign * rng.spread(zAmp)

                c1xArr[idx] = -sign * rng.range(0.3f, 0.6f) * 0.50f * w
                c1yArr[idx] = sign * (-sy) * rng.range(0.3f, 0.6f) * 1.167f * minDim
                c1zArr[idx] = sign * rng.spread(zAmp)
            }

            ShatterDirection.UP_TO_DOWN -> {
                val sx = if (centX >= 0f) 1f else -1f
                c0xArr[idx] = sign * sx * rng.range(0.1f, 0.3f) * 1.167f * minDim
                c0yArr[idx] = sign * rng.range(0.1f, 0.3f) * 0.50f * h
                c0zArr[idx] = sign * rng.spread(zAmp)

                c1xArr[idx] = sign * (-sx) * rng.range(0.3f, 0.6f) * 1.167f * minDim
                c1yArr[idx] = sign * rng.range(0.3f, 0.6f) * 0.50f * h
                c1zArr[idx] = sign * rng.spread(zAmp)
            }
        }
    }

    /**
     * Projects visible triangles for either outgoing or incoming into its dedicated [SlideProjectionBuffers].
     */
    fun projectSlide(
        isIncoming: Boolean,
        uTime: Float,
        halfW: Float,
        halfH: Float,
        camZ: Float,
        zRange: Float,
        clipRx: Float = 0f,
        clipRy: Float = 0f,
    ): Int {
        val target = if (isIncoming) inProj else outProj
        target.resetSlices()

        val d0Arr = if (isIncoming) inDelay0 else outDelay0
        val d1Arr = if (isIncoming) inDelay1 else outDelay1
        val d2Arr = if (isIncoming) inDelay2 else outDelay2
        val durArr = if (isIncoming) inDuration else outDuration
        val c0xArr = if (isIncoming) inC0x else outC0x
        val c0yArr = if (isIncoming) inC0y else outC0y
        val c0zArr = if (isIncoming) inC0z else outC0z
        val c1xArr = if (isIncoming) inC1x else outC1x
        val c1yArr = if (isIncoming) inC1y else outC1y
        val c1zArr = if (isIncoming) inC1z else outC1z
        val texSrc = if (isIncoming) inBaseTex else outBaseTex

        val projVerts = target.verts
        val projTexs = target.texs
        val projZ = target.avgZ
        val projSlice = target.sliceOf
        val sliceHeads = target.sliceHeads
        val nextInSlice = target.nextInSlice

        val safeZRange = zRange.coerceAtLeast(1f)
        val minPerspZ = camZ * 0.25f

        val applyLiveCornerClip = clipRx > builtCornerRadius + 0.5f || clipRy > builtCornerRadius + 0.5f
        val safeClipRx = if (applyLiveCornerClip) clipRx.coerceIn(1e-3f, halfW.coerceAtLeast(1e-3f)) else 1f
        val safeClipRy = if (applyLiveCornerClip) clipRy.coerceIn(1e-3f, halfH.coerceAtLeast(1e-3f)) else 1f
        val clipInnerW = if (applyLiveCornerClip) (halfW - safeClipRx).coerceAtLeast(0f) else halfW
        val clipInnerH = if (applyLiveCornerClip) (halfH - safeClipRy).coerceAtLeast(0f) else halfH

        var activeCount = 0
        for (i in 0 until triangleCount) {
            val dur = durArr[i]
            val td0 = d0Arr[i]
            val td1 = d1Arr[i]
            val td2 = d2Arr[i]

            val minD = min(td0, min(td1, td2))
            val maxD = max(td0, max(td1, td2))

            if (uTime <= minD && isIncoming) continue // Incoming at t=0 has scale 0 -> invisible
            if (uTime >= maxD + dur && !isIncoming) continue // Outgoing at t=1 has scale 0 -> invisible

            var useClampedCorner = false
            var cax = 0f
            var cay = 0f
            var cbx = 0f
            var cby = 0f
            var ccx = 0f
            var ccy = 0f
            if (applyLiveCornerClip) {
                val cx0 = triCx[i]
                val cy0 = triCy[i]
                if (abs(cx0) + builtCellW > clipInnerW && abs(cy0) + builtCellH > clipInnerH) {
                    val vBase = i * 3
                    cax = cx0 + localVx[vBase]
                    cay = cy0 + localVy[vBase]
                    cbx = cx0 + localVx[vBase + 1]
                    cby = cy0 + localVy[vBase + 1]
                    ccx = cx0 + localVx[vBase + 2]
                    ccy = cy0 + localVy[vBase + 2]
                    val outA = isOutsideCorner(cax, cay, clipInnerW, clipInnerH, safeClipRx, safeClipRy)
                    val outB = isOutsideCorner(cbx, cby, clipInnerW, clipInnerH, safeClipRx, safeClipRy)
                    val outC = isOutsideCorner(ccx, ccy, clipInnerW, clipInnerH, safeClipRx, safeClipRy)
                    if (outA && outB && outC) continue
                    if (outA || outB || outC) {
                        useClampedCorner = true
                        if (outA) {
                            val nx = clampCornerX(cax, cay, clipInnerW, clipInnerH, safeClipRx, safeClipRy)
                            val ny = clampCornerY(cax, cay, clipInnerW, clipInnerH, safeClipRx, safeClipRy)
                            cax = nx
                            cay = ny
                        }
                        if (outB) {
                            val nx = clampCornerX(cbx, cby, clipInnerW, clipInnerH, safeClipRx, safeClipRy)
                            val ny = clampCornerY(cbx, cby, clipInnerW, clipInnerH, safeClipRx, safeClipRy)
                            cbx = nx
                            cby = ny
                        }
                        if (outC) {
                            val nx = clampCornerX(ccx, ccy, clipInnerW, clipInnerH, safeClipRx, safeClipRy)
                            val ny = clampCornerY(ccx, ccy, clipInnerW, clipInnerH, safeClipRx, safeClipRy)
                            ccx = nx
                            ccy = ny
                        }
                    }
                }
            }

            // Fast-path 1 & 2: all 3 vertices flat at z = 0 (outgoing before start or incoming after settle)
            if (uTime <= minD || uTime >= maxD + dur) {
                val outVBase = activeCount * 6
                if (useClampedCorner) {
                    writeTriangle(projVerts, outVBase, cax + halfW, cay + halfH, cbx + halfW, cby + halfH, ccx + halfW, ccy + halfH)
                    writeTriangle(projTexs, outVBase, cax + halfW, cay + halfH, cbx + halfW, cby + halfH, ccx + halfW, ccy + halfH)
                } else {
                    val inTBase = i * 6
                    System.arraycopy(texSrc, inTBase, projVerts, outVBase, 6)
                    System.arraycopy(texSrc, inTBase, projTexs, outVBase, 6)
                }
                projZ[activeCount] = 0f
                val slice = SlideProjectionBuffers.FLAT_SLICE
                projSlice[activeCount] = slice
                nextInSlice[activeCount] = sliceHeads[slice]
                sliceHeads[slice] = activeCount
                activeCount++
                continue
            }

            val tp0 = ShatterWaveMath.easeInOutCubic((uTime - td0).coerceIn(0f, dur) / dur)
            val tp1 = ShatterWaveMath.easeInOutCubic((uTime - td1).coerceIn(0f, dur) / dur)
            val tp2 = ShatterWaveMath.easeInOutCubic((uTime - td2).coerceIn(0f, dur) / dur)

            val sc0 = if (isIncoming) tp0 else (1f - tp0)
            val sc1 = if (isIncoming) tp1 else (1f - tp1)
            val sc2 = if (isIncoming) tp2 else (1f - tp2)
            if (sc0 + sc1 + sc2 <= 0.005f) continue

            val cx0 = triCx[i]
            val cy0 = triCy[i]
            val p1x = cx0 + c0xArr[i]
            val p1y = cy0 + c0yArr[i]
            val p1z = c0zArr[i]
            val p2x = cx0 + c1xArr[i]
            val p2y = cy0 + c1yArr[i]
            val p2z = c1zArr[i]

            val vBase = i * 3
            val outVBase = activeCount * 6
            val inTBase = i * 6
            val lvx0 = if (useClampedCorner) cax - cx0 else localVx[vBase]
            val lvy0 = if (useClampedCorner) cay - cy0 else localVy[vBase]
            val lvx1 = if (useClampedCorner) cbx - cx0 else localVx[vBase + 1]
            val lvy1 = if (useClampedCorner) cby - cy0 else localVy[vBase + 1]
            val lvx2 = if (useClampedCorner) ccx - cx0 else localVx[vBase + 2]
            val lvy2 = if (useClampedCorner) ccy - cy0 else localVy[vBase + 2]

            // Vertex 0
            val bx0 = ShatterWaveMath.cubicBezier(cx0, p1x, p2x, cx0, tp0)
            val by0 = ShatterWaveMath.cubicBezier(cy0, p1y, p2y, cy0, tp0)
            val bz0 = ShatterWaveMath.cubicBezier(0f, p1z, p2z, 0f, tp0)
            val persp0 = camZ / (camZ - bz0).coerceAtLeast(minPerspZ)
            projVerts[outVBase] = halfW + (bx0 + lvx0 * sc0) * persp0
            projVerts[outVBase + 1] = halfH + (by0 + lvy0 * sc0) * persp0

            // Vertex 1
            val bx1 = ShatterWaveMath.cubicBezier(cx0, p1x, p2x, cx0, tp1)
            val by1 = ShatterWaveMath.cubicBezier(cy0, p1y, p2y, cy0, tp1)
            val bz1 = ShatterWaveMath.cubicBezier(0f, p1z, p2z, 0f, tp1)
            val persp1 = camZ / (camZ - bz1).coerceAtLeast(minPerspZ)
            projVerts[outVBase + 2] = halfW + (bx1 + lvx1 * sc1) * persp1
            projVerts[outVBase + 3] = halfH + (by1 + lvy1 * sc1) * persp1

            // Vertex 2
            val bx2 = ShatterWaveMath.cubicBezier(cx0, p1x, p2x, cx0, tp2)
            val by2 = ShatterWaveMath.cubicBezier(cy0, p1y, p2y, cy0, tp2)
            val bz2 = ShatterWaveMath.cubicBezier(0f, p1z, p2z, 0f, tp2)
            val persp2 = camZ / (camZ - bz2).coerceAtLeast(minPerspZ)
            projVerts[outVBase + 4] = halfW + (bx2 + lvx2 * sc2) * persp2
            projVerts[outVBase + 5] = halfH + (by2 + lvy2 * sc2) * persp2

            if (useClampedCorner) {
                writeTriangle(projTexs, outVBase, cax + halfW, cay + halfH, cbx + halfW, cby + halfH, ccx + halfW, ccy + halfH)
            } else {
                System.arraycopy(texSrc, inTBase, projTexs, outVBase, 6)
            }

            val zMean = (bz0 + bz1 + bz2) / 3f
            projZ[activeCount] = zMean
            val slice = if (zMean < 0f) {
                // Map [-safeZRange, 0) -> slices 0..15 (strictly behind flat z=0 slice)
                val n = ((zMean + safeZRange) / safeZRange).coerceIn(0f, 0.999f)
                (n * SlideProjectionBuffers.HALF_SLICES).toInt().coerceIn(0, SlideProjectionBuffers.HALF_SLICES - 1)
            } else {
                // Map [0, +safeZRange] -> slices 17..32 (strictly in front of flat z=0 slice)
                val n = (zMean / safeZRange).coerceIn(0f, 0.999f)
                (SlideProjectionBuffers.FLAT_SLICE + 1) +
                    (n * SlideProjectionBuffers.HALF_SLICES).toInt().coerceIn(0, SlideProjectionBuffers.HALF_SLICES - 1)
            }
            projSlice[activeCount] = slice
            nextInSlice[activeCount] = sliceHeads[slice]
            sliceHeads[slice] = activeCount
            activeCount++
        }
        target.activeCount = activeCount
        return activeCount
    }

    private fun writeTriangle(
        dst: FloatArray,
        offset: Int,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        cx: Float,
        cy: Float,
    ) {
        dst[offset] = ax
        dst[offset + 1] = ay
        dst[offset + 2] = bx
        dst[offset + 3] = by
        dst[offset + 4] = cx
        dst[offset + 5] = cy
    }

    fun drawSlice(
        nativeCanvas: Canvas,
        slide: SlideProjectionBuffers,
        slice: Int,
        paint: AndroidPaint,
    ) {
        var idx = slide.sliceHeads[slice]
        if (idx == -1) return

        val srcVerts = slide.verts
        val srcTexs = slide.texs
        val nextInSlice = slide.nextInSlice

        while (idx != -1) {
            var emitTris = 0
            while (idx != -1 && emitTris < MAX_TRIS_PER_DRAW) {
                val src = idx * 6
                val dst = emitTris * 6
                System.arraycopy(srcVerts, src, emitVerts, dst, 6)
                System.arraycopy(srcTexs, src, emitTexs, dst, 6)
                emitTris++
                idx = nextInSlice[idx]
            }
            if (emitTris > 0) {
                nativeCanvas.drawVertices(
                    Canvas.VertexMode.TRIANGLES,
                    emitTris * 6, // Android Canvas.drawVertices expects float-array length (2 * numVertices), NOT vertex count!
                    emitVerts,
                    0,
                    emitTexs,
                    0,
                    null,
                    0,
                    null,
                    0,
                    0,
                    paint,
                )
            }
        }
    }

    fun bottomFadeShader(scrimP: Float): LinearGradient {
        val existing = cachedFadeGradient
        if (existing != null && abs(scrimP - cachedFadeAlpha) < 0.005f) return existing
        // Normalize height so resizing the artwork reuses the same fade.
        val grad = LinearGradient(
            0f, 0f, 0f, 1f,
            intArrayOf(
                0xFF000000.toInt(),
                0xFF000000.toInt(),
                (((1f - 0.10f * scrimP) * 255f).toInt().coerceIn(0, 255) shl 24),
                (((1f - 0.40f * scrimP) * 255f).toInt().coerceIn(0, 255) shl 24),
                (((1f - 0.75f * scrimP) * 255f).toInt().coerceIn(0, 255) shl 24),
                (((1f - scrimP) * 255f).toInt().coerceIn(0, 255) shl 24),
            ),
            floatArrayOf(0.00f, 0.50f, 0.68f, 0.80f, 0.90f, 1.00f),
            Shader.TileMode.CLAMP,
        )
        cachedFadeAlpha = scrimP
        cachedFadeGradient = grad
        return grad
    }
}

private val sharedDstInMaskPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
}


internal fun DrawScope.drawShatterWaveTransition(
    w: Float,
    h: Float,
    progress: Float,
    direction: Int,
    outColB: Bitmap,
    inColB: Bitmap,
    outColorShader: BitmapShader,
    inColorShader: BitmapShader,
    matrixA: Matrix,
    matrixB: Matrix,
    paint: AndroidPaint,
    buffers: ShatterMeshBuffers,
    cornerRadiusPx: Float = 0f,
    overflowPadPx: Float = 0f,
    bottomFadeAlpha: Float = 0f,
    waveNonce: Long = 0L,
) {
    if (w <= 1f || h <= 1f || outColB.isRecycled || inColB.isRecycled || outColB.width <= 0 || outColB.height <= 0 || inColB.width <= 0 || inColB.height <= 0) {
        return
    }
    val shatterDir = ShatterDirection.fromTransitionDirection(direction)
    val effectiveRadius = cornerRadiusPx.coerceIn(0f, min(w, h) * 0.5f)
    val needsProjection = buffers.beginFrame(w, h, shatterDir, effectiveRadius, progress, waveNonce)
    val meshW = buffers.builtW
    val meshH = buffers.builtH
    val clipRx = if (effectiveRadius > 0.5f) effectiveRadius * (meshW / w) else 0f
    val clipRy = if (effectiveRadius > 0.5f) effectiveRadius * (meshH / h) else 0f

    val p = progress.coerceIn(0f, 1f)
    val waveP = (p / ShatterWaveMath.SETTLE_PHASE_FRACTION).coerceIn(0f, 1f)
    val uTime = waveP * ShatterWaveMath.TOTAL_DURATION
    val halfW = meshW * 0.5f
    val halfH = meshH * 0.5f
    val maxDim = max(meshW, meshH)
    val camZ = maxDim * ShatterWaveMath.CAMERA_Z_FACTOR
    val zRange = 0.22f * maxDim

    updateCropShaderMatrixShared(matrixA, outColB.width, outColB.height, w, h)
    matrixA.postScale(meshW / w, meshH / h)
    outColorShader.setLocalMatrix(matrixA)

    updateCropShaderMatrixShared(matrixB, inColB.width, inColB.height, w, h)
    matrixB.postScale(meshW / w, meshH / h)
    inColorShader.setLocalMatrix(matrixB)

    val clipChanged = (clipRx > buffers.builtCornerRadius + 0.5f ||
        clipRy > buffers.builtCornerRadius + 0.5f ||
        buffers.lastClipRx > buffers.builtCornerRadius + 0.5f ||
        buffers.lastClipRy > buffers.builtCornerRadius + 0.5f) &&
        (abs(clipRx - buffers.lastClipRx) > 0.5f || abs(clipRy - buffers.lastClipRy) > 0.5f)

    if (needsProjection || clipChanged) {
        buffers.lastClipRx = clipRx
        buffers.lastClipRy = clipRy
        // Project BOTH slides into their independent buffers BEFORE drawing any depth slice
        buffers.projectSlide(isIncoming = false, uTime = uTime, halfW = halfW, halfH = halfH, camZ = camZ, zRange = zRange, clipRx = clipRx, clipRy = clipRy)
        buffers.projectSlide(isIncoming = true, uTime = uTime, halfW = halfW, halfH = halfH, camZ = camZ, zRange = zRange, clipRx = clipRx, clipRy = clipRy)
    }

    val flatClipPath = if (effectiveRadius > 0.5f) buffers.updateFlatClipPath(meshW, meshH, clipRx, clipRy) else null

    val native = drawContext.canvas.nativeCanvas
    val needsBottomMaskLayer = bottomFadeAlpha > 0.005f
    val saveCount = if (needsBottomMaskLayer) {
        native.saveLayer(-overflowPadPx, -overflowPadPx, w + overflowPadPx, h + overflowPadPx, null)
    } else {
        -1
    }

    val prevAA = paint.isAntiAlias
    paint.isAntiAlias = false
    paint.alpha = 255

    try {
        val meshSave = native.save()
        try {
            native.scale(w / meshW, h / meshH)
            // Interleave outgoing & incoming across 32 depth bands (odd/even alternation avoids flat blanket overlap)
            for (slice in 0..SlideProjectionBuffers.Z_SLICES) {
                val clipFlat = slice == SlideProjectionBuffers.FLAT_SLICE &&
                    flatClipPath != null &&
                    (buffers.outProj.sliceHeads[slice] != -1 || buffers.inProj.sliceHeads[slice] != -1)
                val sliceSave = if (clipFlat) {
                    native.save().also { native.clipPath(flatClipPath) }
                } else {
                    -1
                }
                try {
                    if (slice == SlideProjectionBuffers.FLAT_SLICE || (slice and 1) == 0) {
                        paint.shader = outColorShader
                        buffers.drawSlice(native, buffers.outProj, slice, paint)

                        paint.shader = inColorShader
                        buffers.drawSlice(native, buffers.inProj, slice, paint)
                    } else {
                        paint.shader = inColorShader
                        buffers.drawSlice(native, buffers.inProj, slice, paint)

                        paint.shader = outColorShader
                        buffers.drawSlice(native, buffers.outProj, slice, paint)
                    }
                } finally {
                    if (sliceSave >= 0) {
                        native.restoreToCount(sliceSave)
                    }
                }
            }

        } finally {
            native.restoreToCount(meshSave)
        }
        if (needsBottomMaskLayer) {
            sharedDstInMaskPaint.shader = buffers.bottomFadeShader(bottomFadeAlpha.coerceIn(0f, 1f))
            native.scale(1f, h)
            val padY = overflowPadPx / h
            native.drawRect(-overflowPadPx, -padY, w + overflowPadPx, 1f + padY, sharedDstInMaskPaint)
            sharedDstInMaskPaint.shader = null
        }
    } finally {
        paint.shader = null
        paint.isAntiAlias = prevAA
        if (saveCount >= 0) {
            native.restoreToCount(saveCount)
        }
    }
}

private fun updateCropShaderMatrixShared(
    matrix: Matrix,
    bmpW: Int,
    bmpH: Int,
    viewW: Float,
    viewH: Float,
) {
    val safeW = bmpW.coerceAtLeast(1).toFloat()
    val safeH = bmpH.coerceAtLeast(1).toFloat()
    val scale = max(viewW / safeW, viewH / safeH)
    val drawW = safeW * scale
    val drawH = safeH * scale
    matrix.reset()
    matrix.setScale(scale, scale)
    matrix.postTranslate((viewW - drawW) * 0.5f, (viewH - drawH) * 0.5f)
}
