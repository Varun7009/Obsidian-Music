package com.varun.obsidian.core.playback

import com.varun.obsidian.core.network.AndroidNetworkKey
import com.varun.obsidian.core.playback.auto.ObsidianLibrarySessionCallback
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
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class MusicServiceHandlerUpgradesTest {

    private var fakeClockMs = 10_000L

    @Before
    fun setUp() {
        fakeClockMs = 10_000L
        StreamChoice.clockMs = { fakeClockMs }
        StreamChoice.clear()
        DirectSourceGate.clockMs = { fakeClockMs }
        DirectSourceGate.clear()
        AndroidNetworkKey.resetForTest()
    }

    @After
    fun tearDown() {
        StreamChoice.clockMs = { System.currentTimeMillis() }
        StreamChoice.clear()
        DirectSourceGate.clockMs = { System.nanoTime() / 1_000_000L }
        DirectSourceGate.clear()
        AndroidNetworkKey.resetForTest()
    }

    @Test
    fun controllerAllowlist_allowsTrustedAndRejectsArbitraryApps() {
        val own = "com.varun.obsidian"
        assertTrue(ObsidianLibrarySessionCallback.isControllerAllowed(own, own, trusted = false, automotive = false, autoCompanion = false))
        assertTrue(ObsidianLibrarySessionCallback.isControllerAllowed("com.random.app", own, trusted = true, automotive = false, autoCompanion = false))
        assertTrue(ObsidianLibrarySessionCallback.isControllerAllowed("com.random.app", own, trusted = false, automotive = true, autoCompanion = false))
        assertTrue(ObsidianLibrarySessionCallback.isControllerAllowed("com.random.app", own, trusted = false, automotive = false, autoCompanion = true))
        assertTrue(ObsidianLibrarySessionCallback.isControllerAllowed("com.random.app", own, trusted = false, automotive = false, autoCompanion = false, mediaControlGranted = true))
        assertTrue(ObsidianLibrarySessionCallback.isControllerAllowed("com.google.android.projection.gearhead", own, trusted = false, automotive = false, autoCompanion = false))
        assertTrue(ObsidianLibrarySessionCallback.isControllerAllowed("com.android.bluetooth", own, trusted = false, automotive = false, autoCompanion = false))
        assertFalse(ObsidianLibrarySessionCallback.isControllerAllowed("com.evil.hijacker", own, trusted = false, automotive = false, autoCompanion = false, mediaControlGranted = false))
    }

    @Test
    fun boundedResumptionWindow_centersAroundCurrentIndexAndClampsEdges() {
        assertEquals(IntRange.EMPTY, ObsidianLibrarySessionCallback.boundedResumptionWindow(0, 0, 50))
        assertEquals(0 until 10, ObsidianLibrarySessionCallback.boundedResumptionWindow(10, 5, 50))
        assertEquals(0 until 50, ObsidianLibrarySessionCallback.boundedResumptionWindow(200, 0, 50))
        assertEquals(150 until 200, ObsidianLibrarySessionCallback.boundedResumptionWindow(200, 199, 50))
        val mid = ObsidianLibrarySessionCallback.boundedResumptionWindow(200, 100, 50)
        assertEquals(50, mid.count())
        assertTrue(100 in mid)
    }

    @Test
    fun parallelSourceRace_returnsFastLowerRankAfterGraceWhenHigherRankHangs() = runBlocking {
        fun stub(id: String) = object : MusicSource {
            override val configId = id
            override val kind = SourceKind.ADDON
            override val displayName = id
            override suspend fun health() = SourceHealth.Ok()
            override suspend fun search(query: String, limit: Int, waitForAll: Boolean, request: StreamRequest?) = emptyList<SourceCandidate>()
            override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? = null
        }

        val hangingHighRank = stub("high")
        val fastLowRank = stub("low")

        val t0 = System.nanoTime()
        val winner = SourceResolver.resolveCandidateSourcesParallel(
            candidateSources = listOf(hangingHighRank, fastLowRank),
            perSourceBudgetMs = 4_000L,
            priorityGraceMs = 150L,
        ) { src ->
            if (src.configId == "high") {
                delay(3_000L)
                SourceStream("https://high.example/a.flac", StreamFormat(codec = "flac", isLossless = true), sourceConfigId = "high")
            } else {
                delay(30L)
                SourceStream("https://low.example/b.m4a", StreamFormat(codec = "m4a", kbps = 320), sourceConfigId = "low")
            }
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertNotNull(winner)
        assertEquals("low", winner!!.first.configId)
        assertTrue("Expected fast grace fallback under 1000ms, got ${elapsedMs}ms", elapsedMs < 1_000L)
    }

    @Test
    fun parallelSourceRace_prefersHigherRankWhenItFinishesInsideGraceOrMisses() = runBlocking {
        fun stub(id: String) = object : MusicSource {
            override val configId = id
            override val kind = SourceKind.ADDON
            override val displayName = id
            override suspend fun health() = SourceHealth.Ok()
            override suspend fun search(query: String, limit: Int, waitForAll: Boolean, request: StreamRequest?) = emptyList<SourceCandidate>()
            override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? = null
        }

        val winner = SourceResolver.resolveCandidateSourcesParallel(
            candidateSources = listOf(stub("high"), stub("low")),
            perSourceBudgetMs = 2_000L,
            priorityGraceMs = 400L,
        ) { src ->
            if (src.configId == "high") {
                delay(120L)
                SourceStream("https://high.example/a.flac", StreamFormat(codec = "flac", isLossless = true), sourceConfigId = "high")
            } else {
                delay(20L)
                SourceStream("https://low.example/b.m4a", StreamFormat(codec = "m4a", kbps = 320), sourceConfigId = "low")
            }
        }
        assertEquals("high", winner?.first?.configId)
    }

    @Test
    fun qualityUpgradeUri_bumpsMarkerWhetherFirstOrMiddleAndPreservesFragment() {
        assertEquals(
            "youtube://abc12345678?q=hifi",
            QualityUpgrade.upgradedUri("youtube://abc12345678"),
        )
        assertEquals(
            "youtube://abc12345678?q=hifi-2",
            QualityUpgrade.upgradedUri("youtube://abc12345678?q=hifi"),
        )
        assertEquals(
            "youtube://abc12345678?n=Song&a=Artist&q=hifi-3#frag",
            QualityUpgrade.upgradedUri("youtube://abc12345678?direct=1&n=Song&q=hifi-2&a=Artist#frag"),
        )
    }

    @Test
    fun streamChoice_tracksPinExpiryAndRefusalCooldown() {
        val stream = SourceStream("https://cdn.example/track.flac", StreamFormat(codec = "flac", isLossless = true))
        StreamChoice.remember("vid12345678", stream, substituted = true)
        assertEquals(stream.url, StreamChoice.of("vid12345678")?.url)
        assertTrue(StreamChoice.isSubstitute("vid12345678"))

        fakeClockMs += StreamChoice.TTL_MS + 1L
        assertNull(StreamChoice.of("vid12345678"))
        assertFalse(StreamChoice.isSubstitute("vid12345678"))

        StreamChoice.refuseSubstitutes("vid12345678")
        assertTrue(StreamChoice.substitutesRefused("vid12345678"))
        fakeClockMs += StreamChoice.REFUSAL_TTL_MS + 1L
        assertFalse(StreamChoice.substitutesRefused("vid12345678"))
    }

    @Test
    fun audioCacheHelpers_isolateSourceBucketsAndBypassLocalAndManifests() {
        assertEquals(
            "abc12345678",
            AudioCache.computeCacheKey("youtube", "abc12345678", "youtube://abc12345678", null, isDirectYouTube = false),
        )
        assertEquals(
            "abc12345678#yt",
            AudioCache.computeCacheKey("youtube", "abc12345678", "youtube://abc12345678?direct=1", null, isDirectYouTube = true),
        )
        assertEquals(
            "abc12345678#hifi-2",
            AudioCache.computeCacheKey("youtube", "abc12345678", "youtube://abc12345678?q=hifi-2", "hifi-2", isDirectYouTube = false),
        )

        assertFalse(AudioCache.shouldBypassCache("youtube", "abc12345678", false, false, false, false))
        assertTrue(AudioCache.shouldBypassCache("file", null, false, false, false, false))
        assertTrue(AudioCache.shouldBypassCache("youtube", "content://media/external/audio/media/42", false, false, false, false))
        assertTrue(AudioCache.shouldBypassCache("youtube", "abc12345678", preferDownload = true, false, false, false))
        assertTrue(AudioCache.shouldBypassCache("youtube", "abc12345678", false, hasManifestReopen = true, false, false))
        assertTrue(AudioCache.shouldBypassCache("youtube", "abc12345678", false, false, hasUnwrappedLocal = true, false))
        assertTrue(AudioCache.shouldBypassCache("youtube", "abc12345678", false, false, false, isOfflineWithDownload = true))
    }

    @Test
    fun shouldPrefetchYouTubeCache_skipsBasePrefetchWhenLosslessDirectSourceIsEligible() {
        assertFalse(shouldPrefetchYouTubeCache(uriDirectOrFallback = false, wantsHigherQualityFromAlt = true, substitutesRefused = false))
        assertTrue(shouldPrefetchYouTubeCache(uriDirectOrFallback = true, wantsHigherQualityFromAlt = true, substitutesRefused = false))
        assertTrue(shouldPrefetchYouTubeCache(uriDirectOrFallback = false, wantsHigherQualityFromAlt = false, substitutesRefused = false))
        assertTrue(shouldPrefetchYouTubeCache(uriDirectOrFallback = false, wantsHigherQualityFromAlt = true, substitutesRefused = true))
    }

    @Test
    fun directSourceGate_deduplicatesLookupsAndControlsLookaheadWindow() = runBlocking {
        val calls = AtomicInteger(0)
        val target = TrackMatcher.Target(title = "Midnight", artist = "Artist", durationSec = 200)
        val first = async {
            DirectSourceGate.lookup("vidAAAAAAAA", target, timeoutMs = 1_000L) {
                calls.incrementAndGet()
                delay(120L)
                SourceStream("https://addon.example/track.flac", StreamFormat(codec = "flac", isLossless = true))
            }
        }
        val second = async {
            DirectSourceGate.lookup("vidAAAAAAAA", target, timeoutMs = 1_000L) {
                calls.incrementAndGet()
                delay(120L)
                SourceStream("https://addon.example/track2.flac", StreamFormat(codec = "flac", isLossless = true))
            }
        }
        val r1 = first.await()
        val r2 = second.await()
        assertEquals(1, calls.get())
        assertEquals(r1?.url, r2?.url)

        // Window gating releases blocked waiters only once admitted.
        DirectSourceGate.onPlaying(setOf("trackA"))
        assertTrue(DirectSourceGate.isAdmitted("trackA"))
        assertFalse(DirectSourceGate.isAdmitted("trackB"))
        var released = false
        val waiter = launch {
            DirectSourceGate.awaitOpen("trackB")
            released = true
        }
        delay(50L)
        assertFalse(released)
        assertTrue(DirectSourceGate.openNext("trackB"))
        waiter.join()
        assertTrue(released)

        DirectSourceGate.ungated {
            runBlocking { DirectSourceGate.awaitOpen("trackC") }
        }
    }

    @Test
    fun directSourceGate_keepsSlowLookupAliveViaStillLooking() = runBlocking {
        val target = TrackMatcher.Target(title = "SlowTrack", artist = "Artist", durationSec = 200)
        val quickResult = DirectSourceGate.lookup("vidBBBBBBBB", target, timeoutMs = 40L) {
            delay(200L)
            SourceStream("https://addon.example/slow.flac", StreamFormat(codec = "flac", isLossless = true))
        }
        assertNull(quickResult)
        val pending = DirectSourceGate.stillLooking("vidBBBBBBBB")
        assertNotNull(pending)
        assertEquals("https://addon.example/slow.flac", pending!!.await()?.url)
    }

    @Test
    fun canRestreamMissingDownload_onlyAllowsRemoteDownloadsNotDeviceLibraryFiles() {
        assertTrue(PlaybackFallback.canRestreamMissingDownload("dQw4w9WgXcQ", "file", isLocalLibraryId = false, isValidRemoteVideoId = true))
        assertTrue(PlaybackFallback.canRestreamMissingDownload("dQw4w9WgXcQ", "content", isLocalLibraryId = false, isValidRemoteVideoId = true))
        assertFalse(PlaybackFallback.canRestreamMissingDownload("content://media/external/audio/media/42", "content", isLocalLibraryId = true, isValidRemoteVideoId = false))
        assertFalse(PlaybackFallback.canRestreamMissingDownload("dQw4w9WgXcQ", "youtube", isLocalLibraryId = false, isValidRemoteVideoId = true))
        assertFalse(PlaybackFallback.canRestreamMissingDownload("", "file", isLocalLibraryId = false, isValidRemoteVideoId = true))
    }

    @Test
    fun androidNetworkKey_hashesStablyAndNotifiesOnRealRouteSwitch() {
        val wifiHome1 = AndroidNetworkKey.hashIdentity("wifi", null, listOf("192.168.1.1"), listOf("1.1.1.1", "8.8.8.8"), "home.local")
        val wifiHome2 = AndroidNetworkKey.hashIdentity("wifi", null, listOf("192.168.1.1"), listOf("8.8.8.8", "1.1.1.1"), "home.local")
        val cellA = AndroidNetworkKey.hashIdentity("cell", "40445", listOf("10.0.0.1"), listOf("10.0.0.2"), null)
        val cellB = AndroidNetworkKey.hashIdentity("cell", "40410", listOf("10.0.0.1"), listOf("10.0.0.2"), null)
        assertEquals(wifiHome1, wifiHome2)
        assertNotEquals(wifiHome1, cellA)
        assertNotEquals(cellA, cellB)
        assertEquals(16, wifiHome1.length)

        val transitions = mutableListOf<Pair<String, String>>()
        AndroidNetworkKey.setListenerForTest { prev, next -> transitions.add(prev to next) }
        AndroidNetworkKey.updateKey(wifiHome1)
        AndroidNetworkKey.updateKey(wifiHome1)
        assertEquals(wifiHome1, AndroidNetworkKey.current())
        assertTrue(transitions.isEmpty())
        AndroidNetworkKey.updateKey(cellA)
        assertEquals(listOf(wifiHome1 to cellA), transitions)
        // Real Android switches emit UNKNOWN via onAvailable/onLost before the new network hash arrives.
        AndroidNetworkKey.updateKey(AndroidNetworkKey.UNKNOWN)
        assertEquals(1, transitions.size)
        AndroidNetworkKey.updateKey(cellB)
        assertEquals(listOf(wifiHome1 to cellA, cellA to cellB), transitions)
    }
}
