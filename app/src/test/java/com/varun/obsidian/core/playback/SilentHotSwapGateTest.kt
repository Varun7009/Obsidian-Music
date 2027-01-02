package com.varun.obsidian.core.playback

import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import com.varun.obsidian.core.audio.DeviceCodecs
import com.varun.obsidian.core.audio.DspChain
import com.varun.obsidian.core.audio.PrecisionAudioSink
import com.varun.obsidian.core.audio.Spatial8dReverbProcessor
import com.varun.obsidian.core.audio.SpatialAudioProcessor
import com.varun.obsidian.core.audio.TransitionFilterProcessor
import com.varun.obsidian.core.sources.MusicSource
import com.varun.obsidian.core.sources.QualityUpgrade
import com.varun.obsidian.core.sources.SourceCandidate
import com.varun.obsidian.core.sources.SourceHealth
import com.varun.obsidian.core.sources.SourceKind
import com.varun.obsidian.core.sources.SourceResolver
import com.varun.obsidian.core.sources.SourceStream
import com.varun.obsidian.core.sources.StreamFormat
import com.varun.obsidian.core.sources.StreamRequest
import com.varun.obsidian.core.sources.TrackMatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

@androidx.annotation.OptIn(UnstableApi::class)
class SilentHotSwapGateTest {

    @Before
    fun setUp() {
        DeviceCodecs.clearCacheForTest()
        SourceResolver.clearCooldownsForTest()
    }

    @After
    fun tearDown() {
        DeviceCodecs.clearCacheForTest()
        SourceResolver.clearCooldownsForTest()
        QualityUpgrade.clearAuditionCooldown("track-mono")
        QualityUpgrade.clearAuditionCooldown("track-addon")
    }

    private fun supportedTrack(
        mime: String = MimeTypes.AUDIO_FLAC,
        sr: Int = 48_000,
        ch: Int = 2,
    ) = CrossfadeEngine.AudioTrackSummary(
        isSelected = true,
        isSupported = true,
        mimeType = mime,
        sampleRateHz = sr,
        channelCount = ch,
    )

    private fun unsupportedTrack(
        mime: String = "audio/alac",
        sr: Int = 96_000,
        ch: Int = 2,
    ) = CrossfadeEngine.AudioTrackSummary(
        isSelected = false,
        isSupported = false,
        mimeType = mime,
        sampleRateHz = sr,
        channelCount = ch,
    )

    @Test
    fun standbyWithoutSupportedSelectedAudioTrackIsRejectedWithoutMuting() {
        val baseline = CrossfadeEngine.StandbyAudioOutputSnapshot(
            audioInputFormatChangedCount = 1L,
            sinkConfigureCount = 1L,
            sinkBuffersReceived = 10L,
        )
        val current = CrossfadeEngine.StandbyAudioOutputSnapshot(
            audioInputFormatChangedCount = 2L,
            sinkConfigureCount = 2L,
            sinkBuffersReceived = 25L,
            selectedAudioTracks = listOf(unsupportedTrack("audio/alac", 96_000, 2)),
        )

        assertFalse(CrossfadeEngine.hasSelectedSupportedAudioTrack(current.selectedAudioTracks))
        assertFalse(CrossfadeEngine.hasStandbyAudioOutput(baseline, current))
        assertEquals(
            CrossfadeEngine.StandbyReadiness.NO_SUPPORTED_AUDIO_TRACK,
            CrossfadeEngine.evaluateHotSwapStandbyReadiness(
                readyAndPlaying = true,
                posDeltaMs = 120L,
                baseline = baseline,
                current = current,
            ),
        )
    }

    @Test
    fun standbyWithSelectedTrackButZeroPcmOrSinkActivityIsRejected() {
        val baseline = CrossfadeEngine.StandbyAudioOutputSnapshot(
            audioInputFormatChangedCount = 3L,
            sinkConfigureCount = 4L,
            sinkBuffersReceived = 100L,
        )
        val track = listOf(supportedTrack(MimeTypes.AUDIO_FLAC))

        // 1. Missing onAudioInputFormatChanged
        val missingInputFmt = baseline.copy(
            sinkConfigureCount = 5L,
            sinkBuffersReceived = 105L,
            selectedAudioTracks = track,
        )
        assertEquals(
            CrossfadeEngine.StandbyReadiness.NO_AUDIO_INPUT_FORMAT,
            CrossfadeEngine.evaluateHotSwapStandbyReadiness(true, 100L, baseline, missingInputFmt),
        )

        // 2. Sink never configured
        val missingSinkCfg = baseline.copy(
            audioInputFormatChangedCount = 4L,
            sinkBuffersReceived = 105L,
            selectedAudioTracks = track,
        )
        assertEquals(
            CrossfadeEngine.StandbyReadiness.SINK_NOT_CONFIGURED,
            CrossfadeEngine.evaluateHotSwapStandbyReadiness(true, 100L, baseline, missingSinkCfg),
        )

        // 3. Zero decoded PCM buffers reached AudioSink despite STATE_READY + advancing clock
        val zeroPcm = baseline.copy(
            audioInputFormatChangedCount = 4L,
            sinkConfigureCount = 5L,
            sinkBuffersReceived = 100L,
            selectedAudioTracks = track,
        )
        assertFalse(CrossfadeEngine.hasStandbyAudioOutput(baseline, zeroPcm))
        assertEquals(
            CrossfadeEngine.StandbyReadiness.NO_DECODED_PCM_BUFFERS,
            CrossfadeEngine.evaluateHotSwapStandbyReadiness(true, 100L, baseline, zeroPcm),
        )
    }

    @Test
    fun postSwapWatchdogRollsBackWhenPcmStopsOrTrackDrops() {
        assertFalse(
            CrossfadeEngine.isHotSwapHealthyAfterHandoff(
                playbackState = Player.STATE_READY,
                isPlaying = true,
                posDeltaMs = 200L,
                hasSelectedSupportedAudioTrack = true,
                buffersDelta = 0L,
            ),
        )
        assertFalse(
            CrossfadeEngine.isHotSwapHealthyAfterHandoff(
                playbackState = Player.STATE_READY,
                isPlaying = true,
                posDeltaMs = 200L,
                hasSelectedSupportedAudioTrack = false,
                buffersDelta = 5L,
            ),
        )
        assertTrue(
            CrossfadeEngine.isHotSwapHealthyAfterHandoff(
                playbackState = Player.STATE_READY,
                isPlaying = true,
                posDeltaMs = 200L,
                hasSelectedSupportedAudioTrack = true,
                buffersDelta = 3L,
            ),
        )
    }

    @Test
    fun normalFlacAacAndOpusHotSwapsPassGate() {
        val baseline = CrossfadeEngine.StandbyAudioOutputSnapshot(
            audioInputFormatChangedCount = 0L,
            sinkConfigureCount = 0L,
            sinkBuffersReceived = 0L,
        )
        for (mime in listOf(MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_OPUS)) {
            val current = CrossfadeEngine.StandbyAudioOutputSnapshot(
                audioInputFormatChangedCount = 1L,
                sinkConfigureCount = 1L,
                sinkBuffersReceived = 4L,
                configuredMimeType = mime,
                selectedAudioTracks = listOf(supportedTrack(mime)),
            )
            assertTrue("Expected $mime to pass audio output gate", CrossfadeEngine.hasStandbyAudioOutput(baseline, current))
            assertEquals(
                CrossfadeEngine.StandbyReadiness.READY,
                CrossfadeEngine.evaluateHotSwapStandbyReadiness(true, 60L, baseline, current),
            )
        }
    }

    @Test
    fun auditionCooldownPreventsRetryLoopsAcrossMonochromeAndCustomAddons() {
        val t0 = 1_000_000L
        val target = TrackMatcher.Target(title = "Sao Paulo", artist = "The Weeknd")
        val std = StreamFormat(codec = "opus", kbps = 160, isLossless = false)

        // Monochrome track cooldown
        QualityUpgrade.recordAuditionCooldown("track-mono", 25_000L, nowMs = t0)
        assertTrue(QualityUpgrade.isAuditionCoolingDown("track-mono", nowMs = t0 + 5_000L))
        assertFalse(QualityUpgrade.settledForLess("track-mono", target, std, "monochrome"))
        assertFalse(QualityUpgrade.isAuditionCoolingDown("track-mono", nowMs = t0 + 25_001L))

        // Custom addon track cooldown
        QualityUpgrade.recordAuditionCooldown("track-addon", 25_000L, nowMs = t0)
        assertTrue(QualityUpgrade.isAuditionCoolingDown("track-addon", nowMs = t0 + 10_000L))
        assertFalse(QualityUpgrade.settledForLess("track-addon", target, std, "addon:custom"))
        QualityUpgrade.clearAuditionCooldown("track-addon")
        assertFalse(QualityUpgrade.isAuditionCoolingDown("track-addon", nowMs = t0 + 10_000L))
    }

    @Test
    fun deviceCodecsFiltersUndecodableAlacAndApeAndPrefersFlac() = runBlocking {
        DeviceCodecs.forcedDecoderSupport = { mime, sampleRate, _, _ ->
            when (mime) {
                "audio/alac", "audio/x-ape" -> false
                "audio/flac" -> sampleRate == null || sampleRate <= 192_000
                else -> true
            }
        }
        val opusStd = StreamFormat(codec = "opus", kbps = 160, isLossless = false)
        val alacHiRes = StreamFormat(codec = "alac", bitDepth = 24, sampleRateHz = 96_000, isLossless = true)
        val apeLossless = StreamFormat(codec = "ape", bitDepth = 16, sampleRateHz = 44_100, isLossless = true)
        val flacHiRes = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96_000, isLossless = true)

        assertEquals("audio/alac", DeviceCodecs.mimeTypeForFormat(alacHiRes))
        assertEquals("audio/x-ape", DeviceCodecs.mimeTypeForFormat(apeLossless))
        assertEquals("audio/flac", DeviceCodecs.mimeTypeForFormat(flacHiRes))
        assertFalse(DeviceCodecs.canDecodeFormat(alacHiRes))
        assertFalse(DeviceCodecs.canDecodeFormat(apeLossless))
        assertTrue(DeviceCodecs.canDecodeFormat(flacHiRes))

        assertFalse(SourceResolver.isBetterQuality(alacHiRes, opusStd, wantsDolby = false, wantsLossless = true))
        assertFalse(SourceResolver.isBetterQuality(apeLossless, opusStd, wantsDolby = false, wantsLossless = true))
        assertTrue(SourceResolver.isBetterQuality(flacHiRes, opusStd, wantsDolby = false, wantsLossless = true))

        // Even when ALAC IS decodable, FLAC wins same-tier tie even if ALAC returns first.
        DeviceCodecs.forcedDecoderSupport = { _, _, _, _ -> true }
        assertTrue(SourceResolver.isPreferredSameTierCandidate(flacHiRes, alacHiRes))
        assertFalse(SourceResolver.isPreferredSameTierCandidate(alacHiRes, flacHiRes))

        val alacSource = fakeSource("src-alac")
        val flacSource = fakeSource("src-flac")
        val best = SourceResolver.resolveBestUpgradeStream(
            candidateSources = listOf(alacSource, flacSource),
            playing = opusStd,
            wantsDolby = false,
            wantsLossless = true,
            perSourceBudgetMs = 2_000L,
        ) { src ->
            if (src === alacSource) {
                SourceStream(url = "https://addon.example/song.m4a", format = alacHiRes, sourceConfigId = src.configId)
            } else {
                kotlinx.coroutines.delay(30L)
                SourceStream(url = "https://mono.example/song.flac", format = flacHiRes, sourceConfigId = src.configId)
            }
        }
        assertNotNull(best)
        assertEquals("flac", best?.format?.codec)
    }

    @Test
    fun precisionAudioSinkTracksConfigureAndBuffersInBothPrecisionAndLegacyModes() {
        val delegate = NoOpAudioSink()
        val sink = PrecisionAudioSink(
            delegate = delegate,
            dspChain = DspChain(SpatialAudioProcessor(), Spatial8dReverbProcessor(), TransitionFilterProcessor()),
            enableFloatOutput = false,
        )

        val base = sink.audioOutputSnapshot()
        assertEquals(0L, base.configureCount)
        assertEquals(0L, base.buffersReceived)

        // Precision mode (linear PCM)
        val pcmFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setSampleRate(48_000)
            .setChannelCount(2)
            .build()
        sink.configure(pcmFormat, 0, null)
        val pcmBuf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder())
        sink.handleBuffer(pcmBuf, 1_000L, 1)
        val afterPcm = sink.audioOutputSnapshot()
        assertEquals(1L, afterPcm.configureCount)
        assertEquals(1L, afterPcm.buffersReceived)

        // Legacy/passthrough mode (encoded / non-linear)
        val passthroughFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_E_AC3_JOC)
            .setSampleRate(48_000)
            .setChannelCount(6)
            .build()
        sink.configure(passthroughFormat, 0, null)
        val emptyBuf = ByteBuffer.allocateDirect(0)
        sink.handleBuffer(emptyBuf, 2_000L, 1) // empty buffer must not inflate count
        val encodedBuf = ByteBuffer.allocateDirect(32)
        sink.handleBuffer(encodedBuf, 3_000L, 1)
        val afterLegacy = sink.audioOutputSnapshot()
        assertEquals(2L, afterLegacy.configureCount)
        assertEquals(2L, afterLegacy.buffersReceived)
        assertEquals(MimeTypes.AUDIO_E_AC3_JOC, afterLegacy.configuredMimeType)
    }

    @Test
    fun automixStandbyWithUnsupportedAlacTrackIsRejectedAndFallsBackToOriginalAudio() {
        val unsupportedAlacTracks = listOf(
            CrossfadeEngine.AudioTrackSummary(
                isSelected = false,
                isSupported = false,
                mimeType = "audio/alac",
                sampleRateHz = 48_000,
                channelCount = 2,
            ),
        )
        assertFalse(CrossfadeEngine.hasSelectedSupportedAudioTrack(unsupportedAlacTracks))

        // Mid-transition gate also rejects even if standby claims STATE_READY + isPlaying
        val baseline = CrossfadeEngine.StandbyAudioOutputSnapshot(
            audioInputFormatChangedCount = 2L,
            sinkConfigureCount = 2L,
            sinkBuffersReceived = 20L,
        )
        val silentAlacSnap = baseline.copy(
            audioInputFormatChangedCount = 3L,
            sinkConfigureCount = 2L,
            sinkBuffersReceived = 20L,
            selectedAudioTracks = unsupportedAlacTracks,
        )
        assertEquals(
            CrossfadeEngine.StandbyReadiness.NO_SUPPORTED_AUDIO_TRACK,
            CrossfadeEngine.evaluateHotSwapStandbyReadiness(
                readyAndPlaying = true,
                posDeltaMs = 25L,
                baseline = baseline,
                current = silentAlacSnap,
                enforcePipelineCounters = true,
            ),
        )

        // Fallback policy for an unsupported alternative/upgraded standby triggers Original Audio fallback
        val policy = CrossfadeEngine.resolveStandbyErrorPolicy(
            failedId = "peLRPSCeppI",
            priorRetryCount = 0,
            isCrossfading = false,
            isTransitionEnabled = true,
            isAlternativeOrUpgraded = true,
        )
        assertTrue(policy.shouldMarkStreamFailed)
        assertTrue(policy.shouldFallbackToYouTube)
        assertTrue(policy.shouldRetry)
    }

    @Test
    fun progressiveUpgradeAfterHlsFallbackDoesNotInheritHlsMimeOrManifestReopen() {
        val mediaId = "hls-then-flac"
        StreamContainer.clear(mediaId)
        try {
            // Simulate earlier YouTube HLS fallback recorded in StreamContainer
            StreamContainer.served(mediaId, "https://manifest.googlevideo.com/api/manifest/hls_playlist/index.m3u8")
            assertEquals("application/x-mpegURL", StreamContainer.manifestServing(mediaId))

            val leakedUri = "youtube://$mediaId?q=hifi-1&manifest_reopen=hls&manifest_ticket=7"
            val cleanedUri = StreamContainer.withoutManifestReopen(leakedUri)
            assertFalse("manifest_reopen must be stripped", cleanedUri.contains("manifest_reopen="))
            assertFalse("manifest_ticket must be stripped", cleanedUri.contains("manifest_ticket="))
            assertTrue(cleanedUri.contains("q=hifi-1"))

            // Progressive FLAC upgrade must NOT inherit APPLICATION_M3U8
            val flacMime = CrossfadeEngine.resolveStandbyManifestMime(
                itemMimeType = "application/x-mpegURL",
                itemUri = leakedUri,
                isFallbackToYouTube = false,
                forcedUpgradeUrl = "https://cdn.monochrome.example/track.flac",
                isCachedHlsStream = true,
            )
            assertEquals(null, flacMime)

            // Progressive MP4/AAC upgrade must NOT inherit APPLICATION_M3U8
            val mp4Mime = CrossfadeEngine.resolveStandbyManifestMime(
                itemMimeType = "application/x-mpegURL",
                itemUri = leakedUri,
                isFallbackToYouTube = false,
                forcedUpgradeUrl = "https://addon.example/track.m4a",
                isCachedHlsStream = true,
            )
            assertEquals(null, mp4Mime)

            // Upgrade URI without forcedUpgradeUrl yet must still NOT inherit cached HLS MIME
            val pendingUpgradeMime = CrossfadeEngine.resolveStandbyManifestMime(
                itemMimeType = null,
                itemUri = "youtube://$mediaId?q=hifi-2",
                isFallbackToYouTube = false,
                forcedUpgradeUrl = null,
                isCachedHlsStream = true,
            )
            assertEquals(null, pendingUpgradeMime)

            // Genuine HLS manifest URL MUST still resolve to APPLICATION_M3U8
            val genuineHlsMime = CrossfadeEngine.resolveStandbyManifestMime(
                itemMimeType = null,
                itemUri = "youtube://$mediaId",
                isFallbackToYouTube = false,
                forcedUpgradeUrl = "https://cdn.example/stream/master.m3u8",
                isCachedHlsStream = true,
            )
            assertEquals("application/x-mpegURL", genuineHlsMime)

            // Genuine cached YouTube HLS stream (non-upgrade) keeps APPLICATION_M3U8
            val cachedYtHlsMime = CrossfadeEngine.resolveStandbyManifestMime(
                itemMimeType = null,
                itemUri = "youtube://$mediaId?direct=1",
                isFallbackToYouTube = true,
                forcedUpgradeUrl = null,
                isCachedHlsStream = true,
            )
            assertEquals("application/x-mpegURL", cachedYtHlsMime)
        } finally {
            StreamContainer.clear(mediaId)
        }
    }

    @Test
    fun normalAutomixStandbyPreparedBeforeCrossfadePassesMidTransitionGate() {
        val prepareBaseline = CrossfadeEngine.StandbyAudioOutputSnapshot(
            audioInputFormatChangedCount = 4L,
            sinkConfigureCount = 4L,
            sinkBuffersReceived = 50L,
        )
        for (mime in listOf(MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_OPUS)) {
            val afterPrepareAndStart = CrossfadeEngine.StandbyAudioOutputSnapshot(
                audioInputFormatChangedCount = 5L,
                sinkConfigureCount = 5L,
                sinkBuffersReceived = 52L,
                configuredMimeType = mime,
                selectedAudioTracks = listOf(supportedTrack(mime)),
            )
            assertEquals(
                "Expected $mime standby to confirm immediately during Automix/Crossfade",
                CrossfadeEngine.StandbyReadiness.READY,
                CrossfadeEngine.evaluateHotSwapStandbyReadiness(
                    readyAndPlaying = true,
                    posDeltaMs = 25L,
                    baseline = prepareBaseline,
                    current = afterPrepareAndStart,
                    enforcePipelineCounters = true,
                ),
            )
        }
    }

    @Test
    fun hotSwapGateDistinguishesBufferingSupportedFlacFromRealFailure() {
        // Supported FLAC that merely dipped into STATE_BUFFERING returns AUDITION_TIMEOUT (no churn/retry race)
        assertEquals(
            CrossfadeEngine.HotSwapOutcome.AUDITION_TIMEOUT,
            CrossfadeEngine.resolveHotSwapGateFailureOutcome(
                readiness = CrossfadeEngine.StandbyReadiness.CLOCK_NOT_ADVANCING,
                playbackState = Player.STATE_BUFFERING,
                hasSelectedSupportedAudioTrack = true,
                hadError = false,
                trackChanged = false,
            ),
        )
        // Missing supported audio track returns FAILED_STREAM
        assertEquals(
            CrossfadeEngine.HotSwapOutcome.FAILED_STREAM,
            CrossfadeEngine.resolveHotSwapGateFailureOutcome(
                readiness = CrossfadeEngine.StandbyReadiness.NO_SUPPORTED_AUDIO_TRACK,
                playbackState = Player.STATE_READY,
                hasSelectedSupportedAudioTrack = false,
                hadError = false,
                trackChanged = false,
            ),
        )
        // Player error returns FAILED_STREAM even when buffering
        assertEquals(
            CrossfadeEngine.HotSwapOutcome.FAILED_STREAM,
            CrossfadeEngine.resolveHotSwapGateFailureOutcome(
                readiness = CrossfadeEngine.StandbyReadiness.CLOCK_NOT_ADVANCING,
                playbackState = Player.STATE_BUFFERING,
                hasSelectedSupportedAudioTrack = true,
                hadError = true,
                trackChanged = false,
            ),
        )
        // User skipped track returns ABORTED_NO_ERROR
        assertEquals(
            CrossfadeEngine.HotSwapOutcome.ABORTED_NO_ERROR,
            CrossfadeEngine.resolveHotSwapGateFailureOutcome(
                readiness = CrossfadeEngine.StandbyReadiness.CLOCK_NOT_ADVANCING,
                playbackState = Player.STATE_BUFFERING,
                hasSelectedSupportedAudioTrack = true,
                hadError = false,
                trackChanged = true,
            ),
        )
    }

    @Test
    fun progressAwareHotSwapSettleAndReadinessExtendOnlyWhileBufferingAdvances() {
        // Alignment lead scales smoothly with prepare time and stays bounded
        assertTrue(CrossfadeEngine.computeHotSwapAlignmentLeadMs(0L) == CrossfadeEngine.HOT_SWAP_PAUSE_LEAD_MS)
        assertTrue(CrossfadeEngine.computeHotSwapAlignmentLeadMs(15_000L) in 2_000L..2_500L)

        // Settle wait: actively advancing FLAC past base 3.5s continues up to 14s max ceiling
        assertTrue(
            CrossfadeEngine.shouldContinueHotSwapSettleWait(
                elapsedMs = 6_000L,
                sinceLastProgressMs = 400L,
                hasBufferedProgress = true,
            ),
        )
        // Settle wait: stops at max ceiling (14s)
        assertFalse(
            CrossfadeEngine.shouldContinueHotSwapSettleWait(
                elapsedMs = CrossfadeEngine.HOT_SWAP_ALIGN_MAX_SETTLE_MS,
                sinceLastProgressMs = 100L,
                hasBufferedProgress = true,
            ),
        )
        // Settle wait: stalled buffering (no progress) aborts cleanly
        assertFalse(
            CrossfadeEngine.shouldContinueHotSwapSettleWait(
                elapsedMs = 4_500L,
                sinceLastProgressMs = 4_500L,
                hasBufferedProgress = false,
            ),
        )
        assertFalse(
            CrossfadeEngine.shouldContinueHotSwapSettleWait(
                elapsedMs = 10_000L,
                sinceLastProgressMs = CrossfadeEngine.HOT_SWAP_PROGRESS_STALL_TOLERANCE_MS + 1L,
                hasBufferedProgress = true,
            ),
        )

        // Readiness gate wait: verified buffering FLAC with advancing buffer continues past 5s
        assertTrue(
            CrossfadeEngine.shouldContinueHotSwapReadinessWait(
                elapsedMs = 7_500L,
                isBufferingWithVerifiedAudio = true,
                hasBufferedProgress = true,
                sinceLastProgressMs = 300L,
            ),
        )
        // Readiness gate wait: unverified audio (missing track/sink proof) does NOT extend past base gate
        assertFalse(
            CrossfadeEngine.shouldContinueHotSwapReadinessWait(
                elapsedMs = 2_500L,
                isBufferingWithVerifiedAudio = false,
                hasBufferedProgress = true,
                sinceLastProgressMs = 100L,
            ),
        )
        // Readiness gate wait: stalled buffering aborts promptly
        assertFalse(
            CrossfadeEngine.shouldContinueHotSwapReadinessWait(
                elapsedMs = 3_000L,
                isBufferingWithVerifiedAudio = true,
                hasBufferedProgress = false,
                sinceLastProgressMs = 3_000L,
            ),
        )
        assertFalse(
            CrossfadeEngine.shouldContinueHotSwapReadinessWait(
                elapsedMs = CrossfadeEngine.HOT_SWAP_AUDIO_OUTPUT_MAX_BUFFER_WAIT_MS,
                isBufferingWithVerifiedAudio = true,
                hasBufferedProgress = true,
                sinceLastProgressMs = 100L,
            ),
        )
    }

    @Test
    fun rejectedCandidateUrlAndKeyAreSkippedWhileAnotherValidCandidateSucceeds() = runBlocking {
        SourceResolver.clearCooldownsForTest()
        DeviceCodecs.forcedDecoderSupport = { _, _, _, _ -> true }
        val fakeAlacUrl = "https://pencari.example/blinding-lights-fake-flac.m4a?sig=1"
        val resigFakeAlacUrl = "https://pencari.example/blinding-lights-fake-flac.m4a?sig=2"
        val realFlacUrl = "https://mono.example/blinding-lights-real.flac"

        var fakeStreamCalls = 0
        val source = object : MusicSource {
            override val configId: String = "pencari"
            override val kind: SourceKind = SourceKind.ADDON
            override val displayName: String = "PencariMusic"
            override suspend fun health(): SourceHealth = SourceHealth.Ok()
            override suspend fun search(
                query: String,
                limit: Int,
                waitForAll: Boolean,
                request: StreamRequest?,
            ): List<SourceCandidate> = listOf(
                SourceCandidate(trackId = "fake-1", title = "Blinding Lights", artist = "The Weeknd", durationSec = 200, isLossless = true),
                SourceCandidate(trackId = "real-2", title = "Blinding Lights", artist = "The Weeknd", durationSec = 200, isLossless = true),
            )
            override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? = when (trackId) {
                "fake-1" -> {
                    fakeStreamCalls++
                    SourceStream(
                        url = if (fakeStreamCalls == 1) fakeAlacUrl else resigFakeAlacUrl,
                        format = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 48_000, isLossless = true),
                        durationSec = 200,
                        sourceConfigId = configId,
                    )
                }
                "real-2" -> SourceStream(
                    url = realFlacUrl,
                    format = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 48_000, isLossless = true),
                    durationSec = 200,
                    sourceConfigId = configId,
                )
                else -> null
            }
        }

        // First resolution sees fake-1 and records its identity
        SourceResolver.recordResolvedCandidate(fakeAlacUrl, "pencari", "fake-1")
        // Standby discovers it was actually undecodable audio/alac and rejects that candidate
        SourceResolver.rejectCandidateStream(
            mediaId = "J7p4bzqLvCw",
            streamUrl = fakeAlacUrl,
            reason = "no_supported_audio_track_on_ready",
        )

        // Both the original URL and a re-signed URL for fake-1 are rejected, while real-2 is allowed
        assertTrue(SourceResolver.isCandidateRejected(mediaId = "J7p4bzqLvCw", sourceConfigId = "pencari", candidateTrackId = "fake-1"))
        assertTrue(SourceResolver.isCandidateRejected(mediaId = "J7p4bzqLvCw", streamUrl = fakeAlacUrl))
        assertFalse(SourceResolver.isCandidateRejected(mediaId = "J7p4bzqLvCw", sourceConfigId = "pencari", candidateTrackId = "real-2", streamUrl = realFlacUrl))

        val picked = SourceResolver.matchAndStream(
            source = source,
            target = TrackMatcher.Target(title = "Blinding Lights", artist = "The Weeknd", durationSec = 200),
            request = StreamRequest.Lossless(),
            maxCandidates = 2,
        )
        assertNotNull(picked)
        assertEquals(realFlacUrl, picked?.url)
        assertEquals("fake-1 must be skipped before calling stream()", 0, fakeStreamCalls)
    }

    private fun fakeSource(id: String) = object : MusicSource {
        override val configId: String = id
        override val kind: SourceKind = SourceKind.ADDON
        override val displayName: String = id
        override suspend fun search(
            query: String,
            limit: Int,
            waitForAll: Boolean,
            request: StreamRequest?,
        ): List<SourceCandidate> = emptyList()
        override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? = null
        override suspend fun health(): SourceHealth = SourceHealth.Ok()
    }

    private class NoOpAudioSink : AudioSink {
        override fun setListener(listener: AudioSink.Listener) {}
        override fun supportsFormat(format: Format): Boolean = true
        override fun getFormatSupport(format: Format): Int = AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        override fun getCurrentPositionUs(sourceEnded: Boolean): Long = 0L
        override fun getAudioTrackBufferSizeUs(): Long = C.TIME_UNSET
        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {}
        override fun play() {}
        override fun handleDiscontinuity() {}
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            buffer.position(buffer.limit())
            return true
        }
        override fun playToEndOfStream() {}
        override fun isEnded(): Boolean = false
        override fun hasPendingData(): Boolean = false
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {}
        override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT
        override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {}
        override fun getSkipSilenceEnabled(): Boolean = false
        override fun setAudioAttributes(audioAttributes: AudioAttributes) {}
        override fun getAudioAttributes(): AudioAttributes = AudioAttributes.DEFAULT
        override fun setAudioSessionId(audioSessionId: Int) {}
        override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) {}
        override fun enableTunnelingV21() {}
        override fun disableTunneling() {}
        override fun setVolume(volume: Float) {}
        override fun pause() {}
        override fun flush() {}
        override fun reset() {}
    }
}
