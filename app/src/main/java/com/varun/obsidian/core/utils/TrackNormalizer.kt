package com.varun.obsidian.core.utils

import java.util.regex.Pattern

object TrackNormalizer {

    private val VIDEO_TAG_REGEX = Pattern.compile(
        """(?i)\s*[\(\[\{]\s*(?:official\s+(?:music\s+)?video|official\s+audio|audio|visualizer|lyric\s+video|lyrics|4k|hd|remastered|video\s+clip)\s*[\)\]\}]"""
    )

    private val FEAT_BRACKET_REGEX = Pattern.compile(
        """(?i)\s*[\(\[\{]\s*(?:feat|ft|featuring)\.?\s+[^)\]\}]+[\)\]\}]"""
    )

    private val FEAT_INLINE_REGEX = Pattern.compile(
        """(?i)\s+(?:feat|ft|featuring)\.?\s+.*$"""
    )

    private val TOPIC_SUFFIX_REGEX = Pattern.compile(
        """(?i)\s*-\s*topic\b"""
    )

    private val VEVO_SUFFIX_REGEX = Pattern.compile(
        """(?i)\bvevo\b"""
    )

    private val CLEAN_PUNCTUATION_REGEX = Pattern.compile(
        """[^\p{L}\p{M}\p{N}\s]"""
    )

    private val WHITESPACE_REGEX = Pattern.compile(
        """\s+"""
    )

    /**
     * Normalizes a song title by stripping video tags, bracketed features, punctuation, and extra whitespace.
     */
    fun normalizeTitle(title: String): String {
        if (title.isBlank()) return ""
        var cleaned = title
        cleaned = VIDEO_TAG_REGEX.matcher(cleaned).replaceAll("")
        cleaned = FEAT_BRACKET_REGEX.matcher(cleaned).replaceAll("")
        cleaned = FEAT_INLINE_REGEX.matcher(cleaned).replaceAll("")
        cleaned = CLEAN_PUNCTUATION_REGEX.matcher(cleaned).replaceAll(" ")
        cleaned = WHITESPACE_REGEX.matcher(cleaned).replaceAll(" ").trim()
        return cleaned.lowercase()
    }

    /**
     * Normalizes an artist name by stripping "- Topic", "VEVO", feat variations, punctuation, and whitespace.
     */
    fun normalizeArtist(artist: String): String {
        if (artist.isBlank()) return ""
        var cleaned = artist
        cleaned = TOPIC_SUFFIX_REGEX.matcher(cleaned).replaceAll("")
        cleaned = VEVO_SUFFIX_REGEX.matcher(cleaned).replaceAll("")
        cleaned = FEAT_BRACKET_REGEX.matcher(cleaned).replaceAll("")
        cleaned = FEAT_INLINE_REGEX.matcher(cleaned).replaceAll("")
        cleaned = CLEAN_PUNCTUATION_REGEX.matcher(cleaned).replaceAll(" ")
        cleaned = WHITESPACE_REGEX.matcher(cleaned).replaceAll(" ").trim()
        return cleaned.lowercase()
    }

    /**
     * Creates a composite deduplication key for a track.
     */
    fun createTrackKey(title: String, artist: String): String {
        val normTitle = normalizeTitle(title).ifBlank { title.lowercase().trim() }
        val normArtist = normalizeArtist(artist).ifBlank { artist.lowercase().trim() }
        return "$normTitle::$normArtist"
    }

    private val TYPE_KEYWORDS = setOf("song", "video", "artist", "album", "single", "ep", "playlist")
    private val SUBTITLE_SPLIT_REGEX = Regex("""\s*[•·・|]\s*|\s+[\.\-\u2013\u2014]\s*""")
    private val DURATION_REGEX = Regex("""^\d{1,2}:\d{2}(?::\d{2})?$""")
    private val YEAR_REGEX = Regex("""^(?:19|20)\d{2}$""")
    private val METRIC_LABEL_REGEX = Regex("""^(?:views?|plays?|subscribers?|monthly\s+(?:audience|listeners?)|listeners?)$""")
    private val METRIC_COUNT_REGEX = Regex("""^[\d,.]+\s*[kmb]?\+?\s*(?:views?|plays?|subscribers?|listeners?|monthly\s+(?:audience|listeners?))?$""")

    private fun isMetricToken(lower: String): Boolean =
        METRIC_LABEL_REGEX.matches(lower) || METRIC_COUNT_REGEX.matches(lower)

    fun isMetadataNoiseToken(token: String): Boolean {
        val lower = token.trim().lowercase()
        if (lower.isEmpty()) return true
        if (lower in TYPE_KEYWORDS) return true
        if (isMetricToken(lower)) return true
        if (lower.endsWith("ago") || lower.contains(" ago")) return true
        if (DURATION_REGEX.matches(lower) || YEAR_REGEX.matches(lower)) return true
        return false
    }

    /**
     * Extracts clean artist name and views count from a raw subtitle string such as:
     * "Song • 1.2M views • The Weeknd" -> Pair("The Weeknd", 1200000L)
     * "song . Artist name . plays" -> Pair("Artist name", 0L)
     */
    fun parseSubtitleArtistAndViews(subtitle: String): Pair<String, Long> {
        if (subtitle.isBlank()) return Pair("", 0L)
        val parts = subtitle.split(SUBTITLE_SPLIT_REGEX).map { it.trim().trimEnd('.') }.filter { it.isNotBlank() }
        var cleanArtist = ""
        var parsedViews = 0L

        for (part in parts) {
            val lower = part.lowercase()
            if (lower in TYPE_KEYWORDS) {
                continue
            }
            if (isMetricToken(lower)) {
                val digits = Regex("""(?i)([\d,.]+)\s*([kmb])?""").find(part)
                if (digits != null && !YEAR_REGEX.matches(part.trim())) {
                    val numStr = digits.groupValues[1].replace(",", "")
                    val multiplier = digits.groupValues.getOrNull(2)?.lowercase()
                    val baseNum = numStr.toDoubleOrNull() ?: 0.0
                    val value = when (multiplier) {
                        "k" -> (baseNum * 1_000L).toLong()
                        "m" -> (baseNum * 1_000_000L).toLong()
                        "b" -> (baseNum * 1_000_000_000L).toLong()
                        else -> baseNum.toLong()
                    }
                    if (value > parsedViews && (lower.contains("view") || lower.contains("play") || multiplier != null)) {
                        parsedViews = value
                    }
                }
                continue
            }
            if (isMetadataNoiseToken(part)) {
                continue
            }
            if (cleanArtist.isBlank()) {
                cleanArtist = part
            }
        }

        // Never leak raw view-count/metadata subtitles back as artist names outside Search
        if (cleanArtist.isBlank() && !isMetadataNoiseToken(subtitle) && !subtitle.contains("•") && !subtitle.contains("·")) {
            cleanArtist = subtitle
        }
        return Pair(cleanArtist, parsedViews)
    }

    /**
     * Formats a raw view count into a concise human-readable string (e.g. 1.2M views).
     */
    fun formatViews(views: Long): String {
        if (views <= 0L) return ""
        return when {
            views >= 1_000_000_000L -> String.format(java.util.Locale.US, "%.1fB views", views / 1e9)
            views >= 1_000_000L -> String.format(java.util.Locale.US, "%.1fM views", views / 1e6)
            views >= 1_000L -> String.format(java.util.Locale.US, "%.1fK views", views / 1e3)
            else -> "$views views"
        }
    }
}
