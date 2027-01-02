package com.varun.obsidian.core.network

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.inject.Singleton

/**
 * Prefers IPv4 addresses before IPv6 while retaining IPv6-only fallback,
 * cushions transient Android `netd` DNS hiccups with a short positive/stale cache,
 * per-host in-flight deduplication, negative cooldown, and falls back to DNS-over-HTTPS
 * (Cloudflare 1.1.1.1 / Google 8.8.8.8 via IP bootstrap) when ISP/carrier DNS fails or sinkholes.
 */
object ObsidianDns : Dns {
    private const val FRESH_TTL_MS = 5 * 60_000L
    private const val STALE_FALLBACK_TTL_MS = 15 * 60_000L
    private const val NEGATIVE_COOLDOWN_MS = 5_000L
    private const val MAX_CACHE_ENTRIES = 128
    private const val DOH_BUDGET_MS = 1_800L
    private const val DOH_FAILURE_COOLDOWN_MS = 60_000L
    @Volatile private var dohSkipUntilMs: Long = 0L

    private val DOH_BOOTSTRAP_IPS = setOf("1.1.1.1", "1.0.0.1", "8.8.8.8", "8.8.4.4")
    private val IPV4_LITERAL_REGEX = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    private val dohClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (hostname !in DOH_BOOTSTRAP_IPS) {
                        throw UnknownHostException("Non-bootstrap DoH host rejected: $hostname")
                    }
                    return listOf(InetAddress.getByName(hostname))
                }
            })
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(3, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
    }

    private data class CacheEntry(
        val addresses: List<InetAddress>,
        val resolvedAtMs: Long,
    )

    private class NetworkCache {
        val positiveCache = ConcurrentHashMap<String, CacheEntry>()
        val negativeUntil = ConcurrentHashMap<String, Long>()
        val inFlightLookups = ConcurrentHashMap<String, CompletableFuture<List<InetAddress>>>()
    }

    @Volatile private var networkCache = NetworkCache()

    fun orderAddresses(addresses: List<InetAddress>): List<InetAddress> {
        if (addresses.size <= 1) return addresses
        val (ipv4, other) = addresses.partition { it is Inet4Address }
        return ipv4 + other
    }

    internal fun clearCache() {
        // Lookups already running on the previous route must not refill the new cache.
        networkCache = NetworkCache()
        dohSkipUntilMs = 0L
    }

    internal fun isPublicInternetHost(hostname: String): Boolean {
        val clean = hostname.trim().lowercase().trimEnd('.')
        if (clean.isEmpty() || clean == "localhost") return false
        if (!clean.contains('.')) return false
        if (IPV4_LITERAL_REGEX.matches(clean) || clean.contains(':')) return false
        return !clean.endsWith(".local") &&
            !clean.endsWith(".lan") &&
            !clean.endsWith(".home") &&
            !clean.endsWith(".internal") &&
            !clean.endsWith(".arpa")
    }

    internal fun isSinkholeResponse(hostname: String, addresses: List<InetAddress>): Boolean {
        if (!isPublicInternetHost(hostname) || addresses.isEmpty()) return false
        return addresses.all { it.isLoopbackAddress || it.isAnyLocalAddress }
    }

    internal fun parseDohJsonAddresses(hostname: String, jsonBody: String): List<InetAddress> {
        if (jsonBody.isBlank()) return emptyList()
        return try {
            val root = JSONObject(jsonBody)
            val answers = root.optJSONArray("Answer") ?: return emptyList()
            val parsed = ArrayList<InetAddress>(answers.length())
            for (i in 0 until answers.length()) {
                val entry = answers.optJSONObject(i) ?: continue
                val recordType = entry.optInt("type", -1)
                if (recordType != 1 && recordType != 28) continue
                val data = entry.optString("data", "").trim()
                if (data.isEmpty()) continue
                val addr = parseLiteralAddress(hostname, data, recordType) ?: continue
                if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isLinkLocalAddress) continue
                parsed.add(addr)
            }
            parsed.distinctBy { it.hostAddress }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun parseLiteralAddress(hostname: String, literal: String, recordType: Int): InetAddress? {
        return when (recordType) {
            1 -> {
                if (!IPV4_LITERAL_REGEX.matches(literal)) return null
                val parts = literal.split('.')
                if (parts.size != 4) return null
                val bytes = ByteArray(4)
                for (i in 0 until 4) {
                    val v = parts[i].toIntOrNull() ?: return null
                    if (v !in 0..255) return null
                    bytes[i] = v.toByte()
                }
                InetAddress.getByAddress(hostname, bytes)
            }
            28 -> {
                if (!literal.contains(':') || literal.any { c ->
                        c !in '0'..'9' && c !in 'a'..'f' && c !in 'A'..'F' && c != ':' && c != '.'
                    }
                ) {
                    return null
                }
                val raw = InetAddress.getByName(literal).address
                InetAddress.getByAddress(hostname, raw)
            }
            else -> null
        }
    }

    internal fun lookupViaDoh(hostname: String, budgetMs: Long = DOH_BUDGET_MS): List<InetAddress> {
        if (!isPublicInternetHost(hostname)) return emptyList()
        val now = System.currentTimeMillis()
        if (now < dohSkipUntilMs) return emptyList()
        val encoded = URLEncoder.encode(hostname, "UTF-8")
        val endpoints = listOf(
            "https://1.1.1.1/dns-query?name=$encoded&type=A",
            "https://8.8.8.8/resolve?name=$encoded&type=A",
            "https://1.0.0.1/dns-query?name=$encoded&type=A",
            "https://1.1.1.1/dns-query?name=$encoded&type=AAAA",
            "https://8.8.8.8/resolve?name=$encoded&type=AAAA",
        )
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs)
        for (url in endpoints) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0L || Thread.currentThread().isInterrupted) break
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/dns-json")
                    .build()
                val call = dohClient.newCall(req)
                call.timeout().timeout(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(900L)), TimeUnit.NANOSECONDS)
                call.execute().use { res ->
                    if (!res.isSuccessful) return@use
                    val body = res.body?.string().orEmpty()
                    val addrs = parseDohJsonAddresses(hostname, body)
                    if (addrs.isNotEmpty()) {
                        dohSkipUntilMs = 0L
                        return addrs
                    }
                }
            } catch (_: Throwable) {
                // Try next DoH endpoint
            }
        }
        dohSkipUntilMs = System.currentTimeMillis() + DOH_FAILURE_COOLDOWN_MS
        return emptyList()
    }

    internal fun lookupWithFallback(
        hostname: String,
        nowMs: Long = System.currentTimeMillis(),
        dohLookup: (String) -> List<InetAddress> = { emptyList() },
        systemLookup: (String) -> List<InetAddress> = { Dns.SYSTEM.lookup(it) },
    ): List<InetAddress> {
        val startedAt = System.nanoTime()
        val cache = networkCache
        val positiveCache = cache.positiveCache
        val negativeUntil = cache.negativeUntil
        val inFlightLookups = cache.inFlightLookups
        val key = hostname.lowercase()
        val cached = positiveCache[key]
        if (cached != null && (nowMs - cached.resolvedAtMs) < FRESH_TTL_MS) {
            return cached.addresses
        }
        val negExpiry = negativeUntil[key]
        if (negExpiry != null && nowMs < negExpiry) {
            if (cached != null && (nowMs - cached.resolvedAtMs) < STALE_FALLBACK_TTL_MS) {
                return cached.addresses
            }
            throw UnknownHostException("DNS temporarily unavailable for $hostname")
        }

        val mine = CompletableFuture<List<InetAddress>>()
        val existing = inFlightLookups.putIfAbsent(key, mine)
        if (existing != null) {
            return try {
                existing.get(DOH_BUDGET_MS + 4_000L, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw UnknownHostException("DNS lookup interrupted for $hostname").apply { initCause(e) }
            } catch (e: TimeoutException) {
                return cached?.takeIf { nowMs - it.resolvedAtMs < STALE_FALLBACK_TTL_MS }?.addresses
                    ?: throw UnknownHostException("DNS lookup timed out for $hostname").apply { initCause(e) }
            } catch (e: ExecutionException) {
                if (cached != null && (nowMs - cached.resolvedAtMs) < STALE_FALLBACK_TTL_MS) {
                    cached.addresses
                } else {
                    throw (e.cause as? UnknownHostException)
                        ?: UnknownHostException("DNS temporarily unavailable for $hostname")
                }
            }
        }

        return try {
            var resolved: List<InetAddress> = emptyList()
            var lastUhe: UnknownHostException? = null
            var sinkholed = false

            try {
                val sysAddrs = systemLookup(hostname)
                if (sysAddrs.isNotEmpty() && !isSinkholeResponse(hostname, sysAddrs)) {
                    resolved = sysAddrs
                } else if (isSinkholeResponse(hostname, sysAddrs)) {
                    sinkholed = true
                }
            } catch (uhe: UnknownHostException) {
                lastUhe = uhe
            }

            if (resolved.isEmpty()) {
                val dohAddrs = runCatching { dohLookup(hostname) }.getOrDefault(emptyList())
                if (dohAddrs.isNotEmpty()) {
                    resolved = dohAddrs
                }
            } else if (resolved.none { it is Inet4Address } &&
                isPublicInternetHost(hostname) &&
                nowMs >= dohSkipUntilMs
            ) {
                // System DNS already returned valid IPv6 addresses; keep any IPv4 supplement quick
                // so a VPN blocking direct DoH never stalls lookups by multiple seconds.
                val dohIpv4 = runCatching {
                    dohLookup(hostname).filterIsInstance<Inet4Address>()
                }.getOrDefault(emptyList())
                if (dohIpv4.isNotEmpty()) {
                    resolved = (dohIpv4 + resolved).distinctBy { it.hostAddress }
                }
            }

            val ordered = orderAddresses(resolved)
            if (ordered.isEmpty()) {
                throw lastUhe ?: UnknownHostException(
                    if (sinkholed) "Sinkholed DNS response and DoH fallback failed for $hostname"
                    else "No addresses for $hostname"
                )
            }

            val entryNow = nowMs + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            if (positiveCache.size >= MAX_CACHE_ENTRIES && !positiveCache.containsKey(key)) {
                positiveCache.entries.removeIf { (_, v) -> (entryNow - v.resolvedAtMs) >= STALE_FALLBACK_TTL_MS }
                if (positiveCache.size >= MAX_CACHE_ENTRIES) {
                    positiveCache.entries.minByOrNull { it.value.resolvedAtMs }?.key?.let(positiveCache::remove)
                }
            }
            positiveCache[key] = CacheEntry(ordered, entryNow)
            negativeUntil.remove(key)
            mine.complete(ordered)
            ordered
        } catch (uhe: UnknownHostException) {
            // Throttle from completion, even if a long lookup outlasted the cooldown.
            val finishedAt = nowMs + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            if (negativeUntil.size >= MAX_CACHE_ENTRIES && !negativeUntil.containsKey(key)) {
                negativeUntil.entries.removeIf { (_, until) -> finishedAt >= until }
                if (negativeUntil.size >= MAX_CACHE_ENTRIES) {
                    negativeUntil.entries.minByOrNull { it.value }?.key?.let(negativeUntil::remove)
                }
            }
            negativeUntil[key] = finishedAt + NEGATIVE_COOLDOWN_MS
            if (cached != null && (finishedAt - cached.resolvedAtMs) < STALE_FALLBACK_TTL_MS) {
                mine.complete(cached.addresses)
                return cached.addresses
            }
            mine.completeExceptionally(uhe)
            throw uhe
        } catch (t: Throwable) {
            mine.completeExceptionally(t)
            throw t
        } finally {
            inFlightLookups.remove(key, mine)
        }
    }

    override fun lookup(hostname: String): List<InetAddress> =
        lookupWithFallback(hostname, dohLookup = ::lookupViaDoh)
}

/**
 * App-wide HTTP client.
 *
 * Previously `UpdateManager` injected a bare `OkHttpClient` that no module provided —
 * the dependency graph was broken (a stale successful build masked it). All callers now
 * share one client: pooled connections, sane timeouts, no per-repository builders.
 */
@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    /**
     * Single process-wide OkHttp client sharing one [ConnectionPool], [okhttp3.Dispatcher],
     * and [ObsidianDns] across Hilt singletons, Media3 streaming, Coil, and standalone resolvers.
     * Callers needing custom timeouts, interceptors, or redirect policies MUST derive from
     * `sharedClient.newBuilder()` rather than calling `OkHttpClient.Builder()` directly.
     */
    val sharedClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(ObsidianDns)
            .dispatcher(
                okhttp3.Dispatcher().apply {
                    maxRequests = 64
                    maxRequestsPerHost = 16
                }
            )
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val registeredPools = java.util.concurrent.CopyOnWriteArraySet<ConnectionPool>()

    fun registerConnectionPool(pool: ConnectionPool) {
        registeredPools.add(pool)
    }

    /** Closes idle sockets across the shared pool and any derived client pools on network/VPN changes. */
    fun evictAllConnectionPools() {
        runCatching { sharedClient.connectionPool.evictAll() }
        registeredPools.forEach { pool -> runCatching { pool.evictAll() } }
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient = sharedClient
}
