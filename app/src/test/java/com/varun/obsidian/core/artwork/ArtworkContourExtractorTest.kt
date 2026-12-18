package com.varun.obsidian.core.artwork

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class ArtworkContourExtractorTest {

    @Test
    fun `flat uniform image falls back gracefully to geometric contours`() {
        val w = 128
        val h = 128
        val flat = FloatArray(w * h) { 128f }

        val result = ArtworkContourExtractor.extractContoursFromLuminance(flat, w, h)

        assertTrue("Flat image should return geometric fallback contours", result.isFallback)
        assertTrue("Fallback must contain usable paths", result.polylines.size >= 6)
        assertNormalized(result)
    }

    @Test
    fun `isolated tiny speckles are discarded as noise`() {
        val w = 128
        val h = 128
        val noisy = FloatArray(w * h) { 20f }
        // Inject several tiny 2x2 bright dots (each well below MIN_POLYLINE_POINTS)
        val dots = listOf(20 to 20, 45 to 60, 90 to 30, 80 to 95)
        for ((cx, cy) in dots) {
            noisy[cy * w + cx] = 240f
            noisy[cy * w + (cx + 1)] = 240f
            noisy[(cy + 1) * w + cx] = 240f
            noisy[(cy + 1) * w + (cx + 1)] = 240f
        }

        val result = ArtworkContourExtractor.extractContoursFromLuminance(noisy, w, h)

        assertTrue("Tiny speckles must be pruned and fall back", result.isFallback)
    }

    @Test
    fun `synthetic geometric cover extracts bounded simplified structural contours`() {
        val w = 180
        val h = 180
        val lum = FloatArray(w * h) { 18f }

        // Bold outer square frame + inner bright disc + diagonal band -> clear multi-contour edges
        for (y in 0 until h) {
            for (x in 0 until w) {
                val inOuterFrame = x in 20..159 && y in 20..159 && !(x in 32..147 && y in 32..147)
                val distCenter = hypot((x - 90).toDouble(), (y - 90).toDouble())
                val inRing = distCenter in 28.0..38.0
                val inDiagonal = (x - y) in -6..6 && x in 45..135
                if (inOuterFrame || inRing || inDiagonal) {
                    lum[y * w + x] = 240f
                }
            }
        }

        val result = ArtworkContourExtractor.extractContoursFromLuminance(lum, w, h, aspectRatio = 1.5f)

        assertFalse("Strong structural shapes should yield extracted contours", result.isFallback)
        assertEquals(1.5f, result.aspectRatio, 0.001f)
        assertTrue(
            "Expected 4..68 contours, got ${result.polylines.size}",
            result.polylines.size in 4..68
        )
        assertNormalized(result)
        // Verify polylines are sorted longest-first so primary contours lead forward & draw stylus tips
        val arcLengths = result.polylines.map { poly ->
            var len = 0f
            var i = 2
            while (i < poly.size) {
                len += hypot(poly[i] - poly[i - 2], poly[i + 1] - poly[i - 1])
                i += 2
            }
            len
        }
        for (i in 0 until arcLengths.lastIndex) {
            assertTrue(
                "Contours must be sorted descending by arc length: ${arcLengths[i]} < ${arcLengths[i + 1]}",
                arcLengths[i] + 1e-5f >= arcLengths[i + 1]
            )
        }
    }

    @Test
    fun `isoluminant rgb color boundaries still extract accurate structural contours`() {
        val w = 180
        val h = 180
        val count = w * h
        // Background pure-ish color (~lum 100), shapes have matching ~lum 100 via opposite R/G/B contrast
        val r = FloatArray(count) { 40f }
        val g = FloatArray(count) { 145f }
        val b = FloatArray(count) { 25f }

        for (y in 0 until h) {
            for (x in 0 until w) {
                val inBox = x in 24..155 && y in 24..155 && !(x in 34..145 && y in 34..145)
                val dist = hypot((x - 90).toDouble(), (y - 90).toDouble())
                val inCircle = dist in 25.0..34.0
                if (inBox || inCircle) {
                    // ~0.299*225 + 0.587*30 + 0.114*140 ≈ 100.8 matching background luminance ~99.9
                    r[y * w + x] = 225f
                    g[y * w + x] = 30f
                    b[y * w + x] = 140f
                }
            }
        }

        val result = ArtworkContourExtractor.extractContoursFromRgb(r, g, b, w, h)

        assertFalse("Color-channel edges should extract real contours even when luminance matches", result.isFallback)
        assertTrue("Expected rich contours from RGB contrast, got ${result.polylines.size}", result.polylines.size >= 4)
        assertNormalized(result)
    }

    @Test
    fun `xdog ink sketch preserves bright paper highlights and renders dark ink edges`() {
        val w = 120
        val h = 120
        val count = w * h
        // Bright highlight field (230) with a dark central shape + colorful equal-luminance shape
        val r = FloatArray(count) { 230f }
        val g = FloatArray(count) { 230f }
        val b = FloatArray(count) { 230f }

        for (y in 35..85) {
            for (x in 35..85) {
                r[y * w + x] = 30f
                g[y * w + x] = 35f
                b[y * w + x] = 45f
            }
        }

        val pixels = ArtworkContourExtractor.renderXdogInkSketchPixels(r, g, b, w, h)
        assertEquals(count, pixels.size)

        // Bright corner paper pixel should remain high paper white
        val cornerPx = pixels[10 * w + 10]
        val cornerR = (cornerPx ushr 16) and 0xFF
        assertTrue("Bright background should stay bright paper ink, got $cornerR", cornerR > 195)

        // Interior dark shape & border pixels should turn deep ink
        val borderPx = pixels[35 * w + 60]
        val borderR = (borderPx ushr 16) and 0xFF
        assertTrue("Ink edge contour should render deep dark ink, got $borderR", borderR < 65)
    }

    @Test
    fun `fallbackContours returns cached stable object with valid polylines`() {
        val a = ArtworkContourExtractor.fallbackContours()
        val b = ArtworkContourExtractor.fallbackContours()
        assertEquals(a, b)
        assertTrue(a.isFallback)
        assertTrue(a.polylines.all { it.size >= 4 && it.size % 2 == 0 })
    }

    private fun assertNormalized(data: ContourPathData) {
        for (poly in data.polylines) {
            assertTrue("Polyline must hold at least 2 points", poly.size >= 4)
            assertEquals("Polyline float count must be even", 0, poly.size % 2)
            for (v in poly) {
                assertTrue("Normalized coordinate out of bounds: $v", v in 0f..1f)
            }
        }
    }
}
