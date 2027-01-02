package com.varun.obsidian.features.discovery

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.varun.obsidian.core.network.NetworkModule
import com.varun.obsidian.core.playback.StreamContainer
import com.varun.obsidian.core.playback.httpResponseCodeOf
import com.varun.obsidian.core.playback.isNonRetryableHttpStatus
import com.varun.obsidian.core.sources.SourceStream
import com.varun.obsidian.core.sources.StreamHealthProber
import com.varun.obsidian.core.sources.YouTubeInnertubeResolver
import com.varun.obsidian.core.utils.ObsidianLog
import java.io.IOException

/**
 * Isolated streaming & recovery engine used ONLY by Discover previews.
 *
 * Intentionally separated from [com.varun.obsidian.core.playback.ObsidianPlaybackService]
 * and [com.varun.obsidian.core.playback.ChunkedDataSource] so Discover can fail fast on
 * HTTP 403/404/410 refusals, immediately exclude bad YouTube clients, and recover with a
 * fresh stream without affecting the main music player's behavior or caches.
 */
@OptIn(UnstableApi::class)
internal object DiscoveryStreamEngine {

    private const val TAG = "DiscoveryStream"
    internal const val MAX_ATTEMPTS = 3
    internal const val CHUNK_BYTES = 512L * 1024L

    /**
     * Bitrate cap for Discover preview resolution:
     * - Attempt 0 uses the lightweight preview cap (160 kbps, or 96 kbps on slow links).
     * - After an HTTP refusal (e.g. YouTube 403 on VISIONOS), drops the cap so Discover
     *   can receive the same reliable fallback / non-YouTube sources as full-track playback.
     */
    internal fun previewCapForAttempt(attempt: Int, low: Boolean, hadHttpRefusal: Boolean): Int? =
        if (hadHttpRefusal && attempt > 0) null
        else if (low) 96
        else 160

    /**
     * Returns true if Discover should fail fast without Media3 repeating the same dead URL.
     */
    internal fun shouldAbortImmediately(statusCode: Int?): Boolean =
        isNonRetryableHttpStatus(statusCode) || statusCode == 429

    /**
     * Builds the client-aligned headers for a Discover stream request.
     */
    internal fun resolveRequestHeaders(source: SourceStream): Map<String, String> {
        val merged = StreamHealthProber.mergeHeadersForProbe(source.url, source.headers)
        if (merged.keys.any { it.equals("User-Agent", ignoreCase = true) }) {
            return merged
        }
        val fallback = YouTubeInnertubeResolver.clientHeadersForStreamUrl(source.url)
        if (fallback.isEmpty()) return merged
        return LinkedHashMap<String, String>(merged.size + fallback.size).apply {
            putAll(fallback)
            putAll(merged)
        }
    }

    /**
     * Creates a Discover-only [DefaultMediaSourceFactory] that:
     * - Sends client-aligned headers for `googlevideo.com` URLs.
     * - Uses fast bounded 512 KB range chunks for progressive HTTP/HTTPS streams.
     * - Immediately reports HTTP 400/401/403/404/410/429 refusals via [onHttpRefused]
     *   and aborts dead-URL retries on the very first refusal so Discover swaps cleanly
     *   to another working client/source instead of stalling or skipping tracks.
     */
    fun createMediaSourceFactory(
        context: Context,
        source: SourceStream,
        onHttpRefused: (url: String, statusCode: Int) -> Unit,
    ): DefaultMediaSourceFactory {
        val headers = resolveRequestHeaders(source)
        val httpFactory = OkHttpDataSource.Factory(NetworkModule.sharedClient)
            .setDefaultRequestProperties(headers)

        val isHttp = source.url.startsWith("https://") || source.url.startsWith("http://")
        val upstreamFactory: DataSource.Factory = if (isHttp && !StreamContainer.isManifest(source.url)) {
            DiscoveryRangeDataSource.Factory(
                upstreamFactory = httpFactory,
                chunkBytes = CHUNK_BYTES,
                maxRangeBytesProvider = YouTubeInnertubeResolver::maxRangeBytesForStreamUrl,
                onHttpRefused = onHttpRefused,
            )
        } else {
            httpFactory
        }

        val loadErrorPolicy = object : DefaultLoadErrorHandlingPolicy() {
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                val code = httpResponseCodeOf(loadErrorInfo.exception)
                if (shouldAbortImmediately(code)) {
                    // Hand control straight back to DiscoveryPreview so it fetches a fresh URL immediately.
                    return C.TIME_UNSET
                }
                if (loadErrorInfo.errorCount > 2) return C.TIME_UNSET
                return super.getRetryDelayMsFor(loadErrorInfo)
            }
        }

        return DefaultMediaSourceFactory(DefaultDataSource.Factory(context, upstreamFactory))
            .setLoadErrorHandlingPolicy(loadErrorPolicy)
    }

    /**
     * Bounded byte-range [DataSource] dedicated to Discover previews.
     * Fails fast on HTTP refusals (400/401/403/404/410/429) without retry storms.
     */
    internal class DiscoveryRangeDataSource internal constructor(
        private val upstream: DataSource,
        private val chunkBytes: Long,
        private val maxRangeBytesProvider: (String) -> Long,
        private val onHttpRefused: (url: String, statusCode: Int) -> Unit,
        private val subRangeOpener: ((DataSpec?, Long, Long) -> Long)? = null,
    ) : DataSource {

        class Factory(
            private val upstreamFactory: DataSource.Factory,
            private val chunkBytes: Long = CHUNK_BYTES,
            private val maxRangeBytesProvider: (String) -> Long = { Long.MAX_VALUE },
            private val onHttpRefused: (url: String, statusCode: Int) -> Unit = { _, _ -> },
        ) : DataSource.Factory {
            override fun createDataSource(): DataSource = DiscoveryRangeDataSource(
                upstream = upstreamFactory.createDataSource(),
                chunkBytes = chunkBytes,
                maxRangeBytesProvider = maxRangeBytesProvider,
                onHttpRefused = onHttpRefused,
            )
        }

        private var baseSpec: DataSpec? = null
        private var sourceUrl: String = ""
        private var hostLabel: String? = null
        private var position = 0L
        private var bytesRemaining = C.LENGTH_UNSET.toLong()
        private var chunkRemaining = 0L
        private var chunkOpen = false
        private var effectiveChunkBytes = chunkBytes

        override fun addTransferListener(transferListener: TransferListener) {
            upstream.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long = openResolved(
            url = dataSpec.uri.toString(),
            host = dataSpec.uri.host,
            startPos = dataSpec.position,
            requestedLength = dataSpec.length,
            totalClen = dataSpec.uri.getQueryParameter("clen")?.toLongOrNull()?.takeIf { it > 0L },
            initialSpec = dataSpec,
        )

        internal fun openResolved(
            url: String,
            host: String?,
            startPos: Long,
            requestedLength: Long,
            totalClen: Long?,
            initialSpec: DataSpec? = null,
        ): Long {
            closeCurrentChunk()
            baseSpec = initialSpec
            sourceUrl = url
            hostLabel = host
            position = startPos
            val hostCap = runCatching { maxRangeBytesProvider(sourceUrl) }
                .getOrDefault(Long.MAX_VALUE)
                .coerceAtLeast(1L)
            effectiveChunkBytes = minOf(chunkBytes, hostCap).coerceAtLeast(1L)

            bytesRemaining = when {
                requestedLength != C.LENGTH_UNSET.toLong() -> requestedLength
                totalClen != null -> (totalClen - position).coerceAtLeast(0L)
                else -> C.LENGTH_UNSET.toLong()
            }
            if (bytesRemaining == 0L) return 0L

            val opened = openNextChunk(isInitialOpen = true)
            if (opened == C.LENGTH_UNSET.toLong() && bytesRemaining == C.LENGTH_UNSET.toLong()) {
                return C.LENGTH_UNSET.toLong()
            }
            return bytesRemaining
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

            if (!chunkOpen || chunkRemaining == 0L) {
                if (openNextChunk(isInitialOpen = false) <= 0L) {
                    return C.RESULT_END_OF_INPUT
                }
            }

            val toRead = if (chunkRemaining != C.LENGTH_UNSET.toLong()) {
                minOf(length.toLong(), chunkRemaining).toInt()
            } else {
                length
            }
            val read = upstream.read(buffer, offset, toRead)
            if (read == C.RESULT_END_OF_INPUT) {
                closeCurrentChunk()
                if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
                // Try opening the next range cleanly if total length wasn't reached yet.
                if (bytesRemaining == C.LENGTH_UNSET.toLong()) return C.RESULT_END_OF_INPUT
                if (openNextChunk(isInitialOpen = false) <= 0L) return C.RESULT_END_OF_INPUT
                val nextToRead = if (chunkRemaining != C.LENGTH_UNSET.toLong()) {
                    minOf(length.toLong(), chunkRemaining).toInt()
                } else {
                    length
                }
                val retryRead = upstream.read(buffer, offset, nextToRead)
                if (retryRead <= 0) return C.RESULT_END_OF_INPUT
                advance(retryRead)
                return retryRead
            }
            if (read > 0) advance(read)
            return read
        }

        override fun getUri(): Uri? = upstream.uri ?: baseSpec?.uri

        override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

        override fun close() {
            closeCurrentChunk()
            baseSpec = null
            sourceUrl = ""
        }

        private fun advance(count: Int) {
            position += count
            if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                bytesRemaining = (bytesRemaining - count).coerceAtLeast(0L)
            }
            if (chunkRemaining != C.LENGTH_UNSET.toLong()) {
                chunkRemaining = (chunkRemaining - count).coerceAtLeast(0L)
            }
        }

        private fun openNextChunk(isInitialOpen: Boolean): Long {
            closeCurrentChunk()
            if (bytesRemaining == 0L) return 0L

            val requestLen = if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                minOf(effectiveChunkBytes, bytesRemaining)
            } else {
                effectiveChunkBytes
            }
            val opener = subRangeOpener
            if (opener == null && baseSpec == null) return C.RESULT_END_OF_INPUT.toLong()

            try {
                val len = if (opener != null) {
                    opener(baseSpec, position, requestLen)
                } else {
                    val spec = requireNotNull(baseSpec)
                    val chunkSpec = spec.buildUpon()
                        .setPosition(position)
                        .setLength(requestLen)
                        .build()
                    upstream.open(chunkSpec)
                }
                chunkOpen = true
                chunkRemaining = if (len != C.LENGTH_UNSET.toLong()) len else requestLen
                if (isInitialOpen && bytesRemaining == C.LENGTH_UNSET.toLong()) {
                    parseContentRangeTotal(upstream.responseHeaders)?.let { total ->
                        bytesRemaining = (total - position).coerceAtLeast(0L)
                    }
                }
                return chunkRemaining
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                val code = e.responseCode
                if (shouldAbortImmediately(code)) {
                    ObsidianLog.w(TAG, "Discover stream refused (HTTP $code) for $hostLabel; switching source")
                    onHttpRefused(sourceUrl, code)
                    throw e
                }
                throw e
            } catch (e: IOException) {
                val code = httpResponseCodeOf(e)
                if (shouldAbortImmediately(code) && code != null) {
                    ObsidianLog.w(TAG, "Discover stream refused (HTTP $code) for $hostLabel; switching source")
                    onHttpRefused(sourceUrl, code)
                }
                throw e
            }
        }

        private fun parseContentRangeTotal(headers: Map<String, List<String>>): Long? {
            val raw = headers.entries
                .firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
                ?.value
                ?.firstOrNull()
                ?: return null
            val slash = raw.lastIndexOf('/')
            if (slash < 0 || slash + 1 >= raw.length) return null
            return raw.substring(slash + 1).trim().toLongOrNull()?.takeIf { it > 0L }
        }

        private fun closeCurrentChunk() {
            if (!chunkOpen) return
            chunkOpen = false
            chunkRemaining = 0L
            runCatching { upstream.close() }
        }
    }
}
