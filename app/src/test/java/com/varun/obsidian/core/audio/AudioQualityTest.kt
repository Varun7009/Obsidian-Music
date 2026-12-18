package com.varun.obsidian.core.audio

import com.varun.obsidian.features.player.synthesizeInstrumentalGaps
import com.varun.obsidian.features.player.INSTRUMENTAL_GAP_THRESHOLD_MS
import com.varun.obsidian.features.player.fluid.models.Line
import com.varun.obsidian.features.player.fluid.models.Word
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * Verifies that FLAC bit depth is read from the REAL STREAMINFO metadata block — never
 * inferred from filename/title/URL — and that the badge only ever shows a depth the file
 * itself declares. Also covers the instrumental-gap synthesis contract.
 */
class AudioQualityTest {

    // ── STREAMINFO fixture builder ────────────────────────────────────────────
    // Builds a minimal but spec-conformant FLAC head: "fLaC" + STREAMINFO header +
    // 34-byte body with the given fields packed into bytes 10..19 exactly as the
    // FLAC spec defines (20b sampleRate | 3b channels-1 | 5b bps-1 | 36b totalSamples).

    private fun buildFlacHead(sampleRate: Int, channels: Int, bitDepth: Int, totalSamples: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte()))
        // Block header: type 0 (STREAMINFO), not-last flag, length 34 (0x000022).
        out.write(byteArrayOf(0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x22.toByte()))
        val body = ByteArray(34)
        // min/max block size (0..3), min/max frame size (4..9): arbitrary valid values.
        body[0] = 0x10; body[1] = 0x00 // min block 4096
        body[2] = 0x10; body[3] = 0x00
        // min/max frame size 0 (unknown) — body[4..9] already zero.
        // Packed field: bytes 10..19.
        val packed = (sampleRate.toLong() shl 44) or
            ((channels - 1).toLong() shl 41) or
            ((bitDepth - 1).toLong() shl 36) or
            (totalSamples and 0xFFFFFFFFFL)
        for (i in 0 until 8) {
            body[10 + i] = ((packed shr (56 - 8 * i)) and 0xFFL).toByte()
        }
        // body[18..33] MD5 — zeros fine.
        out.write(body)
        // A second (non-STREAMINFO) block header so the head resembles a real file.
        out.write(byteArrayOf(0x81.toByte(), 0x00.toByte(), 0x00.toByte(), 0x04.toByte())) // last-block VORBIS_COMMENT, len 4
        out.write(byteArrayOf(0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte()))
        return out.toByteArray()
    }

    // ── Format test matrix (Section 8) ────────────────────────────────────────

    @Test
    fun `parses FLAC 16-bit 44100Hz stereo`() {
        val info = FlacStreamInfoParser.parse(buildFlacHead(44100, 2, 16, 10_000_000L))!!
        assertEquals(16, info.bitDepth)
        assertEquals(44100, info.sampleRateHz)
        assertEquals(2, info.channels)
    }

    @Test
    fun `parses FLAC 16-bit 48000Hz stereo`() {
        val info = FlacStreamInfoParser.parse(buildFlacHead(48000, 2, 16, 10_000_000L))!!
        assertEquals(16, info.bitDepth)
        assertEquals(48000, info.sampleRateHz)
    }

    @Test
    fun `parses FLAC 24-bit 44100Hz stereo`() {
        val info = FlacStreamInfoParser.parse(buildFlacHead(44100, 2, 24, 10_000_000L))!!
        assertEquals(24, info.bitDepth)
        assertEquals(44100, info.sampleRateHz)
    }

    @Test
    fun `parses FLAC 24-bit 48000Hz 5 point 1`() {
        val info = FlacStreamInfoParser.parse(buildFlacHead(48000, 6, 24, 10_000_000L))!!
        assertEquals(24, info.bitDepth)
        assertEquals(6, info.channels)
    }

    @Test
    fun `parses FLAC 24-bit 96000Hz stereo`() {
        val info = FlacStreamInfoParser.parse(buildFlacHead(96000, 2, 24, 10_000_000L))!!
        assertEquals(24, info.bitDepth)
        assertEquals(96000, info.sampleRateHz)
    }

    // ── Rejection paths: unknown must stay unknown ────────────────────────────

    @Test
    fun `rejects non-flac bytes`() {
        val notFlac = ByteArray(64) { it.toByte() }
        assertNull(FlacStreamInfoParser.parse(notFlac))
        assertNull(FlacStreamInfoParser.parse(ByteArrayInputStream(notFlac)))
    }

    @Test
    fun `rejects truncated head`() {
        val full = buildFlacHead(44100, 2, 16, 1000L)
        assertNull(FlacStreamInfoParser.parse(full.copyOf(20)))
        assertNull(FlacStreamInfoParser.parse(ByteArrayInputStream(full.copyOf(20))))
    }

    @Test
    fun `rejects wrong first block type`() {
        val head = buildFlacHead(44100, 2, 16, 1000L)
        head[4] = 0x01 // type 1 (padding) first — invalid per spec
        assertNull(FlacInfoAssert.parse(head))
    }

    // ── Badge matrix (Sections 5/6) ───────────────────────────────────────────

    @Test
    fun `badge for detected depths`() {
        assertEquals("FLAC 16 Bits", AudioQualityStore.badgeOf(AudioQuality.flac(16, 44100, 2)))
        assertEquals("FLAC 24 Bits", AudioQualityStore.badgeOf(AudioQuality.flac(24, 48000, 2)))
        assertEquals("FLAC 24 Bits", AudioQualityStore.badgeOf(AudioQuality.flac(24, 96000, 2)))
    }

    @Test
    fun `badge never invents a depth`() {
        assertNull("unknown depth must fall back (no made-up number)", AudioQualityStore.badgeOf(AudioQuality.flac(null, 44100, 2)))
        assertNull("zero depth is not a depth", AudioQualityStore.badgeOf(AudioQuality.flac(0, 44100, 2)))
    }

    @Test
    fun `badge is flac-only`() {
        assertNull("AAC must never show FLAC bit depth", AudioQualityStore.badgeOf(AudioQuality("AAC", lossless = false, bitDepth = 16, sampleRateHz = 44100, channels = 2)))
        assertNull("Opus must never show FLAC bit depth", AudioQualityStore.badgeOf(AudioQuality("Opus", lossless = false, bitDepth = 16, sampleRateHz = 48000, channels = 2)))
        assertNull("MP3 must never show FLAC bit depth", AudioQualityStore.badgeOf(AudioQuality("MP3", lossless = false, bitDepth = 16, sampleRateHz = 44100, channels = 2)))
    }

    @Test
    fun `store publishes and clears per mediaId`() {
        val store = AudioQualityStore()
        store.publish("trackA", AudioQuality.flac(16, 44100, 2))
        assertEquals("FLAC 16 Bits", store.badgeFor("trackA"))

        store.publish("trackB", AudioQuality.flac(24, 96000, 2))
        assertEquals("FLAC 16 Bits", store.badgeFor("trackA"))
        assertEquals("FLAC 24 Bits", store.badgeFor("trackB"))

        store.clear("trackA")
        assertNull("cleared track must not keep stale depth", store.badgeFor("trackA"))
        assertEquals("FLAC 24 Bits", store.badgeFor("trackB"))

        // Re-publishing identical quality is a no-op (idempotent).
        store.publish("trackB", AudioQuality.flac(24, 96000, 2))
        assertEquals("FLAC 24 Bits", store.badgeFor("trackB"))
    }

    // ── Instrumental gap synthesis (Section 2) ────────────────────────────────

    private fun vocalLine(startMs: Long, endMs: Long, text: String = "la"): Line =
        Line(
            words = listOf(Word(text = text, startMs = startMs, endMs = endMs)),
            startMs = startMs
        )

    private fun interludeLine(startMs: Long, endMs: Long): Line =
        Line(words = emptyList(), startMs = startMs, isInterlude = true, interludeEndMs = endMs)

    @Test
    fun `no gap inserted below threshold`() {
        val lines = listOf(
            vocalLine(0, 3000),
            vocalLine(3000 + INSTRUMENTAL_GAP_THRESHOLD_MS - 1, 8000)
        )
        val out = synthesizeInstrumentalGaps(lines)
        assertEquals(2, out.size)
        assertTrue(out.none { it.isInterlude })
    }

    @Test
    fun `gap at threshold inserts exactly one interlude spanning the real timestamps`() {
        val a = vocalLine(0, 3000)
        val b = vocalLine(3000 + INSTRUMENTAL_GAP_THRESHOLD_MS, 10_000)
        val out = synthesizeInstrumentalGaps(listOf(a, b))
        assertEquals(3, out.size)
        val interlude = out[1]
        assertTrue(interlude.isInterlude)
        assertEquals(a.endMs, interlude.startMs)
        assertEquals(b.startMs, interlude.interludeEndMs)
        // Nothing moved:
        assertEquals(a, out[0])
        assertEquals(b, out[2])
    }

    @Test
    fun `synthesis is idempotent`() {
        val lines = listOf(
            vocalLine(0, 2000),
            vocalLine(2000 + 6_000, 9000),
            vocalLine(9000 + 7_500, 15_000)
        )
        val once = synthesizeInstrumentalGaps(lines)
        val twice = synthesizeInstrumentalGaps(once)
        assertEquals(once, twice)
    }

    @Test
    fun `provider interlude prevents duplicate synthesized gap`() {
        val provider = interludeLine(2000, 2000 + INSTRUMENTAL_GAP_THRESHOLD_MS)
        val b = vocalLine(2000 + INSTRUMENTAL_GAP_THRESHOLD_MS, 9000)
        val a = vocalLine(0, 2000)
        val out = synthesizeInstrumentalGaps(listOf(a, provider, b))
        // Provider interlude passes through verbatim; NO second interlude synthesized.
        assertEquals(3, out.size)
        assertEquals(provider, out[1])
        assertTrue(out.count { it.isInterlude } == 1)
    }

    @Test
    fun `background vocals preserved and never anchor the vocal timeline`() {
        val bg = Line(words = listOf(Word(text = "ooh", startMs = 1000, endMs = 3000)), startMs = 1000, isBackground = true)
        val a = vocalLine(0, 2000)
        val b = vocalLine(2000 + INSTRUMENTAL_GAP_THRESHOLD_MS, 9000)
        val out = synthesizeInstrumentalGaps(listOf(a, bg, b))
        assertEquals(4, out.size) // a, bg, interlude, b — bg preserved in place
        assertTrue(out[1] === bg)
        val interlude = out[2]
        assertTrue(interlude.isInterlude)
        assertEquals(a.endMs, interlude.startMs)
        assertEquals(b.startMs, interlude.interludeEndMs)
    }

    @Test
    fun `single line and empty input pass through`() {
        assertEquals(0, synthesizeInstrumentalGaps(emptyList()).size)
        val one = listOf(vocalLine(0, 1000))
        assertEquals(one, synthesizeInstrumentalGaps(one))
    }
}

/** Small helper so the wrong-block-type test stays readable. */
private object FlacInfoAssert {
    fun parse(bytes: ByteArray) = FlacStreamInfoParser.parse(bytes)
}
