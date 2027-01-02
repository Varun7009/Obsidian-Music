package com.varun.obsidian.core.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.varun.obsidian.core.utils.ObsidianLog
import java.io.IOException
import java.io.InterruptedIOException

internal fun isStreamCancellation(t: Throwable?): Boolean =
    Thread.currentThread().isInterrupted ||
        generateSequence(t) { it.cause }
            .take(12)
            .any {
                it is InterruptedException ||
                    (it is IOException && it.message.equals("Canceled", ignoreCase = true)) ||
                    (it is InterruptedIOException &&
                        it !is java.net.SocketTimeoutException &&
                        it.message?.contains("timeout", ignoreCase = true) != true)
            }

internal fun httpResponseCodeOf(t: Throwable?): Int? =
    generateSequence(t) { it.cause }
        .take(12)
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
        .firstOrNull()
        ?.responseCode

internal fun isNonRetryableHttpStatus(code: Int?): Boolean =
    code == 400 || code == 401 || code == 403 || code == 404 || code == 410

internal fun isTransientBusyHttpStatus(code: Int?): Boolean =
    code == 429 || (code != null && code in 500..599)

internal fun retryAfterDelayMsOf(t: Throwable?, defaultMs: Long = 1_500L): Long =
    retryAfterDelayMs(retryAfterHeaderOf(t), defaultMs)

private fun retryAfterHeaderOf(t: Throwable?): String? {
    val invalid = generateSequence(t) { it.cause }
        .take(12)
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
        .firstOrNull()
    return invalid?.headerFields?.entries
        ?.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
        ?.value
        ?.firstOrNull()
}

internal const val MAX_RETRY_AFTER_DELAY_MS = 120_250L

internal fun retryAfterDelayMs(value: String?, defaultMs: Long): Long {
    val header = value?.trim() ?: return defaultMs
    // Honor provider Retry-After values, bounded so a bogus proxy/VPN header cannot freeze playback for hours.
    header.toLongOrNull()?.let {
        val rawMs = (it.coerceIn(1L, Long.MAX_VALUE / 1000L) * 1000L + 250L)
        return rawMs.coerceAtMost(MAX_RETRY_AFTER_DELAY_MS)
    }
    val date = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US)
    date.isLenient = false
    return runCatching {
        (date.parse(header)!!.time - System.currentTimeMillis()).coerceIn(1_000L, MAX_RETRY_AFTER_DELAY_MS)
    }.getOrDefault(defaultMs)
}

internal fun shouldSkipPassthroughFallback(code: Int?): Boolean =
    isNonRetryableHttpStatus(code) || isTransientBusyHttpStatus(code)

/**
 * Fetches a stream as a run of bounded ranges instead of one open-ended read.
 *
 * Streaming CDNs pace continuous open-ended reads down to real-time playback speed (~15kB/s).
 * Bounded range requests are served at full line-rate (5+ MB/s), allowing deep buffering
 * and preventing underruns/crackling on high-bitrate FLAC and Opus streams.
 */
@UnstableApi
class ChunkedDataSource internal constructor(
    private val upstream: DataSource,
    private val chunkBytes: Long,
    private val subRangeOpener: (DataSpec?, Long, Long) -> Long,
    private val sleepFn: (Long) -> Unit = { Thread.sleep(it) },
    private val maxRangeBytesProvider: (String) -> Long = { Long.MAX_VALUE },
    private val onStreamRefused: ((url: String, statusCode: Int) -> Unit)? = null,
) : DataSource {

    constructor(
        upstream: DataSource,
        chunkBytes: Long,
        maxRangeBytesProvider: (String) -> Long = { Long.MAX_VALUE },
        onStreamRefused: ((url: String, statusCode: Int) -> Unit)? = null,
    ) : this(
        upstream = upstream,
        chunkBytes = chunkBytes,
        subRangeOpener = { base, pos, len ->
            val target = requireNotNull(base).let { spec ->
                if (spec.position == pos && spec.length == len) spec
                else spec.buildUpon().setPosition(pos).setLength(len).build()
            }
            upstream.open(target)
        },
        maxRangeBytesProvider = maxRangeBytesProvider,
        onStreamRefused = onStreamRefused,
    )

    private var baseSpec: DataSpec? = null
    private var sourceUrl: String? = null
    private var baseLength = C.LENGTH_UNSET.toLong()
    private var hostLabel: String? = null
    private var position = 0L
    private var bytesRemaining = 0L
    private var chunkRemaining = 0L
    private var chunkOpen = false
    private var rangeBytes = chunkBytes

    private var passthrough = false

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long = openResolved(
        startPos = dataSpec.position,
        requestedLength = dataSpec.length,
        totalClen = dataSpec.uri.getQueryParameter("clen")?.toLongOrNull(),
        hostLabel = dataSpec.uri.host,
        initialSpec = dataSpec,
    )

    internal fun openResolved(
        startPos: Long,
        requestedLength: Long,
        totalClen: Long?,
        hostLabel: String?,
        initialSpec: DataSpec? = null,
        sourceUrl: String? = initialSpec?.uri?.toString(),
    ): Long {
        baseSpec = initialSpec
        this.sourceUrl = sourceUrl ?: initialSpec?.uri?.toString()
        baseLength = requestedLength
        this.hostLabel = hostLabel
        position = startPos
        passthroughRecoveryAttempts = 0
        lastPassthroughRecoveryPos = -1L

        if (totalClen == null) {
            try {
                val opened = openPassthroughWithRetry(initialSpec, startPos, requestedLength)
                passthrough = true
                chunkOpen = true
                bytesRemaining = if (opened > 0L) opened else C.LENGTH_UNSET.toLong()
                return opened
            } catch (e: Exception) {
                if (!isStreamCancellation(e)) {
                    val urlForReport = sourceUrl
                    val statusCode = httpResponseCodeOf(e)
                    val who = hostLabel ?: "stream"
                    ObsidianLog.w(TAG, "$who refused the stream (HTTP $statusCode): ${e.javaClass.simpleName}")
                    if (statusCode != null) {
                        com.varun.obsidian.core.sources.SourceResolver.reportHostHttpFailure(
                            urlForReport,
                            statusCode,
                        )
                        if (urlForReport != null && isNonRetryableHttpStatus(statusCode)) {
                            onStreamRefused?.invoke(urlForReport, statusCode)
                        }
                    }
                }
                throw e
            }
        }

        passthrough = false
        val end = if (requestedLength == C.LENGTH_UNSET.toLong()) {
            totalClen
        } else {
            minOf(totalClen, position + requestedLength)
        }
        bytesRemaining = (end - position).coerceAtLeast(0L)
        val effectiveMaxChunk = sourceUrl?.let { url ->
            maxRangeBytesProvider(url).takeIf { it > 0L } ?: Long.MAX_VALUE
        } ?: Long.MAX_VALUE
        rangeBytes = minOf(chunkBytes, effectiveMaxChunk)
        if (bytesRemaining > 0) openChunk()
        return bytesRemaining
    }

    private fun sleepInterruptibly(delayMs: Long, interruptedMessage: String) {
        try {
            sleepFn(delayMs)
        } catch (ie: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException(interruptedMessage).apply { initCause(ie) }
        }
    }

    private fun recordMediaRateLimit(error: Throwable) {
        val url = sourceUrl ?: return
        if (com.varun.obsidian.core.sources.YouTubeInnertubeResolver.isYouTubeMediaHost(url)) {
            com.varun.obsidian.core.sources.YouTubeInnertubeResolver.recordPlaybackRateLimit(retryAfterHeaderOf(error))
        }
    }
    private fun openPassthroughWithRetry(spec: DataSpec?, pos: Long, len: Long): Long {
        var remainingSleepBudgetMs = MAX_PASSTHROUGH_RETRY_SLEEP_MS
        for (attempt in 0 until MAX_PASSTHROUGH_OPEN_ATTEMPTS) {
            try {
                val opened = subRangeOpener(spec, pos, len)
                if (pos > 0L) {
                    val contentRange = upstream.responseHeaders.entries
                        .firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
                        ?.value
                        ?.firstOrNull()
                    if (contentRange != null) {
                        val actualStart = contentRange
                            .substringAfter("bytes", "")
                            .trim()
                            .substringBefore('-')
                            .trim()
                            .toLongOrNull()
                        if (actualStart != null && actualStart != pos) {
                            throw IOException("Range mismatch: requested pos=$pos but server returned Content-Range=$contentRange")
                        }
                    }
                }
                return opened
            } catch (e: Exception) {
                runCatching { upstream.close() }
                if (isStreamCancellation(e)) throw e
                val statusCode = httpResponseCodeOf(e)
                if (statusCode == 429) recordMediaRateLimit(e)
                if (statusCode != 429 && attempt < MAX_PASSTHROUGH_OPEN_ATTEMPTS - 1 && isTransientBusyHttpStatus(statusCode)) {
                    val waitMs = retryAfterDelayMsOf(e)
                    if (waitMs <= remainingSleepBudgetMs) {
                        ObsidianLog.i(
                            TAG,
                            "${hostLabel ?: "stream"} returned HTTP $statusCode at pos=$pos; retrying in ${waitMs}ms " +
                                "(attempt ${attempt + 1}/$MAX_PASSTHROUGH_OPEN_ATTEMPTS)",
                        )
                        sleepInterruptibly(waitMs, "Stream open retry interrupted")
                        remainingSleepBudgetMs -= waitMs
                        continue
                    }
                }
                throw e
            }
        }
        error("Unreachable")
    }

    private fun openPassthroughFromPosition(): Boolean {
        val passthroughLength = if (baseLength == C.LENGTH_UNSET.toLong()) {
            C.LENGTH_UNSET.toLong()
        } else {
            bytesRemaining
        }
        return try {
            runCatching { upstream.close() }
            openPassthroughWithRetry(baseSpec, position, passthroughLength)
            passthrough = true
            chunkOpen = true
            true
        } catch (e: Exception) {
            runCatching { upstream.close() }
            if (isStreamCancellation(e) || shouldSkipPassthroughFallback(httpResponseCodeOf(e))) throw e
            ObsidianLog.w(TAG, "passthrough fallback failed at $position for $hostLabel: ${e.message}")
            false
        }
    }

    private fun openChunk() {
        var lastError: Exception? = null
        repeat(2) { attempt ->
            val length = minOf(rangeBytes, bytesRemaining)
            try {
                subRangeOpener(baseSpec, position, length)
                chunkRemaining = length
                chunkOpen = true
                return
            } catch (e: Exception) {
                runCatching { upstream.close() }
                if (isStreamCancellation(e)) throw e
                val statusCode = httpResponseCodeOf(e)
                if (statusCode == 429) recordMediaRateLimit(e)
                val urlStr = this.sourceUrl ?: baseSpec?.uri?.toString()
                if (statusCode != null) {
                    com.varun.obsidian.core.sources.SourceResolver.reportHostHttpFailure(
                        urlStr,
                        statusCode,
                    )
                    if (urlStr != null && isNonRetryableHttpStatus(statusCode)) {
                        onStreamRefused?.invoke(urlStr, statusCode)
                    }
                }
                if (isNonRetryableHttpStatus(statusCode) || statusCode == 429 ||
                    (isTransientBusyHttpStatus(statusCode) && retryAfterDelayMsOf(e, 0L) > 0L)
                ) {
                    ObsidianLog.w(
                        TAG,
                        "range $position-${position + length - 1} rejected (HTTP $statusCode) for $hostLabel",
                    )
                    throw e
                }
                lastError = e
                if (attempt == 0) {
                    rangeBytes = maxOf(rangeBytes / 2L, MIN_CHUNK_BYTES)
                    sleepInterruptibly(RETRY_BACKOFF_MS, "Chunk retry interrupted")
                } else {
                    ObsidianLog.w(
                        TAG,
                        "range $position-${position + length - 1} refused for " +
                            "$hostLabel: ${e.message}",
                    )
                }
            }
        }
        // Range requests may be rejected (HTTP 416) or reset by certain CDN edges;
        // degrade transparently to open-ended streaming from the current byte offset,
        // unless the upstream explicitly refused with 503/429 or a non-retryable HTTP status.
        if (!shouldSkipPassthroughFallback(httpResponseCodeOf(lastError)) && openPassthroughFromPosition()) {
            ObsidianLog.i(TAG, "Recovered via passthrough fallback at $position for $hostLabel")
            return
        }
        throw lastError ?: IOException("Failed to open chunk at $position")
    }

    private fun readPassthrough(buffer: ByteArray, offset: Int, length: Int): Int {
        while (true) {
            val read = try {
                upstream.read(buffer, offset, length)
            } catch (e: IOException) {
                if (httpResponseCodeOf(e) == 429) recordMediaRateLimit(e)
                if (isStreamCancellation(e) || shouldSkipPassthroughFallback(httpResponseCodeOf(e)) || !canAttemptPassthroughRecovery()) {
                    throw e
                }
                if (openPassthroughFromPosition()) {
                    continue
                }
                throw e
            }
            if (read != C.RESULT_END_OF_INPUT) {
                position += read
                if (bytesRemaining > 0L) {
                    bytesRemaining = (bytesRemaining - read).coerceAtLeast(0L)
                }
                return read
            }
            if (bytesRemaining > 0L && canAttemptPassthroughRecovery()) {
                if (openPassthroughFromPosition()) {
                    continue
                }
            }
            if (bytesRemaining > 0L) {
                throw IOException("Upstream ended passthrough stream early with $bytesRemaining bytes remaining at $position")
            }
            return C.RESULT_END_OF_INPUT
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (passthrough) {
            return readPassthrough(buffer, offset, length)
        }
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        repeat(MAX_EMPTY_RANGES) { attempt ->
            if (chunkRemaining == 0L) {
                closeChunk()
                openChunk()
                if (passthrough) {
                    return readPassthrough(buffer, offset, length)
                }
            }
            val read = try {
                upstream.read(buffer, offset, minOf(length.toLong(), chunkRemaining).toInt())
            } catch (e: IOException) {
                if (isStreamCancellation(e)) throw e
                val statusCode = httpResponseCodeOf(e)
                if (statusCode == 429) recordMediaRateLimit(e)
                val urlStr = this.sourceUrl ?: baseSpec?.uri?.toString()
                if (statusCode != null) {
                    com.varun.obsidian.core.sources.SourceResolver.reportHostHttpFailure(
                        urlStr,
                        statusCode,
                    )
                    if (urlStr != null && isNonRetryableHttpStatus(statusCode)) {
                        onStreamRefused?.invoke(urlStr, statusCode)
                    }
                }
                closeChunk()
                if (shouldSkipPassthroughFallback(httpResponseCodeOf(e))) throw e
                if (attempt < MAX_EMPTY_RANGES - 1 && bytesRemaining > 0L) {
                    rangeBytes = maxOf(rangeBytes / 2L, MIN_CHUNK_BYTES)
                    sleepInterruptibly(RETRY_BACKOFF_MS, "Chunk IO recovery interrupted")
                    chunkRemaining = 0L
                    return@repeat
                }
                if (!shouldSkipPassthroughFallback(httpResponseCodeOf(e)) && openPassthroughFromPosition()) {
                    return readPassthrough(buffer, offset, length)
                }
                throw e
            }
            if (read != C.RESULT_END_OF_INPUT) {
                position += read
                chunkRemaining -= read
                bytesRemaining -= read
                return read
            }
            chunkRemaining = 0L
            if (attempt > 0 && bytesRemaining > 0L) {
                rangeBytes = maxOf(rangeBytes / 2L, MIN_CHUNK_BYTES)
                sleepInterruptibly(RETRY_BACKOFF_MS, "Chunk read retry interrupted")
            }
        }
        if (openPassthroughFromPosition()) {
            return readPassthrough(buffer, offset, length)
        }
        throw IOException("Upstream ended chunk early with $bytesRemaining bytes remaining at $position")
    }

    private var passthroughRecoveryAttempts = 0
    private var lastPassthroughRecoveryPos = -1L

    private fun canAttemptPassthroughRecovery(): Boolean {
        if (passthroughRecoveryAttempts >= MAX_PASSTHROUGH_RECOVERIES) return false
        if (passthroughRecoveryAttempts > 0 && position <= lastPassthroughRecoveryPos) return false
        passthroughRecoveryAttempts++
        lastPassthroughRecoveryPos = position
        return true
    }

    private fun closeChunk() {
        if (chunkOpen) {
            upstream.close()
            chunkOpen = false
        }
    }

    override fun getUri(): Uri? = upstream.uri ?: baseSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        closeChunk()
        baseSpec = null
        sourceUrl = null
        bytesRemaining = 0L
        chunkRemaining = 0L
        passthrough = false
        passthroughRecoveryAttempts = 0
        lastPassthroughRecoveryPos = -1L
    }

    private companion object {
        const val TAG = "ChunkedDataSource"
        const val MAX_EMPTY_RANGES = 3
        const val MAX_PASSTHROUGH_RECOVERIES = 4
        const val MAX_PASSTHROUGH_OPEN_ATTEMPTS = 3
        const val MAX_PASSTHROUGH_RETRY_SLEEP_MS = 9_000L
        const val MIN_CHUNK_BYTES = 128L * 1024L
        const val RETRY_BACKOFF_MS = 400L
    }

    class Factory(
        private val upstream: DataSource.Factory,
        private val chunkBytesProvider: () -> Long,
        private val maxRangeBytesProvider: (String) -> Long = { Long.MAX_VALUE },
        private val onStreamRefused: ((url: String, statusCode: Int) -> Unit)? = null,
    ) : DataSource.Factory {
        constructor(upstream: DataSource.Factory, chunkBytes: Long) : this(upstream, { chunkBytes })

        override fun createDataSource(): DataSource =
            ChunkedDataSource(
                upstream = upstream.createDataSource(),
                chunkBytes = chunkBytesProvider(),
                maxRangeBytesProvider = maxRangeBytesProvider,
                onStreamRefused = onStreamRefused,
            )
    }
}
