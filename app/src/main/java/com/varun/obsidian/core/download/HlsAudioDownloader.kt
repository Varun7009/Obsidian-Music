package com.varun.obsidian.core.download

import kotlinx.coroutines.delay
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Pure-Kotlin HLS (`.m3u8`) playlist parser & sequential segment downloader used strictly
 * as a fallback for offline downloads when YouTube serves only a manifest instead of a
 * progressive single-file stream.
 */
internal object HlsAudioDownloader {

    sealed interface ParsedPlaylist {
        data class Master(val variantUrl: String) : ParsedPlaylist
        data class Media(val initSegmentUrl: String?, val segmentUrls: List<String>) : ParsedPlaylist
        data class Unsupported(val reason: String) : ParsedPlaylist
    }

    data class TransferResult(
        val success: Boolean,
        val bytesWritten: Long = 0L,
        val segmentsDownloaded: Int = 0,
        val refusedStatusCode: Int = 0,
        val errorMessage: String? = null,
    )

    private val BANDWIDTH_REGEX = Regex("""BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)
    private val URI_ATTR_REGEX = Regex("""URI="([^"]+)"""", RegexOption.IGNORE_CASE)
    private val TYPE_AUDIO_REGEX = Regex("""TYPE=AUDIO""", RegexOption.IGNORE_CASE)
    private val METHOD_REGEX = Regex("""METHOD=([A-Z0-9-]+)""", RegexOption.IGNORE_CASE)

    private fun resolveUrl(baseUrl: String, reference: String): String? {
        val clean = reference.trim()
        if (clean.isEmpty()) return null
        if (clean.startsWith("https://", true) || clean.startsWith("http://", true)) return clean
        return baseUrl.toHttpUrlOrNull()?.resolve(clean)?.toString()
    }

    fun parseManifest(baseUrl: String, body: String): ParsedPlaylist {
        val lines = body.lineSequence()
            .map { it.trim().removePrefix("\uFEFF") }
            .filter { it.isNotEmpty() }
            .toList()
        if (lines.isEmpty() || lines.none { it.startsWith("#EXTM3U", ignoreCase = true) }) {
            return ParsedPlaylist.Unsupported("Not an HLS playlist")
        }

        // Check for encrypted media segments we cannot decrypt cleanly.
        for (line in lines) {
            if (line.startsWith("#EXT-X-KEY:", ignoreCase = true)) {
                val method = METHOD_REGEX.find(line)?.groupValues?.getOrNull(1)?.uppercase() ?: "NONE"
                if (method != "NONE") {
                    return ParsedPlaylist.Unsupported("Encrypted HLS stream ($method)")
                }
            }
        }

        // Master playlist: prefer dedicated audio rendition URI, otherwise highest-bandwidth variant.
        val audioRenditions = mutableListOf<String>()
        val variants = mutableListOf<Pair<Long, String>>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-MEDIA:", ignoreCase = true) && TYPE_AUDIO_REGEX.containsMatchIn(line)) {
                URI_ATTR_REGEX.find(line)?.groupValues?.getOrNull(1)?.let { ref ->
                    resolveUrl(baseUrl, ref)?.let(audioRenditions::add)
                }
            } else if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
                val bw = BANDWIDTH_REGEX.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                val nextUriLine = lines.drop(i + 1).firstOrNull { !it.startsWith("#") }
                if (nextUriLine != null) {
                    resolveUrl(baseUrl, nextUriLine)?.let { resolved -> variants.add(bw to resolved) }
                }
            }
            i++
        }
        if (audioRenditions.isNotEmpty()) {
            return ParsedPlaylist.Master(audioRenditions.first())
        }
        if (variants.isNotEmpty()) {
            return ParsedPlaylist.Master(variants.maxBy { it.first }.second)
        }

        // Media playlist: optional fMP4 init map + ordered segments.
        var initSegment: String? = null
        val segments = mutableListOf<String>()
        for (line in lines) {
            if (line.startsWith("#EXT-X-MAP:", ignoreCase = true)) {
                URI_ATTR_REGEX.find(line)?.groupValues?.getOrNull(1)?.let { ref ->
                    initSegment = resolveUrl(baseUrl, ref)
                }
            } else if (!line.startsWith("#")) {
                resolveUrl(baseUrl, line)?.let(segments::add)
            }
        }
        if (segments.isEmpty()) {
            return ParsedPlaylist.Unsupported("HLS playlist has no segments")
        }
        return ParsedPlaylist.Media(initSegmentUrl = initSegment, segmentUrls = segments)
    }

    suspend fun downloadToFile(
        client: OkHttpClient,
        manifestUrl: String,
        headers: Map<String, String>,
        outputFile: File,
        userAgent: String,
        isAllowedNow: () -> Boolean,
        ensureActive: () -> Unit,
        onCallCreated: (Call?) -> Unit,
        onProgress: suspend (Float) -> Unit,
        maxHops: Int = 2,
        segmentRetries: Int = 3,
    ): TransferResult {
        var currentUrl = manifestUrl
        var media: ParsedPlaylist.Media? = null

        for (hop in 0..maxHops) {
            ensureActive()
            if (!isAllowedNow()) {
                return TransferResult(success = false, errorMessage = "Wi-Fi only")
            }
            val manifestBody = fetchText(client, currentUrl, headers, userAgent, onCallCreated)
                ?: return TransferResult(success = false, errorMessage = "Could not fetch HLS manifest")
            if (manifestBody.refusedCode > 0) {
                return TransferResult(
                    success = false,
                    refusedStatusCode = manifestBody.refusedCode,
                    errorMessage = "HLS manifest refused (HTTP ${manifestBody.refusedCode})",
                )
            }
            when (val parsed = parseManifest(currentUrl, manifestBody.text.orEmpty())) {
                is ParsedPlaylist.Master -> currentUrl = parsed.variantUrl
                is ParsedPlaylist.Media -> {
                    media = parsed
                    break
                }
                is ParsedPlaylist.Unsupported -> {
                    return TransferResult(success = false, errorMessage = parsed.reason)
                }
            }
        }

        val resolvedMedia = media ?: return TransferResult(success = false, errorMessage = "Too many HLS redirects")
        val allUrls = buildList {
            resolvedMedia.initSegmentUrl?.let(::add)
            addAll(resolvedMedia.segmentUrls)
        }
        var totalBytes = 0L
        var lastReported = 0f
        var lastReportAt = 0L

        try {
            BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
                val buffer = ByteArray(64 * 1024)
                for ((index, segUrl) in allUrls.withIndex()) {
                    ensureActive()
                    if (!isAllowedNow()) {
                        return TransferResult(success = false, errorMessage = "Wi-Fi only")
                    }
                    var segDone = false
                    var lastErr: String? = null
                    var refusedCode = 0
                    for (attempt in 1..segmentRetries) {
                        ensureActive()
                        if (!isAllowedNow()) {
                            return TransferResult(success = false, errorMessage = "Wi-Fi only")
                        }
                        val req = buildRequest(segUrl, headers, userAgent)
                        val call = client.newCall(req)
                        onCallCreated(call)
                        try {
                            call.execute().use { resp ->
                                if (!resp.isSuccessful || resp.body == null) {
                                    if (DownloadManager.isRefusalStatus(resp.code)) {
                                        refusedCode = resp.code
                                    }
                                    throw IOException("HLS segment HTTP ${resp.code}")
                                }
                                val stream = resp.body!!.byteStream()
                                val segTemp = java.io.ByteArrayOutputStream()
                                var read = stream.read(buffer)
                                while (read >= 0) {
                                    ensureActive()
                                    if (!isAllowedNow()) return TransferResult(success = false, errorMessage = "Wi-Fi only")
                                    segTemp.write(buffer, 0, read)
                                    read = stream.read(buffer)
                                }
                                val bytes = segTemp.toByteArray()
                                if (bytes.isEmpty()) {
                                    throw IOException("Empty HLS segment")
                                }
                                out.write(bytes)
                                totalBytes += bytes.size
                                segDone = true
                            }
                        } catch (e: IOException) {
                            lastErr = e.message
                            if (refusedCode > 0) break
                            if (attempt < segmentRetries) {
                                delay(DownloadQueueManager.retryDelayMs(attempt))
                            }
                        } finally {
                            onCallCreated(null)
                        }
                        if (segDone) break
                    }
                    if (!segDone) {
                        return TransferResult(
                            success = false,
                            bytesWritten = totalBytes,
                            segmentsDownloaded = index,
                            refusedStatusCode = refusedCode,
                            errorMessage = lastErr ?: "HLS segment download failed",
                        )
                    }
                    val now = System.currentTimeMillis()
                    val ratio = ((index + 1).toFloat() / allUrls.size.toFloat()).coerceIn(0.01f, 0.95f)
                    if (ratio - lastReported >= 0.05f || now - lastReportAt >= 900L || index == allUrls.lastIndex) {
                        onProgress(ratio)
                        lastReported = ratio
                        lastReportAt = now
                    }
                }
                out.flush()
            }
        } catch (e: IOException) {
            return TransferResult(
                success = false,
                bytesWritten = totalBytes,
                errorMessage = e.message ?: "HLS write error",
            )
        }

        return TransferResult(
            success = totalBytes > 0L,
            bytesWritten = totalBytes,
            segmentsDownloaded = allUrls.size,
        )
    }

    private data class TextFetchResult(val text: String? = null, val refusedCode: Int = 0)

    private fun fetchText(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        userAgent: String,
        onCallCreated: (Call?) -> Unit,
    ): TextFetchResult? {
        val call = client.newCall(buildRequest(url, headers, userAgent))
        onCallCreated(call)
        return try {
            call.execute().use { resp ->
                if (!resp.isSuccessful || resp.body == null) {
                    if (DownloadManager.isRefusalStatus(resp.code)) {
                        return TextFetchResult(refusedCode = resp.code)
                    }
                    return null
                }
                TextFetchResult(text = resp.body!!.string())
            }
        } catch (_: IOException) {
            null
        } finally {
            onCallCreated(null)
        }
    }

    private fun buildRequest(url: String, headers: Map<String, String>, userAgent: String): Request {
        val builder = Request.Builder().url(url)
        val merged = com.varun.obsidian.core.sources.StreamHealthProber.mergeHeadersForProbe(url, headers)
        merged.forEach { (name, value) -> builder.header(name, value) }
        if (merged.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            builder.header("User-Agent", userAgent)
        }
        builder.header("Accept", "*/*")
        return builder.build()
    }
}
