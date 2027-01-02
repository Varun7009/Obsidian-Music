package com.varun.obsidian.core.playback

import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.download.DownloadQuality
import com.varun.obsidian.core.sources.StreamFormat
import com.varun.obsidian.core.sources.StreamRequest
import com.varun.obsidian.core.sources.YouTubeInnertubeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamRecoverySelectionTest {
    @Test
    fun playbackUsesTheSelectedRegionAndRejectsAlreadyExpiredFreshUrls() {
        val payload = YouTubeInnertubeResolver.buildPlayerPayload("abcdefghijk", null, "IL")
        assertEquals("IL", org.json.JSONObject(payload).getJSONObject("context").getJSONObject("client").getString("gl"))
        val expired = AudioStreamRepository.ResolvedYouTubeStream(
            url = "https://example.com/music?expire=1700000000",
            format = StreamFormat(codec = "opus", kbps = 160, isLossless = false)
        )
        assertNull(AudioStreamRepository.SelectionHelper.selectCandidate(
            listOf(expired), emptySet(), nowMs = 1_700_000_001_000L
        ))
    }


    @Test
    fun selectCandidate_rotatesPastFailedUrlsAndPreservesFallbackOrder() {
        val opusUrl = "https://rr1.googlevideo.com/videoplayback?itag=251"
        val m4aUrl = "https://rr2.googlevideo.com/videoplayback?itag=140"
        val muxedUrl = "https://rr3.googlevideo.com/videoplayback?itag=18"
        val candidates = listOf(
            AudioStreamRepository.ResolvedYouTubeStream(
                url = opusUrl,
                format = StreamFormat(codec = "opus", kbps = 160, isLossless = false)
            ),
            AudioStreamRepository.ResolvedYouTubeStream(
                url = m4aUrl,
                format = StreamFormat(codec = "m4a", kbps = 128, isLossless = false)
            ),
            AudioStreamRepository.ResolvedYouTubeStream(
                url = muxedUrl,
                format = StreamFormat(codec = "m4a", kbps = 96, isLossless = false)
            )
        )

        val first = AudioStreamRepository.SelectionHelper.selectCandidate(candidates, emptySet())
        assertEquals(opusUrl, first?.url)

        val afterOpusFailed = AudioStreamRepository.SelectionHelper.selectCandidate(candidates, setOf(opusUrl))
        assertEquals(m4aUrl, afterOpusFailed?.url)

        val afterAudioFailed = AudioStreamRepository.SelectionHelper.selectCandidate(candidates, setOf(opusUrl, m4aUrl))
        assertEquals(muxedUrl, afterAudioFailed?.url)

        val exhausted = AudioStreamRepository.SelectionHelper.selectCandidate(candidates, setOf(opusUrl, m4aUrl, muxedUrl))
        assertNull(exhausted)
    }

    @Test
    fun streamContainer_tracksAndClearsLastServedUrl() {
        val mediaId = "test_freia_track_123"
        val cdnUrl = "https://rr4.googlevideo.com/videoplayback?itag=251&clen=4096"
        StreamContainer.clear(mediaId)
        assertNull(StreamContainer.lastServedUrl(mediaId))

        StreamContainer.served(mediaId, cdnUrl)
        assertEquals(cdnUrl, StreamContainer.lastServedUrl(mediaId))

        StreamContainer.clear(mediaId)
        assertNull(StreamContainer.lastServedUrl(mediaId))
    }

    @Test
    fun directYouTubeSourceUri_stripsTemporaryFlagsWithoutLosingTrackParams() {
        val cleaned = PlaybackFallback.directYouTubeSourceUri(
            "youtube://abc123?n=FREIA&a=Artist&q=hifi&fallback=1&manifest_reopen=dash"
        )
        assertEquals("youtube://abc123?n=FREIA&a=Artist&direct=1", cleaned)
        assertEquals(
            "youtube://abc123?n=FREIA&a=Artist",
            PlaybackFallback.withoutDirectFlags("youtube://abc123?n=FREIA&a=Artist&direct=1&fallback=1&manifest_reopen=dash&manifest_ticket=42")
        )
        assertEquals(
            "youtube://abc123",
            PlaybackFallback.withoutDirectFlags("youtube://abc123?direct=1")
        )
    }

    @Test
    fun innertubeResolver_rejectsStubContentLength() {
        assertTrue(YouTubeInnertubeResolver.isStubContentLength(durationSec = 250, contentLength = 127770L))
        assertFalse(YouTubeInnertubeResolver.isStubContentLength(durationSec = 250, contentLength = 4042912L))
        assertFalse(YouTubeInnertubeResolver.isStubContentLength(durationSec = 15, contentLength = 20000L))
        assertFalse(YouTubeInnertubeResolver.isStubContentLength(durationSec = null, contentLength = 127770L))
    }

    @Test
    fun innertubeResolver_parsesAudioAndHlsBackupWithHeadersAndRejectsNonOk() {
        val okJson = """
            {
              "playabilityStatus": {"status": "OK"},
              "videoDetails": {"title": "Subhanallah", "author": "Pritam", "lengthSeconds": "250"},
              "streamingData": {
                "adaptiveFormats": [
                  {
                    "itag": 140,
                    "url": "https://cdn.example/m4a",
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "bitrate": 131137,
                    "contentLength": "4042912",
                    "audioSampleRate": "44100",
                    "audioChannels": 2
                  },
                  {
                    "itag": 251,
                    "url": "https://cdn.example/opus",
                    "mimeType": "audio/webm; codecs=\"opus\"",
                    "bitrate": 179923,
                    "contentLength": "4483870",
                    "audioSampleRate": "48000",
                    "audioChannels": 2
                  },
                  {
                    "itag": 999,
                    "url": "https://cdn.example/stub",
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "bitrate": 128000,
                    "contentLength": "127770"
                  }
                ],
                "hlsManifestUrl": "https://manifest.example/playlist.m3u8"
              }
            }
        """.trimIndent()

        val result = YouTubeInnertubeResolver.parsePlayerResponse(okJson)
        assertNotNull(result)
        assertEquals("Subhanallah", result!!.title)
        assertEquals("Pritam", result.artist)
        assertEquals(250, result.durationSec)
        assertEquals(3, result.candidates.size)
        assertEquals("https://cdn.example/opus", result.candidates[0].url)
        assertEquals("opus", result.candidates[0].format.codec)
        assertEquals(YouTubeInnertubeResolver.VISIONOS_USER_AGENT, result.candidates[0].headers["User-Agent"])
        assertEquals("https://cdn.example/m4a", result.candidates[1].url)
        assertEquals("https://manifest.example/playlist.m3u8", result.candidates[2].url)
        assertTrue(result.candidates[2].isHls)

        val downloadResult = YouTubeInnertubeResolver.parsePlayerResponse(okJson, preferMusicContainer = true)
        assertNotNull(downloadResult)
        assertEquals("https://cdn.example/m4a", downloadResult!!.candidates[0].url)
        assertEquals("m4a", downloadResult.candidates[0].format.codec)
        assertEquals("https://cdn.example/opus", downloadResult.candidates[1].url)

        val blockedJson = """{"playabilityStatus": {"status": "LOGIN_REQUIRED"}}"""
        assertNull(YouTubeInnertubeResolver.parsePlayerResponse(blockedJson))
    }

    @Test
    fun syncResolveTimeoutMs_givesDownloadsFullAddonBudgetWhileKeepingPlaybackFast() {
        assertEquals(
            AudioStreamRepository.SYNC_RESOLVE_TIMEOUT_MS,
            AudioStreamRepository.syncResolveTimeoutMs(downloadQuality = null, forceLossless = false)
        )
        assertEquals(
            AudioStreamRepository.DOWNLOAD_RESOLVE_TIMEOUT_MS,
            AudioStreamRepository.syncResolveTimeoutMs(downloadQuality = DownloadQuality.LOSSLESS, forceLossless = false)
        )
        assertEquals(
            AudioStreamRepository.DOWNLOAD_RESOLVE_TIMEOUT_MS,
            AudioStreamRepository.syncResolveTimeoutMs(downloadQuality = DownloadQuality.HIGH, forceLossless = false)
        )
        assertEquals(
            AudioStreamRepository.DOWNLOAD_RESOLVE_TIMEOUT_MS,
            AudioStreamRepository.syncResolveTimeoutMs(downloadQuality = null, forceLossless = true)
        )
    }

    @Test
    fun shouldTriggerPlaybackUpgrade_neverFiresForDownloads() {
        assertTrue(
            AudioStreamRepository.shouldTriggerPlaybackUpgrade(
                downloadQuality = null,
                wantsLossless = true,
                isDirectYouTube = false,
                canSubstitute = true
            )
        )
        assertFalse(
            AudioStreamRepository.shouldTriggerPlaybackUpgrade(
                downloadQuality = DownloadQuality.LOSSLESS,
                wantsLossless = true,
                isDirectYouTube = false,
                canSubstitute = true
            )
        )
        assertFalse(
            AudioStreamRepository.shouldTriggerPlaybackUpgrade(
                downloadQuality = DownloadQuality.HIGH,
                wantsLossless = true,
                isDirectYouTube = false,
                canSubstitute = true
            )
        )
        // Medium / Low / High with Dolby Atmos OFF must NOT trigger upgrades
        assertFalse(
            AudioStreamRepository.shouldTriggerPlaybackUpgrade(
                downloadQuality = null,
                wantsLossless = false,
                wantsAtmos = false,
                isDirectYouTube = false,
                canSubstitute = true
            )
        )
        // Dolby Atmos ON triggers upgrades even on Medium / Low / High tiers
        assertTrue(
            AudioStreamRepository.shouldTriggerPlaybackUpgrade(
                downloadQuality = null,
                wantsLossless = false,
                wantsAtmos = true,
                isDirectYouTube = false,
                canSubstitute = true
            )
        )
    }

    @Test
    fun syncSubstituteRequest_honorsHighAndLosslessDownloadTiers() {
        assertNull(AudioStreamRepository.syncSubstituteRequest(null, forceLossless = false, dolbyAtmos = true))
        assertNull(AudioStreamRepository.syncSubstituteRequest(DownloadQuality.STANDARD, forceLossless = false, dolbyAtmos = true))
        assertEquals(
            StreamRequest.Best(wantsDolbyAtmos = true),
            AudioStreamRepository.syncSubstituteRequest(DownloadQuality.HIGH, forceLossless = false, dolbyAtmos = true)
        )
        assertEquals(
            StreamRequest.Lossless(wantsDolbyAtmos = false),
            AudioStreamRepository.syncSubstituteRequest(DownloadQuality.LOSSLESS, forceLossless = false, dolbyAtmos = false)
        )
    }

    @Test
    fun urlExpiryParsingAndNetworkHandoff_evictStaleCandidates() {
        val freshExpSec = 2_000_000_000L
        val urlQuery = "https://rr1.googlevideo.com/videoplayback?itag=251&expire=$freshExpSec&ip=1.2.3.4"
        val urlPath = "https://manifest.googlevideo.com/api/manifest/dash/expire/$freshExpSec/source/yt"
        assertEquals(freshExpSec * 1000L, AudioStreamRepository.SelectionHelper.extractUrlExpiryMs(urlQuery))
        assertEquals(freshExpSec * 1000L, AudioStreamRepository.SelectionHelper.extractUrlExpiryMs(urlPath))

        val cachedAtMs = (freshExpSec - 3600L) * 1000L
        // Still outside 120s expiry buffer
        assertFalse(
            AudioStreamRepository.SelectionHelper.isStreamUrlStale(
                url = urlQuery,
                cachedAtMs = cachedAtMs,
                nowMs = (freshExpSec - 121L) * 1000L,
            )
        )
        // Within 120s expiry buffer -> stale even though 4-hour TTL has not elapsed
        assertTrue(
            AudioStreamRepository.SelectionHelper.isStreamUrlStale(
                url = urlQuery,
                cachedAtMs = cachedAtMs,
                nowMs = (freshExpSec - 119L) * 1000L,
            )
        )

        // Network handoff detection
        assertTrue(AudioStreamRepository.SelectionHelper.hasNetworkChanged(1001L, 2002L))
        assertFalse(AudioStreamRepository.SelectionHelper.hasNetworkChanged(1001L, 1001L))
        assertFalse(AudioStreamRepository.SelectionHelper.hasNetworkChanged(null, 2002L))
    }

    @Test
    fun sourceResolver_503CooldownBlocksDeadAddonHostAndExemptsYouTubeCdn() {
        val resolver = com.varun.obsidian.core.sources.SourceResolver
        resolver.clearCooldownsForTest()

        val herokuUrl1 = "https://worker-a.addon.example/a/TrackOne.flac"
        val herokuUrl2 = "https://worker-a.addon.example/b/OtherTrack.flac"
        val ytUrl = "https://rr3---sn-gwpa-cagz.googlevideo.com/videoplayback?itag=251"
        val now = 1_000_000L

        resolver.reportHostHttpFailure(herokuUrl1, httpStatus = 503, nowMs = now)
        assertTrue(resolver.isStreamUrlOrHostCooledDown(herokuUrl1, nowMs = now + 5_000L))
        assertTrue("Other tracks on the same 503 host must also cool down briefly", resolver.isStreamUrlOrHostCooledDown(herokuUrl2, nowMs = now + 5_000L))
        // Expires after cooldown
        assertFalse(resolver.isStreamUrlOrHostCooledDown(herokuUrl2, nowMs = now + resolver.HOST_TRANSIENT_COOLDOWN_MS + 1L))

        // Transient IO failures without an HTTP status must never ban an alternative URL for 5 minutes
        val transientUrl = "https://worker-b.addon.example/a/TrackTwo.flac"
        resolver.reportHostHttpFailure(transientUrl, httpStatus = null, nowMs = now)
        assertFalse(resolver.isStreamUrlOrHostCooledDown(transientUrl, nowMs = now + 1_000L))

        // First-party YouTube CDN hosts are never globally host-banned
        resolver.reportHostHttpFailure(ytUrl, httpStatus = 503, nowMs = now)
        assertFalse(resolver.isStreamUrlOrHostCooledDown(ytUrl, nowMs = now + 1_000L))
        resolver.clearCooldownsForTest()
    }

    @Test
    fun clientHeadersForStreamUrl_alignsUserAgentWithSignedYoutubeClient() {
        val iosHeaders = YouTubeInnertubeResolver.clientHeadersForStreamUrl(
            "https://rr3---sn-gwpa-pqge.googlevideo.com/videoplayback?itag=140&c=IOS&clen=4042912"
        )
        assertTrue(iosHeaders["User-Agent"].orEmpty().contains("com.google.ios.youtube"))

        val androidHeaders = YouTubeInnertubeResolver.clientHeadersForStreamUrl(
            "https://rr3---sn-gwpa-pqge.googlevideo.com/videoplayback?itag=251&c=ANDROID&clen=4042912"
        )
        assertTrue(androidHeaders["User-Agent"].orEmpty().contains("com.google.android.youtube"))

        val visionHeaders = YouTubeInnertubeResolver.clientHeadersForStreamUrl(
            "https://rr3---sn-gwpa-pqge.googlevideo.com/videoplayback?itag=251&c=VISIONOS&clen=4042912"
        )
        assertEquals(YouTubeInnertubeResolver.VISIONOS_USER_AGENT, visionHeaders["User-Agent"])

        val vrHeaders = YouTubeInnertubeResolver.clientHeadersForStreamUrl(
            "https://rr3---sn-gwpa-pqge.googlevideo.com/videoplayback?itag=251&c=ANDROID_VR&clen=4042912"
        )
        assertEquals(YouTubeInnertubeResolver.ANDROID_VR_USER_AGENT, vrHeaders["User-Agent"])

        val vrPayload = org.json.JSONObject(YouTubeInnertubeResolver.buildAndroidVrPayload("abcdefghijk", "IN"))
        assertEquals("ANDROID_VR", vrPayload.getJSONObject("context").getJSONObject("client").getString("clientName"))

        assertTrue(
            YouTubeInnertubeResolver.clientHeadersForStreamUrl(
                "https://cdn.example.com/audio.flac"
            ).isEmpty()
        )
    }

    @Test
    fun selectCandidate_rotatesPastDemotedClientTagAfterHttpRejection() {
        val androidOpus = AudioStreamRepository.ResolvedYouTubeStream(
            url = "https://rr1.googlevideo.com/videoplayback?itag=251&c=ANDROID",
            format = StreamFormat(codec = "opus", kbps = 160, isLossless = false)
        )
        val androidM4a = AudioStreamRepository.ResolvedYouTubeStream(
            url = "https://rr2.googlevideo.com/videoplayback?itag=140&c=ANDROID",
            format = StreamFormat(codec = "m4a", kbps = 128, isLossless = false)
        )
        val iosM4a = AudioStreamRepository.ResolvedYouTubeStream(
            url = "https://rr3.googlevideo.com/videoplayback?itag=140&c=IOS",
            format = StreamFormat(codec = "m4a", kbps = 128, isLossless = false)
        )

        val picked = AudioStreamRepository.SelectionHelper.selectCandidate(
            candidates = listOf(androidOpus, androidM4a, iosM4a),
            failedUrls = setOf(androidOpus.url),
            demotedFormatKeys = setOf("opus"),
            demotedClientTags = setOf("ANDROID"),
        )
        assertEquals(iosM4a.url, picked?.url)
    }

    @Test
    fun visionOsPayloadUsesUpdatedClientAndParsesHttp400Precondition() {
        val payload = org.json.JSONObject(YouTubeInnertubeResolver.buildPlayerPayload("abcdefghijk", "vd-123", "IN"))
        val client = payload.getJSONObject("context").getJSONObject("client")
        assertEquals("VISIONOS", client.getString("clientName"))
        assertEquals("1.02", client.getString("clientVersion"))
        assertEquals("RealityDevice17,1", client.getString("deviceModel"))
        assertEquals("26.5.23O471", client.getString("osVersion"))
        assertEquals("vd-123", client.getString("visitorData"))
        assertEquals("US", com.varun.obsidian.core.music.MusicService.normalizeMusicRegionCode("SY"))

        val (status, summary) = YouTubeInnertubeResolver.extractHttpErrorSummary(
            """{"error":{"code":400,"message":"Precondition check failed.","status":"FAILED_PRECONDITION"}}"""
        )
        assertEquals("FAILED_PRECONDITION", status)
        assertEquals("FAILED_PRECONDITION: Precondition check failed.", summary)
    }

    @Test
    fun selectCandidate_handlesNullClientTagWithConcurrentHashMapSet_andEvictsWhenAllClientsDemoted() {
        val concurrentDemotedClients: MutableSet<String> =
            java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
        concurrentDemotedClients.add("EGVO2ADSNQ%3D%3D")

        val failedOpus = AudioStreamRepository.ResolvedYouTubeStream(
            url = "https://rr3---sn-gwpa-5hqe6.googlevideo.com/videoplayback?itag=251&c=EgVo2aDSNQ%3D%3D",
            format = StreamFormat(codec = "opus", kbps = 146, isLossless = false)
        )
        val sameClientM4a = AudioStreamRepository.ResolvedYouTubeStream(
            url = "https://rr3---sn-gwpa-5hqe6.googlevideo.com/videoplayback?itag=140&c=EgVo2aDSNQ%3D%3D",
            format = StreamFormat(codec = "m4a", kbps = 128, isLossless = false)
        )
        val hlsManifestNoClientParam = AudioStreamRepository.ResolvedYouTubeStream(
            url = "https://manifest.googlevideo.com/api/manifest/hls_variant/source/youtube/file/index.m3u8",
            format = StreamFormat(codec = "m4a", kbps = 128, isLossless = false),
            isHls = true,
        )

        // Previously threw NullPointerException inside ConcurrentHashMap.containsKey(null)
        val pickedHls = AudioStreamRepository.SelectionHelper.selectCandidate(
            candidates = listOf(failedOpus, sameClientM4a, hlsManifestNoClientParam),
            failedUrls = setOf(failedOpus.url),
            demotedFormatKeys = setOf("opus"),
            demotedClientTags = concurrentDemotedClients,
            requireNonDemotedClient = true,
        )
        assertEquals(hlsManifestNoClientParam.url, pickedHls?.url)

        // When no HLS or non-demoted client remains in cache, requireNonDemotedClient returns null so remote fallback runs
        assertNull(
            AudioStreamRepository.SelectionHelper.selectCandidate(
                candidates = listOf(failedOpus, sameClientM4a),
                failedUrls = setOf(failedOpus.url),
                demotedFormatKeys = setOf("opus"),
                demotedClientTags = concurrentDemotedClients,
                requireNonDemotedClient = true,
            )
        )
    }

    @Test
    fun pathStyleHlsClientTagResolvesHeaders_andNativeManifestIsNotAlternative() {
        val hlsUrl = "https://manifest.googlevideo.com/api/manifest/hls_variant/expire/1797595453/c/VISIONOS/source/youtube/file/index.m3u8"
        assertEquals("VISIONOS", YouTubeInnertubeResolver.clientTagOfStreamUrl(hlsUrl))
        assertEquals(
            YouTubeInnertubeResolver.VISIONOS_USER_AGENT,
            YouTubeInnertubeResolver.clientHeadersForStreamUrl(hlsUrl)["User-Agent"]
        )

        val mediaId = "lG3RpIqP3CU"
        StreamContainer.clear(mediaId)
        StreamContainer.declare(hlsUrl, "hls")
        StreamContainer.served(mediaId, hlsUrl)
        assertFalse(StreamContainer.isAlternative(mediaId, "youtube://$mediaId"))
        StreamContainer.clear(mediaId)
    }
}
