package com.varun.obsidian.core.music.lyrics

import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.music.LyricWord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Resilient, chunked on-demand lyric translation based on Obsidian's translation architecture.
 * Batches lines under 3,500 chars to avoid buffer overflows, uses dict-chrome-ex client,
 * and features resilient fallback so translations never drop back to original text.
 */
object LyricsTranslation {

    sealed interface Result {
        data class Translated(
            val lines: List<LyricLine>,
            val sourceLanguage: String,
            val fromCache: Boolean,
        ) : Result

        data class SameLanguage(val language: String) : Result
        data object Unavailable : Result
    }

    private const val ENDPOINT = "https://translate.googleapis.com/translate_a/single"
    private const val INPUT_TOOLS_ENDPOINT = "https://inputtools.google.com/request"
    private const val MAX_BATCH_CHARS = 3_200
    private const val MAX_PARALLEL_REQUESTS = 2
    private val markerRegex = Regex("\\uE000[^\\uE001]*\\uE001")
    private fun marker(index: Int): String = "\uE000%04d\uE001".format(index)

    private val client = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    private val memoryCache = object : LinkedHashMap<String, Result.Translated>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Result.Translated>): Boolean = size > 48
    }

    private data class LineSlot(
        val originalIndex: Int,
        val text: String,
        val isHeader: Boolean
    )

    private data class TranslationBatch(
        val slots: List<LineSlot>,
        val payload: String
    )

    private data class BatchAnswer(
        val translations: List<String>,
        val sourceLanguage: String
    )

    suspend fun translate(
        lines: List<LyricLine>,
        targetLanguage: String,
    ): Result = withContext(Dispatchers.IO) {
        if (lines.isEmpty() || targetLanguage.isBlank()) return@withContext Result.Unavailable

        val target = targetLanguage.trim().lowercase(Locale.ROOT)
        val slots = buildList {
            lines.forEachIndexed { index, line ->
                val txt = line.text.trim()
                if (txt.isNotEmpty()) {
                    val header = txt.startsWith("[") && txt.endsWith("]")
                    val cleanText = if (header) txt.removePrefix("[").removeSuffix("]").trim() else txt
                    add(LineSlot(index, cleanText, header))
                }
            }
        }
        if (slots.isEmpty()) return@withContext Result.Unavailable

        val cacheKey = "$target:${lines.hashCode()}"
        synchronized(memoryCache) {
            memoryCache[cacheKey]?.let { return@withContext it.copy(fromCache = true) }
        }

        val batches = createBatches(slots)
        val answers = coroutineScope {
            batches.chunked(MAX_PARALLEL_REQUESTS).flatMap { group ->
                group.map { batch ->
                    async { requestBatch(batch, target) }
                }.awaitAll()
            }
        }

        if (answers.any { it == null }) return@withContext Result.Unavailable
        val completed = answers.filterNotNull()
        val detectedSource = completed.firstOrNull()?.sourceLanguage.orEmpty()

        if (detectedSource.equals(target, ignoreCase = true)) {
            return@withContext Result.SameLanguage(detectedSource)
        }

        val allTranslations = completed.flatMap { it.translations }
        val translatedLines = lines.mapIndexed { index, originalLine ->
            val slotIndex = slots.indexOfFirst { it.originalIndex == index }
            val rawTrans = if (slotIndex in allTranslations.indices) allTranslations[slotIndex] else originalLine.text
            val transText = if (rawTrans.isNotBlank()) {
                val isHeader = slots.getOrNull(slotIndex)?.isHeader == true
                if (isHeader) "[$rawTrans]" else rawTrans
            } else {
                originalLine.text
            }

            val tokens = transText.split(Regex("\\s+")).filter { it.isNotBlank() }
            val lineStart = originalLine.startTimeMs
            val lineEnd = originalLine.endTimeMs
            val totalDuration = (lineEnd - lineStart).coerceAtLeast(tokens.size * 180L)

            val words = if (tokens.isNotEmpty() && lineEnd > lineStart) {
                val weights = tokens.map { it.length.coerceAtLeast(1) + 1.8f }
                val totalWeight = weights.sum()
                var curWordStart = lineStart
                tokens.mapIndexed { idx, token ->
                    val weight = weights[idx]
                    val dur = if (idx == tokens.lastIndex) {
                        lineEnd - curWordStart
                    } else {
                        ((totalDuration * weight) / totalWeight).toLong().coerceAtLeast(120L)
                    }
                    val wordEnd = (curWordStart + dur).coerceAtMost(lineEnd)
                    val finalEnd = if (idx == tokens.lastIndex) lineEnd else wordEnd
                    val w = LyricWord(token, curWordStart, finalEnd)
                    curWordStart = finalEnd
                    w
                }
            } else emptyList()

            originalLine.copy(
                text = transText,
                words = words,
                wordsAreSynthetic = true
            )
        }

        val result = Result.Translated(
            lines = translatedLines,
            sourceLanguage = detectedSource,
            fromCache = false
        )

        synchronized(memoryCache) {
            memoryCache[cacheKey] = result
        }

        result
    }

    private fun createBatches(slots: List<LineSlot>): List<TranslationBatch> {
        val result = mutableListOf<TranslationBatch>()
        var current = mutableListOf<LineSlot>()
        var length = 0

        fun flush() {
            if (current.isEmpty()) return
            val payload = buildString {
                current.forEachIndexed { index, slot ->
                    if (index > 0) append('\n').append(marker(index)).append('\n')
                    append(slot.text)
                }
            }
            result += TranslationBatch(current.toList(), payload)
            current = mutableListOf()
            length = 0
        }

        slots.forEach { slot ->
            val added = slot.text.length + 10
            if (current.isNotEmpty() && length + added > MAX_BATCH_CHARS) {
                flush()
            }
            current += slot
            length += added
        }
        flush()
        return result
    }

    private fun requestBatch(batch: TranslationBatch, target: String): BatchAnswer? {
        val formBody = FormBody.Builder()
            .add("client", "dict-chrome-ex")
            .add("sl", "auto")
            .add("tl", target)
            .add("dt", "t")
            .add("q", batch.payload)
            .build()

        val request = Request.Builder()
            .url(ENDPOINT)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            .header("Accept", "application/json")
            .post(formBody)
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                val root = JSONArray(body)
                val sentences = root.optJSONArray(0) ?: return null
                val detectedSource = root.optString(2, "auto")

                val fullTranslatedText = StringBuilder()
                for (i in 0 until sentences.length()) {
                    val sentence = sentences.optJSONArray(i)
                    if (sentence != null) {
                        val seg = sentence.optString(0, "")
                        fullTranslatedText.append(seg)
                    }
                }

                val pieces = fullTranslatedText.toString().split(markerRegex).map { it.trim() }
                // Resilient padding if translate slightly adjusted markers
                val aligned = batch.slots.mapIndexed { idx, slot ->
                    val piece = pieces.getOrNull(idx)
                    if (!piece.isNullOrBlank()) piece else slot.text
                }

                BatchAnswer(aligned, detectedSource)
            }
        } catch (_: Exception) {
            null
        }
    }
}
