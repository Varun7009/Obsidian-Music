package com.varun.obsidian.core.playback

import com.varun.obsidian.core.data.local.UserAccountManager
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.sources.PlaybackRequestCooldown
import com.varun.obsidian.core.sources.StreamFormat
import com.varun.obsidian.core.sources.StreamHealthProber
import com.varun.obsidian.core.sources.YouTubeInnertubeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class PlaybackResilienceAndAuthTest {

    private var fakeNowMs = 1_000_000L
    private var fakeNetwork = "wifi-1"

    @Before
    fun setUp() {
        fakeNowMs = 1_000_000L
        fakeNetwork = "wifi-1"
        StreamHealthProber.enabled = false
        YouTubeInnertubeResolver.clockMs = { fakeNowMs }
        YouTubeInnertubeResolver.networkScopeProvider = { fakeNetwork }
        YouTubeInnertubeResolver.poTokenAvailabilityProvider = { true }
        YouTubeInnertubeResolver.visitorDataFetcherOverride = { "test-visitor-$it" }
        YouTubeInnertubeResolver.playerExecutorOverride = null
        YouTubeInnertubeResolver.sessionProvider = null
        YouTubeInnertubeResolver.onSessionChanged()
    }

    @After
    fun tearDown() {
        StreamHealthProber.enabled = true
        YouTubeInnertubeResolver.clockMs = { System.currentTimeMillis() }
        YouTubeInnertubeResolver.networkScopeProvider = null
        YouTubeInnertubeResolver.poTokenAvailabilityProvider = { com.varun.obsidian.core.sources.ObsidianPoTokenBridge.isWarmReady() }
        YouTubeInnertubeResolver.visitorDataFetcherOverride = null
        YouTubeInnertubeResolver.playerExecutorOverride = null
        YouTubeInnertubeResolver.sessionProvider = null
        YouTubeInnertubeResolver.onSessionChanged()
    }

    @Test
    fun http429StopsCurrentClientChainAndOtherTracksUntilRetryAfter() {
        val resolver = YouTubeInnertubeResolver
        val saved = resolver.playbackRequestCooldown
        val requests = AtomicInteger()
        try {
            resolver.playbackRequestCooldown = PlaybackRequestCooldown { fakeNowMs }
            resolver.playerExecutorOverride = object : YouTubeInnertubeResolver.PlayerExecutor {
                override fun execute(
                    clientKey: String,
                    supportsCookie: Boolean,
                    requiresPoToken: Boolean,
                    videoId: String,
                    visitorData: String?,
                    country: String,
                    useCookie: Boolean,
                ): YouTubeInnertubeResolver.PlayerOutcome {
                    requests.incrementAndGet()
                    return YouTubeInnertubeResolver.PlayerOutcome.HttpFailure(
                        code = 429, errorStatus = null, summary = "", retryAfter = "90",
                    )
                }
            }
            assertEquals("RATE_LIMITED", resolver.resolve("abcdefghijk")?.blockedStatus)
            assertEquals(1, requests.get())
            fakeNowMs += 30_000L
            resolver.onSessionChanged() // A cookie pause must not reset the provider's deadline.
            assertEquals("RATE_LIMITED", resolver.resolve("lmnopqrstuv")?.blockedStatus)
            assertEquals(1, requests.get())
            // Switching to a new network/VPN IP clears the old IP's rate-limit cooldown immediately.
            fakeNetwork = "other-network"
            resolver.onNetworkChanged()
            assertEquals("RATE_LIMITED", resolver.resolve("lmnopqrstuv")?.blockedStatus)
            assertEquals(2, requests.get())
            fakeNowMs += 90_251L
            assertEquals("RATE_LIMITED", resolver.resolve("lmnopqrstuv")?.blockedStatus)
            assertEquals(3, requests.get())
        } finally {
            resolver.playbackRequestCooldown = saved
        }
    }

    @Test
    fun newPipe429_isClassifiedAsRateLimitedNotBotVerification() {
        val err = com.varun.obsidian.core.network.BasicDownloader.RateLimitedException("15", "https://www.youtube.com/watch?v=abcdefghijk")
        val wrapped = RuntimeException("Extractor failed", err)
        assertEquals(
            AudioStreamRepository.StreamFailureReason.RATE_LIMITED,
            AudioStreamRepository.classifyYouTubeError(wrapped),
        )
    }

    @Test
    fun newerShorterRateLimitDoesNotShortenOriginalCooldown() {
        val cooldown = PlaybackRequestCooldown { fakeNowMs }
        cooldown.record("120")
        fakeNowMs += 1_000L
        cooldown.record(null)
        fakeNowMs += 118_000L
        assertTrue(cooldown.isActive())
        fakeNowMs += 1_251L
        assertFalse(cooldown.isActive())
    }


    @Test
    fun signedInOrdering_skipsUnavailableExcludedAndCoolingClients() {
        val cookieClients = setOf("ANDROID_MUSIC", "WEB_REMIX", "TVHTML5", "ANDROID", "WEB")
        val anonClients = setOf("VISIONOS", "IOS", "ANDROID_VR")

        // Even if VISIONOS was preferred earlier, signed-in ordering keeps all cookie clients first.
        val orderWithPot = YouTubeInnertubeResolver.orderedClientKeysForTest(
            hasSession = true,
            poTokenAvailable = true,
            preferredKey = "VISIONOS",
            nowMs = fakeNowMs,
        )
        val firstAnonIdx = orderWithPot.indexOfFirst { it in anonClients }
        val lastCookieIdx = orderWithPot.indexOfLast { it in cookieClients }
        assertTrue(lastCookieIdx in 0 until firstAnonIdx)

        // Without PO tokens, non-PoToken cookie clients precede anonymous fallback clients cleanly.
        val orderWithoutPot = YouTubeInnertubeResolver.orderedClientKeysForTest(
            hasSession = true,
            poTokenAvailable = false,
            nowMs = fakeNowMs,
        )
        assertEquals(listOf("ANDROID_MUSIC", "TVHTML5", "ANDROID", "VISIONOS", "IOS", "ANDROID_VR"), orderWithoutPot)

        val recoveredOrder = YouTubeInnertubeResolver.orderedClientKeysForTest(
            hasSession = true,
            poTokenAvailable = false,
            cooledDownKeys = cookieClients,
            nowMs = fakeNowMs,
        )
        assertEquals(anonClients, recoveredOrder.toSet())
        assertTrue(YouTubeInnertubeResolver.orderedClientKeysForTest(
            hasSession = false, poTokenAvailable = true, excludedKeys = anonClients, cooledDownKeys = cookieClients
        ).isEmpty())
    }

    @Test
    fun runtimePoTokenFailure_fallsThroughToNonPoTokenCookieClients_withoutAnonymousFirst() {
        val called = mutableListOf<String>()
        val okCandidate = YouTubeInnertubeResolver.ExtractedCandidate(
            url = "https://rr1.googlevideo.com/videoplayback?c=TVHTML5&itag=251",
            format = StreamFormat(codec = "opus", kbps = 128),
        )
        YouTubeInnertubeResolver.sessionProvider = {
            YouTubeInnertubeResolver.AuthSession(
                cookie = "SAPISID=valid_cookie",
                visitorData = "visitor-auth",
                sapisidHashFor = { "SAPISIDHASH 1_abc" },
            )
        }
        YouTubeInnertubeResolver.playerExecutorOverride = object : YouTubeInnertubeResolver.PlayerExecutor {
            override fun execute(
                clientKey: String,
                supportsCookie: Boolean,
                requiresPoToken: Boolean,
                videoId: String,
                visitorData: String?,
                country: String,
                useCookie: Boolean,
            ): YouTubeInnertubeResolver.PlayerOutcome {
                called += "$clientKey:cookie=$useCookie"
                return when (clientKey) {
                    "ANDROID_MUSIC" -> YouTubeInnertubeResolver.PlayerOutcome.Failed
                    "WEB_REMIX" -> YouTubeInnertubeResolver.PlayerOutcome.PoTokenUnavailable
                    "TVHTML5" -> YouTubeInnertubeResolver.PlayerOutcome.Success(
                        YouTubeInnertubeResolver.ExtractionResult("Track", "Artist", 180, listOf(okCandidate))
                    )
                    else -> YouTubeInnertubeResolver.PlayerOutcome.Failed
                }
            }
        }

        val res = YouTubeInnertubeResolver.resolve("dQw4w9WgXcQ", region = "US")
        assertNotNull(res)
        assertEquals(
            listOf("ANDROID_MUSIC:cookie=true", "WEB_REMIX:cookie=true", "TVHTML5:cookie=true"),
            called,
        )
    }

    @Test
    fun signedInBotCheck_neverExpiresCookie_skipsAnonymousDuplicateRetry_andCoolsDownClients() {
        val tracker = UserAccountManager.CookieAuthRejectionTracker(clockMs = { fakeNowMs })
        var expired = false
        val cookie = "SAPISID=valid_token_123"
        val callsSong1 = mutableListOf<String>()

        YouTubeInnertubeResolver.sessionProvider = {
            if (expired) null else YouTubeInnertubeResolver.AuthSession(
                cookie = cookie,
                visitorData = "v1",
                sapisidHashFor = { "SAPISIDHASH 1_xyz" },
                onCookieRejected = { src, c ->
                    expired = tracker.recordRejection(src, c)
                    expired
                },
                onCookieAccepted = { c -> tracker.recordSuccess(c) },
            )
        }
        YouTubeInnertubeResolver.playerExecutorOverride = object : YouTubeInnertubeResolver.PlayerExecutor {
            override fun execute(
                clientKey: String,
                supportsCookie: Boolean,
                requiresPoToken: Boolean,
                videoId: String,
                visitorData: String?,
                country: String,
                useCookie: Boolean,
            ): YouTubeInnertubeResolver.PlayerOutcome {
                callsSong1 += "$clientKey:$useCookie"
                return YouTubeInnertubeResolver.PlayerOutcome.Success(
                    YouTubeInnertubeResolver.ExtractionResult(
                        title = "Track",
                        artist = "Artist",
                        durationSec = 200,
                        candidates = emptyList(),
                        blockedStatus = "LOGIN_REQUIRED",
                        blockedReason = "Sign in to confirm you\u2019re not a bot",
                    )
                )
            }
        }

        val r1 = YouTubeInnertubeResolver.resolve("aaaaaaaaaa1", region = "US")
        assertFalse("Bot-check LOGIN_REQUIRED alone must NEVER expire session", expired)
        assertEquals("LOGIN_REQUIRED", r1?.blockedStatus)
        // Stops after 2 distinct bot-check rejections instead of aborting on the first client or hammering all 8.
        assertEquals(2, callsSong1.size)
        assertEquals(callsSong1.size, callsSong1.distinct().size)
        assertTrue(callsSong1.indexOf("ANDROID_MUSIC:true") >= 0)
        assertFalse(YouTubeInnertubeResolver.isPlaybackRequestRateLimited())

        // Second song on the same network skips cooled-down clients cleanly and pauses signed-in after 3 failures.
        callsSong1.clear()
        val r2 = YouTubeInnertubeResolver.resolve("bbbbbbbbbb2", region = "US")
        assertNotNull(r2)
        assertTrue("Second song should stop early on bot-check too", callsSong1.size <= 2)
        assertTrue(YouTubeInnertubeResolver.isSignedInPaused())

        // A new network clears client health and signed-in pause.
        fakeNetwork = "cell-2"
        YouTubeInnertubeResolver.onNetworkChanged()
        assertFalse(YouTubeInnertubeResolver.isSignedInPaused())
        callsSong1.clear()
        YouTubeInnertubeResolver.resolve("cccccccccc3", region = "US")
        assertEquals(2, callsSong1.size)
    }

    @Test
    fun cancelResolve_stopsSupersededTrackLoopWithoutCoolingDownClients() {
        val enteredFirst = CountDownLatch(1)
        val allowReturn = CountDownLatch(1)
        val called = java.util.concurrent.CopyOnWriteArrayList<String>()

        YouTubeInnertubeResolver.playerExecutorOverride = object : YouTubeInnertubeResolver.PlayerExecutor {
            override fun execute(
                clientKey: String,
                supportsCookie: Boolean,
                requiresPoToken: Boolean,
                videoId: String,
                visitorData: String?,
                country: String,
                useCookie: Boolean,
            ): YouTubeInnertubeResolver.PlayerOutcome {
                called += "$videoId:$clientKey"
                if (videoId == "zzzzzzzzzz1" && called.size == 1) {
                    enteredFirst.countDown()
                    allowReturn.await(2, TimeUnit.SECONDS)
                }
                return YouTubeInnertubeResolver.PlayerOutcome.Failed
            }
        }

        val executor = Executors.newSingleThreadExecutor()
        try {
            val future = executor.submit<YouTubeInnertubeResolver.ExtractionResult?> {
                YouTubeInnertubeResolver.resolve("zzzzzzzzzz1", region = "US")
            }
            assertTrue(enteredFirst.await(1, TimeUnit.SECONDS))
            YouTubeInnertubeResolver.cancelResolve("zzzzzzzzzz1")
            allowReturn.countDown()
            assertEquals(null, future.get(2, TimeUnit.SECONDS))
            assertEquals("Cancelled track must not call remaining clients", 1, called.size)
        } finally {
            allowReturn.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun androidMusicHeaders_neverSendBrowserOriginHeadersToNativeEndpoint() {
        val signedInSession = YouTubeInnertubeResolver.AuthSession(
            cookie = "SAPISID=abc123",
            sapisidHashFor = { origin -> "SAPISIDHASH 123_${origin.hashCode()}" },
        )
        val signedInHeaders = YouTubeInnertubeResolver.buildPlayerAuthOriginHeaders(
            clientKey = "ANDROID_MUSIC",
            activeCookie = signedInSession.cookie,
            authSession = signedInSession,
        )
        // Native ANDROID_MUSIC returns HTTP 400 INVALID_ARGUMENT if browser Origin/X-Origin/Referer are sent.
        assertFalse(signedInHeaders.containsKey("Origin"))
        assertFalse(signedInHeaders.containsKey("X-Origin"))
        assertFalse(signedInHeaders.containsKey("Referer"))
        assertTrue(signedInHeaders["Authorization"].orEmpty().startsWith("SAPISIDHASH "))

        val webRemixHeaders = YouTubeInnertubeResolver.buildPlayerAuthOriginHeaders(
            clientKey = "WEB_REMIX",
            activeCookie = signedInSession.cookie,
            authSession = signedInSession,
        )
        assertEquals("https://music.youtube.com", webRemixHeaders["Origin"])
        assertEquals("https://music.youtube.com", webRemixHeaders["X-Origin"])
        assertEquals("https://music.youtube.com/", webRemixHeaders["Referer"])
        assertTrue(webRemixHeaders["Authorization"].orEmpty().startsWith("SAPISIDHASH "))
    }

    @Test
    fun authRejectionExpiresOnlyAfterTwoRejections_andStopsSendingExpiredCookie() {
        val tracker = UserAccountManager.CookieAuthRejectionTracker(clockMs = { fakeNowMs })
        var expired = false
        val cookie = "SAPISID=expired_cookie_xyz"
        val calls = mutableListOf<String>()

        YouTubeInnertubeResolver.sessionProvider = {
            if (expired) null else YouTubeInnertubeResolver.AuthSession(
                cookie = cookie,
                visitorData = "v-old",
                sapisidHashFor = { "SAPISIDHASH 1_old" },
                onCookieRejected = { src, c ->
                    expired = tracker.recordRejection(src, c)
                    expired
                },
                onCookieAccepted = { c -> tracker.recordSuccess(c) },
            )
        }

        // Single 401 followed by a working client must keep the session valid and reset the rejection count.
        YouTubeInnertubeResolver.playerExecutorOverride = object : YouTubeInnertubeResolver.PlayerExecutor {
            override fun execute(
                clientKey: String,
                supportsCookie: Boolean,
                requiresPoToken: Boolean,
                videoId: String,
                visitorData: String?,
                country: String,
                useCookie: Boolean,
            ): YouTubeInnertubeResolver.PlayerOutcome {
                calls += "$clientKey:$useCookie"
                return if (clientKey == "ANDROID_MUSIC") {
                    YouTubeInnertubeResolver.PlayerOutcome.HttpFailure(401, null, "")
                } else {
                    YouTubeInnertubeResolver.PlayerOutcome.Success(
                        YouTubeInnertubeResolver.ExtractionResult(
                            "Song",
                            "Artist",
                            180,
                            listOf(
                                YouTubeInnertubeResolver.ExtractedCandidate(
                                    "https://rr2.googlevideo.com/videoplayback?c=WEB_REMIX",
                                    StreamFormat("opus", 160),
                                )
                            ),
                        )
                    )
                }
            }
        }
        assertNotNull(YouTubeInnertubeResolver.resolve("dddddddddd4", region = "US"))
        assertFalse(expired)

        // Two cookie clients rejecting (401 then 403) expires session cleanly and returns SESSION_EXPIRED.
        calls.clear()
        fakeNetwork = "wifi-reset"
        YouTubeInnertubeResolver.onNetworkChanged()
        YouTubeInnertubeResolver.playerExecutorOverride = object : YouTubeInnertubeResolver.PlayerExecutor {
            override fun execute(
                clientKey: String,
                supportsCookie: Boolean,
                requiresPoToken: Boolean,
                videoId: String,
                visitorData: String?,
                country: String,
                useCookie: Boolean,
            ): YouTubeInnertubeResolver.PlayerOutcome {
                calls += "$clientKey:$useCookie"
                return when (clientKey) {
                    "ANDROID_MUSIC" -> YouTubeInnertubeResolver.PlayerOutcome.HttpFailure(401, null, "")
                    "WEB_REMIX" -> YouTubeInnertubeResolver.PlayerOutcome.HttpFailure(403, null, "")
                    else -> YouTubeInnertubeResolver.PlayerOutcome.HttpFailure(403, null, "")
                }
            }
        }
        val expiredResult = YouTubeInnertubeResolver.resolve("eeeeeeeeee5", region = "US")
        assertTrue(expired)
        assertEquals(YouTubeInnertubeResolver.STATUS_SESSION_EXPIRED, expiredResult?.blockedStatus)
        assertEquals(listOf("ANDROID_MUSIC:true", "WEB_REMIX:true"), calls)

        // Once expired, subsequent requests never send the stale cookie.
        calls.clear()
        YouTubeInnertubeResolver.resolve("ffffffffff6", region = "US")
        assertTrue(calls.isNotEmpty())
        assertTrue(calls.none { it.endsWith(":true") })
    }

    @Test
    fun musicService401And403_usesSameTwoRejectionThreshold_andProvidesVisitorDataAnonymously() {
        val tracker = UserAccountManager.CookieAuthRejectionTracker(clockMs = { fakeNowMs })
        val cookie = "SAPISID=catalog_cookie"

        // Single MusicService 403 falls back anonymously and does NOT expire session.
        assertFalse(tracker.recordRejection("MusicService:getRadio:1", cookie))
        assertTrue(MusicService.shouldRetryAnonymously(403, allowAnonymousRetry = true, hasUserCookie = true))

        // Second MusicService 401/403 within window marks session expired.
        assertTrue(tracker.recordRejection("MusicService:getTrackLinks:2", cookie))

        // Anonymous and expired requests still receive visitor data (header + context parity).
        val anonVisitor = MusicService.resolveVisitorDataForRequest(
            authenticated = false,
            region = "US",
            accountVisitorData = null,
            cachedAnonVisitorData = "cached-anon-visitor",
            fetchAnonVisitorData = { null },
        )
        assertEquals("cached-anon-visitor", anonVisitor)
    }

    @Test
    fun catalogDoesNotMixVisitorIdentities() {
        assertEquals(null, MusicService.resolveVisitorDataForRequest(
            authenticated = false, region = "US", accountVisitorData = "account", cachedAnonVisitorData = null,
            fetchAnonVisitorData = { null },
        ))
        assertEquals(null, MusicService.resolveVisitorDataForRequest(
            authenticated = true, region = "US", accountVisitorData = null, cachedAnonVisitorData = "anonymous",
            fetchAnonVisitorData = { error("A signed-in request should not fetch another visitor") },
        ))
        assertEquals("account", MusicService.resolveVisitorDataForRequest(
            authenticated = true, region = "US", accountVisitorData = "account", cachedAnonVisitorData = "other",
        ))
    }

    @Test
    fun sessionChangeDiscardsPendingVisitorFetch() {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val pending = pool.submit<String?> {
                YouTubeInnertubeResolver.fetchOrReuseVisitorDataWith {
                    started.countDown()
                    finish.await(3, TimeUnit.SECONDS)
                    "old"
                }("US")
            }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            YouTubeInnertubeResolver.onSessionChanged()
            assertEquals("new", YouTubeInnertubeResolver.fetchOrReuseVisitorDataWith { "new" }("US"))
            finish.countDown()
            assertEquals(null, pending.get(3, TimeUnit.SECONDS))
            assertEquals("new", YouTubeInnertubeResolver.peekCachedVisitorData())
        } finally {
            finish.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun resolverSingleFlight_coalescesConcurrentThreadsForSameTrack() {
        val execCalls = AtomicInteger(0)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        YouTubeInnertubeResolver.playerExecutorOverride = object : YouTubeInnertubeResolver.PlayerExecutor {
            override fun execute(
                clientKey: String,
                supportsCookie: Boolean,
                requiresPoToken: Boolean,
                videoId: String,
                visitorData: String?,
                country: String,
                useCookie: Boolean,
            ): YouTubeInnertubeResolver.PlayerOutcome {
                execCalls.incrementAndGet()
                started.countDown()
                assertTrue("Owner was not released", release.await(8, TimeUnit.SECONDS))
                return YouTubeInnertubeResolver.PlayerOutcome.Success(
                    YouTubeInnertubeResolver.ExtractionResult(
                        "Shared",
                        "Artist",
                        180,
                        listOf(
                            YouTubeInnertubeResolver.ExtractedCandidate(
                                "https://rr3.googlevideo.com/videoplayback?c=$clientKey",
                                StreamFormat("opus", 160),
                            )
                        ),
                    )
                )
            }
        }

        val pool = Executors.newFixedThreadPool(4)
        try {
            val f1 = pool.submit<YouTubeInnertubeResolver.ExtractionResult?> { YouTubeInnertubeResolver.resolve("gggggggggg7", region = "US") }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            val joiners = List(3) { AtomicReference<Thread>() }
            val pending = joiners.map { thread ->
                pool.submit<YouTubeInnertubeResolver.ExtractionResult?> {
                    thread.set(Thread.currentThread())
                    YouTubeInnertubeResolver.resolve("gggggggggg7", region = "US")
                }
            }
            // Release the owner only after every competing caller is waiting on the
            // shared result. A fixed sleep races scheduling on a busy build machine.
            fun allJoined(): Boolean = joiners.all { ref ->
                ref.get()?.stackTrace?.any {
                    it.className == "java.util.concurrent.CompletableFuture" && it.methodName == "get"
                } == true
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
            while (!allJoined() && System.nanoTime() < deadline) Thread.sleep(5)
            assertTrue("All callers should join the shared request before release", allJoined())
            release.countDown()

            assertNotNull(f1.get(3, TimeUnit.SECONDS))
            pending.forEach { assertNotNull(it.get(3, TimeUnit.SECONDS)) }
            assertEquals(1, execCalls.get())
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun temporaryCookiePause_releasesCurrentTrackToPublicClientWithSeparateVisitor() {
        val calls = mutableListOf<String>()
        var paused = false
        val session = YouTubeInnertubeResolver.AuthSession(
            cookie = "SAPISID=example", visitorData = "account-visitor",
            onCookieRejected = { _, _ ->
                if (calls.size == 2) paused = true
                false // The account manager has paused cookie use without expiring the account.
            },
        )
        YouTubeInnertubeResolver.sessionProvider = { session.takeUnless { paused } }
        YouTubeInnertubeResolver.playerExecutorOverride = object : YouTubeInnertubeResolver.PlayerExecutor {
            override fun execute(
                clientKey: String, supportsCookie: Boolean, requiresPoToken: Boolean, videoId: String,
                visitorData: String?, country: String, useCookie: Boolean,
            ): YouTubeInnertubeResolver.PlayerOutcome {
                calls += "$clientKey:$useCookie:$visitorData"
                if (useCookie) return YouTubeInnertubeResolver.PlayerOutcome.HttpFailure(401, null, "")
                return YouTubeInnertubeResolver.PlayerOutcome.Success(
                    YouTubeInnertubeResolver.ExtractionResult("Song", "Artist", 180, listOf(
                        YouTubeInnertubeResolver.ExtractedCandidate("https://example.org/track", StreamFormat("opus", 128)),
                    ))
                )
            }
        }
        assertEquals(1, YouTubeInnertubeResolver.resolve("abcdefghijk", region = "US")?.candidates?.size)
        assertEquals(listOf(
            "ANDROID_MUSIC:true:account-visitor", "WEB_REMIX:true:account-visitor", "VISIONOS:false:test-visitor-US"
        ), calls)
    }

    @Test
    fun expiredWork_doesNotStartAnotherClientOrPoisonClientHealth() {
        var active = true
        val calls = mutableListOf<String>()
        YouTubeInnertubeResolver.playerExecutorOverride = object : YouTubeInnertubeResolver.PlayerExecutor {
            override fun execute(
                clientKey: String, supportsCookie: Boolean, requiresPoToken: Boolean, videoId: String,
                visitorData: String?, country: String, useCookie: Boolean,
            ): YouTubeInnertubeResolver.PlayerOutcome {
                calls += clientKey
                active = false
                return YouTubeInnertubeResolver.PlayerOutcome.Failed
            }
        }
        repeat(2) {
            active = true
            assertEquals(null, YouTubeInnertubeResolver.resolve("abcdefghijk", region = "US", isActive = { active }))
        }
        assertEquals(listOf("VISIONOS", "VISIONOS"), calls)
    }

    @Test
    fun explicitVerificationAndContentDenials_areTerminalAndKeepTheirReason() {
        val outcomes = listOf(
            YouTubeInnertubeResolver.PlayerOutcome.HttpFailure(403, null, "Sign in to confirm you're not a bot"),
            YouTubeInnertubeResolver.PlayerOutcome.Success(YouTubeInnertubeResolver.ExtractionResult(
                "", "", null, emptyList(), "UNPLAYABLE", "This video is not available in your country",
            )),
        )
        var count = 0
        YouTubeInnertubeResolver.playerExecutorOverride = object : YouTubeInnertubeResolver.PlayerExecutor {
            override fun execute(
                clientKey: String, supportsCookie: Boolean, requiresPoToken: Boolean, videoId: String,
                visitorData: String?, country: String, useCookie: Boolean,
            ) = outcomes[count++]
        }
        val first = requireNotNull(YouTubeInnertubeResolver.resolve("abcdefghijk"))
        assertEquals(1, count)
        assertEquals(AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION,
            AudioStreamRepository.classifyPlayability(first.blockedStatus, first.blockedReason))
        val second = requireNotNull(YouTubeInnertubeResolver.resolve("lmnopqrstuv"))
        assertEquals(2, count)
        assertEquals(AudioStreamRepository.StreamFailureReason.REGIONAL,
            AudioStreamRepository.classifyPlayability(second.blockedStatus, second.blockedReason))
    }

    @Test
    fun botMessages_differentiateSignedOut_signedInWithRemainingWait_andExpiredSession() {
        val signedOutWithoutWait = AudioStreamRepository.formatUserMessageFor(
            reason = AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION,
            isSignedIn = false,
            needsRelogin = false,
            remainingWaitMs = 0L,
        )
        assertTrue(signedOutWithoutWait.contains("Sign in to YouTube"))
        assertFalse(signedOutWithoutWait.contains("shortly"))

        val signedOutWithWait = AudioStreamRepository.formatUserMessageFor(
            reason = AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION,
            isSignedIn = false,
            needsRelogin = false,
            remainingWaitMs = 28_000L,
        )
        assertTrue(signedOutWithWait.contains("Sign in to YouTube"))
        assertTrue(signedOutWithWait.contains("28s"))

        val signedInWithWait = AudioStreamRepository.formatUserMessageFor(
            reason = AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION,
            isSignedIn = true,
            needsRelogin = false,
            remainingWaitMs = 105_000L,
        )
        assertTrue(signedInWithWait.contains("1m 45s"))
        assertFalse(signedInWithWait.contains("Sign in"))

        val signedInWithoutWait = AudioStreamRepository.formatUserMessageFor(
            reason = AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION,
            isSignedIn = true,
            needsRelogin = false,
            remainingWaitMs = 0L,
        )
        assertTrue(signedInWithoutWait.contains("Try again shortly"))

        val expiredSessionMsg = AudioStreamRepository.formatUserMessageFor(
            reason = AudioStreamRepository.StreamFailureReason.SESSION_EXPIRED,
            isSignedIn = false,
            needsRelogin = true,
            remainingWaitMs = 25_000L,
        )
        assertEquals("Your YouTube session expired. Sign in to YouTube again.", expiredSessionMsg)
    }

    @Test
    fun anonymousVisionOsHedge_rescuesSlowPrimaryWithoutSendingCookies_andSkipsWhenFast() {
        val hedgeStarted = CountDownLatch(1)
        val releaseSlowPrimary = CountDownLatch(1)
        val hedgeUsedCookie = AtomicReference<Boolean?>(null)
        val visionCalls = AtomicInteger(0)

        try {
            YouTubeInnertubeResolver.anonymousHedgeOverride = true
            YouTubeInnertubeResolver.hedgeDelayMsOverride = 60L
            YouTubeInnertubeResolver.sessionProvider = {
                YouTubeInnertubeResolver.AuthSession(
                    cookie = "SAPISID=valid_cookie",
                    visitorData = "v-auth",
                    sapisidHashFor = { "SAPISIDHASH 1_abc" },
                )
            }
            YouTubeInnertubeResolver.playerExecutorOverride = object : YouTubeInnertubeResolver.PlayerExecutor {
                override fun execute(
                    clientKey: String,
                    supportsCookie: Boolean,
                    requiresPoToken: Boolean,
                    videoId: String,
                    visitorData: String?,
                    country: String,
                    useCookie: Boolean,
                ): YouTubeInnertubeResolver.PlayerOutcome {
                    if (clientKey == "VISIONOS" && !useCookie) {
                        visionCalls.incrementAndGet()
                        hedgeUsedCookie.set(useCookie)
                        hedgeStarted.countDown()
                        return YouTubeInnertubeResolver.PlayerOutcome.Success(
                            YouTubeInnertubeResolver.ExtractionResult(
                                "Rescued",
                                "Artist",
                                200,
                                listOf(
                                    YouTubeInnertubeResolver.ExtractedCandidate(
                                        "https://rr1.googlevideo.com/videoplayback?c=VISIONOS&itag=251",
                                        StreamFormat("opus", 160),
                                    )
                                ),
                            )
                        )
                    }
                    releaseSlowPrimary.await(2, TimeUnit.SECONDS)
                    return YouTubeInnertubeResolver.PlayerOutcome.Failed
                }
            }

            val rescued = YouTubeInnertubeResolver.resolve("hhhhhhhhhh8", region = "US")
            assertTrue("Hedge should fire when primary stalls past delay", hedgeStarted.await(1, TimeUnit.SECONDS))
            releaseSlowPrimary.countDown()
            assertNotNull(rescued)
            assertEquals("Rescued", rescued?.title)
            assertEquals(false, hedgeUsedCookie.get())
            assertEquals(1, visionCalls.get())

            // Fast primary must never trigger the anonymous VISIONOS hedge.
            visionCalls.set(0)
            YouTubeInnertubeResolver.playerExecutorOverride = object : YouTubeInnertubeResolver.PlayerExecutor {
                override fun execute(
                    clientKey: String,
                    supportsCookie: Boolean,
                    requiresPoToken: Boolean,
                    videoId: String,
                    visitorData: String?,
                    country: String,
                    useCookie: Boolean,
                ): YouTubeInnertubeResolver.PlayerOutcome {
                    if (clientKey == "VISIONOS" && !useCookie) visionCalls.incrementAndGet()
                    return YouTubeInnertubeResolver.PlayerOutcome.Success(
                        YouTubeInnertubeResolver.ExtractionResult(
                            "Fast",
                            "Artist",
                            200,
                            listOf(
                                YouTubeInnertubeResolver.ExtractedCandidate(
                                    "https://rr1.googlevideo.com/videoplayback?c=ANDROID_MUSIC&itag=251",
                                    StreamFormat("opus", 160),
                                )
                            ),
                        )
                    )
                }
            }
            val fast = YouTubeInnertubeResolver.resolve("iiiiiiiiii9", region = "US")
            assertEquals("Fast", fast?.title)
            assertEquals(0, visionCalls.get())
        } finally {
            releaseSlowPrimary.countDown()
            YouTubeInnertubeResolver.anonymousHedgeOverride = null
            YouTubeInnertubeResolver.hedgeDelayMsOverride = null
        }
    }

    @Test
    fun shouldQuietlySkipOnTrackError_skipsPerTrackFailuresButStopsWhenOfflineOrAuthExpired() {
        assertTrue(shouldQuietlySkipOnTrackError(true, false, null, 0))
        assertTrue(shouldQuietlySkipOnTrackError(true, false, AudioStreamRepository.StreamFailureReason.PRIVATE, 1))
        assertTrue(shouldQuietlySkipOnTrackError(true, false, AudioStreamRepository.StreamFailureReason.REGIONAL, 2))
        assertTrue(shouldQuietlySkipOnTrackError(true, false, AudioStreamRepository.StreamFailureReason.REGIONAL, 3))
        assertFalse(shouldQuietlySkipOnTrackError(true, false, AudioStreamRepository.StreamFailureReason.PRIVATE, 4))
        assertFalse(shouldQuietlySkipOnTrackError(true, false, AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION, 0))
        assertFalse(shouldQuietlySkipOnTrackError(true, false, AudioStreamRepository.StreamFailureReason.EXTRACT_COOLDOWN, 0))
        assertFalse(shouldQuietlySkipOnTrackError(true, true, null, 0))
        assertFalse(shouldQuietlySkipOnTrackError(true, false, AudioStreamRepository.StreamFailureReason.SESSION_EXPIRED, 0))
        assertFalse(shouldQuietlySkipOnTrackError(true, false, AudioStreamRepository.StreamFailureReason.RATE_LIMITED, 0))
        assertFalse(shouldQuietlySkipOnTrackError(false, false, null, 0))
    }

    @Test
    fun shouldDismissSessionOnTaskRemoved_clearsPausedStoppedAndIdleButKeepsActiveOrAuto() {
        // Paused, stopped, idle, or ended with no Android Auto -> must dismiss notification & Live Activity.
        assertTrue(shouldDismissSessionOnTaskRemoved(false, false, androidx.media3.common.Player.STATE_READY, false))
        assertTrue(shouldDismissSessionOnTaskRemoved(false, false, androidx.media3.common.Player.STATE_IDLE, false))
        assertTrue(shouldDismissSessionOnTaskRemoved(false, true, androidx.media3.common.Player.STATE_ENDED, false))
        assertTrue(shouldDismissSessionOnTaskRemoved(false, true, androidx.media3.common.Player.STATE_IDLE, false))
        // Actively playing/buffering or Android Auto connected -> keep service running.
        assertFalse(shouldDismissSessionOnTaskRemoved(true, true, androidx.media3.common.Player.STATE_READY, false))
        assertFalse(shouldDismissSessionOnTaskRemoved(false, true, androidx.media3.common.Player.STATE_BUFFERING, false))
        assertFalse(shouldDismissSessionOnTaskRemoved(false, false, androidx.media3.common.Player.STATE_READY, true))
    }
}
