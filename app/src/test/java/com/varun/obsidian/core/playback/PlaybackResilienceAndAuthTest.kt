package com.varun.obsidian.core.playback

import com.varun.obsidian.core.data.local.UserAccountManager
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.data.repository.GlobalBotBreaker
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
        YouTubeInnertubeResolver.poTokenAvailabilityProvider = { true }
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
            assertEquals("RATE_LIMITED", resolver.resolve("lmnopqrstuv")?.blockedStatus)
            assertEquals(1, requests.get())
            fakeNetwork = "other-network"
            resolver.onNetworkChanged()
            fakeNowMs += 60_000L
            assertEquals("RATE_LIMITED", resolver.resolve("lmnopqrstuv")?.blockedStatus)
            assertEquals(1, requests.get())
            fakeNowMs += 251L
            assertEquals("RATE_LIMITED", resolver.resolve("lmnopqrstuv")?.blockedStatus)
            assertEquals(2, requests.get())
        } finally {
            resolver.playbackRequestCooldown = saved
        }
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
    fun signedInOrdering_putsCookieClientsFirst_handlesPoTokenFailure_andNeverLeavesZeroCookieClients() {
        val cookieClients = setOf("ANDROID_MUSIC", "WEB_REMIX", "TVHTML5", "ANDROID", "WEB")
        val anonClients = setOf("VISIONOS", "IOS", "ANDROID_VR")

        // Even if VISIONOS was preferred earlier, signed-in ordering keeps all cookie clients first.
        val orderWithPot = YouTubeInnertubeResolver.orderedClientKeysForTest(
            hasSession = true,
            prioritizeAuth = true,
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
            prioritizeAuth = true,
            poTokenAvailable = false,
            nowMs = fakeNowMs,
        )
        assertEquals(listOf("ANDROID_MUSIC", "TVHTML5", "ANDROID", "VISIONOS", "IOS", "ANDROID_VR"), orderWithoutPot)

        // Even if every cookie client is cooled down or PoToken unavailable, signed-in users keep >= 1 cookie client.
        val recoveredOrder = YouTubeInnertubeResolver.orderedClientKeysForTest(
            hasSession = true,
            prioritizeAuth = true,
            poTokenAvailable = false,
            cooledDownKeys = cookieClients,
            nowMs = fakeNowMs,
        )
        assertTrue("Signed-in resolve must retain at least one cookie-supporting client", recoveredOrder.any { it in cookieClients })
        assertTrue(recoveredOrder.first() in cookieClients)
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
        // Each client runs only once (no useCookie=true -> useCookie=false duplicate traffic).
        assertEquals(callsSong1.size, callsSong1.distinct().size)
        assertTrue(callsSong1.indexOf("ANDROID_MUSIC:true") >= 0)
        assertTrue(callsSong1.indexOf("ANDROID_VR:false") > callsSong1.indexOf("WEB:true"))

        // Second song on the same network skips most cooled-down clients rather than retrying all 8.
        callsSong1.clear()
        val r2 = YouTubeInnertubeResolver.resolve("bbbbbbbbbb2", region = "US")
        assertNotNull(r2)
        assertTrue("Second song should only probe cooled-down minimum instead of all 8", callsSong1.size <= 2)

        // Network switch resets cooldowns cleanly on the new route.
        fakeNetwork = "cell-2"
        YouTubeInnertubeResolver.onNetworkChanged()
        callsSong1.clear()
        YouTubeInnertubeResolver.resolve("cccccccccc3", region = "US")
        assertEquals(8, callsSong1.size)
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
    fun globalBotBreaker_requiresTwoDistinctVideos_escalatesHalfOpen_andAllowsOneNewPipePerWindow() {
        var now = 10_000L
        val breaker = GlobalBotBreaker(clockMs = { now })

        // Same video failing twice or unrelated errors (PRIVATE / EXTRACT_COOLDOWN / LOGIN_REQUIRED) must NOT open breaker.
        breaker.recordFailure("v1", AudioStreamRepository.StreamFailureReason.PRIVATE, false)
        breaker.recordFailure("v2", AudioStreamRepository.StreamFailureReason.LOGIN_REQUIRED, false)
        breaker.recordFailure("v1", AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION, false)
        breaker.recordFailure("v1", AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION, false)
        assertEquals(GlobalBotBreaker.State.CLOSED, breaker.state())

        // Window 0 allows one NewPipe fallback on bot-check before skipping the second track.
        assertTrue(breaker.tryConsumeNewPipeBotFallback())
        assertFalse(breaker.tryConsumeNewPipeBotFallback())

        // Second distinct video with BOT_VERIFICATION opens Stage 1 (30s).
        breaker.recordFailure("v2", AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION, false)
        assertEquals(GlobalBotBreaker.State.OPEN, breaker.state())
        assertEquals(1, breaker.stage())
        assertEquals(30_000L, breaker.remainingWaitMs())
        assertTrue(breaker.isBackgroundPaused())

        // While OPEN (< 30s), both user and background resolves are blocked cleanly with remaining wait.
        val blockedUser = breaker.acquirePermission("v3", isUserInitiated = true)
        assertTrue(blockedUser is GlobalBotBreaker.Permission.Blocked)
        assertEquals(30_000L, (blockedUser as GlobalBotBreaker.Permission.Blocked).remainingMs)

        // Advance past 30s -> transitions to HALF_OPEN: background paused, strictly ONE user probe allowed.
        now += 30_000L
        assertEquals(GlobalBotBreaker.State.HALF_OPEN, breaker.state())
        assertTrue(breaker.isBackgroundPaused())
        assertTrue(breaker.acquirePermission("v3", isUserInitiated = false) is GlobalBotBreaker.Permission.Blocked)

        val probe1 = breaker.acquirePermission("v3", isUserInitiated = true)
        assertEquals(GlobalBotBreaker.Permission.Allowed(isHalfOpenProbe = true), probe1)
        // Different track cannot start a second concurrent probe while v3 probe is running.
        assertTrue(breaker.acquirePermission("v4", isUserInitiated = true) is GlobalBotBreaker.Permission.Blocked)
        // New breaker window grants 1 NewPipe attempt during the probe.
        assertTrue(breaker.tryConsumeNewPipeBotFallback())
        assertFalse(breaker.tryConsumeNewPipeBotFallback())

        // Probe failure escalates immediately to Stage 2 (2m = 120_000ms).
        breaker.recordFailure("v3", AudioStreamRepository.StreamFailureReason.RATE_LIMITED, fromHalfOpenProbe = true)
        assertEquals(GlobalBotBreaker.State.OPEN, breaker.state())
        assertEquals(2, breaker.stage())
        assertEquals(120_000L, breaker.remainingWaitMs())

        // Advance past 2m -> probe fails -> escalates to Stage 3 (10m = 600_000ms).
        now += 120_000L
        assertEquals(GlobalBotBreaker.Permission.Allowed(isHalfOpenProbe = true), breaker.acquirePermission("v5", isUserInitiated = true))
        breaker.recordFailure("v5", AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION, fromHalfOpenProbe = true)
        assertEquals(3, breaker.stage())
        assertEquals(600_000L, breaker.remainingWaitMs())

        // Success on half-open probe resets stage back to 0 (CLOSED) and unpauses background resolves.
        now += 600_000L
        assertEquals(GlobalBotBreaker.Permission.Allowed(isHalfOpenProbe = true), breaker.acquirePermission("v6", isUserInitiated = true))
        breaker.recordSuccess()
        assertEquals(GlobalBotBreaker.State.CLOSED, breaker.state())
        assertEquals(0, breaker.stage())
        assertFalse(breaker.isBackgroundPaused())
    }

    @Test
    fun botMessages_differentiateSignedOut_signedInWithRemainingWait_andExpiredSession() {
        val signedOutPreBreaker = AudioStreamRepository.formatUserMessageFor(
            reason = AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION,
            isSignedIn = false,
            needsRelogin = false,
            remainingWaitMs = 0L,
        )
        assertTrue(signedOutPreBreaker.contains("Sign in to YouTube"))
        assertFalse(signedOutPreBreaker.contains("shortly"))

        val signedOutDuringBreaker = AudioStreamRepository.formatUserMessageFor(
            reason = AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION,
            isSignedIn = false,
            needsRelogin = false,
            remainingWaitMs = 28_000L,
        )
        assertTrue(signedOutDuringBreaker.contains("Sign in to YouTube"))
        assertTrue(signedOutDuringBreaker.contains("28s"))

        val signedInDuringBreaker = AudioStreamRepository.formatUserMessageFor(
            reason = AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION,
            isSignedIn = true,
            needsRelogin = false,
            remainingWaitMs = 105_000L,
        )
        assertTrue(signedInDuringBreaker.contains("1m 45s"))
        assertFalse(signedInDuringBreaker.contains("Sign in"))

        val signedInPreBreaker = AudioStreamRepository.formatUserMessageFor(
            reason = AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION,
            isSignedIn = true,
            needsRelogin = false,
            remainingWaitMs = 0L,
        )
        assertTrue(signedInPreBreaker.contains("Try again shortly"))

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
        assertTrue(shouldQuietlySkipOnTrackError(true, false, AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION, 1))
        assertTrue(shouldQuietlySkipOnTrackError(true, false, AudioStreamRepository.StreamFailureReason.EXTRACT_COOLDOWN, 2))
        assertFalse(shouldQuietlySkipOnTrackError(true, false, AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION, 3))
        assertFalse(shouldQuietlySkipOnTrackError(true, true, null, 0))
        assertFalse(shouldQuietlySkipOnTrackError(true, false, AudioStreamRepository.StreamFailureReason.SESSION_EXPIRED, 0))
        assertFalse(shouldQuietlySkipOnTrackError(true, false, AudioStreamRepository.StreamFailureReason.RATE_LIMITED, 0))
        assertFalse(shouldQuietlySkipOnTrackError(false, false, null, 0))
    }
}
