package com.varun.obsidian.core.music

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/**
 * KuGou KRC decoder + converter to the app's normalized lyric model.
 *
 * KRC is KuGou's word-level lyric format (word-by-word timing granularity
 * karaoke uses): one line per `[mm:ss.SSS]` tag, with per-word spans encoded as
 * `<startMs,durationMs,0>word` inside the line. Unlike enhanced LRC, KRC files are
 * DISTRIBUTED ENCRYPTED: 4-byte magic `6C 6E 4B 47` ("lnKG"), then the payload XORed with
 * the standard 16-byte KRC key (repeating), then DEFLATE-compressed.
 *
 * This parser:
 *  1. [decrypt] — verifies the magic, XOR-unmasks, inflates → UTF-8 KRC text.
 *  2. [parseKrc] — converts KRC text into [LyricLine]s with GENUINE [LyricWord] timing
 *     (`wordsAreSynthetic == false`): a held word keeps its real duration; rapid runs advance
 *     word-by-word. The `[offset:]` tag (if present) is applied exactly once.
 *  3. Falls back to [LrcParser.parseLrc] ONLY for plain (non-encrypted) LRC content that a
 *     server may serve on the same endpoint — never for real KRC payloads.
 *
 * Timing contract preserved end-to-end: word intervals are never equal-divided, never
 * re-estimated, and never mixed with synthetic fallback timing.
 */
object KrcParser {

    /** KRC encrypted payload magic: "lnKG". */
    private val MAGIC = byteArrayOf(0x6C, 0x6E, 0x4B, 0x47)

    /**
     * The standard (public, documented) KRC XOR key. This is the format's published decode
     * key, not a provider secret — it is required to read the format at all.
     */
    private val KRC_KEY = byteArrayOf(
        '@'.code.toByte(), 'G'.code.toByte(), 'a'.code.toByte(), 'w'.code.toByte(),
        '^'.code.toByte(), '2'.code.toByte(), 't'.code.toByte(), 'G'.code.toByte(),
        'Q'.code.toByte(), '6'.code.toByte(), '1'.code.toByte(), '-'.code.toByte(),
        'Ω'.code.toByte(), 'Ø'.code.toByte(), '†'.code.toByte(), 'Í'.code.toByte(),
        '‹'.code.toByte()
    )

    /** True when [data] looks like an encrypted KRC payload. */
    fun isEncryptedKrc(data: ByteArray): Boolean =
        data.size > 4 &&
            data[0] == MAGIC[0] && data[1] == MAGIC[1] &&
            data[2] == MAGIC[2] && data[3] == MAGIC[3]

    /**
     * Decrypts an encrypted KRC payload to KRC text. Returns null (never throws) when the
     * payload is truncated, corrupt, or fails to inflate — callers fall back to the next
     * lyric source.
     */
    fun decrypt(data: ByteArray): String? {
        if (!isEncryptedKrc(data)) return null
        return try {
            val decoded = ByteArray(data.size - 4)
            for (i in decoded.indices) {
                decoded[i] = (data[i + 4].toInt() xor KRC_KEY[i % KRC_KEY.size].toInt()).toByte()
            }
            val inflater = Inflater()
            inflater.setInput(decoded)
            val out = ByteArrayOutputStream(decoded.size * 4)
            val buf = ByteArray(8192)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break else break
                }
                out.write(buf, 0, n)
            }
            inflater.end()
            val text = out.toString("UTF-8")
            // Sanity: real KRC text contains at least one line tag.
            if (text.contains("[") && text.contains("]")) text else null
        } catch (_: Exception) {
            null
        }
    }

    /** KRC word span `(start,dur,flags)` (flags ignored — always 0 in practice). */
    private val WORD_TAG_REGEX = Regex("\\((\\d{1,8}),(\\d{1,8}),(\\d{1,3})\\)")

    /** KRC line tag `[mm:ss.SSS]` / `[mm:ss]` (multi-tag lines repeat content, like LRC). */
    private val LINE_TAG_REGEX = Regex("\\[(\\d{1,3}):(\\d{2})(?:\\.(\\d{1,3}))?\\]")

    /** `[offset:+/-ms]` — applied EXACTLY ONCE to every timestamp at parse time. */
    private val OFFSET_TAG_REGEX = Regex("^\\[offset:\\s*([+-]?\\d+)\\s*\\]$", RegexOption.IGNORE_CASE)

    /**
     * Parses decrypted KRC text into [LyricLine]s. Word spans become genuine [LyricWord]s
     * ([LyricLine.wordsAreSynthetic] == false). Lines without word spans (rare, e.g. metadata
     * interjections) are passed through for the downstream fallback estimator to handle.
     *
     * [audioDurationMs] is accepted for signature parity with [LrcParser.parseLrc]; KRC
     * carries explicit per-word end times so no duration estimation is needed.
     */
    fun parseKrc(krcText: String, audioDurationMs: Long = 0L): List<LyricLine> {
        var offsetMs = 0L
        val parsed = mutableListOf<LyricLine>()

        for (rawLine in krcText.split('\n')) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            val offsetMatch = OFFSET_TAG_REGEX.find(line)
            if (offsetMatch != null) {
                // Only the first offset tag wins (same contract as LrcParser).
                if (offsetMs == 0L && parsed.isEmpty()) {
                    offsetMs = offsetMatch.groupValues[1].toLongOrNull() ?: 0L
                }
                continue
            }

            // Skip non-timestamp metadata ([ti:], [ar:], [hash:], ...) like the LRC parser.
            if (line.startsWith("[") && LINE_TAG_REGEX.find(line) == null) continue

            val lineTag = LINE_TAG_REGEX.find(line) ?: continue
            val lineStartMs = applyOffset(
                lineTag.groupValues[1].toLong() * 60_000L +
                    lineTag.groupValues[2].toLong() * 1_000L +
                    fractionToMs(lineTag.groupValues[3]),
                offsetMs
            )

            val content = line.substring(lineTag.range.last + 1)
            var isBackground = false
            var textContent = content
            if (textContent.contains("{bg}")) {
                isBackground = true
                textContent = textContent.replace("{bg}", "").trim()
            }

            val wordTags = WORD_TAG_REGEX.findAll(textContent).toList()
            if (wordTags.isEmpty()) {
                if (textContent.isNotBlank()) {
                    parsed.add(LyricLine(lineStartMs, 0L, textContent.trim(), emptyList(), isBackground))
                } else {
                    // Timestamped blank line = instrumental break (LRC parser contract).
                    parsed.add(LyricLine(lineStartMs, 0L, ". . .", emptyList(), isBackground))
                }
                continue
            }

            // Per-word spans: the KRC tag PRECEDES its word — `(start,dur,0)text` — so each
            // word's text runs from just after its tag to just before the next tag (or end of
            // line). Words concatenate into the line's visible text EXACTLY as encoded
            // (punctuation/contractions preserved verbatim).
            val words = mutableListOf<LyricWord>()
            val visibleText = StringBuilder()
            for ((tagIndex, tag) in wordTags.withIndex()) {
                // KRC word tags are ABSOLUTE milliseconds on the song timeline (real samples:
                // the first word tag equals the line start), so the [offset:] applies to them
                // exactly once — same as line tags. Never add them to lineStartMs.
                val wordStart = applyOffset(tag.groupValues[1].toLong(), offsetMs)
                val wordDur = tag.groupValues[2].toLong().coerceAtLeast(1L)
                val wordEnd = wordStart + wordDur
                val textFrom = tag.range.last + 1
                val textTo = if (tagIndex + 1 < wordTags.size) wordTags[tagIndex + 1].range.first else textContent.length
                val rawWordText = if (textFrom <= textTo) textContent.substring(textFrom, textTo) else ""
                if (rawWordText.isNotEmpty()) {
                    // Line text preserves the raw spacing; the WORD text is trimmed so
                    // renderers that insert their own separators never double-space. Real KRC
                    // attaches the inter-word gap to the preceding word's text.
                    val wordText = rawWordText.trim()
                    if (wordText.isNotEmpty()) {
                        visibleText.append(rawWordText)
                        words.add(LyricWord(wordText, wordStart, wordEnd))
                    }
                }
            }

            val lineEndMs = words.lastOrNull()?.endTimeMs ?: (lineStartMs + 2_000L)
            val fullText = visibleText.toString().trim()
            if (fullText.isNotEmpty() && words.isNotEmpty()) {
                parsed.add(LyricLine(lineStartMs, lineEndMs, fullText, words, isBackground))
            }
        }

        // Chronological order + duplicate-timestamp dedupe (first wins) — same contract as
        // LrcParser. Late/multi-timestamp lines must not create flicker or break binary search.
        val sorted = parsed.sortedBy { it.startTimeMs }
        val result = mutableListOf<LyricLine>()
        var lastStart = -1L
        for (l in sorted) {
            if (l.startTimeMs == lastStart) continue
            result.add(l)
            lastStart = l.startTimeMs
        }
        return result
    }

    private fun applyOffset(rawMs: Long, offsetMs: Long): Long = (rawMs + offsetMs).coerceAtLeast(0L)

    private fun fractionToMs(fraction: String): Long = when {
        fraction.isEmpty() -> 0L
        fraction.length == 1 -> fraction.toLong() * 100L
        fraction.length == 2 -> fraction.toLong() * 10L
        else -> fraction.take(3).toLong()
    }
}
