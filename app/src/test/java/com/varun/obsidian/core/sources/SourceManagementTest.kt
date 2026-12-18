package com.varun.obsidian.core.sources

import com.varun.obsidian.core.sources.addon.AddonManifest
import com.varun.obsidian.core.sources.addon.DetectedFormat
import com.varun.obsidian.core.sources.addon.SourceFormats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceManagementTest {

    @Test
    fun testCanonicalUrlNormalization() {
        val u1 = SourceRegistry.canonicalUrl("https://addon.example.com")
        val u2 = SourceRegistry.canonicalUrl("https://addon.example.com/")
        val u3 = SourceRegistry.canonicalUrl("https://ADDON.EXAMPLE.COM/manifest.json")
        val u4 = SourceRegistry.canonicalUrl("https://addon.example.com:443/manifest.json")

        assertEquals("https://addon.example.com", u1)
        assertEquals(u1, u2)
        assertEquals(u1, u3)
        assertEquals(u1, u4)
    }

    @Test
    fun testDetectValidManifest() {
        val validManifestJson = """
            {
                "id": "org.test.music",
                "name": "Test Hi-Res Music",
                "version": "1.2.0",
                "resources": ["search", "stream"],
                "allowDownloads": true,
                "checkValidLossless": false
            }
        """.trimIndent()

        val detected = SourceFormats.detect(validManifestJson, "https://addon.example.com")
        assertTrue(detected is DetectedFormat.Addon)
        val addon = detected as DetectedFormat.Addon
        assertEquals("Test Hi-Res Music", addon.manifest.name)
        assertEquals("1.2.0", addon.manifest.version)
        assertTrue(addon.manifest.isPlayable)
    }

    @Test
    fun testDetectManifestWithoutSearchCapabilityIsRejected() {
        val manifestNoSearch = """
            {
                "id": "org.test.nosearch",
                "name": "Only Stream Addon",
                "version": "1.0.0",
                "resources": ["stream"]
            }
        """.trimIndent()

        val detected = SourceFormats.detect(manifestNoSearch, "https://addon.example.com")
        assertTrue(detected is DetectedFormat.Unsupported)
        val unsupported = detected as DetectedFormat.Unsupported
        assertTrue(unsupported.reason.contains("search", ignoreCase = true))
    }

    @Test
    fun testDetectInvalidJson() {
        val badJson = "<html><body>Not Found</body></html>"
        val detected = SourceFormats.detect(badJson, "https://addon.example.com")
        assertTrue(detected is DetectedFormat.Unsupported)
    }

    @Test
    fun testDetectJsonListRejected() {
        val listJson = "[{\"id\": 1}, {\"id\": 2}]"
        val detected = SourceFormats.detect(listJson, "https://addon.example.com")
        assertTrue(detected is DetectedFormat.Unsupported)
        assertTrue((detected as DetectedFormat.Unsupported).reason.contains("list", ignoreCase = true))
    }

    @Test
    fun testDuplicateDetection() {
        val config = SourceConfig(
            id = "test-addon-1",
            kind = SourceKind.ADDON,
            label = "My Addon",
            baseUrl = "https://music.custom-addon.com"
        )
        // With an empty registry:
        assertNull(SourceRegistry.duplicateOf("https://other.com"))
    }

    @Test
    fun testSourceConfigDisplayNames() {
        val addonWithLabel = SourceConfig(
            kind = SourceKind.ADDON,
            baseUrl = "https://custom.addon.org",
            label = "Flac Vault"
        )
        assertEquals("Flac Vault", addonWithLabel.displayName)

        val addonWithoutLabel = SourceConfig(
            kind = SourceKind.ADDON,
            baseUrl = "https://audio-provider.net/manifest.json",
            label = ""
        )
        assertEquals("Audio-provider.net", addonWithoutLabel.displayName)

        val ytConfig = SourceConfig(
            kind = SourceKind.YOUTUBE,
            label = "YouTube Music"
        )
        assertEquals("YouTube Music", ytConfig.displayName)
    }

    @Test
    fun testDownloadEligibilityFilteringOnConfigs() {
        val streamOnlyAddon = SourceConfig(
            id = "stream_only",
            kind = SourceKind.ADDON,
            baseUrl = "https://streamonly.example",
            enabled = true,
            allowDownloads = false
        )
        val downloadableAddon = SourceConfig(
            id = "dl_ok",
            kind = SourceKind.ADDON,
            baseUrl = "https://dl.example",
            enabled = true,
            allowDownloads = true
        )
        assertFalse(SourceRegistry.isDownloadEligible(streamOnlyAddon))
        assertTrue(SourceRegistry.isDownloadEligible(downloadableAddon))
        assertFalse(SourceRegistry.isDownloadEligible(downloadableAddon.copy(enabled = false)))
    }

    @Test
    fun testDetectOpenSubsonicAndJellyfinAndCustomEndpointsManifests() {
        val subsonicJson = """{"subsonic-response":{"status":"ok","type":"navidrome","serverVersion":"0.52.5"}}"""
        val subsonic = SourceFormats.detect(subsonicJson, "https://navidrome.home/rest")
        assertTrue(subsonic is DetectedFormat.Addon)
        assertEquals(com.varun.obsidian.core.sources.addon.AddonProtocol.OPENSUBSONIC, (subsonic as DetectedFormat.Addon).manifest.protocol)
        assertEquals("navidrome", subsonic.manifest.name)

        val jellyfinJson = """{"ServerName":"Home Media","Id":"jf-123","Version":"10.9.10","ProductName":"Jellyfin Server"}"""
        val jellyfin = SourceFormats.detect(jellyfinJson, "https://jf.home")
        assertTrue(jellyfin is DetectedFormat.Addon)
        assertEquals(com.varun.obsidian.core.sources.addon.AddonProtocol.JELLYFIN, (jellyfin as DetectedFormat.Addon).manifest.protocol)
        assertEquals("Home Media", jellyfin.manifest.name)

        val customJson = """{"id":"custom-hi","name":"Custom HiFi","endpoints":{"search":true,"stream":true},"allowDownloads":0,"checkValidLossless":1}"""
        val custom = SourceFormats.detect(customJson, "https://custom.home")
        assertTrue(custom is DetectedFormat.Addon)
        assertTrue((custom as DetectedFormat.Addon).manifest.isPlayable)
        assertFalse((custom).manifest.downloadsAllowed)
        assertTrue((custom).manifest.requiresLosslessOutput)
    }

    @Test
    fun testParallelSourceResolutionPreservesPriorityAndRunsConcurrently() = kotlinx.coroutines.runBlocking {
        fun stubSource(id: String, name: String) = object : MusicSource {
            override val configId = id
            override val kind = SourceKind.ADDON
            override val displayName = name
            override suspend fun health() = SourceHealth.Ok()
            override suspend fun search(query: String, limit: Int, waitForAll: Boolean, request: StreamRequest?) = emptyList<SourceCandidate>()
            override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? = null
        }

        val slowMissA = stubSource("a", "Source A")
        val slowMissB = stubSource("b", "Source B")
        val slowMissC = stubSource("c", "Source C")

        // All 3 miss after 220ms each; parallel wall clock must stay far below sequential 660ms.
        val t0 = System.nanoTime()
        val miss = SourceResolver.resolveCandidateSourcesParallel(
            candidateSources = listOf(slowMissA, slowMissB, slowMissC),
            perSourceBudgetMs = 2_000L
        ) {
            kotlinx.coroutines.delay(220)
            null
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertNull(miss)
        assertTrue("Expected parallel miss under 500ms, got ${elapsedMs}ms", elapsedMs < 500L)

        // Priority source A (180ms) must win over faster lower-priority source B (40ms).
        val winner = SourceResolver.resolveCandidateSourcesParallel(
            candidateSources = listOf(slowMissA, slowMissB),
            perSourceBudgetMs = 2_000L
        ) { src ->
            if (src.configId == "a") {
                kotlinx.coroutines.delay(180)
                SourceStream(url = "https://a.example/track.flac", format = StreamFormat(codec = "flac", isLossless = true), sourceConfigId = "a")
            } else {
                kotlinx.coroutines.delay(40)
                SourceStream(url = "https://b.example/track.m4a", format = StreamFormat(codec = "m4a", isLossless = false), sourceConfigId = "b")
            }
        }
        assertNotNull(winner)
        assertEquals("a", winner!!.first.configId)
        assertEquals("https://a.example/track.flac", winner.second.url)
    }

    @Test
    fun testMatchAndStreamUpgradesTo24BitHiResAcrossTopCandidatesWhenLosslessRequested() = kotlinx.coroutines.runBlocking {
        val target = TrackMatcher.Target(title = "Starboy", artist = "The Weeknd", durationSec = 230)
        val streamCalls = mutableListOf<String>()
        val source = object : MusicSource {
            override val configId = "addon_1"
            override val kind = SourceKind.ADDON
            override val displayName = "Test Addon"
            override suspend fun health() = SourceHealth.Ok()
            override suspend fun search(
                query: String,
                limit: Int,
                waitForAll: Boolean,
                request: StreamRequest?,
            ): List<SourceCandidate> = listOf(
                SourceCandidate(trackId = "cd16", title = "Starboy", artist = "The Weeknd", durationSec = 230, isLossless = true, sourceQuality = "LOSSLESS"),
                SourceCandidate(trackId = "hi24", title = "Starboy", artist = "The Weeknd", durationSec = 230, isLossless = true, sourceQuality = "LOSSLESS"),
            )

            override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
                streamCalls.add(trackId)
                return when (trackId) {
                    "cd16" -> SourceStream(
                        url = "https://cdn.example/16.flac",
                        format = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44100, isLossless = true),
                        durationSec = 230,
                        sourceConfigId = configId,
                    )
                    "hi24" -> SourceStream(
                        url = "https://cdn.example/24.flac",
                        format = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96000, isLossless = true),
                        durationSec = 230,
                        sourceConfigId = configId,
                    )
                    else -> null
                }
            }
        }

        val chosen = SourceResolver.matchAndStream(
            source = source,
            target = target,
            request = StreamRequest.Lossless(),
            maxCandidates = 3,
        )
        assertNotNull(chosen)
        assertEquals("https://cdn.example/24.flac", chosen!!.url)
        assertEquals(listOf("cd16", "hi24"), streamCalls)
    }

    @Test
    fun testMatchAndStreamProbesTopCandidatesInParallelAndShortCircuitsOnDolbyAtmos() = kotlinx.coroutines.runBlocking {
        val target = TrackMatcher.Target(title = "Blinding Lights", artist = "The Weeknd", durationSec = 200)
        val source = object : MusicSource {
            override val configId = "addon_atmos"
            override val kind = SourceKind.ADDON
            override val displayName = "Test Atmos Addon"
            override suspend fun health() = SourceHealth.Ok()
            override suspend fun search(
                query: String,
                limit: Int,
                waitForAll: Boolean,
                request: StreamRequest?,
            ): List<SourceCandidate> = listOf(
                SourceCandidate(trackId = "slow_lossless", title = "Blinding Lights", artist = "The Weeknd", durationSec = 200, isLossless = true, sourceQuality = "LOSSLESS"),
                SourceCandidate(trackId = "fast_atmos", title = "Blinding Lights", artist = "The Weeknd", durationSec = 200, isDolbyAtmos = true, sourceQuality = "DOLBY_ATMOS"),
            )

            override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? = when (trackId) {
                "slow_lossless" -> {
                    kotlinx.coroutines.delay(3_000L)
                    SourceStream(
                        url = "https://cdn.example/16.flac",
                        format = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44100, isLossless = true),
                        durationSec = 200,
                        sourceConfigId = configId,
                    )
                }
                "fast_atmos" -> {
                    kotlinx.coroutines.delay(25L)
                    SourceStream(
                        url = "https://cdn.example/atmos.mp4",
                        format = StreamFormat(codec = "eac3-joc", kbps = 768, isLossless = false, isDolbyAtmos = true),
                        durationSec = 200,
                        sourceConfigId = configId,
                    )
                }
                else -> null
            }
        }

        val startMs = System.currentTimeMillis()
        val chosen = SourceResolver.matchAndStream(
            source = source,
            target = target,
            request = StreamRequest.Lossless(wantsDolbyAtmos = true),
            maxCandidates = 3,
        )
        val elapsedMs = System.currentTimeMillis() - startMs

        assertNotNull(chosen)
        assertEquals("https://cdn.example/atmos.mp4", chosen!!.url)
        assertTrue("Expected parallel short-circuit well under 3s slow candidate; took ${elapsedMs}ms", elapsedMs < 1_500L)
    }

    @Test
    fun testCapabilitiesForBuiltInAndAddonConfigs() {
        val youtubeCaps = SourceRegistry.capabilitiesFor(SourceConfig(kind = SourceKind.YOUTUBE, label = "YouTube Music"))
        assertTrue(youtubeCaps.verified)
        assertFalse(youtubeCaps.lossless)
        assertFalse(youtubeCaps.hiRes)
        assertFalse(youtubeCaps.dolbyAtmos)
        assertTrue(youtubeCaps.downloads)

        val jioSaavnCaps = SourceRegistry.capabilitiesFor(SourceConfig(kind = SourceKind.JIOSAAVN, label = "JioSaavn"))
        assertTrue(jioSaavnCaps.verified)
        assertFalse(jioSaavnCaps.lossless)
        assertFalse(jioSaavnCaps.dolbyAtmos)
        assertTrue(jioSaavnCaps.downloads)

        val addonCfg = SourceConfig(
            id = "hifi_addon",
            kind = SourceKind.ADDON,
            baseUrl = "https://hifi.example",
            enabled = true,
            allowDownloads = false,
            checkValidLossless = true,
            supportsLossless = true,
            supportsHiRes = true,
            supportsDolbyAtmos = true,
        )
        val unprobed = SourceRegistry.capabilitiesFor(addonCfg, health = null)
        assertFalse(unprobed.verified)
        assertTrue(unprobed.lossless)
        assertTrue(unprobed.hiRes)
        assertTrue(unprobed.dolbyAtmos)
        assertFalse(unprobed.downloads)
        assertFalse(SourceRegistry.isDownloadEligible(addonCfg))

        val rejected = SourceRegistry.capabilitiesFor(addonCfg, health = SourceHealth.Rejected("403"))
        assertFalse(rejected.verified)
    }

    @Test
    fun testProbeCandidateWithCapabilitiesDetectsManifestAndSearchCapabilities() = kotlinx.coroutines.runBlocking {
        val manifestBody = """
            {
              "id": "live-hifi",
              "name": "Live HiFi Addon",
              "allowDownloads": false,
              "checkValidLossless": true,
              "endpoints": { "search": true, "stream": true },
              "capabilities": { "lossless": true, "hiRes": true, "dolbyAtmos": false },
              "settings": { "quality": ["LOSSLESS", "HI_RES_LOSSLESS"] }
            }
        """.trimIndent()
        val searchBody = """
            {
              "tracks": [
                {
                  "id": "t1",
                  "title": "Test Track",
                  "artist": "Test Artist",
                  "duration": 210,
                  "audioQuality": "HI_RES_LOSSLESS",
                  "mediaMetadata": { "tags": ["HIRES_LOSSLESS", "DOLBY_ATMOS"] }
                }
              ]
            }
        """.trimIndent()

        val server = java.net.ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))
        val acceptThread = kotlin.concurrent.thread(isDaemon = true) {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                sock.use { s ->
                    val reader = java.io.BufferedReader(java.io.InputStreamReader(s.getInputStream()))
                    val reqLine = reader.readLine().orEmpty()
                    while (true) {
                        val h = reader.readLine() ?: break
                        if (h.isEmpty()) break
                    }
                    val target = reqLine.split(" ").getOrNull(1).orEmpty().substringBefore('?')
                    val (code, body) = when {
                        target.endsWith("/manifest.json") -> 200 to manifestBody
                        target.contains("/search") -> 200 to searchBody
                        else -> 404 to """{"error":"Not found"}"""
                    }
                    val bytes = body.toByteArray()
                    val header = "HTTP/1.1 $code OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    val out = s.getOutputStream()
                    out.write(header.toByteArray())
                    out.write(bytes)
                    out.flush()
                }
            }
        }
        try {
            val baseUrl = "http://127.0.0.1:${server.localPort}"
            val identified = SourceRegistry.identify(baseUrl).getOrThrow()
            assertFalse(identified.allowDownloads)
            assertTrue(identified.checkValidLossless)
            assertTrue(identified.supportsLossless)
            assertTrue(identified.supportsHiRes)

            val (health, caps) = SourceRegistry.probeCandidateWithCapabilities(identified, deepVerifyStream = false)
            assertTrue("Expected Ok health, got $health", health is SourceHealth.Ok)
            assertTrue(caps.verified)
            assertTrue(caps.lossless)
            assertTrue(caps.hiRes)
            assertTrue("Expected Atmos detected from live search track tags", caps.dolbyAtmos)
            assertFalse("Expected downloads blocked by allowDownloads=false", caps.downloads)
        } finally {
            server.close()
            acceptThread.join(1_000)
        }
    }

    @Test
    fun testMatchAndStreamReturns16BitLosslessEarlyWhenSiblingMirrorHangsPastGrace() = kotlinx.coroutines.runBlocking {
        val target = TrackMatcher.Target(title = "The Medallion Calls", artist = "Klaus Badelt", durationSec = 113)
        val source = object : MusicSource {
            override val configId = "addon_slow_sibling"
            override val kind = SourceKind.ADDON
            override val displayName = "Addon Slow Sibling"
            override suspend fun health() = SourceHealth.Ok()
            override suspend fun search(
                query: String,
                limit: Int,
                waitForAll: Boolean,
                request: StreamRequest?,
            ): List<SourceCandidate> = listOf(
                SourceCandidate(trackId = "fast_16", title = "The Medallion Calls", artist = "Klaus Badelt", durationSec = 113, isLossless = true, sourceQuality = "LOSSLESS"),
                SourceCandidate(trackId = "hung_24", title = "The Medallion Calls", artist = "Klaus Badelt", durationSec = 113, isLossless = true, sourceQuality = "HI_RES_LOSSLESS"),
            )

            override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? = when (trackId) {
                "fast_16" -> SourceStream(
                    url = "https://cdn.example/16.flac",
                    format = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44100, isLossless = true),
                    durationSec = 113,
                    sourceConfigId = configId,
                )
                "hung_24" -> {
                    kotlinx.coroutines.delay(5_000L)
                    SourceStream(
                        url = "https://cdn.example/24.flac",
                        format = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96000, isLossless = true),
                        durationSec = 113,
                        sourceConfigId = configId,
                    )
                }
                else -> null
            }
        }

        val t0 = System.nanoTime()
        val chosen = kotlinx.coroutines.withTimeoutOrNull(1_200L) {
            SourceResolver.matchAndStream(
                source = source,
                target = target,
                request = StreamRequest.Lossless(),
                maxCandidates = 2,
                siblingGraceAfterLosslessMs = 150L,
                siblingGraceAfterAnyMatchMs = 250L,
            )
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertNotNull("Expected 16-bit lossless stream instead of timing out behind hung sibling", chosen)
        assertEquals("https://cdn.example/16.flac", chosen!!.url)
        assertTrue("Expected grace cutoff well below 1200ms outer timeout, got ${elapsedMs}ms", elapsedMs < 900L)
    }
}
