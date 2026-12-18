package com.varun.obsidian.core.sources.addon

import com.varun.obsidian.core.sources.SourceConfig
import com.varun.obsidian.core.sources.SourceHealth
import com.varun.obsidian.core.sources.SourceKind
import com.varun.obsidian.core.sources.SourceRegistry
import com.varun.obsidian.core.sources.StreamRequest
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonClientAndModelsTest {

    @Test
    fun addonClient_cooldownTriggersImmediatelyOn403AndRespectsRateLimitAndTransientThreshold() {
        val client = AddonClient("https://tidal-addon.example")
        val t0 = 1_000_000L
        assertFalse(client.isCoolingDown(t0))

        client.recordFailure(AddonClient.HttpStatusException(403, "HTTP 403 searching addon"), nowMs = t0)
        assertTrue(client.isCoolingDown(t0 + 10_000L))
        assertTrue(client.isCoolingDown(t0 + 299_000L))
        assertFalse(client.isCoolingDown(t0 + 300_001L))

        // Consecutive 401/403 failures escalate backoff (5m -> 15m -> 30m) until a request succeeds
        client.recordFailure(AddonClient.HttpStatusException(401, "HTTP 401 searching addon"), nowMs = t0 + 301_000L)
        assertEquals(401, client.authRejectionCode(t0 + 400_000L))
        assertTrue(client.isCoolingDown(t0 + 301_000L + 899_000L))
        assertFalse(client.isCoolingDown(t0 + 301_000L + 900_001L))

        client.recordFailure(AddonClient.HttpStatusException(401, "HTTP 401 searching addon"), nowMs = t0 + 1_300_000L)
        assertTrue(client.isCoolingDown(t0 + 1_300_000L + 1_799_000L))
        assertFalse(client.isCoolingDown(t0 + 1_300_000L + 1_800_001L))

        assertEquals(
            "https://mirror.example/v1?token=secret123&u=demo",
            AddonClient.normalizeStoredUrl("  https://mirror.example/v1/manifest.json/?token=secret123&u=demo  ")
        )
        assertEquals(
            "https://mirror.example/v1",
            AddonClient.normalizeBase("https://mirror.example/v1/manifest.json/?token=secret123&u=demo")
        )

        client.recordSuccess()
        assertFalse(client.isCoolingDown(t0 + 10_000L))

        client.recordFailure(AddonClient.HttpStatusException(429, "Rate limited"), retryAfterSeconds = 45L, nowMs = t0)
        assertTrue(client.isCoolingDown(t0 + 44_000L))
        assertFalse(client.isCoolingDown(t0 + 45_001L))

        val t1 = t0 + 50_000L
        client.recordFailure(IllegalStateException("timeout 1"), nowMs = t1)
        assertFalse(client.isCoolingDown(t1 + 1L))
        client.recordFailure(IllegalStateException("timeout 2"), nowMs = t1)
        assertFalse(client.isCoolingDown(t1 + 1L))
        client.recordFailure(IllegalStateException("timeout 3"), nowMs = t1)
        assertTrue(client.isCoolingDown(t1 + 1L))

        val client503 = AddonClient("https://addon-a.example")
        client503.recordFailure(AddonClient.HttpStatusException(503, "HTTP 503 searching addon"), nowMs = t1)
        assertTrue("HTTP 503 on search must trigger immediate cooldown", client503.isCoolingDown(t1 + 59_000L))
        assertFalse(client503.isCoolingDown(t1 + 60_001L))

        val perTrackClient = AddonClient("https://addon-a.example")
        perTrackClient.recordFailure(
            AddonClient.HttpStatusException(503, "HTTP 503 fetching stream for WqPr0y"),
            isPerTrackStreamFailure = true,
            nowMs = t1
        )
        assertFalse("Per-track /stream 503 must not freeze addon search globally", perTrackClient.isCoolingDown(t1 + 1_000L))

        // Per-track 404s do not trip host cooldown, whereas repeated non-JSON/HTML error pages DO.
        val perTrack404Client = AddonClient("https://prodpwh.example")
        repeat(4) { idx ->
            perTrack404Client.recordFailure(
                AddonClient.HttpStatusException(404, "HTTP 404 fetching stream for missing_$idx"),
                isPerTrackStreamFailure = true,
                nowMs = t1 + idx * 1_000L
            )
        }
        assertFalse("Per-track /stream 404s must not freeze addon globally", perTrack404Client.isCoolingDown(t1 + 5_000L))

        val htmlPerTrackClient = AddonClient("https://prodpwh.example")
        val htmlErr = IllegalStateException("Addon returned non-JSON payload (<!DOCTYPE html> <html lang=\"en\"> <head> )")
        htmlPerTrackClient.recordFailure(htmlErr, isPerTrackStreamFailure = true, nowMs = t1)
        assertFalse(htmlPerTrackClient.isCoolingDown(t1 + 1L))
        htmlPerTrackClient.recordFailure(htmlErr, isPerTrackStreamFailure = true, nowMs = t1 + 100L)
        assertFalse(htmlPerTrackClient.isCoolingDown(t1 + 101L))
        htmlPerTrackClient.recordFailure(htmlErr, isPerTrackStreamFailure = true, nowMs = t1 + 200L)
        assertTrue(
            "3 consecutive HTML error pages on /stream must trigger host cooldown",
            htmlPerTrackClient.isCoolingDown(t1 + 1_000L)
        )
        assertFalse(htmlPerTrackClient.isCoolingDown(t1 + 46_000L))
    }

    @Test
    fun parseJsonObjectSafe_rejectsHtmlChallengePagesAndAcceptsAlternativeStreamUrlKeys() {
        assertThrows(IllegalStateException::class.java) {
            AddonClient.parseJsonObjectSafe("<html><head><title>403 Forbidden</title></head></html>")
        }

        val altKeyStream = AddonStream.fromJson(
            JSONObject("""{"streamUrl":"https://cdn.example/track.flac","codec":"flac","bitDepth":16,"headers":{"Authorization":"Bearer tok123","Referer":"https://cdn.example/","EmptyKey":""}}""")
        )
        assertEquals("https://cdn.example/track.flac", altKeyStream.url)
        assertEquals("flac", altKeyStream.statedCodec)
        assertEquals(
            mapOf("Authorization" to "Bearer tok123", "Referer" to "https://cdn.example/"),
            altKeyStream.headers
        )
    }

    @Test
    fun addonFlacMetadataInfersHiResInsteadOfMislabeled16BitOver1411Kbps() {
        val hiResInferred = AddonSource.normalizeFlacMetadata(
            codec = "flac",
            statedBits = null,
            statedSampleRateHz = null,
            statedKbps = 2836,
            inferredLossless = true
        )
        assertEquals(24, hiResInferred.bitDepth)
        assertEquals(96_000, hiResInferred.sampleRateHz)
        assertEquals(2836, hiResInferred.kbps)

        // Explicit 16-bit 44.1kHz cannot exceed 1411 kbps PCM ceiling
        val cappedExplicit16 = AddonSource.normalizeFlacMetadata(
            codec = "flac",
            statedBits = 16,
            statedSampleRateHz = 44_100,
            statedKbps = 2836,
            inferredLossless = true
        )
        assertEquals(16, cappedExplicit16.bitDepth)
        assertEquals(44_100, cappedExplicit16.sampleRateHz)
        assertEquals(1411, cappedExplicit16.kbps)
    }

    @Test
    fun multiFormatLosslessCodecsRecognizedAcrossAddonModelsNerdStatsAndResolver() {
        val formats = listOf(
            "alac" to "ALAC",
            "audio/x-wav" to "WAV",
            "aiff" to "AIFF",
            "wavpack" to "WavPack",
            "audio/x-ape" to "APE",
            "dsf" to "DSD",
            "lpcm" to "PCM",
            "mqa" to "MQA"
        )
        for ((codec, expectedLabel) in formats) {
            assertTrue("Expected lossless for $codec", com.varun.obsidian.core.sources.NerdStats.isLosslessMime(codec))
            assertEquals(expectedLabel, com.varun.obsidian.core.sources.NerdStats.codecLabel(codec))
            val tier = com.varun.obsidian.core.sources.SourceResolver.qualityTierOf(
                com.varun.obsidian.core.sources.StreamFormat(codec = codec, isLossless = null)
            )
            assertEquals(com.varun.obsidian.core.sources.SourceResolver.AudioQualityTier.LOSSLESS, tier)
        }

        val alacStream = AddonStream.fromJson(
            JSONObject("""{"url":"https://cdn.example/song.m4a","format":"ALAC 24-bit 96kHz","quality":"HI_RES_LOSSLESS","bitDepth":24,"sampleRate":96000}""")
        )
        assertTrue(alacStream.isLossless)
        assertEquals("alac", AddonSource.inferredLosslessCodec(alacStream, alacStream.url))

        val wavUrlStream = AddonStream.fromJson(
            JSONObject("""{"url":"https://cdn.example/master.wav?token=1","quality":"Lossless"}""")
        )
        assertTrue(wavUrlStream.isLossless)
        assertEquals("wav", AddonSource.inferredLosslessCodec(wavUrlStream, wavUrlStream.url))
        assertTrue(com.varun.obsidian.core.sources.NerdStats.isLosslessFileUri(wavUrlStream.url))
    }

    @Test
    fun atmosAndSpatialStreamsDetectAc4TrueHdAndEac3JocCleanly() {
        val ac4Stream = AddonStream.fromJson(
            JSONObject("""{"url":"https://cdn.example/track.mp4","audioMode":"ac4","quality":"Dolby Atmos AC-4","bitrate":768}""")
        )
        assertTrue(ac4Stream.isDolbyAtmos)
        assertFalse(ac4Stream.isLossless)
        assertEquals("ac4", AddonSource.inferredAtmosCodec(ac4Stream, ac4Stream.url))

        val jocTrack = AddonTrack.fromJson(
            JSONObject("""{"id":"t1","title":"Spatial","artist":"Artist","format":"dd+","audioQuality":"JOC 768kbps"}""")
        )
        assertTrue(jocTrack.isDolbyAtmos)
        assertFalse(jocTrack.isLossless)

        val trueHdStream = AddonStream.fromJson(
            JSONObject("""{"url":"https://cdn.example/master.m4a","quality":"TrueHD Atmos","mimeType":"audio/true-hd"}""")
        )
        assertTrue(trueHdStream.isDolbyAtmos)
        assertEquals("truehd", AddonSource.inferredAtmosCodec(trueHdStream, trueHdStream.url))
    }

    @Test
    fun universalAddonSchemasSupportMultipleEnvelopesNestedArtistsDurationMsAndStreamArrays() {
        // 1. Nested data.items envelope with object artist/album and durationMs
        val itemsJson = """
            {"data":{"items":[{"songId":"s1","trackName":"Starlight","artist":{"name":"Muse"},"album":{"name":"BH&R"},"durationMs":240000,"cover":"https://img.example/1.jpg"}]}}
        """.trimIndent()
        val itemsTracks = AddonClient.extractTrackArray(itemsJson)
        assertEquals(1, itemsTracks.size)
        assertEquals("s1", itemsTracks[0].id)
        assertEquals("Starlight", itemsTracks[0].title)
        assertEquals("Muse", itemsTracks[0].artist)
        assertEquals("BH&R", itemsTracks[0].album)
        assertEquals(240, itemsTracks[0].durationSec)
        assertEquals("https://img.example/1.jpg", itemsTracks[0].artworkURL)

        // 2. Root array and artists[] array
        val rootArrayJson = """[{"id":99,"name":"Nights","artists":[{"name":"Frank Ocean"}],"length":307,"suffix":"flac"}]"""
        val arrayTracks = AddonClient.extractTrackArray(rootArrayJson)
        assertEquals(1, arrayTracks.size)
        assertEquals("99", arrayTracks[0].id)
        assertEquals("Frank Ocean", arrayTracks[0].artist)
        assertTrue(arrayTracks[0].isLossless)

        // 3. OpenSubsonic searchResult3 & Jellyfin Items envelopes
        val subsonicSearch = """{"subsonic-response":{"status":"ok","searchResult3":{"song":[{"id":"sub-1","title":"Time","artist":"Pink Floyd","album":"DSOTM","duration":413,"suffix":"flac"}]}}}"""
        assertEquals("sub-1", AddonClient.extractTrackArray(subsonicSearch).first().id)

        val jellyfinSearch = """{"Items":[{"Id":"jf-1","Name":"Dreams","Artists":["Fleetwood Mac"],"Album":"Rumours","RunTimeTicks":2540000000,"Container":"alac"}]}"""
        val jfTracks = AddonClient.extractTrackArray(jellyfinSearch)
        assertEquals("jf-1", jfTracks.first().id)
        assertEquals(254, jfTracks.first().durationSec)
        assertTrue(jfTracks.first().isLossless)

        // 4. Multi-candidate streams[] response selects lossless or Atmos over lossy AAC
        val multiStreamResp = JSONObject(
            """
            {
              "data": {
                "streams": [
                  {"url":"https://cdn.example/low.m4a","codec":"aac","bitrate":128000},
                  {"url":"https://cdn.example/hires.flac","codec":"flac","bitDepth":24,"sampleRateHz":96000},
                  {"url":"https://cdn.example/atmos.mp4","audioMode":"atmos","codec":"eac3-joc","bitrate":768}
                ]
              }
            }
            """.trimIndent()
        )
        val losslessPick = AddonStream.fromStreamResponse(multiStreamResp, tier = "lossless", wantsDolbyAtmos = false)
        assertEquals("https://cdn.example/hires.flac", losslessPick.url)
        val atmosPick = AddonStream.fromStreamResponse(multiStreamResp, tier = "lossless", wantsDolbyAtmos = true)
        assertEquals("https://cdn.example/atmos.mp4", atmosPick.url)
        val lowPick = AddonStream.fromStreamResponse(multiStreamResp, tier = "low", wantsDolbyAtmos = false)
        assertEquals("https://cdn.example/low.m4a", lowPick.url)
    }

    @Test
    fun base64InlineDashHlsManifestsAndExtensionlessManifestUrlsAreDetectedCleanly() {
        val mpdXml = """<?xml version="1.0"?><MPD type="static"><Period/></MPD>"""
        val mpdB64 = java.util.Base64.getEncoder().encodeToString(mpdXml.toByteArray(Charsets.UTF_8))
        val inlineDash = AddonStream.fromJson(
            JSONObject("""{"manifestMimeType":"application/dash+xml","manifest":"$mpdB64","codec":"flac","bitDepth":16}""")
        )
        assertEquals("dash", inlineDash.transport)
        val dashUri = inlineDash.resolvedStreamUrl!!
        assertTrue(dashUri.startsWith("data:application/dash+xml;base64,"))
        assertEquals(androidx.media3.common.MimeTypes.APPLICATION_MPD, com.varun.obsidian.core.playback.StreamContainer.manifestMimeOf(dashUri))

        val rawHls = "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:10,\nhttps://cdn.example/seg.aac\n"
        val inlineHls = AddonStream.fromJson(JSONObject().apply {
            put("manifestMimeType", "application/vnd.apple.mpegurl")
            put("manifest", rawHls)
        })
        assertEquals("hls", inlineHls.transport)
        val hlsUri = inlineHls.resolvedStreamUrl!!
        assertTrue(hlsUri.startsWith("data:application/vnd.apple.mpegurl;base64,"))
        assertEquals(androidx.media3.common.MimeTypes.APPLICATION_M3U8, com.varun.obsidian.core.playback.StreamContainer.manifestMimeOf(hlsUri))

        // Extensionless manifest URL detection
        assertEquals(
            androidx.media3.common.MimeTypes.APPLICATION_M3U8,
            com.varun.obsidian.core.playback.StreamContainer.manifestMimeOf("https://cdn.example/stream?format=hls&id=42")
        )
        assertEquals(
            androidx.media3.common.MimeTypes.APPLICATION_MPD,
            com.varun.obsidian.core.playback.StreamContainer.manifestMimeOf("https://cdn.example/dash/master?token=xyz")
        )
        assertEquals(
            null,
            com.varun.obsidian.core.playback.StreamContainer.manifestMimeOf("https://googlevideo.com/videoplayback?mime=audio%2Fmp4&id=abc")
        )
    }

    @Test
    fun streamRetryDelayAndTransientUnavailableTtlHonorPreparing503Tracks() {
        assertEquals(5_000L, AddonClient.streamRetryDelayMs(statusCode = 503, retryAfterSeconds = 5L, isPreparingBody = true))
        assertEquals(3_000L, AddonClient.streamRetryDelayMs(statusCode = 503, retryAfterSeconds = null, isPreparingBody = true))
        assertEquals(5_000L, AddonClient.streamRetryDelayMs(statusCode = 503, retryAfterSeconds = 12L, isPreparingBody = false))
        assertEquals(350L, AddonClient.streamRetryDelayMs(statusCode = 502, retryAfterSeconds = null, isPreparingBody = false))

        assertEquals(
            AddonSource.TRANSIENT_UNAVAILABLE_TTL_MS,
            AddonSource.unavailableTtlMs(
                AddonClient.HttpStatusException(503, "HTTP 503 fetching stream for loLq3p"),
                detailMessage = null,
            )
        )
        assertEquals(
            AddonSource.TRANSIENT_UNAVAILABLE_TTL_MS,
            AddonSource.unavailableTtlMs(
                IllegalStateException("timeout"),
                detailMessage = null,
            )
        )
        assertEquals(
            AddonSource.TRANSIENT_UNAVAILABLE_TTL_MS,
            AddonSource.unavailableTtlMs(
                IllegalStateException("Addon returned non-JSON payload (<!DOCTYPE html> <html lang=\"en\"> <head> )"),
                detailMessage = null,
            )
        )
        assertEquals(
            10 * 60_000L,
            AddonSource.unavailableTtlMs(
                AddonClient.HttpStatusException(404, "HTTP 404 fetching stream"),
                detailMessage = null,
            )
        )
    }

    @Test
    fun resolveRedirectUrl_preservesBaseTokenPrefixWhenWorkerRedirectStripsIt() {
        val baseUrl = "https://stream.addon.example/demo-token-prefix/music"
        val reqUrl = "https://stream1.addon.example/demo-token-prefix/music/stream/5XctK7?quality=lossless&atmos=always".toHttpUrl()
        val strippedLocation = "https://worker-a.addon.example/music/stream/5XctK7?quality=lossless&atmos=always"

        val resolved = AddonClient.resolveRedirectUrl(baseUrl, reqUrl, strippedLocation)
        assertEquals(
            "https://worker-a.addon.example/demo-token-prefix/music/stream/5XctK7?quality=lossless&atmos=always",
            resolved.toString()
        )

        // When redirect keeps token prefix or points to a different CDN download path, do not alter it
        val validLocation = "https://worker-b.addon.example/demo-token-prefix/music/stream/5XctK7?quality=lossless"
        assertEquals(validLocation, AddonClient.resolveRedirectUrl(baseUrl, reqUrl, validLocation).toString())

        val cdnLocation = "https://cdn.example/api/download/file.flac"
        assertEquals(cdnLocation, AddonClient.resolveRedirectUrl(baseUrl, reqUrl, cdnLocation).toString())
    }

    @Test
    fun describeError_classifiesNotFoundAuthNetworkAndJsonErrorsClearly() {
        val e404 = AddonClient.describeError(AddonClient.HttpStatusException(404, "HTTP 404 searching addon"))
        assertTrue(e404.isRejected)
        assertTrue(e404.reason.contains("404"))

        val e401 = AddonClient.describeError(AddonClient.HttpStatusException(401, "HTTP 401 fetching manifest"))
        assertTrue(e401.isRejected)
        assertTrue(e401.reason.contains("401"))

        val e503 = AddonClient.describeError(AddonClient.HttpStatusException(503, "HTTP 503"))
        assertFalse(e503.isRejected)
        assertTrue(e503.reason.contains("503"))

        val dns = AddonClient.describeError(UnknownHostException("dead.addon.local"))
        assertFalse(dns.isRejected)
        assertTrue(dns.reason.contains("DNS", ignoreCase = true))

        val timeout = AddonClient.describeError(SocketTimeoutException("timeout"))
        assertFalse(timeout.isRejected)
        assertTrue(timeout.reason.contains("timed out", ignoreCase = true))
    }

    @Test
    fun addonHealth_rejectsManifestOkWithBrokenSearchAndPropagatesLiveErrors() = runBlocking {
        val searchStatus = AtomicInteger(404)
        val searchBody = AtomicReference("""{"error":"Endpoint not found"}""")
        val manifestStatus = AtomicInteger(200)
        val manifestBody = """{"id":"testaddon","name":"TestAddon","version":"1.0","resources":["search","stream"]}"""

        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val acceptThread = thread(isDaemon = true) {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                sock.use { s ->
                    val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                    val reqLine = reader.readLine().orEmpty()
                    while (true) {
                        val h = reader.readLine() ?: break
                        if (h.isEmpty()) break
                    }
                    val target = reqLine.split(" ").getOrNull(1).orEmpty().substringBefore('?')
                    val (code, body) = when {
                        target.endsWith("/manifest.json") -> {
                            val mCode = manifestStatus.get()
                            mCode to if (mCode == 200) manifestBody else """{"error":"Missing"}"""
                        }
                        target.contains("/search") -> searchStatus.get() to searchBody.get()
                        target.contains("/stream") -> 404 to """{"error":"Track not found"}"""
                        else -> 404 to """{"error":"Not found"}"""
                    }
                    val bytes = body.toByteArray()
                    val header = "HTTP/1.1 $code Status\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    val out = s.getOutputStream()
                    out.write(header.toByteArray())
                    out.write(bytes)
                    out.flush()
                }
            }
        }
        try {
            val baseUrl = "http://127.0.0.1:${server.localPort}"
            val cfg = SourceConfig(id = "addon_health_test", kind = SourceKind.ADDON, baseUrl = baseUrl, enabled = true)
            val source = AddonSource(cfg)

            // 1. Manifest 200 + Search 404 -> MUST reject with 404 error, never report Connected
            val brokenSearchHealth = source.health()
            assertTrue("Expected Rejected when /search is 404, got $brokenSearchHealth", brokenSearchHealth is SourceHealth.Rejected)
            assertTrue((brokenSearchHealth as SourceHealth.Rejected).reason.contains("404"))
            assertTrue(source.currentRuntimeHealth() is SourceHealth.Rejected)

            // 2. Manifest 200 + Search 200 {"error":"Track index not found"} -> MUST still reject!
            searchStatus.set(200)
            searchBody.set("""{"error":"Track index not found"}""")
            val jsonErrHealth = source.health()
            assertTrue("Expected Rejected on JSON error payload, got $jsonErrHealth", jsonErrHealth is SourceHealth.Rejected)
            assertTrue((jsonErrHealth as SourceHealth.Rejected).reason.contains("Track index not found"))

            // 3. Both healthy -> Ok and clears prior runtime error
            searchBody.set("""{"tracks":[{"id":"t1","title":"Song","artist":"Artist","duration":180}]}""")
            val okHealth = source.health()
            assertTrue("Expected Ok when manifest & search work, got $okHealth", okHealth is SourceHealth.Ok)
            assertEquals(null, source.currentRuntimeHealth())

            // 4. Single missing track (/stream -> 404) does NOT poison whole-addon runtime health
            source.stream("missing_track_id", StreamRequest.Lossless())
            assertEquals(null, source.currentRuntimeHealth())

            // 5. Runtime /search 404 immediately updates live runtime health with specific 404 reason
            searchStatus.set(404)
            searchBody.set("""{"error":"Not found"}""")
            source.search("hello world", limit = 5, waitForAll = true, request = StreamRequest.Lossless())
            val runtime404 = source.currentRuntimeHealth()
            assertTrue("Runtime search 404 must surface in currentRuntimeHealth", runtime404 is SourceHealth.Rejected)
            assertTrue((runtime404 as SourceHealth.Rejected).reason.contains("404"))

            // 6. All endpoints 404 while adding -> SourceFormats.identify must fail with HTTP 404 (not Connected)
            manifestStatus.set(404)
            val identified = SourceFormats.identify(baseUrl)
            assertTrue("Broken 404 URL must fail identification", identified.isFailure)
            val diagnosed = SourceRegistry.diagnoseConnectionError(identified.exceptionOrNull()!!)
            assertTrue(diagnosed is SourceHealth.Rejected)
            assertTrue((diagnosed as SourceHealth.Rejected).reason.contains("404"))
        } finally {
            runCatching { server.close() }
            runCatching { acceptThread.join(500) }
        }
    }

    @Test
    fun verifyDeep_enforcesHttpsRejects404ManifestAndPrankStreamsAndAcceptsRealFlac() = runBlocking {
        // 1. Public HTTP is rejected while HTTPS and loopback/LAN HTTP are allowed
        assertTrue(AddonClient.isAllowedUrlScheme("https://addon.example.com/music".toHttpUrl()))
        assertFalse(AddonClient.isAllowedUrlScheme("http://addon.example.com/music".toHttpUrl()))
        assertTrue(AddonClient.isAllowedUrlScheme("http://127.0.0.1:8080/music".toHttpUrl()))
        assertTrue(AddonClient.isAllowedUrlScheme("http://192.168.1.25/music".toHttpUrl()))

        val plainHttpDetected = SourceFormats.identify("http://public-addon.example/manifest.json").getOrNull()
        assertTrue(plainHttpDetected is DetectedFormat.Unsupported)
        assertTrue((plainHttpDetected as DetectedFormat.Unsupported).reason.contains("HTTPS"))

        val mode = AtomicReference("404_MANIFEST")
        val server = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        val acceptThread = thread(isDaemon = true) {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                sock.use { s ->
                    val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                    val reqLine = reader.readLine().orEmpty()
                    while (true) {
                        val h = reader.readLine() ?: break
                        if (h.isEmpty()) break
                    }
                    val target = reqLine.split(" ").getOrNull(1).orEmpty().substringBefore('?')
                    val curMode = mode.get()
                    val baseHttp = "http://127.0.0.1:${server.localPort}"
                    var contentType = "application/json"
                    val (code, bytes) = when {
                        target.endsWith("/manifest.json") -> {
                            if (curMode == "404_MANIFEST") {
                                404 to """{"error":"Not Found"}""".toByteArray()
                            } else {
                                200 to """{"id":"real","name":"RealLossless","version":"1.0","resources":["search","stream"]}""".toByteArray()
                            }
                        }
                        target.contains("/search") -> {
                            200 to """{"tracks":[{"id":"t1","title":"Song One","artist":"Artist","duration":200,"format":"flac","audioQuality":"LOSSLESS"},{"id":"t2","title":"Song Two","artist":"Artist","duration":210,"format":"flac","audioQuality":"LOSSLESS"}]}""".toByteArray()
                        }
                        target.contains("/stream/") -> {
                            val trackId = target.substringAfterLast("/")
                            val audioPath = when (curMode) {
                                "PRANK_MP4" -> "/cdn/prank.mp4"
                                "PRANK_DUPLICATE" -> "/cdn/same.flac"
                                else -> "/cdn/$trackId.flac"
                            }
                            200 to """{"url":"$baseHttp$audioPath","codec":"flac","format":"flac","audioQuality":"LOSSLESS","bitDepth":24,"sampleRate":96000,"mimeType":"audio/x-flac"}""".toByteArray()
                        }
                        target == "/cdn/prank.mp4" -> {
                            contentType = "video/mp4"
                            val mp4Head = byteArrayOf(0, 0, 0, 0x18, 0x66, 0x74, 0x79, 0x70, 0x6D, 0x70, 0x34, 0x32)
                            200 to mp4Head
                        }
                        target.startsWith("/cdn/") -> {
                            if (curMode == "STREAM_404") {
                                404 to """{"error":"File not found"}""".toByteArray()
                            } else {
                                contentType = "audio/x-flac"
                                val flacHead = byteArrayOf(0x66, 0x4C, 0x61, 0x43, 0, 0, 0, 0x22, 0x10, 0, 0x10, 0)
                                206 to flacHead
                            }
                        }
                        else -> 404 to """{"error":"Not found"}""".toByteArray()
                    }
                    val header = "HTTP/1.1 $code Status\r\nContent-Type: $contentType\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    val out = s.getOutputStream()
                    out.write(header.toByteArray())
                    out.write(bytes)
                    out.flush()
                }
            }
        }
        try {
            val baseUrl = "http://127.0.0.1:${server.localPort}"
            val source = AddonSource(SourceConfig(id = "deep_verify_test", kind = SourceKind.ADDON, baseUrl = baseUrl, enabled = true))

            // 2. Explicit /manifest.json returning 404 MUST fail identify even when /search returns 200
            val json404 = SourceFormats.identify("$baseUrl/manifest.json")
            assertTrue("Explicit .json returning 404 must fail", json404.isFailure)
            assertEquals(404, (json404.exceptionOrNull() as? AddonClient.HttpStatusException)?.code)

            // 3. Prank video/mp4 claiming FLAC must be Rejected
            mode.set("PRANK_MP4")
            val mp4Res = source.verifyDeep()
            assertTrue("Expected Rejected for prank video/mp4, got $mp4Res", mp4Res is SourceHealth.Rejected)

            // 4. Prank addon returning identical FLAC URL for different track IDs must be Rejected
            mode.set("PRANK_DUPLICATE")
            val dupRes = source.verifyDeep()
            assertTrue("Expected Rejected for identical URLs across tracks, got $dupRes", dupRes is SourceHealth.Rejected)
            assertTrue((dupRes as SourceHealth.Rejected).reason.contains("identical", ignoreCase = true))

            // 5. Broken /cdn/... 404 stream URL must be Rejected
            mode.set("STREAM_404")
            val stream404Res = source.verifyDeep()
            assertTrue("Expected Rejected when audio URL returns 404, got $stream404Res", stream404Res is SourceHealth.Rejected)

            // 6. Genuine unique FLAC streams with fLaC header must pass verifyDeep cleanly
            mode.set("REAL_FLAC")
            val okRes = source.verifyDeep()
            assertTrue("Expected Ok for verified FLAC streams, got $okRes", okRes is SourceHealth.Ok)
            assertTrue((okRes as SourceHealth.Ok).detail.orEmpty().contains("Lossless (FLAC) verified"))
        } finally {
            runCatching { server.close() }
            runCatching { acceptThread.join(500) }
        }
    }

    @Test
    fun matchTierPrefersHiResOverGenericLosslessRegardlessOfManifestOrder() {
        assertEquals(
            "HI_RES_LOSSLESS",
            AddonClient.matchTier(AddonClient.TIER_LOSSLESS, listOf("LOSSLESS", "HI_RES_LOSSLESS", "HIGH", "LOW"))
        )
        assertEquals(
            "max",
            AddonClient.matchTier(AddonClient.TIER_LOSSLESS, listOf("flac", "max", "320"))
        )
        assertEquals(
            "24-bit",
            AddonClient.matchTier(AddonClient.TIER_LOSSLESS, listOf("16-bit lossless", "24-bit"))
        )
        assertEquals(
            "lossless",
            AddonClient.matchTier(AddonClient.TIER_LOSSLESS, listOf("lossless", "high", "low"))
        )

        val hiResTrack = AddonTrack.fromJson(
            JSONObject("""{"id":"t1","title":"Song","artist":"Artist","audioQuality":"HI_RES_LOSSLESS","format":"flac"}""")
        )
        assertTrue(hiResTrack.isHiRes)
        assertTrue(hiResTrack.isLossless)

        val cdTrack = AddonTrack.fromJson(
            JSONObject("""{"id":"t2","title":"Song","artist":"Artist","audioQuality":"LOSSLESS","format":"flac"}""")
        )
        assertFalse(cdTrack.isHiRes)
        assertTrue(cdTrack.isLossless)
    }

    @Test
    fun manifestCapabilitiesAndAtmosQualityOptionAreParsedAccurately() {
        val fullManifest = AddonManifest.fromJson(
            JSONObject(
                """
                {
                  "id": "hi-fi-atmos",
                  "name": "HiFi Atmos Addon",
                  "version": "2.0.0",
                  "resources": ["search", "stream"],
                  "allowDownloads": false,
                  "settings": [
                    {"key": "quality", "default": "HI_RES_LOSSLESS", "options": ["LOW", "HIGH", "LOSSLESS", "HI_RES_LOSSLESS"]},
                    {"key": "atmos", "default": "auto", "options": ["auto", "always", "never"]}
                  ]
                }
                """.trimIndent()
            )
        )
        assertTrue(fullManifest.supportsLossless)
        assertTrue(fullManifest.supportsHiRes)
        assertTrue(fullManifest.supportsDolbyAtmos)
        assertFalse(fullManifest.downloadsAllowed)

        val qualityOnlyAtmosManifest = AddonManifest.fromJson(
            JSONObject(
                """
                {
                  "id": "cap-obj",
                  "name": "Cap Addon",
                  "capabilities": {"search": true, "stream": true, "lossless": true, "atmos": false, "downloads": true},
                  "settings": [
                    {"key": "quality", "options": ["lossless", "dolby_atmos"]},
                    {"key": "atmos", "default": "never", "options": ["never"]}
                  ]
                }
                """.trimIndent()
            )
        )
        assertTrue(qualityOnlyAtmosManifest.supportsLossless)
        assertTrue(qualityOnlyAtmosManifest.supportsDolbyAtmos)
        assertTrue(qualityOnlyAtmosManifest.downloadsAllowed)
        assertEquals(
            "dolby_atmos",
            AddonClient.matchTier(AddonClient.TIER_LOSSLESS, listOf("lossless", "dolby_atmos"), wantsDolbyAtmos = true)
        )
        assertEquals(
            "lossless",
            AddonClient.matchTier(AddonClient.TIER_LOSSLESS, listOf("lossless", "dolby_atmos"), wantsDolbyAtmos = false)
        )
    }
}
