package com.varun.obsidian.core.music

data class LyricWord(
    val text: String,
    val startTimeMs: Long,
    val endTimeMs: Long
)

data class LyricLine(
    val startTimeMs: Long, 
    val endTimeMs: Long, 
    val text: String,
    val words: List<LyricWord> = emptyList(),
    val isBackground: Boolean = false,
    /**
     * Timing provenance for [words]:
     *  - false = GENUINE provider word timestamps (enhanced LRC `<mm:ss.xx>` word tags or
     *    equivalent). The UI must render these as-is: karaoke progression follows the actual
     *    vocal performance, including long held words and rapid runs.
     *  - true = words are a synthesized FALLBACK (even-ish weighted estimate from line timing,
     *    used only when the provider supplied no word timing). UIs must treat this as an
     *    estimate and must never present it as true word sync.
     * The parser sets this; downstream code must never flip genuine timing to synthetic.
     */
    val wordsAreSynthetic: Boolean = false,
    val background: LyricLine? = null
)

fun Char.isComplexScriptOrCombining(): Boolean {
    val code = this.code
    // Indic / Brahmic scripts:
    // Devanagari (0x0900..0x097F) - Hindi, Sanskrit, Marathi, Nepali, Bhojpuri
    // Bengali & Assamese (0x0980..0x09FF)
    // Gurmukhi (0x0A00..0x0A7F)
    // Gujarati (0x0A80..0x0AFF)
    // Oriya / Odia (0x0B00..0x0B7F)
    // Tamil (0x0B80..0x0BFF)
    // Telugu (0x0C00..0x0C7F)
    // Kannada (0x0C80..0x0CFF)
    // Malayalam (0x0D00..0x0DFF)
    // Sinhala (0x0D80..0x0DFF)
    if (code in 0x0900..0x0DFF) return true
    
    // Southeast Asian complex scripts:
    // Thai (0x0E00..0x0E7F)
    // Lao (0x0E80..0x0EFF)
    // Tibetan (0x0F00..0x0FFF)
    // Myanmar / Burmese (0x1000..0x109F)
    // Khmer (0x1780..0x17FF)
    if (code in 0x0E00..0x109F || code in 0x1780..0x17FF) return true
    
    // Arabic, Urdu, Persian, Hebrew (0x0590..0x08FF)
    if (code in 0x0590..0x08FF) return true
    
    // Unicode Combining Diacritical Marks blocks
    if (code in 0x0300..0x036F || code in 0x1DC0..0x1DFF || code in 0x20D0..0x20FF || code in 0xFE20..0xFE2F) return true
    
    // General Unicode combining mark categories
    val type = Character.getType(this)
    return type == Character.NON_SPACING_MARK.toInt() ||
           type == Character.COMBINING_SPACING_MARK.toInt() ||
           type == Character.ENCLOSING_MARK.toInt()
}

fun CharSequence.hasComplexScript(): Boolean = any { it.isComplexScriptOrCombining() }

object LrcParser {

    private const val TAG = "LrcParser"

    /** [offset:+/-ms] — applied EXACTLY ONCE to every timestamp at parse time (LRC standard). */
    private val OFFSET_TAG_REGEX = Regex("^\\[offset:\\s*([+-]?\\d+)\\s*\\]$", RegexOption.IGNORE_CASE)

    fun parseLrc(lrc: String, audioDurationMs: Long = 0L): List<LyricLine> {
        val lines = lrc.split("\n")
        val parsedLines = mutableListOf<LyricLine>()
        
        // Word-level timestamps may appear at single-second resolution; line minutes can exceed
        // two digits for long mixes, so the digit counts are deliberately permissive.
        val timeRegex = Regex("\\[(\\d{1,3}):(\\d{2})(?:\\.(\\d{1,3}))?\\]")
        val wordTimeRegex = Regex("<(\\d{1,3}):(\\d{2})(?:\\.(\\d{1,3}))?>")
        
        var lengthTagMs = 0L
        val lengthRegex = Regex("\\[length:\\s*(\\d{1,3}):(\\d{2})(?:\\.(\\d{1,3}))?\\]")

        // ── [offset:] handling ────────────────────────────────────────────────────────
        // The first offset tag wins and is applied EXACTLY ONCE to every timestamp below.
        // Audit note: previously no path applied the offset at all; no other component may
        // apply an offset a second time (offset is never read downstream of the parser).
        var offsetMs = 0L
        for (line in lines) {
            val offsetMatch = OFFSET_TAG_REGEX.find(line.trim())
            if (offsetMatch != null) {
                offsetMs = (offsetMatch.groupValues[1].toLongOrNull() ?: 0L)
                break
            }
        }

        /** Parses "mm", "ss" and optional fractional "f..f" (2 or 3 digits) to milliseconds. */
        fun toMs(minutes: String, seconds: String, fraction: String?): Long {
            val mins = minutes.toLongOrNull() ?: return -1L
            val secs = seconds.toLongOrNull() ?: return -1L
            val ms = when {
                fraction == null -> 0L
                fraction.length == 1 -> fraction.toLong() * 100L
                fraction.length == 2 -> fraction.toLong() * 10L
                else -> {
                    // >3 digits: truncate to milliseconds precision
                    fraction.take(3).toLong()
                }
            }
            return mins * 60_000L + secs * 1_000L + ms
        }

        /** Applies the offset exactly once; negative results clamp to 0 (no pre-roll timestamps). */
        fun applyOffset(rawMs: Long): Long = (rawMs + offsetMs).coerceAtLeast(0L)

        for (line in lines) {
            if (lengthTagMs == 0L) {
                val lengthMatch = lengthRegex.find(line)
                if (lengthMatch != null) {
                    val parsed = toMs(lengthMatch.groupValues[1], lengthMatch.groupValues[2], lengthMatch.groupValues[3])
                    if (parsed >= 0L) lengthTagMs = parsed
                }
            }

            val trimmed = line.trim()
            if (trimmed.isNotEmpty() && trimmed.startsWith("[") && timeRegex.find(trimmed) == null) {
                // Metadata tag line ([ti:..], [ar:..], [offset:..], ...) — skip.
                continue
            }

            val matchResult = timeRegex.find(line)
            if (matchResult != null) {
                val rawStartMs = toMs(matchResult.groupValues[1], matchResult.groupValues[2], matchResult.groupValues[3])
                if (rawStartMs < 0L) continue // malformed timestamp → skip line safely

                // MULTI-TIMESTAMP LINES: "[00:10.00][00:35.00]chorus" repeats the text at both
                // times. Parse every timestamp on the line and emit one entry per timestamp.
                val allMatches = timeRegex.findAll(line).toList()
                val textStartIndex = allMatches.last().range.last + 1
                var textWithTags = line.substring(textStartIndex).trim()

                var isBackground = false
                if (textWithTags.contains("{bg}")) {
                    isBackground = true
                    textWithTags = textWithTags.replace("{bg}", "").trim()
                }
                
                val effectiveStart = applyOffset(rawStartMs)

                if (textWithTags.isNotEmpty()) {
                    val hasWordTags = wordTimeRegex.containsMatchIn(textWithTags)
                    if (hasWordTags) {
                        val words = mutableListOf<LyricWord>()
                        val parts = wordTimeRegex.split(textWithTags)
                        val tags = wordTimeRegex.findAll(textWithTags).toList()
                        
                        fun tagMs(tag: MatchResult): Long {
                            val parsed = toMs(tag.groupValues[1], tag.groupValues[2], tag.groupValues[3])
                            return if (parsed < 0L) -1L else applyOffset(parsed)
                        }

                        var currentWordStart = effectiveStart
                        
                        if (parts.isNotEmpty() && parts[0].trim().isNotEmpty()) {
                            val firstWordTime = if (tags.isNotEmpty()) tagMs(tags[0]) else currentWordStart + 500L
                            words.add(LyricWord(parts[0].trim(), currentWordStart, firstWordTime.coerceAtLeast(currentWordStart)))
                        }
                        
                        for (i in tags.indices) {
                            val wordStart = tagMs(tags[i])
                            if (wordStart < 0L) continue // malformed word tag → skip word safely
                            
                            val text = if (i + 1 < parts.size) parts[i + 1].trim() else ""
                            if (text.isNotEmpty()) {
                                val wordEnd = if (i + 1 < tags.size) {
                                    val next = tagMs(tags[i + 1])
                                    if (next > wordStart) next else wordStart + (text.length * 80L)
                                } else {
                                    wordStart + (text.length * 80L)
                                }
                                words.add(LyricWord(text, wordStart, wordEnd))
                            }
                        }
                        
                        val lineEnd = if (words.isNotEmpty()) words.last().endTimeMs else effectiveStart + 2000L
                        parsedLines.add(LyricLine(effectiveStart, lineEnd, textWithTags.replace(wordTimeRegex, "").trim(), words, isBackground))
                    } else {
                        parsedLines.add(LyricLine(effectiveStart, 0L, textWithTags, emptyList(), isBackground))
                    }
                } else {
                    // Blank line with timestamp in LRC indicates an instrumental break
                    parsedLines.add(LyricLine(effectiveStart, 0L, ". . .", emptyList(), isBackground))
                }

                // Additional timestamps on the same line (beyond the first) repeat the content.
                if (allMatches.size > 1) {
                    for (extra in allMatches.drop(1)) {
                        val extraRaw = toMs(extra.groupValues[1], extra.groupValues[2], extra.groupValues[3])
                        if (extraRaw < 0L) continue
                        val extraStart = applyOffset(extraRaw)
                        if (textWithTags.isNotEmpty()) {
                            parsedLines.add(LyricLine(extraStart, 0L, textWithTags, emptyList(), isBackground))
                        } else {
                            parsedLines.add(LyricLine(extraStart, 0L, ". . .", emptyList(), isBackground))
                        }
                    }
                }
            } else if (trimmed.isNotEmpty() && !trimmed.startsWith("[")) {
                // Timestamp-less stray text: ignore lines that look like HTML tags, JSON or API responses
                if (!trimmed.startsWith("<") && !trimmed.startsWith("{") && !trimmed.startsWith("}") &&
                    !trimmed.startsWith("]") && !trimmed.startsWith("\"") &&
                    !trimmed.contains("<!DOCTYPE", ignoreCase = true) &&
                    !trimmed.contains("<html", ignoreCase = true) &&
                    !trimmed.contains("404 Not Found", ignoreCase = true) &&
                    !trimmed.contains("502 Bad Gateway", ignoreCase = true)
                ) {
                    parsedLines.add(LyricLine(-1L, 0L, trimmed, emptyList()))
                }
            }
        }
        
        // Robustness pass:
        //  1. Timed lines are sorted chronologically (producers emit lines out of order).
        //     Synthetic untimed lines (bare text, sentinel -1) are APPENDED AT THE END in input
        //     order when real timing exists.
        //  2. Fully unsynced files preserve the original line sequence and distribute timing
        //     smoothly across the song duration (never scramble lines by hashCode!).
        //  3. Duplicate timestamps (first wins) — duplicates must not create flicker lines.
        val timedLines = parsedLines.filter { it.startTimeMs >= 0L }.sortedBy { it.startTimeMs }
        val untimedLines = parsedLines.filter { it.startTimeMs < 0L }
        val sorted = if (timedLines.isNotEmpty()) {
            timedLines + untimedLines
        } else {
            val totalLines = untimedLines.size.coerceAtLeast(1)
            val durationToUse = if (audioDurationMs > 0) audioDurationMs else (totalLines * 4000L)
            val lineDuration = (durationToUse / totalLines).coerceIn(1500L, 8000L)
            untimedLines.mapIndexed { index, l ->
                val start = index * lineDuration
                val end = start + (lineDuration - 300L).coerceAtLeast(1000L)
                l.copy(startTimeMs = start, endTimeMs = end)
            }
        }

        val result = mutableListOf<LyricLine>()
        var lastStart = -1L
        for (line in sorted) {
            if (line.startTimeMs == lastStart && result.isNotEmpty() && line.startTimeMs >= 0L) {
                // DUPLICATE TIMESTAMP: keep the first entry, drop later duplicates unless the
                // first is an instrumental placeholder and this one carries real text.
                val previous = result.last()
                val previousIsPlaceholder = previous.text == ". . ."
                val currentHasText = line.text.isNotBlank() && line.text != ". . ."
                if (previousIsPlaceholder && currentHasText) {
                    result[result.lastIndex] = line
                }
                continue
            }
            result.add(line)
            lastStart = line.startTimeMs
        }

        // Populate smooth, weighted per-word timings for lines lacking word sync
        for (i in result.indices) {
            val line = result[i]
            val isInterlude = line.text == ". . ." || line.text == "..."
            if (isInterlude) {
                // Ensure interlude lines always have a proper endTimeMs based on the next line's start
                val nextNonEmpty = result.subList(i + 1, result.size).firstOrNull { it.text.isNotBlank() }
                val calculatedEnd = if (line.endTimeMs > line.startTimeMs) {
                    line.endTimeMs
                } else if (nextNonEmpty != null && nextNonEmpty.startTimeMs > line.startTimeMs) {
                    nextNonEmpty.startTimeMs
                } else {
                    line.startTimeMs + 3000L
                }
                result[i] = line.copy(endTimeMs = calculatedEnd)
                continue
            }

            if (line.words.isEmpty() && line.text.isNotBlank()) {
                val currentStartTime = line.startTimeMs
                val nextLine = result.subList(i + 1, result.size).firstOrNull { 
                    it.text.isNotBlank() && it.text != ". . ." && it.text != "..." 
                }
                val wordsList = line.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                val estimatedSingingDur = (wordsList.size * 320L + line.text.length * 40L).coerceIn(1500L, 4500L)
                val lineEnd = if (line.endTimeMs > currentStartTime + 400L) {
                    line.endTimeMs
                } else if (nextLine != null && nextLine.startTimeMs > currentStartTime) {
                    val gap = nextLine.startTimeMs - currentStartTime
                    val naturalDur = minOf(gap - 250L, estimatedSingingDur).coerceAtLeast(minOf(gap, 800L))
                    currentStartTime + naturalDur
                } else {
                    currentStartTime + estimatedSingingDur
                }

                if (wordsList.isNotEmpty()) {
                    val totalDuration = (lineEnd - currentStartTime).coerceAtLeast(wordsList.size * 180L)
                    val weights = wordsList.map { it.length.coerceAtLeast(1) + 1.8f }
                    val totalWeight = weights.sum()

                    var curWordStart = currentStartTime
                    val fakeWords = mutableListOf<LyricWord>()
                    for (wIdx in wordsList.indices) {
                        val wordStr = wordsList[wIdx]
                        val weight = weights[wIdx]
                        val wordDuration = if (wIdx == wordsList.lastIndex) {
                            lineEnd - curWordStart
                        } else {
                            ((totalDuration * weight) / totalWeight).toLong().coerceAtLeast(120L)
                        }
                        val wordEnd = (curWordStart + wordDuration).coerceAtMost(lineEnd)
                        val finalEnd = if (wIdx == wordsList.lastIndex) lineEnd else wordEnd
                        fakeWords.add(LyricWord(wordStr, curWordStart, finalEnd))
                        curWordStart = finalEnd
                    }

                    // FALLBACK PROVENANCE: these words are estimated from line timing,
                    // not measured by the provider.
                    result[i] = line.copy(endTimeMs = lineEnd, words = fakeWords, wordsAreSynthetic = true)
                } else {
                    result[i] = line.copy(endTimeMs = currentStartTime + 3000L)
                }
            }
        }
        
        return result
    }
}
