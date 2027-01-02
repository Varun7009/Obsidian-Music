package com.varun.obsidian.features.discovery

import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.network.LyricsRepository
import com.varun.obsidian.core.network.NetworkModule
import com.varun.obsidian.core.sources.YouTubeInnertubeResolver
import com.varun.obsidian.features.home.domain.model.HomeTrack
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Keep the evidence until the stream (or Media3) tells us the actual recording length. */
internal data class DiscoveryEvidence(val heat: Heatmap? = null, val lines: List<LyricLine> = emptyList()) {
    fun pick(durationMs: Long): BestPartStart {
        // The stream resolver can substitute a different edit of the same recording.
        val matchingHeat = heat?.takeIf { abs(it.durationMs - durationMs) <= maxOf(4_000L, durationMs / 30L) }
        val timed = if (lines.any { !it.isBackground && it.text.isNotBlank() && it.startTimeMs > durationMs + 4_000L }) {
            emptyList()
        } else lines.asSequence().filter {
            !it.isBackground && it.startTimeMs in 0L until durationMs && it.text.isNotBlank()
        }.sortedBy { it.startTimeMs }.distinctBy { it.startTimeMs }.take(700)
            .map { BestPartLyricLine(it.startTimeMs, it.text) }.toList()
        val selected = BestPart.pick(matchingHeat, timed, durationMs)
        if (selected.source == BestPartStart.Source.LYRICS) {
            // Ignore stutters confined to one phrase. Short repeated hooks still count.
            fun key(line: BestPartLyricLine) = line.text.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
            val block = timed.filter { it.timeMs in selected.startMs..(selected.startMs + 12_000L) }
                .map(::key).filter { it.length >= 4 }.toSet()
            if (timed.none { it.timeMs >= selected.startMs + 15_000L && key(it) in block }) {
                return BestPartStart(BestPart.fallbackMs(durationMs), BestPartStart.Source.FALLBACK)
            }
        }
        return selected
    }

    fun range(durationMs: Long, clipDurationMs: Long = DISCOVER_SAMPLE_MS): LongRange? {
        if (durationMs < clipDurationMs || clipDurationMs <= 0L) return null
        val part = pick(durationMs)
        if (part.source == BestPartStart.Source.FALLBACK) return selectDiscoverySample(durationMs, clipDurationMs)
        val start = part.startMs.coerceIn(0L, durationMs - clipDurationMs)
        return start..(start + clipDurationMs)
    }
}

internal fun discoveryChorus(
    lines: List<LyricLine>,
    durationMs: Long,
    clipDurationMs: Long = DISCOVER_SAMPLE_MS,
): LongRange? {
    val result = DiscoveryEvidence(lines = lines).pick(durationMs)
    return if (result.source == BestPartStart.Source.LYRICS && durationMs >= clipDurationMs) {
        val start = result.startMs.coerceIn(0L, durationMs - clipDurationMs)
        start..(start + clipDurationMs)
    } else null
}

internal class DiscoveryBestPart(
    cacheDir: File,
    private val lyrics: LyricsRepository,
    private val owner: CoroutineScope,
) {
    private val cache = DiscoveryHeatmaps(File(cacheDir, "discover-replay"))
    private val lyricSlots = Semaphore(2)
    private class CachedEvidence(val value: DiscoveryEvidence, val cachedAtMs: Long, val isFallback: Boolean)
    private val recent = object : LinkedHashMap<String, CachedEvidence>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedEvidence>) = size > 24
    }

    suspend fun resolve(track: HomeTrack, maxWaitMs: Long = 6_000L): DiscoveryEvidence = coroutineScope {
        val duration = track.durationSeconds * 1000L
        if (duration in 1 until BestPart.MIN_SONG_MS) return@coroutineScope DiscoveryEvidence()
        val now = System.currentTimeMillis()
        synchronized(recent) {
            recent[track.videoId]?.let { entry ->
                val ttl = if (entry.isFallback) FALLBACK_CACHE_TTL_MS else Long.MAX_VALUE
                if (now - entry.cachedAtMs < ttl) return@coroutineScope entry.value
            }
        }
        val timed = AtomicReference<List<LyricLine>>()
        val completedWords = AtomicReference<List<LyricLine>>()
        val words = owner.async(Dispatchers.IO) {
            withTimeoutOrNull(6_000L) { synced(track, duration, timed) }
                ?.also { completedWords.set(it) }
        }
        val heat = withTimeoutOrNull(maxWaitMs.coerceAtLeast(800L)) { cache.load(track.videoId) }
        // A peak can play without lyrics. Return promptly for playback while letting
        // the in-flight lyrics job populate both LyricsRepository and recent cache for Story Studio.
        val lines = if (heat != null && (duration <= 0 || abs(heat.durationMs - duration) <= 4_000L) &&
            BestPart.peakMs(heat) != null) {
            withTimeoutOrNull(350L) { words.await() }
        } else {
            withTimeoutOrNull(maxWaitMs.coerceAtLeast(800L)) { words.await() }
        }
        val resolvedLines = lines ?: timed.get().orEmpty()
        val evidence = DiscoveryEvidence(heat, resolvedLines)
        val isFallback = duration <= 0L || evidence.pick(duration).source == BestPartStart.Source.FALLBACK
        synchronized(recent) {
            recent[track.videoId] = CachedEvidence(evidence, System.currentTimeMillis(), isFallback)
        }
        if (resolvedLines.isEmpty()) {
            words.invokeOnCompletion {
                val late = completedWords.get() ?: timed.get()
                if (!late.isNullOrEmpty()) {
                    val upgraded = DiscoveryEvidence(heat, late)
                    val fb = duration <= 0L || upgraded.pick(duration).source == BestPartStart.Source.FALLBACK
                    synchronized(recent) {
                        recent[track.videoId] = CachedEvidence(upgraded, System.currentTimeMillis(), fb)
                    }
                }
            }
        }
        evidence
    }

    private companion object {
        const val FALLBACK_CACHE_TTL_MS = 5L * 60L * 1000L
    }

    private suspend fun synced(
        track: HomeTrack, duration: Long, timed: AtomicReference<List<LyricLine>>,
    ): List<LyricLine> {
        val result = CompletableDeferred<List<LyricLine>>()
        // The full player waits for all enabled providers. Discover can use the first
        // timed response, even if another provider is still waiting on blocking I/O.
        val fetch = owner.launch(Dispatchers.IO) {
            try {
                lyricSlots.withPermit {
                    val found = lyrics.getAdvancedLyricsWithProgress(
                        track.title, track.artist, duration, track.videoId,
                        onSourceResult = { _, _, lines ->
                            if (lines != null && lines.count { it.startTimeMs > 0 && !it.isBackground && it.text.isNotBlank() } >= 2 &&
                                (duration <= 0 || lines.none { it.startTimeMs > duration + 4_000L && it.text.isNotBlank() })) {
                                timed.compareAndSet(null, lines)
                                if (BestPart.chorusMs(lines.filterNot { it.isBackground }.sortedBy { it.startTimeMs }
                                        .map { BestPartLyricLine(it.startTimeMs, it.text) }, duration) != null) {
                                    result.complete(lines)
                                }
                            }
                        },
                    )
                    result.complete(timed.get() ?: found)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                result.complete(emptyList())
            }
        }
        fetch.invokeOnCompletion { result.complete(emptyList()) }
        return try { result.await() } finally { fetch.cancel() }
    }
}

/** Cache only the small curve, never the WEB response, lyrics or a guessed start. */
internal class DiscoveryHeatmaps(
    private val directory: File,
    private val request: suspend (String) -> JsonObject? = ::fetchDiscoveryReplay,
) {
    suspend fun load(id: String): Heatmap? {
        if (!AudioStreamRepository.isValidYouTubeVideoId(id) || id != id.trim()) return null
        val file = File(directory, "$id.json")
        val now = System.currentTimeMillis()
        val cached = if (file.isFile) runCatching {
            Json.decodeFromString(Heatmap.serializer(), file.readText())
        }.getOrNull() else null
        val age = now - file.lastModified()
        if (cached != null && age in 0L until 30L * 86_400_000L) return cached
        val response = try {
            withTimeoutOrNull(8_000L) { request(id) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { null } ?: return cached
        val returnedId = (response["currentVideoEndpoint"] as? JsonObject)
            ?.get("watchEndpoint") as? JsonObject
        if ((returnedId?.get("videoId") as? JsonPrimitive)?.contentOrNull?.let { it != id } == true) return cached
        val heat = BestPart.parseHeatmap(response) ?: return cached
        runCatching {
            directory.mkdirs()
            val temp = File.createTempFile("curve", ".tmp", directory)
            try {
                temp.writeText(Json.encodeToString(Heatmap.serializer(), heat))
                temp.renameTo(file)
            } finally { temp.delete() }
            val files = directory.listFiles { f -> f.extension == "json" }.orEmpty()
            if (files.size > 500) files.sortedByDescending { it.lastModified() }.drop(500).forEach { it.delete() }
        }
        return heat
    }
}

private suspend fun fetchDiscoveryReplay(id: String): JsonObject? {
    val locale = Locale.getDefault()
    val body = buildJsonObject {
        putJsonObject("context") {
            putJsonObject("client") {
                put("clientName", "WEB")
                put("clientVersion", MusicService.WEB_CLIENT_VERSION)
                put("hl", locale.language.ifBlank { "en" })
                put("gl", locale.country.ifBlank { "US" })
            }
        }
        put("videoId", id)
    }
    val request = Request.Builder()
        .url("https://www.youtube.com/youtubei/v1/next?prettyPrint=false")
        .header("User-Agent", YouTubeInnertubeResolver.WEB_USER_AGENT)
        .header("Origin", "https://www.youtube.com")
        .header("Referer", "https://www.youtube.com/watch?v=$id")
        .header("X-YouTube-Client-Name", "1")
        .header("X-YouTube-Client-Version", MusicService.WEB_CLIENT_VERSION)
        .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()
    val raw = suspendCancellableCoroutine<String?> { continuation ->
        val call = NetworkModule.sharedClient.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resume(null)
            override fun onResponse(call: Call, response: Response) {
                val maxBytes = 2L * 1024L * 1024L
                val text = runCatching {
                    response.use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val body = resp.body ?: return@use null
                        if (body.contentLength() > maxBytes) return@use null
                        body.source().use { src ->
                            src.request(maxBytes + 1)
                            if (src.buffer.size > maxBytes) null else src.readUtf8()
                        }
                    }
                }.getOrNull()
                continuation.resume(text)
            }
        })
    } ?: return null
    return Json.parseToJsonElement(raw) as? JsonObject
}
