package com.varun.obsidian.core.components

import com.varun.obsidian.core.playback.TrackTransitionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

class ShatterArtworkTransitionMathTest {
    @Test
    fun resizeAndReverseReuseTheCurrentProjectionUntilTimeAdvances() {
        val mesh = ShatterMeshBuffers()
        val direction = ShatterDirection.RIGHT_TO_LEFT
        assertTrue(mesh.beginFrame(900f, 900f, direction, 80f, 0.42f))
        for (h in listOf(960f, 1100f, 1150f, 960f, 900f)) {
            assertEquals(false, mesh.beginFrame(900f, h, direction, 0f, 0.42f))
        }
        assertTrue(mesh.beginFrame(900f, 1080f, direction, 0f, 0.43f))
        assertTrue(mesh.beginFrame(900f, 1080f, ShatterDirection.LEFT_TO_RIGHT, 0f, 0.43f))
        assertEquals(1080f, mesh.builtH, 0f)
    }

    @Test
    fun resizingMidWavePreservesGeometryUntilTheNextWave() {
        val mesh = ShatterMeshBuffers()
        mesh.beginFrame(600f, 600f, ShatterDirection.UP_TO_DOWN, 36f, 0.1f)
        val count = mesh.triangleCount
        mesh.beginFrame(1000f, 1250f, ShatterDirection.UP_TO_DOWN, 0f, 0.6f)
        assertEquals(count, mesh.triangleCount)
        assertEquals(600f, mesh.builtW, 0f)
        mesh.beginFrame(1000f, 1250f, ShatterDirection.UP_TO_DOWN, 0f, 0.02f)
        assertEquals(1000f, mesh.builtW, 0f)
    }


    @Test
    fun `shatter direction maps Next and AutoMix right-to-left, Previous left-to-right, and Pick up-to-down`() {
        assertEquals(
            ShatterDirection.RIGHT_TO_LEFT,
            ShatterDirection.fromTransitionDirection(TrackTransitionDirection.NEXT_RIGHT_TO_LEFT),
        )
        assertEquals(
            ShatterDirection.RIGHT_TO_LEFT,
            ShatterDirection.fromTransitionDirection(TrackTransitionDirection.NEUTRAL),
        )
        assertEquals(
            ShatterDirection.LEFT_TO_RIGHT,
            ShatterDirection.fromTransitionDirection(TrackTransitionDirection.PREVIOUS_LEFT_TO_RIGHT),
        )
        assertEquals(
            ShatterDirection.UP_TO_DOWN,
            ShatterDirection.fromTransitionDirection(TrackTransitionDirection.PICK_UP_TO_DOWN),
        )
    }

    @Test
    fun `easeInOutCubic matches endpoints and stays strictly monotonic`() {
        assertEquals(0f, ShatterWaveMath.easeInOutCubic(-0.2f), 0.0001f)
        assertEquals(0f, ShatterWaveMath.easeInOutCubic(0f), 0.0001f)
        assertEquals(0.5f, ShatterWaveMath.easeInOutCubic(0.5f), 0.0001f)
        assertEquals(1f, ShatterWaveMath.easeInOutCubic(1f), 0.0001f)
        assertEquals(1f, ShatterWaveMath.easeInOutCubic(1.5f), 0.0001f)

        var prev = -1f
        for (i in 0..100) {
            val t = i / 100f
            val e = ShatterWaveMath.easeInOutCubic(t)
            assertTrue("easeInOutCubic must be monotonic at $t", e >= prev)
            prev = e
        }
    }

    @Test
    fun `cubic bezier loop returns exact centroid at t=0 and t=1 and peaks smoothly mid-flight`() {
        val centroid = 42.5f
        val c0 = centroid + 120f
        val c1 = centroid - 180f

        assertEquals(centroid, ShatterWaveMath.cubicBezier(centroid, c0, c1, centroid, 0f), 0.0001f)
        assertEquals(centroid, ShatterWaveMath.cubicBezier(centroid, c0, c1, centroid, 1f), 0.0001f)
        val mid = ShatterWaveMath.cubicBezier(centroid, c0, c1, centroid, 0.25f)
        assertTrue("Mid-flight bezier point should displace from centroid", abs(mid - centroid) > 1f)
    }

    @Test
    fun `triangle delays follow Right-to-Left, Left-to-Right, and Up-to-Down sweep ordering`() {
        val halfW = 200f
        val halfH = 200f
        val dur = 1.0f

        val rtlRight = ShatterWaveMath.triangleDelay(+180f, 0f, halfW, halfH, ShatterDirection.RIGHT_TO_LEFT, true, dur, 0f)
        val rtlLeft = ShatterWaveMath.triangleDelay(-180f, 0f, halfW, halfH, ShatterDirection.RIGHT_TO_LEFT, true, dur, 0f)
        assertTrue("RTL right ($rtlRight) must start before left ($rtlLeft)", rtlRight < rtlLeft)

        val ltrLeft = ShatterWaveMath.triangleDelay(-180f, 0f, halfW, halfH, ShatterDirection.LEFT_TO_RIGHT, true, dur, 0f)
        val ltrRight = ShatterWaveMath.triangleDelay(+180f, 0f, halfW, halfH, ShatterDirection.LEFT_TO_RIGHT, true, dur, 0f)
        assertTrue("LTR left ($ltrLeft) must start before right ($ltrRight)", ltrLeft < ltrRight)

        val utdTop = ShatterWaveMath.triangleDelay(0f, -180f, halfW, halfH, ShatterDirection.UP_TO_DOWN, true, dur, 0f)
        val utdBottom = ShatterWaveMath.triangleDelay(0f, +180f, halfW, halfH, ShatterDirection.UP_TO_DOWN, true, dur, 0f)
        assertTrue("Up-to-Down top ($utdTop) must start before bottom ($utdBottom)", utdTop < utdBottom)
    }

    @Test
    fun `per-vertex staggered delays settle cleanly before TOTAL_DURATION and project independent slide buffers`() {
        val buffers = ShatterMeshBuffers()
        buffers.ensureBuilt(width = 600f, height = 600f, direction = ShatterDirection.UP_TO_DOWN, cornerRadiusPx = 40f)

        assertTrue("Dense grid should trigger multi-batch drawVertices (> ${ShatterMeshBuffers.MAX_TRIS_PER_DRAW} tris, got ${buffers.triangleCount})", buffers.triangleCount > ShatterMeshBuffers.MAX_TRIS_PER_DRAW)
        for (i in 0 until buffers.triangleCount) {
            val outEnd = max(buffers.outDelay0[i], max(buffers.outDelay1[i], buffers.outDelay2[i])) + buffers.outDuration[i]
            val inEnd = max(buffers.inDelay0[i], max(buffers.inDelay1[i], buffers.inDelay2[i])) + buffers.inDuration[i]
            assertTrue("Out triangle $i ends ($outEnd) <= TOTAL_DURATION", outEnd <= ShatterWaveMath.TOTAL_DURATION + 0.0001f)
            assertTrue("In triangle $i ends ($inEnd) <= TOTAL_DURATION", inEnd <= ShatterWaveMath.TOTAL_DURATION + 0.0001f)
        }

        val camZ = 600f * ShatterWaveMath.CAMERA_Z_FACTOR
        val zRange = 600f * 0.22f
        val midTime = ShatterWaveMath.TOTAL_DURATION * 0.48f

        val outMid = buffers.projectSlide(isIncoming = false, uTime = midTime, halfW = 300f, halfH = 300f, camZ = camZ, zRange = zRange)
        val snapshotOutX0 = buffers.outProj.verts[0]
        val inMid = buffers.projectSlide(isIncoming = true, uTime = midTime, halfW = 300f, halfH = 300f, camZ = camZ, zRange = zRange)

        assertTrue("Mid-flight outgoing count > 0", outMid > 0)
        assertTrue("Mid-flight incoming count > 0", inMid > 0)
        // Projecting incoming MUST NOT overwrite outgoing projection buffers
        assertEquals(snapshotOutX0, buffers.outProj.verts[0], 0.0001f)
        assertNotEquals(buffers.outProj.verts, buffers.inProj.verts)

        // Verify active mid-flight slices use 32-band depth binning (0..15 behind, 17..32 front) and exclude FLAT_SLICE (16)
        assertEquals(32, SlideProjectionBuffers.Z_SLICES)
        assertEquals(16, SlideProjectionBuffers.FLAT_SLICE)
        var inOffPlaneCount = 0
        for (i in 0 until inMid) {
            val s = buffers.inProj.sliceOf[i]
            assertTrue("Valid slice index $s", s in 0..SlideProjectionBuffers.Z_SLICES)
            val b = i * 6
            assertTrue("Finite projected vertex x0", buffers.inProj.verts[b].isFinite())
            assertTrue("Finite projected vertex y0", buffers.inProj.verts[b + 1].isFinite())
            if (s == SlideProjectionBuffers.FLAT_SLICE) {
                assertEquals(0f, buffers.inProj.avgZ[i], 0.0001f)
            } else {
                inOffPlaneCount++
            }
        }
        assertTrue("Active mid-flight frame must populate depth slices outside FLAT_SLICE", inOffPlaneCount > 0)

       
        var maxMidSpan = 0f
        for (i in 0 until inMid) {
            val b = i * 6
            val xSpan = max(buffers.inProj.verts[b], max(buffers.inProj.verts[b + 2], buffers.inProj.verts[b + 4])) -
                minOf(buffers.inProj.verts[b], buffers.inProj.verts[b + 2], buffers.inProj.verts[b + 4])
            val ySpan = max(buffers.inProj.verts[b + 1], max(buffers.inProj.verts[b + 3], buffers.inProj.verts[b + 5])) -
                minOf(buffers.inProj.verts[b + 1], buffers.inProj.verts[b + 3], buffers.inProj.verts[b + 5])
            maxMidSpan = max(maxMidSpan, max(xSpan, ySpan))
        }
        assertTrue("Per-vertex Bézier stagger should stretch shards > 24px (got $maxMidSpan)", maxMidSpan > 24f)

        // Verify at progress = 1f incoming mesh settles 1:1 to exact texture coordinates inside FLAT_SLICE
        val inEndCount = buffers.projectSlide(isIncoming = true, uTime = ShatterWaveMath.TOTAL_DURATION, halfW = 300f, halfH = 300f, camZ = camZ, zRange = zRange)
        assertEquals(buffers.triangleCount, inEndCount)
        assertTrue("Projected vertex float buffer must hold at least triangleCount * 6 floats for Android Canvas.drawVertices", buffers.inProj.verts.size >= buffers.triangleCount * 6)
        for (i in 0 until buffers.triangleCount) {
            assertEquals("Settled triangle $i must live in FLAT_SLICE", SlideProjectionBuffers.FLAT_SLICE, buffers.inProj.sliceOf[i])
        }
        for (i in 0 until buffers.triangleCount * 3) {
            assertEquals(buffers.inBaseTex[i * 2], buffers.inProj.verts[i * 2], 0.01f)
            assertEquals(buffers.inBaseTex[i * 2 + 1], buffers.inProj.verts[i * 2 + 1], 0.01f)
        }

        // Verify settle crossfade fraction lies strictly inside (0.9f, 0.99f)
        assertTrue(ShatterWaveMath.SETTLE_PHASE_FRACTION in 0.9f..0.99f)

        // Verify small Mini-Player orb (< 220px) still receives crisp 36x36 mesh (> 1,500 tris)
        buffers.ensureBuilt(width = 120f, height = 120f, direction = ShatterDirection.RIGHT_TO_LEFT, cornerRadiusPx = 60f)
        assertTrue("Small orb mesh should exceed 1,500 tris (got ${buffers.triangleCount})", buffers.triangleCount > 1500)
    }

    @Test
    fun `immersive to normal mid-wave curves corners without rebuilding mesh`() {
        val mesh = ShatterMeshBuffers()
        val imW = 1080f
        val imH = 1600f
        assertTrue(mesh.beginFrame(imW, imH, ShatterDirection.RIGHT_TO_LEFT, 0f, 0.1f))
        assertEquals(0f, mesh.builtCornerRadius, 0f)
        val fullTriCount = mesh.triangleCount

        val halfW = imW * 0.5f
        val halfH = imH * 0.5f
        val maxDim = max(imW, imH)
        val camZ = maxDim * ShatterWaveMath.CAMERA_Z_FACTOR
        val zRange = 0.22f * maxDim

        // Normal card mid-wave: w=900, h=900, effectiveRadius=96px -> elliptical mesh radii
        val normW = 900f
        val normH = 900f
        val screenRadius = 96f
        val clipRx = screenRadius * (imW / normW)
        val clipRy = screenRadius * (imH / normH)

        val settledCount = mesh.projectSlide(
            isIncoming = true,
            uTime = ShatterWaveMath.TOTAL_DURATION,
            halfW = halfW,
            halfH = halfH,
            camZ = camZ,
            zRange = zRange,
            clipRx = clipRx,
            clipRy = clipRy,
        )
        assertTrue("Outer square corner triangles must be omitted when curving ($settledCount < $fullTriCount)", settledCount < fullTriCount)

        // Every projected settled vertex (scaled to screen space) must lie inside or on the 96px rounded corner
        val scaleX = normW / imW
        val scaleY = normH / imH
        val screenHalfW = normW * 0.5f
        val screenHalfH = normH * 0.5f
        val screenInnerW = screenHalfW - screenRadius
        val screenInnerH = screenHalfH - screenRadius
        for (i in 0 until settledCount) {
            val base = i * 6
            for (v in 0 until 3) {
                val sx = mesh.inProj.verts[base + v * 2] * scaleX - screenHalfW
                val sy = mesh.inProj.verts[base + v * 2 + 1] * scaleY - screenHalfH
                if (abs(sx) > screenInnerW && abs(sy) > screenInnerH) {
                    val dx = abs(sx) - screenInnerW
                    val dy = abs(sy) - screenInnerH
                    val dist = kotlin.math.hypot(dx, dy)
                    assertTrue("Corner vertex ($sx, $sy) must lie within screen radius $screenRadius (dist=$dist)", dist <= screenRadius + 0.5f)
                }
            }
        }
        // Mesh geometry itself stayed untouched so returning to square restores full triangle count
        val restoredCount = mesh.projectSlide(
            isIncoming = true,
            uTime = ShatterWaveMath.TOTAL_DURATION,
            halfW = halfW,
            halfH = halfH,
            camZ = camZ,
            zRange = zRange,
            clipRx = 0f,
            clipRy = 0f,
        )
        assertEquals(fullTriCount, restoredCount)
    }

    @Test
    fun reversingProgressWithSameWaveNoncePreservesMeshGeometryUntilWaveNonceChanges() {
        val mesh = ShatterMeshBuffers()
        val rebuiltStart = mesh.beginFrame(600f, 600f, ShatterDirection.RIGHT_TO_LEFT, 24f, 0.2f, waveNonce = 1L)
        assertTrue(rebuiltStart)
        val initialCount = mesh.triangleCount
        assertTrue(mesh.beginFrame(900f, 900f, ShatterDirection.RIGHT_TO_LEFT, 24f, 0.35f, waveNonce = 1L))
        // Rapid reverse: progress drops below previousProgress while waveNonce stays 1L -> re-projects without rebuilding
        assertTrue(mesh.beginFrame(900f, 900f, ShatterDirection.RIGHT_TO_LEFT, 24f, 0.12f, waveNonce = 1L))
        assertEquals(false, mesh.beginFrame(900f, 900f, ShatterDirection.RIGHT_TO_LEFT, 24f, 0.12f, waveNonce = 1L))
        assertEquals(600f, mesh.builtW, 0f)
        assertEquals(initialCount, mesh.triangleCount)

        // New waveNonce rebuilds geometry with updated bounds even when progress does not decrease
        assertTrue(mesh.beginFrame(900f, 900f, ShatterDirection.RIGHT_TO_LEFT, 24f, 0.50f, waveNonce = 2L))
        assertEquals(900f, mesh.builtW, 0f)
    }
}
