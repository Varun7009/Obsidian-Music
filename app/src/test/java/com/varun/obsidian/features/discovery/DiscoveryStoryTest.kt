package com.varun.obsidian.features.discovery

import com.varun.obsidian.core.data.local.LyricsStyleNormalizer
import com.varun.obsidian.core.music.LyricLine
import org.junit.Assert.*
import org.junit.Test

class DiscoveryStoryTest {

    @Test
    fun storyTimedLyricsFiltersBackgroundBlankAndSorts() {
        val raw = listOf(
            LyricLine(20_000L, 22_000L, "Second"),
            LyricLine(10_000L, 12_000L, "First"),
            LyricLine(15_000L, 16_000L, "bg vocal", isBackground = true),
            LyricLine(18_000L, 19_000L, "   "),
            LyricLine(-500L, 1_000L, "Negative"),
            LyricLine(10_000L, 12_000L, "First"),
        )
        val clean = storyTimedLyrics(raw)
        assertEquals(listOf("First", "Second"), clean.map { it.text })
    }

    @Test
    fun playerLyricStylesMatchExactFullPlayerNormalizer() {
        assertEquals(
            listOf(
                LyricsStyleNormalizer.DYNAMIC,
                LyricsStyleNormalizer.KINETIC,
                LyricsStyleNormalizer.TIMELINE,
                LyricsStyleNormalizer.CLASSIC,
                LyricsStyleNormalizer.OBSIDIAN_STYLE,
            ),
            STORY_PLAYER_LYRIC_STYLES,
        )
        assertEquals(
            listOf(StoryLayoutStyle.ART_TOP, StoryLayoutStyle.LYRICS_TOP, StoryLayoutStyle.CORNER_FULL),
            StoryLayoutStyle.entries,
        )
    }

    @Test
    fun frameExactPtsAndFrameCountsMatchClipDuration() {
        assertEquals(0L, storyVideoPtsUs(0, 24))
        assertEquals(1_000_000L, storyVideoPtsUs(24, 24))
        assertEquals(15_000_000L, storyVideoPtsUs(360, 24))
        assertEquals(120, storyTotalFrames(5_000L, 24))
        assertEquals(360, storyTotalFrames(15_000L, 24))
        assertEquals(720, storyTotalFrames(30_000L, 24))
    }

    @Test
    fun progressAndCaptureBoundsClampSafely() {
        assertEquals(0f, storyProgressFraction(0L, 15_000L), 0f)
        assertEquals(0.5f, storyProgressFraction(7_500L, 15_000L), 0.0001f)
        assertEquals(1f, storyProgressFraction(20_000L, 15_000L), 0f)
        assertEquals(0f, storyProgressFraction(5_000L, 0L), 0f)
        assertNull(clampCaptureBounds(0, 0, 10, 10, 1080, 2400))
        val clamped = requireNotNull(clampCaptureBounds(-20, 100, 1200, 1900, 1080, 2400))
        assertEquals(0, clamped.left)
        assertEquals(1080, clamped.right)
        // PixelCopy mutates Rect in place on Android; toRect() must yield a fresh instance every call.
        val firstRect = clamped.toRect()
        val secondRect = clamped.toRect()
        assertTrue(firstRect !== secondRect)
    }

    @Test
    fun dedicatedStoryLyricsTimingAndAdaptiveSizingWorkCleanly() {
        val lines = listOf(
            LyricLine(10_000L, 14_000L, "I been in the valley"),
            LyricLine(14_000L, 18_000L, "Can't nobody tell me nothin'"),
        )
        assertEquals(-1, storyActiveLineIndex(lines, 5_000L))
        assertEquals(0, storyActiveLineIndex(lines, 10_000L))
        assertEquals(1, storyActiveLineIndex(lines, 14_500L))
        assertEquals(14_000L, storyLineEndMs(lines, 0))
        assertEquals(0.5f, storyLineProgress(lines, 0, 12_000L), 0.001f)
        val prog = storyContinuousWordProgress(lines[0], 14_000L, 12_000L)
        assertEquals(2.5f, prog, 0.01f)
        assertTrue(storyAdaptiveFontSp(22f, "Short", fullPage = false) < storyAdaptiveFontSp(22f, "Short", fullPage = true))
        assertTrue(storyAdaptiveFontSp(22f, "A".repeat(75), fullPage = true) < storyAdaptiveFontSp(22f, "Short", fullPage = true))
        assertEquals(listOf(0, 1), storyLyricWindow(lines, 0, before = 2, after = 2).map { it.first })
    }

    @Test
    fun storyEnrichmentGapInjectionSweepAndCascadeStaySmooth() {
        val raw = listOf(
            LyricLine(startTimeMs = 3_000L, endTimeMs = 5_000L, text = "First line"),
            LyricLine(startTimeMs = 9_000L, endTimeMs = 11_000L, text = "After break"),
        )
        val rows = storyEnrichRows(raw)
        assertEquals(4, rows.size) // intro gap, first, interlude gap, second
        assertTrue(rows[0].isGap)
        assertTrue(!rows[1].isGap)
        assertTrue(rows[2].isGap)
        assertEquals("After break", rows[3].text)
        assertEquals(0, storyActiveRowIndex(rows, 1_000L))
        assertEquals(1, storyActiveRowIndex(rows, 3_500L))
        assertEquals(2, storyActiveRowIndex(rows, 6_500L))
        assertEquals(3, storyActiveRowIndex(rows, 9_200L))
        val midChars = storyRevealedChars(rows[1], 4_000L)
        assertTrue(midChars > 1f && midChars < rows[1].text.length.toFloat())
        assertTrue(
            storyCascadeOffsetPx(
                elapsedMs = 120f,
                durationMs = 400,
                deltaPx = 100f,
                stepBehind = 2,
                maxSteps = 3,
                staggerFrac = 0.06f,
                easing = StoryDynamicEasing,
            ) > 0f
        )
        assertEquals(
            0f,
            storyCascadeOffsetPx(
                elapsedMs = 120f,
                durationMs = 400,
                deltaPx = 100f,
                stepBehind = 0,
                maxSteps = 3,
                staggerFrac = 0.06f,
                easing = StoryDynamicEasing,
            ),
            0.001f,
        )
    }

    @Test
    fun automixFadeEnvelopeAndPcmFadeShapeClipStartAndEnd() {
        // Starts gently at 0, reaches full level in the middle, fades smoothly to 0 at end.
        assertEquals(0f, discoveryFadeEnvelopeGain(0L, 10_000L), 0.001f)
        val midIn = discoveryFadeEnvelopeGain(190L, 10_000L)
        assertTrue(midIn > 0.3f && midIn < 0.99f)
        assertEquals(1f, discoveryFadeEnvelopeGain(2_000L, 10_000L), 0.001f)
        val midOut = discoveryFadeEnvelopeGain(9_000L, 10_000L)
        assertTrue(midOut > 0.3f && midOut < 0.99f)
        assertEquals(0f, discoveryFadeEnvelopeGain(10_000L, 10_000L), 0.001f)

        // Verify 16-bit LE PCM scaling attenuates samples at clip end and leaves mid-clip intact.
        val sample = 10_000.toShort()
        val lo = (sample.toInt() and 0xFF).toByte()
        val hi = ((sample.toInt() shr 8) and 0xFF).toByte()
        val midPcm = byteArrayOf(lo, hi, lo, hi)
        DiscoveryStoryExporter.applyStoryPcmAutomixFade(midPcm, 48_000, 1, startPtsMs = 2_000L, clipDurationMs = 10_000L)
        assertEquals(10_000, ((midPcm[1].toInt() shl 8) or (midPcm[0].toInt() and 0xFF)).toShort().toInt())

        val endPcm = byteArrayOf(lo, hi, lo, hi)
        DiscoveryStoryExporter.applyStoryPcmAutomixFade(endPcm, 48_000, 1, startPtsMs = 10_000L, clipDurationMs = 10_000L)
        assertEquals(0, ((endPcm[1].toInt() shl 8) or (endPcm[0].toInt() and 0xFF)).toShort().toInt())
    }

    @Test
    fun chunkSizeNeverOverflowsAndAudioHeaderChecksWork() {
        assertEquals(2L * 1024L * 1024L, DiscoveryStoryExporter.resolveStoryChunkSize(Long.MAX_VALUE))
        assertEquals(2L * 1024L * 1024L, DiscoveryStoryExporter.resolveStoryChunkSize(-1L))
        assertEquals(512L * 1024L, DiscoveryStoryExporter.resolveStoryChunkSize(512L * 1024L))
        assertTrue(DiscoveryStoryExporter.looksLikeHlsPlaylist("#EXTM3U\n#EXT-X-VERSION:3".toByteArray()))
        assertFalse(DiscoveryStoryExporter.isLikelyValidAudioHeader("#EXTM3U\n#EXT-X-TARGETDURATION:6".toByteArray()))
        assertFalse(DiscoveryStoryExporter.isLikelyValidAudioHeader("{\"error\":\"forbidden\"}".toByteArray()))
        assertTrue(DiscoveryStoryExporter.isLikelyValidAudioHeader(byteArrayOf(0, 0, 0, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'M'.code.toByte(), '4'.code.toByte(), 'A'.code.toByte(), ' '.code.toByte())))
    }

    @Test
    fun exportResolutionTiersAndCaptureBuffersWorkCleanly() {
        assertEquals(listOf("720p", "1080p", "2K", "4K"), StoryExportResolution.entries.map { it.label })
        assertEquals(720 to 1280, DiscoveryStoryExporter.computeCaptureBufferSize(720, 1280, 1080, 1920))
        assertEquals(1080 to 1920, DiscoveryStoryExporter.computeCaptureBufferSize(1080, 1920, 1080, 1920))
        // 4K export captures at preview bounds (no 66MB OOM), then GLES20 scales to 2160x3840.
        assertEquals(1080 to 1920, DiscoveryStoryExporter.computeCaptureBufferSize(2160, 3840, 1081, 1921))
        assertEquals(1440 to 2560, StoryExportResolution.QHD_2K.width to StoryExportResolution.QHD_2K.height)
        assertEquals(2160 to 3840, StoryExportResolution.UHD_4K.width to StoryExportResolution.UHD_4K.height)
    }

    @Test
    fun hlsMasterPlaylistSelectsAudioRenditionInsteadOfVideoOnlyVariant() {
        val master = listOf(
            "#EXTM3U",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"233\",NAME=\"Low\",DEFAULT=YES,AUTOSELECT=YES,URI=\"https://cdn.example.com/audio_low.m3u8\"",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"234\",NAME=\"High\",DEFAULT=YES,AUTOSELECT=YES,URI=\"https://cdn.example.com/audio_high.m3u8\"",
            "#EXT-X-STREAM-INF:BANDWIDTH=48000,RESOLUTION=240x240,CODECS=\"avc1.4D400C\",AUDIO=\"233\"",
            "https://cdn.example.com/video_only_240.m3u8",
        )
        assertEquals(
            "https://cdn.example.com/audio_high.m3u8",
            DiscoveryStoryExporter.selectHlsAudioPlaylistUrl("https://cdn.example.com/master.m3u8", master),
        )

        val muxedFallback = listOf(
            "#EXTM3U",
            "#EXT-X-STREAM-INF:BANDWIDTH=48000,CODECS=\"avc1.4D400C\"",
            "video_only.m3u8",
            "#EXT-X-STREAM-INF:BANDWIDTH=128000,CODECS=\"avc1.42E01E,mp4a.40.2\"",
            "muxed_av.m3u8",
        )
        assertEquals(
            "https://cdn.example.com/hls/muxed_av.m3u8",
            DiscoveryStoryExporter.selectHlsAudioPlaylistUrl("https://cdn.example.com/hls/master.m3u8", muxedFallback),
        )
    }

    @Test
    fun muxCopyBufferScalesFor4kKeyframesAndGrowsSafely() {
        val buf720 = DiscoveryStoryExporter.computeCopyBufferSize(maxInputSize = 0, width = 720, height = 1280)
        val buf1080 = DiscoveryStoryExporter.computeCopyBufferSize(maxInputSize = 0, width = 1080, height = 1920)
        val buf2k = DiscoveryStoryExporter.computeCopyBufferSize(maxInputSize = 0, width = 1440, height = 2560)
        val buf4k = DiscoveryStoryExporter.computeCopyBufferSize(maxInputSize = 0, width = 2160, height = 3840)
        assertTrue(buf720 >= 1024 * 1024)
        assertTrue(buf1080 > buf720)
        assertTrue(buf2k > buf1080)
        assertTrue(buf4k > buf2k && buf4k <= 16 * 1024 * 1024)
        // Bogus huge metadata is clamped to 16 MB.
        assertEquals(16 * 1024 * 1024, DiscoveryStoryExporter.computeCopyBufferSize(Int.MAX_VALUE, 2160, 3840))
        // Growth handles sudden oversized frames and stops at cap.
        assertEquals(4 * 1024 * 1024, DiscoveryStoryExporter.nextCopyBufferSize(2 * 1024 * 1024))
        assertEquals(null, DiscoveryStoryExporter.nextCopyBufferSize(16 * 1024 * 1024))
    }
}
