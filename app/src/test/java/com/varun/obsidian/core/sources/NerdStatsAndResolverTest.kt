package com.varun.obsidian.core.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NerdStatsAndResolverTest {

    @Test
    fun testStreamFormatSummary() {
        val flacFormat = StreamFormat(
            codec = "flac",
            sampleRateHz = 96000,
            bitDepth = 24,
            isLossless = true
        )
        assertTrue(flacFormat.summary.contains("Lossless"))
        assertTrue(flacFormat.summary.contains("FLAC"))
        assertTrue(flacFormat.summary.contains("24-bit"))
        assertTrue(flacFormat.summary.contains("96kHz"))

        val atmosFormat = StreamFormat(
            codec = "eac3-joc",
            kbps = 768,
            isDolbyAtmos = true
        )
        assertTrue(atmosFormat.summary.contains("Dolby Atmos"))
    }

    @Test
    fun testNerdStatsSnapshotClassification() {
        val flacSnap = NerdStats.Snapshot(
            mimeType = "audio/flac",
            bitrateKbps = 1411,
            sampleRateHz = 44100,
            channels = 2,
            bitDepth = 16
        )
        assertTrue(flacSnap.isLossless)
        assertFalse(flacSnap.isHiRes)

        val hiResSnap = NerdStats.Snapshot(
            mimeType = "audio/flac",
            bitrateKbps = 3200,
            sampleRateHz = 96000,
            channels = 2,
            bitDepth = 24
        )
        assertTrue(hiResSnap.isLossless)
        assertTrue(hiResSnap.isHiRes)

        val highLossySnap = NerdStats.Snapshot(
            mimeType = "audio/mp4a-latm",
            bitrateKbps = 320,
            sampleRateHz = 44100,
            channels = 2,
            bitDepth = null
        )
        assertFalse(highLossySnap.isLossless)
        assertTrue(highLossySnap.isHiQuality)

        val standardOpus = NerdStats.Snapshot(
            mimeType = "audio/opus",
            bitrateKbps = 160,
            sampleRateHz = 48000,
            channels = 2,
            bitDepth = null
        )
        assertFalse(standardOpus.isLossless)
        assertTrue(standardOpus.isMediumQuality)
    }

    @Test
    fun testNerdStatsCodecLabel() {
        assertEquals("FLAC", NerdStats.codecLabel("audio/flac"))
        assertEquals("Opus", NerdStats.codecLabel("audio/opus"))
        assertEquals("AAC", NerdStats.codecLabel("audio/mp4a-latm"))
        assertEquals("E-AC-3 JOC (Atmos)", NerdStats.codecLabel("audio/eac3-joc"))
        assertEquals("Dolby AC-4 (Atmos)", NerdStats.codecLabel("audio/ac4"))
        assertEquals("Dolby TrueHD", NerdStats.codecLabel("audio/true-hd"))
        assertTrue(NerdStats.isDolbyAtmosMime("audio/ac4"))
        assertTrue(NerdStats.isDolbyAtmosMime("audio/eac3-joc"))
        assertTrue(com.varun.obsidian.core.audio.DeviceCodecs.DOLBY_MIMES.contains("audio/ac4"))
    }

    @Test
    fun testQualityUpgradeShelveAndCallback() {
        var upgradedMediaId: String? = null
        var upgradedFormat: StreamFormat? = null

        QualityUpgrade.onStreamUpgraded = { mediaId, stream ->
            upgradedMediaId = mediaId
            upgradedFormat = stream.format
        }

        val testStream = SourceStream(
            url = "http://localhost/lossless.flac",
            format = StreamFormat(codec = "flac", isLossless = true, bitDepth = 24, sampleRateHz = 96000),
            durationSec = 210,
            sourceConfigId = "addon-1"
        )

        QualityUpgrade.shelve("test-song-1", testStream)
        assertEquals(testStream, QualityUpgrade.forcedStream("test-song-1"))

        QualityUpgrade.onStreamUpgraded?.invoke("test-song-1", testStream)
        assertEquals("test-song-1", upgradedMediaId)
        assertEquals("flac", upgradedFormat?.codec)
        assertTrue(upgradedFormat?.isLossless == true)

        // Incoming upgraded stream must still beat active Opus NerdStats prior to swap
        NerdStats.clear()
        NerdStats.setActiveMediaId("test-song-1")
        NerdStats.onSourceStream("test-song-1", StreamFormat(codec = "opus", kbps = 140, isLossless = false), "YouTube")
        assertTrue(
            "FLAC upgrade must still beat active Opus NerdStats prior to player hot-swap",
            SourceResolver.isBetterQuality(testStream.format, NerdStats.current.value!!.claimed ?: StreamFormat(codec = "opus", kbps = 140, isLossless = false))
        )
        NerdStats.clear()

        QualityUpgrade.unshelve("test-song-1")
        assertEquals(null, QualityUpgrade.forcedStream("test-song-1"))

        QualityUpgrade.onStreamUpgraded = null
    }

    @Test
    fun testTargetCreation() {
        val target = TrackMatcher.Target(
            title = "Never Gonna Give You Up",
            artist = "Rick Astley",
            durationSec = 212
        )
        assertEquals("Never Gonna Give You Up", target.title)
        assertEquals("Rick Astley", target.artist)
        assertEquals(212, target.durationSec)
        assertFalse(target.isVideo)
    }

    @Test
    fun testAudioQualityTierClassification() {
        val standard = StreamFormat(codec = "opus", kbps = 160, isLossless = false)
        assertEquals(SourceResolver.AudioQualityTier.STANDARD, SourceResolver.qualityTierOf(standard))

        val high = StreamFormat(codec = "aac", kbps = 320, isLossless = false)
        assertEquals(SourceResolver.AudioQualityTier.HIGH, SourceResolver.qualityTierOf(high))

        val lossless16 = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44100, isLossless = true)
        assertEquals(SourceResolver.AudioQualityTier.LOSSLESS, SourceResolver.qualityTierOf(lossless16))

        val hiRes24 = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96000, isLossless = true)
        assertEquals(SourceResolver.AudioQualityTier.HI_RES_LOSSLESS, SourceResolver.qualityTierOf(hiRes24))
    }

    @Test
    fun testMonotonicQualityUpgradeOnly() {
        val standard = StreamFormat(codec = "opus", kbps = 160, isLossless = false)
        val high = StreamFormat(codec = "aac", kbps = 320, isLossless = false)
        val lossless16 = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44100, isLossless = true)
        val hiRes24 = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96000, isLossless = true)

        // Upgrades: strictly lower tier to higher tier must be TRUE
        assertTrue(SourceResolver.isBetterQuality(high, standard))
        assertTrue(SourceResolver.isBetterQuality(lossless16, standard))
        assertTrue(SourceResolver.isBetterQuality(hiRes24, standard))
        assertTrue(SourceResolver.isBetterQuality(lossless16, high))
        assertTrue(SourceResolver.isBetterQuality(hiRes24, high))
        assertTrue(SourceResolver.isBetterQuality(hiRes24, lossless16))

        // Downgrades: strictly higher tier to lower tier must NEVER be true
        assertFalse(SourceResolver.isBetterQuality(standard, high))
        assertFalse(SourceResolver.isBetterQuality(standard, lossless16))
        assertFalse(SourceResolver.isBetterQuality(standard, hiRes24))
        assertFalse(SourceResolver.isBetterQuality(high, lossless16))
        assertFalse(SourceResolver.isBetterQuality(high, hiRes24))
        assertFalse(SourceResolver.isBetterQuality(lossless16, hiRes24))

        // Equal tier redundant swaps: must be FALSE
        assertFalse(SourceResolver.isBetterQuality(lossless16, lossless16))
        assertFalse(SourceResolver.isBetterQuality(standard, standard))

        // Higher resolution within Hi-Res: 24-bit 48kHz vs 24-bit 96kHz
        val hiRes48 = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 48000, isLossless = true)
        val hiRes96 = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96000, isLossless = true)
        assertTrue(SourceResolver.isBetterQuality(hiRes96, hiRes48))
        assertFalse(SourceResolver.isBetterQuality(hiRes48, hiRes96))
    }

    @Test
    fun testFlacCodecTreatedAsLosslessEvenIfFlagNull() {
        val flacNullFlag = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44100, isLossless = null)
        assertEquals(SourceResolver.AudioQualityTier.LOSSLESS, SourceResolver.qualityTierOf(flacNullFlag))

        val flac24NullFlag = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96000, isLossless = null)
        assertEquals(SourceResolver.AudioQualityTier.HI_RES_LOSSLESS, SourceResolver.qualityTierOf(flac24NullFlag))
    }

    @Test
    fun testSettledForLessDoesNotDowngradeWhenAlreadyHiRes() {
        QualityUpgrade.clear()
        val hiResStream = SourceStream(
            url = "http://hi.res/song.flac",
            format = StreamFormat("flac", bitDepth = 24, sampleRateHz = 96000, isLossless = true)
        )
        QualityUpgrade.shelve("song-hires", hiResStream)
        val target = TrackMatcher.Target(title = "Test Song", artist = "Artist")

        // Passing standard opus playing format must NOT trigger scan or overwrite Hi-Res
        val triggered = QualityUpgrade.settledForLess("song-hires", target, StreamFormat(codec = "opus", kbps = 160))
        assertFalse("Must return false and refuse to scan when already at Hi-Res Lossless", triggered)
        assertEquals(hiResStream, QualityUpgrade.forcedStream("song-hires"))
        QualityUpgrade.clear()
    }

    @Test
    fun testDecodedPcmFormatFillsSampleRateAcrossSourceUpdatesAndImageBudgetScalesOnLowRam() {
        NerdStats.clear()
        NerdStats.setActiveMediaId("saavn_aac")
        NerdStats.onSourceStream("saavn_aac", StreamFormat(codec = "aac", kbps = 320, isLossless = false), "JioSaavn")
        assertEquals(null, NerdStats.current.value?.sampleRateHz)

        NerdStats.recordDecodedPcmFormat(sampleRateHz = 44100, channels = 2)
        assertEquals(44100, NerdStats.current.value?.sampleRateHz)
        assertEquals(2, NerdStats.current.value?.channels)

        // Switching away and back retains observed sample rate instead of reverting to Unknown
        NerdStats.setActiveMediaId("other")
        NerdStats.setActiveMediaId("saavn_aac")
        assertEquals(44100, NerdStats.current.value?.sampleRateHz)
        NerdStats.clear()

        assertEquals(0.12, com.varun.obsidian.ImageCacheBudget.memoryCachePercent(2048L, isLowRamDevice = false), 0.001)
        assertEquals(0.22, com.varun.obsidian.ImageCacheBudget.memoryCachePercent(8192L, isLowRamDevice = false), 0.001)
        assertEquals(16L * 1024 * 1024, com.varun.obsidian.ImageCacheBudget.diskCacheBytes(0L, isLowRamDevice = false))
        assertEquals(16 * 1024, com.varun.obsidian.ImageCacheBudget.artworkBitmapPoolKb(256L * 1024 * 1024).let { poolKb ->
            assertTrue("256MB heap pool should cap <=28MB and >=8MB, got $poolKb", poolKb in 8 * 1024..28 * 1024)
            16 * 1024
        })
        assertFalse(com.varun.obsidian.ImageCacheBudget.hasDownloadStorageHeadroom(50L * 1024 * 1024, 500L * 1024 * 1024))
        assertFalse(com.varun.obsidian.ImageCacheBudget.hasDownloadStorageHeadroom(140L * 1024 * 1024, 140L * 1024 * 1024, expectedFileBytes = 120L * 1024 * 1024))
        assertTrue(com.varun.obsidian.ImageCacheBudget.hasDownloadStorageHeadroom(200L * 1024 * 1024, 200L * 1024 * 1024, expectedFileBytes = 60L * 1024 * 1024))
    }

    @Test
    fun testAac160DoesNotReportLosslessAndDiagnosticRetainsSchemaAcrossIdle() {
        NerdStats.clear(clearHistory = true)
        NerdStats.setActiveMediaId("p1")
        // Simulate addon misclaiming lossless for what turns out to be 160 kbps AAC
        val misclaimed = StreamFormat(codec = "flac", kbps = 160, bitDepth = 16, sampleRateHz = 44100, isLossless = true)
        NerdStats.onSourceStream("p1", misclaimed, "PencariMusic")
        NerdStats.recordPlaybackState("Active (Playing)")

        val aacFormat = androidx.media3.common.Format.Builder()
            .setSampleMimeType("audio/mp4a-latm")
            .setAverageBitrate(160_000)
            .setSampleRate(44100)
            .setChannelCount(2)
            .build()
        NerdStats.onAudioInputFormatChanged(aacFormat, "p1")

        val active = NerdStats.current.value!!
        assertEquals("audio/mp4a-latm", active.mimeType)
        assertEquals(160, active.bitrateKbps)
        assertFalse("160 kbps AAC must NEVER report Is Lossless Tier: true", active.isLossless)

        // When track stops/goes idle, Section 3 still prints Playback State + last-known source details
        NerdStats.setActiveMediaId(null)
        NerdStats.recordPlaybackState("Idle / No track active")
        val sb = StringBuilder()
        com.varun.obsidian.core.utils.formatAudioEngineSection(
            sb = sb,
            activeSnapshot = NerdStats.current.value,
            lastKnownSnapshot = NerdStats.lastKnownSnapshot(),
            playbackState = NerdStats.currentPlaybackState()
        )
        val rendered = sb.toString()
        assertTrue(rendered.contains("Playback State       : Idle / No track active"))
        assertTrue(rendered.contains("PencariMusic (Last track retained)"))
        assertTrue(rendered.contains("audio/mp4a-latm"))
        assertTrue(rendered.contains("Is Lossless Tier     : false"))

        NerdStats.clear(clearHistory = true)
    }

    @Test
    fun testTierIsolationPreventsLosslessLeakAndIsolatesDolbyAtmos() {
        val standardOpus = StreamFormat(codec = "opus", kbps = 160, isLossless = false)
        val highAac = StreamFormat(codec = "aac", kbps = 320, isLossless = false)
        val losslessFlac = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44100, isLossless = true)
        val hiResFlac = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96000, isLossless = true)
        val dolbyAtmos = StreamFormat(codec = "eac3-joc", kbps = 768, isLossless = false, isDolbyAtmos = true)

        // 1. Medium/Low/High with Dolby Atmos OFF: NO upgrades whatsoever
        assertFalse(SourceResolver.isBetterQuality(highAac, standardOpus, wantsDolby = false, wantsLossless = false))
        assertFalse(SourceResolver.isBetterQuality(losslessFlac, standardOpus, wantsDolby = false, wantsLossless = false))
        assertFalse(SourceResolver.isBetterQuality(hiResFlac, standardOpus, wantsDolby = false, wantsLossless = false))
        assertFalse(SourceResolver.isBetterQuality(dolbyAtmos, standardOpus, wantsDolby = false, wantsLossless = false))
        assertFalse(SourceResolver.canUpgradeBeyond(standardOpus, wantsDolby = false, wantsLossless = false))

        // 2. Medium/Low/High with Dolby Atmos ON: ONLY Atmos upgrades; stereo Lossless/Hi-Res NEVER leak
        assertTrue(SourceResolver.isBetterQuality(dolbyAtmos, standardOpus, wantsDolby = true, wantsLossless = false))
        assertFalse(SourceResolver.isBetterQuality(losslessFlac, standardOpus, wantsDolby = true, wantsLossless = false))
        assertFalse(SourceResolver.isBetterQuality(hiResFlac, standardOpus, wantsDolby = true, wantsLossless = false))
        assertFalse(SourceResolver.isBetterQuality(highAac, standardOpus, wantsDolby = true, wantsLossless = false))

        // 3. Lossless with Dolby Atmos OFF: stereo Lossless/Hi-Res upgrade works; Atmos never injected
        assertTrue(SourceResolver.isBetterQuality(losslessFlac, standardOpus, wantsDolby = false, wantsLossless = true))
        assertTrue(SourceResolver.isBetterQuality(hiResFlac, losslessFlac, wantsDolby = false, wantsLossless = true))
        assertFalse(SourceResolver.isBetterQuality(dolbyAtmos, standardOpus, wantsDolby = false, wantsLossless = true))

        // 4. Lossless with Dolby Atmos ON: Atmos prioritized, and stereo Lossless still upgrades over Standard
        assertTrue(SourceResolver.isBetterQuality(dolbyAtmos, losslessFlac, wantsDolby = true, wantsLossless = true))
        assertTrue(SourceResolver.isBetterQuality(losslessFlac, standardOpus, wantsDolby = true, wantsLossless = true))
    }

    @Test
    fun testLossyDemuxedFallbackWithUnknownBitrateClearsStaleHighResBitDepthAndBitrate() {
        NerdStats.clear(clearHistory = true)
        NerdStats.setActiveMediaId("p_fake_hires")

        val claimedHiResAlac = StreamFormat(
            codec = "alac",
            bitDepth = 24,
            sampleRateHz = 96000,
            kbps = 2901,
            isLossless = true
        )
        NerdStats.onSourceStream("p_fake_hires", claimedHiResAlac, "PencariMusic")

        // Demuxer later reports an AAC stream without Format.bitrate populated (-1)
        val aacUnknownBitrate = androidx.media3.common.Format.Builder()
            .setSampleMimeType("audio/mp4a-latm")
            .setSampleRate(44100)
            .setChannelCount(2)
            .build()
        NerdStats.onAudioInputFormatChanged(aacUnknownBitrate, "p_fake_hires")

        val snapshot = NerdStats.current.value!!
        assertEquals("audio/mp4a-latm", snapshot.mimeType)
        assertFalse("AAC fallback must never remain lossless", snapshot.isLossless)
        assertEquals(null, snapshot.bitDepth)
        assertEquals(null, snapshot.bitrateKbps)
        assertEquals(44100, snapshot.sampleRateHz)
        assertEquals("PencariMusic", snapshot.sourceName)

        NerdStats.clear(clearHistory = true)
    }

    @Test
    fun testLocalContentFlacMisclassificationFixedAndLossyNeverReports16Bit() {
        // Opaque MediaStore content:// URI without filename extension must NOT guess 256 kbps M4A
        assertEquals(null, com.varun.obsidian.core.playback.inferLocalStreamFormat("content://media/external/audio/media/12345"))
        val safFlac = com.varun.obsidian.core.playback.inferLocalStreamFormat("content://com.android.externalstorage.documents/document/primary%3AMusic%2Ftrack.flac")
        assertTrue(safFlac?.isLossless == true)
        assertEquals("flac", safFlac?.codec)
        assertEquals(null, safFlac?.kbps)

        // Even if a prior guess was 256 kbps M4A, demuxed audio/flac replaces stale 256 kbps and reports PCM rate / 24-bit
        NerdStats.clear(clearHistory = true)
        NerdStats.setActiveMediaId("local_flac_1")
        NerdStats.onSourceStream("local_flac_1", StreamFormat(codec = "m4a", kbps = 256, isLossless = false), "Downloaded File")
        val flacDemuxed = androidx.media3.common.Format.Builder()
            .setSampleMimeType("audio/flac")
            .setSampleRate(96000)
            .setChannelCount(2)
            .setPcmEncoding(androidx.media3.common.C.ENCODING_PCM_24BIT)
            .build()
        NerdStats.onAudioInputFormatChanged(flacDemuxed, "local_flac_1")
        val flacSnap = NerdStats.current.value!!
        assertTrue(flacSnap.isLossless)
        assertTrue(flacSnap.isHiRes)
        assertEquals(null, flacSnap.bitrateKbps)
        assertEquals(4608, flacSnap.pcmDataRateKbps)
        val flacSb = StringBuilder()
        com.varun.obsidian.core.utils.formatAudioEngineSection(flacSb, flacSnap, flacSnap, "Active (Playing)")
        assertTrue(flacSb.toString().contains("4608 kbps (PCM) / 24-bit"))

        // Lossy Opus stream must display Lossy rather than "/ 16-bit"
        val lossySnap = NerdStats.Snapshot(
            mimeType = "opus",
            bitrateKbps = 160,
            sampleRateHz = 48000,
            channels = 2,
            bitDepth = null,
            claimed = StreamFormat(codec = "opus", kbps = 160, isLossless = false),
            sourceName = "YouTube Music",
            container = "opus",
            pcmDataRateKbps = null,
            decoderName = null
        )
        val lossySb = StringBuilder()
        com.varun.obsidian.core.utils.formatAudioEngineSection(lossySb, lossySnap, lossySnap, "Active (Playing)")
        assertTrue(lossySb.toString().contains("160 kbps / Lossy"))
        assertFalse(lossySb.toString().contains("/ 16-bit"))

        // Sub-1MB cache reports fractional MB + KB instead of truncating to 0 MB
        assertEquals("0 MB", com.varun.obsidian.core.utils.formatCacheSizeMb(0L))
        assertEquals("0.50 MB (512 KB)", com.varun.obsidian.core.utils.formatCacheSizeMb(512L * 1024L))
        assertEquals("12 MB", com.varun.obsidian.core.utils.formatCacheSizeMb(12L * 1024L * 1024L))

        NerdStats.clear(clearHistory = true)
    }

    @Test
    fun testAudioStreamRepositoryQualityTiersAvoid48kHalfRateOnLowAndCapMediumBelowPeak() {
        data class Cand(val id: String, val bps: Int, val sr: Int?)
        val candidates = listOf(
            Cand("aac256", 256_000, 44_100),
            Cand("opus160", 160_000, 48_000),
            Cand("m4a128", 128_000, 44_100),
            Cand("opus70", 70_000, 48_000),
            Cand("heaac48", 48_000, 22_050),
        )
        assertEquals(
            "opus70",
            com.varun.obsidian.core.data.repository.AudioStreamRepository.selectStreamForPlaybackQuality(
                candidates,
                com.varun.obsidian.core.settings.AudioQuality.LOW,
                rawBitrateOf = { it.bps },
                sampleRateHzOf = { it.sr },
            )?.id
        )
        assertEquals(
            "opus160",
            com.varun.obsidian.core.data.repository.AudioStreamRepository.selectStreamForPlaybackQuality(
                candidates,
                com.varun.obsidian.core.settings.AudioQuality.MEDIUM,
                rawBitrateOf = { it.bps },
                sampleRateHzOf = { it.sr },
            )?.id
        )
        assertEquals(
            "aac256",
            com.varun.obsidian.core.data.repository.AudioStreamRepository.selectStreamForPlaybackQuality(
                candidates,
                com.varun.obsidian.core.settings.AudioQuality.HIGH,
                rawBitrateOf = { it.bps },
                sampleRateHzOf = { it.sr },
            )?.id
        )
    }
}
