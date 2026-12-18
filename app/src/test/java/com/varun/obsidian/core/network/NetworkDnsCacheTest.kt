package com.varun.obsidian.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class NetworkDnsCacheTest {

    @Test
    fun networkChangeDoesNotLetOldLookupsRefillTheCurrentCache() {
        val old = InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1))
        val fresh = InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))
        ObsidianDns.lookupWithFallback("example.org") {
            ObsidianDns.clearCache()
            listOf(old)
        }
        assertEquals(listOf(fresh), ObsidianDns.lookupWithFallback("example.org") { listOf(fresh) })
    }

    @Before
    fun setUp() {
        ObsidianDns.clearCache()
    }

    @Test
    fun obsidianDns_cachesPositiveResultsServesStaleOnTransientOutageAndThrottlesOfflineLookups() {
        val v4 = InetAddress.getByAddress("music.youtube.com", byteArrayOf(142.toByte(), 250.toByte(), 182.toByte(), 14))
        val v6 = InetAddress.getByAddress(
            "music.youtube.com",
            byteArrayOf(0x24, 0x04, 0x68, 0x00, 0x40, 0x07, 0x08, 0x0a, 0, 0, 0, 0, 0, 0, 0x20, 0x0e),
        )

        var lookups = 0
        val t0 = 10_000_000L
        val first = ObsidianDns.lookupWithFallback("music.youtube.com", nowMs = t0) {
            lookups++
            listOf(v6, v4)
        }
        assertEquals(listOf(v4, v6), first)
        assertEquals(1, lookups)

        // Fresh cache hit within 5 min
        val cached = ObsidianDns.lookupWithFallback("music.youtube.com", nowMs = t0 + 60_000L) {
            lookups++
            listOf(v4)
        }
        assertEquals(listOf(v4, v6), cached)
        assertEquals(1, lookups)

        // After fresh TTL (5m+), transient UnknownHostException falls back to stale entry up to 15m
        val stale = ObsidianDns.lookupWithFallback("music.youtube.com", nowMs = t0 + 6 * 60_000L) {
            lookups++
            throw UnknownHostException("netd busy")
        }
        assertEquals(listOf(v4, v6), stale)
        assertEquals(2, lookups)

        // Uncached host failing DNS enters 2s negative cooldown without hammering system lookup
        var offlineLookups = 0
        assertThrows(UnknownHostException::class.java) {
            ObsidianDns.lookupWithFallback("offline.example.com", nowMs = t0) {
                offlineLookups++
                throw UnknownHostException("offline")
            }
        }
        assertThrows(UnknownHostException::class.java) {
            ObsidianDns.lookupWithFallback("offline.example.com", nowMs = t0 + 500L) {
                offlineLookups++
                throw UnknownHostException("offline")
            }
        }
        assertEquals(1, offlineLookups)
    }

    @Test
    fun concurrentOfflineLookupsCoalesceAndDiagnosticBufferThrottlesExactMsStampedes() {
        val t0 = 50_000_000L
        val gate = java.util.concurrent.CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val futures = List(4) {
                pool.submit<Boolean> {
                    try {
                        ObsidianDns.lookupWithFallback("stampede.music.youtube.com", nowMs = t0) {
                            calls.incrementAndGet()
                            gate.await()
                            throw UnknownHostException("Unable to resolve host \"music.youtube.com\"")
                        }
                        false
                    } catch (_: UnknownHostException) {
                        true
                    }
                }
            }
            Thread.sleep(30)
            gate.countDown()
            futures.forEach { assertEquals(true, it.get()) }
            // Singleflight coalescing ensures concurrent threads share one system DNS lookup
            assertEquals(1, calls.get())
        } finally {
            pool.shutdownNow()
        }

        // Verify diagnostic event stampede throttling within 15s offline cooldown
        com.varun.obsidian.core.utils.AppDiagnosticManager.clearEventsForTest()
        val uhe = UnknownHostException("Unable to resolve host \"music.youtube.com\"")
        repeat(20) { offset ->
            com.varun.obsidian.core.utils.AppDiagnosticManager.recordEventAt(
                level = "WARN",
                tag = "Obsidian",
                message = "Operation failed",
                throwable = uhe,
                nowMs = t0 + (offset % 4).toLong()
            )
        }
        assertEquals(1, com.varun.obsidian.core.utils.AppDiagnosticManager.getRecordedEvents().size)
        com.varun.obsidian.core.utils.AppDiagnosticManager.clearEventsForTest()
    }

    @Test
    fun obsidianDns_fallsBackToDohOnSystemFailureOrSinkholeAndParsesDnsJson() {
        val dohV4 = InetAddress.getByAddress("music.youtube.com", byteArrayOf(142.toByte(), 250.toByte(), 72.toByte(), 14))
        val sinkhole = InetAddress.getByAddress("music.youtube.com", byteArrayOf(0, 0, 0, 0))
        val loopback = InetAddress.getByAddress("music.youtube.com", byteArrayOf(127, 0, 0, 1))
        val lan = InetAddress.getByAddress("myserver.local", byteArrayOf(127, 0, 0, 1))
        val t0 = 70_000_000L

        // 1. ISP/system DNS throws UnknownHostException -> DoH resolves and caches
        var dohCalls = 0
        val resolvedFromDoh = ObsidianDns.lookupWithFallback(
            hostname = "blocked.music.youtube.com",
            nowMs = t0,
            dohLookup = {
                dohCalls++
                listOf(dohV4)
            },
        ) {
            throw UnknownHostException("ISP NXDOMAIN")
        }
        assertEquals(listOf(dohV4), resolvedFromDoh)
        assertEquals(1, dohCalls)

        // Cached immediately without re-querying DoH
        val cachedAfterDoh = ObsidianDns.lookupWithFallback(
            hostname = "blocked.music.youtube.com",
            nowMs = t0 + 10_000L,
            dohLookup = {
                dohCalls++
                emptyList()
            },
        ) {
            throw UnknownHostException("should not run")
        }
        assertEquals(listOf(dohV4), cachedAfterDoh)
        assertEquals(1, dohCalls)

        // 2. ISP sinkhole IP (0.0.0.0 / 127.0.0.1) on public host triggers DoH override
        val unpoisoned = ObsidianDns.lookupWithFallback(
            hostname = "poisoned.music.youtube.com",
            nowMs = t0,
            dohLookup = { listOf(dohV4) },
        ) {
            listOf(sinkhole, loopback)
        }
        assertEquals(listOf(dohV4), unpoisoned)

        // 3. Non-public/local host keeps local resolution without triggering DoH override
        val localResult = ObsidianDns.lookupWithFallback(
            hostname = "myserver.local",
            nowMs = t0,
            dohLookup = { throw AssertionError("DoH must not override .local") },
        ) {
            listOf(lan)
        }
        assertEquals(listOf(lan), localResult)

        // 4. DoH JSON parser ignores CNAME/sinkhole records and extracts valid A/AAAA records
        val sampleJson = """
            {
              "Status": 0,
              "Answer": [
                {"name": "music.youtube.com.", "type": 5, "data": "music.l.google.com."},
                {"name": "music.l.google.com.", "type": 1, "data": "0.0.0.0"},
                {"name": "music.l.google.com.", "type": 1, "data": "127.0.0.1"},
                {"name": "music.l.google.com.", "type": 1, "data": "142.250.72.14"},
                {"name": "music.l.google.com.", "type": 28, "data": "2404:6800:4007:80a::200e"}
              ]
            }
        """.trimIndent()
        val parsed = ObsidianDns.parseDohJsonAddresses("music.youtube.com", sampleJson)
        assertEquals(2, parsed.size)
        assertEquals("142.250.72.14", parsed[0].hostAddress)

        // 5. System DNS returning IPv6-only on a public host supplements with DoH IPv4 ahead of IPv6
        val v6Only = InetAddress.getByName("2001:67c:4e8:f004::9")
        val supplemented = ObsidianDns.lookupWithFallback(
            hostname = "music.youtube.com",
            nowMs = t0,
            dohLookup = { listOf(dohV4) },
        ) {
            listOf(v6Only)
        }
        assertEquals(2, supplemented.size)
        org.junit.Assert.assertTrue(supplemented[0] is java.net.Inet4Address)
        assertEquals(dohV4.hostAddress, supplemented[0].hostAddress)
        assertEquals(v6Only.hostAddress, supplemented[1].hostAddress)
    }

    @Test
    fun networkModule_sharedClientReusesSinglePoolDispatcherAndDnsAcrossDerivedBuilders() {
        val root = NetworkModule.sharedClient
        org.junit.Assert.assertSame(root, NetworkModule.provideOkHttpClient())

        val streamDerived = root.newBuilder()
            .callTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()
        val apiDerived = root.newBuilder()
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .build()

        org.junit.Assert.assertSame(root.connectionPool, streamDerived.connectionPool)
        org.junit.Assert.assertSame(root.connectionPool, apiDerived.connectionPool)
        org.junit.Assert.assertSame(root.dispatcher, streamDerived.dispatcher)
        org.junit.Assert.assertSame(root.dispatcher, apiDerived.dispatcher)
        org.junit.Assert.assertSame(ObsidianDns, streamDerived.dns)
        assertEquals(64, root.dispatcher.maxRequests)
        assertEquals(12, root.dispatcher.maxRequestsPerHost)
        assertEquals(0, streamDerived.callTimeoutMillis)
    }
}
