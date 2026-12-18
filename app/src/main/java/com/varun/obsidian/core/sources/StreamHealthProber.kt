package com.varun.obsidian.core.sources

import com.varun.obsidian.core.network.NetworkModule
import com.varun.obsidian.core.utils.ObsidianLog
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Verifies resolved media URLs with a bounded Range request before handing them
 * to ExoPlayer or storing them in the URL cache.
 *
 * Uses [NetworkModule.sharedClient] so DNS resolution, IPv4-first ordering, and
 * connection pooling match actual playback fetches.
 */
object StreamHealthProber {

    private const val TAG = "StreamProber"
    private const val PROBE_TIMEOUT_SECONDS = 5L
    private const val AUTH_BOUNDARY_BYTES = 1024L * 1024L
    private const val PROBE_READ_BYTES = 16L * 1024L
    private val REFUSAL_STATUSES = setOf(401, 403, 404, 410)

    enum class Verdict {
        OK,
        REFUSED,
        UNREACHABLE,
    }

    @Volatile
    internal var enabled: Boolean = true

    private val probeClient: OkHttpClient by lazy {
        NetworkModule.sharedClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun probe(
        url: String,
        headers: Map<String, String> = emptyMap(),
        isHls: Boolean = false,
        allowVideoMime: Boolean = false,
    ): Verdict {
        if (!enabled) return Verdict.OK
        val parsed = url.toHttpUrlOrNull() ?: return Verdict.REFUSED
        if (parsed.scheme != "http" && parsed.scheme != "https") return Verdict.OK

        val effectiveHeaders = mergeHeadersForProbe(url, headers)
        val reqBuilder = Request.Builder().url(parsed)
        effectiveHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }

        val clen = parsed.queryParameter("clen")?.toLongOrNull()
        if (!isHls) {
            val start = if (clen != null && clen > AUTH_BOUNDARY_BYTES + PROBE_READ_BYTES) {
                AUTH_BOUNDARY_BYTES
            } else {
                0L
            }
            val maxWindow = YouTubeInnertubeResolver.maxRangeBytesForStreamUrl(url)
            val rangeHeader = when {
                maxWindow != Long.MAX_VALUE -> {
                    val end = minOf(start + maxWindow, clen ?: Long.MAX_VALUE) - 1L
                    "bytes=$start-$end"
                }
                clen != null && clen > start -> "bytes=$start-${clen - 1L}"
                else -> "bytes=$start-"
            }
            reqBuilder.header("Range", rangeHeader)
        }

        return try {
            probeClient.newCall(reqBuilder.build()).execute().use { resp ->
                val code = resp.code
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (code in REFUSAL_STATUSES) {
                    ObsidianLog.w(TAG, "Probe refused HTTP $code for host=${parsed.host} c=${parsed.queryParameter("c")} itag=${parsed.queryParameter("itag")}")
                    return Verdict.REFUSED
                }
                if (code !in 200..299 && code != 416) {
                    ObsidianLog.w(TAG, "Probe unreachable HTTP $code for host=${parsed.host}")
                    return Verdict.UNREACHABLE
                }

                val validMime = if (isHls) {
                    contentType.contains("mpegurl") ||
                        contentType.contains("m3u8") ||
                        contentType.startsWith("text/") ||
                        contentType.startsWith("application/")
                } else {
                    contentType.startsWith("audio/") ||
                        (allowVideoMime && contentType.startsWith("video/")) ||
                        contentType.contains("octet-stream")
                }
                if (contentType.isNotEmpty() && !validMime) {
                    ObsidianLog.w(TAG, "Probe rejected non-audio content-type '$contentType' for host=${parsed.host}")
                    return Verdict.REFUSED
                }

                if (!isHls) {
                    val remaining = if (clen != null) {
                        val start = if (clen > AUTH_BOUNDARY_BYTES + PROBE_READ_BYTES) AUTH_BOUNDARY_BYTES else 0L
                        (clen - start).coerceAtLeast(1L)
                    } else {
                        PROBE_READ_BYTES
                    }
                    val bytesNeeded = minOf(PROBE_READ_BYTES, remaining)
                    val gotBytes = resp.body?.source()?.request(bytesNeeded) == true
                    if (!gotBytes) {
                        ObsidianLog.w(TAG, "Probe stalled before reading ${bytesNeeded}B from host=${parsed.host}")
                        return Verdict.UNREACHABLE
                    }
                }
                Verdict.OK
            }
        } catch (e: Exception) {
            ObsidianLog.w(TAG, "Probe exception for host=${parsed.host}: ${ObsidianLog.describe(e)}")
            Verdict.UNREACHABLE
        }
    }

    internal fun mergeHeadersForProbe(url: String, explicitHeaders: Map<String, String>): Map<String, String> {
        val inferred = YouTubeInnertubeResolver.clientHeadersForStreamUrl(url)
        if (inferred.isEmpty() && explicitHeaders.isEmpty()) return emptyMap()
        val merged = LinkedHashMap<String, String>()
        inferred.forEach { (k, v) -> merged[k] = v }
        explicitHeaders.forEach { (k, v) ->
            val existingKey = merged.keys.firstOrNull { it.equals(k, ignoreCase = true) }
            if (existingKey != null && existingKey != k) {
                merged.remove(existingKey)
            }
            merged[k] = v
        }
        return merged
    }
}
