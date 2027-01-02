package com.varun.obsidian.features.search

import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.utils.TrackNormalizer
import kotlin.math.log10

/**
 * Pure-Kotlin query intent analysis and popularity/recency song ranking for Search.
 */
object SearchRanking {

    data class QueryIntent(
        val rawQuery: String,
        val coreTokens: List<String>,
        val coreQuery: String,
        val preferLatest: Boolean,
        val wantsEditorialOrSoundtrack: Boolean,
        val wantsSongsExplicitly: Boolean,
        val wantsRemix: Boolean,
        val wantsCover: Boolean,
        val wantsSlowed: Boolean,
        val wantsLofi: Boolean,
        val wantsInstrumental: Boolean,
        val wantsLive: Boolean
    )

    private val FILLER_TOKENS = setOf(
        "song", "songs", "music", "track", "tracks", "audio", "video",
        "latest", "new", "recent", "trending", "top", "best", "all",
        "hit", "hits", "full", "official", "playlist", "mix"
    )

    private val SONG_EXPLICIT_TOKENS = setOf("song", "songs", "track", "tracks", "music", "audio")
    private val RECENCY_TOKENS = setOf("latest", "new", "recent", "trending", "2025", "2026")

    private val EDITORIAL_HINTS = setOf(
        "hindi", "english", "punjabi", "tamil", "telugu", "bollywood", "hollywood",
        "haryanvi", "bhojpuri", "marathi", "bengali", "pop", "hip", "rap", "rock",
        "indie", "edm", "lofi", "movie", "film", "ost", "bgm", "soundtrack",
        "trailer", "theme", "game", "gta"
    )

    private val LATEST_QUERY_REGEX = Regex("""\b(?:latest|new|recent|trending|2025|2026)\b""")
    private val EDITORIAL_QUERY_REGEX = Regex("""\b(?:movie|ost|soundtrack|trailer|gta)\b""")
    private val REMIX_QUERY_REGEX = Regex("""\b(?:remix|dj|mashup)\b""")
    private val COVER_QUERY_REGEX = Regex("""\b(?:cover|karaoke|tribute)\b""")
    private val SLOWED_QUERY_REGEX = Regex("""\b(?:slowed|reverb|sped\s+up)\b""")
    private val LOFI_QUERY_REGEX = Regex("""\b(?:lofi|lo-fi)\b""")
    private val INSTRUMENTAL_QUERY_REGEX = Regex("""\b(?:instrumental|piano|acoustic|karaoke|ringtone)\b""")
    private val LIVE_QUERY_REGEX = Regex("""\b(?:live|unplugged|concert)\b""")

    private val REMIX_DERIVATIVE_REGEX = Regex("""\b(?:remix|mashup|nonstop|dj\s+mix|club\s+mix|bass\s+boosted|8d)\b""")
    private val COVER_DERIVATIVE_REGEX = Regex("""\b(?:karaoke|tribute|parody)\b|[\(\[\{]\s*cover\b|\bcover\s+by\b|\bcover\s+version\b""")
    private val SLOWED_DERIVATIVE_REGEX = Regex("""\b(?:slowed|reverb|sped\s+up)\b""")
    private val LOFI_DERIVATIVE_REGEX = Regex("""\b(?:lofi|lo-fi)\b""")
    private val INSTRUMENTAL_DERIVATIVE_REGEX = Regex("""\b(?:instrumental|ringtone)\b|[\(\[\{]\s*(?:acoustic|piano)\b|\b(?:acoustic|piano)\s+version\b""")
    private val LIVE_DERIVATIVE_REGEX = Regex("""[\(\[\{]\s*live\b|\blive\s+(?:at|from|in|session|performance|version)\b|\b(?:unplugged|concert)\b""")

    private val REMIX_VARIANT_REGEX = Regex("""\b(?:remix|mashup|dj)\b""")
    private val COVER_VARIANT_REGEX = Regex("""\b(?:cover|karaoke|tribute)\b""")
    private val INSTRUMENTAL_VARIANT_REGEX = Regex("""\b(?:instrumental|acoustic|piano)\b""")

    fun analyzeQuery(query: String): QueryIntent {
        val normalized = TrackNormalizer.normalizeTitle(query)
        val tokens = normalized.split(' ').filter { it.isNotBlank() }
        val lower = query.lowercase()
        val preferLatest = tokens.any { it in RECENCY_TOKENS } ||
            (LATEST_QUERY_REGEX.containsMatchIn(lower) && !lower.contains("new york"))
        val coreTokens = tokens.filterNot { it in FILLER_TOKENS }.ifEmpty { tokens }
        val wantsSongsExplicitly = tokens.any { it in SONG_EXPLICIT_TOKENS }
        val wantsEditorialOrSoundtrack =
            (tokens.any { it in EDITORIAL_HINTS } && (tokens.any { it in FILLER_TOKENS } || coreTokens.size >= 2)) ||
                EDITORIAL_QUERY_REGEX.containsMatchIn(lower)
        return QueryIntent(
            rawQuery = query.trim(),
            coreTokens = coreTokens,
            coreQuery = coreTokens.joinToString(" ").ifBlank { query.trim() },
            preferLatest = preferLatest,
            wantsEditorialOrSoundtrack = wantsEditorialOrSoundtrack,
            wantsSongsExplicitly = wantsSongsExplicitly,
            wantsRemix = REMIX_QUERY_REGEX.containsMatchIn(lower),
            wantsCover = COVER_QUERY_REGEX.containsMatchIn(lower),
            wantsSlowed = SLOWED_QUERY_REGEX.containsMatchIn(lower),
            wantsLofi = LOFI_QUERY_REGEX.containsMatchIn(lower),
            wantsInstrumental = INSTRUMENTAL_QUERY_REGEX.containsMatchIn(lower),
            wantsLive = LIVE_QUERY_REGEX.containsMatchIn(lower)
        )
    }

    /** Returns true if at least [minCount] playable results match any core subject token cleanly. */
    fun hasStrongMatches(results: List<SearchResult>, query: String, minCount: Int = 5): Boolean {
        val intent = analyzeQuery(query)
        if (intent.coreTokens.isEmpty()) return results.size >= minCount
        val strong = results.count { item ->
            item.type in setOf("song", "video") &&
                matchedTokenRatio(item, intent.coreTokens) >= 0.5 &&
                !isUnsolicitedDerivative(item.title.lowercase(), intent)
        }
        return strong >= minCount
    }

    /**
     * Ranks search results so relevant, famous (high view/play count), and recent tracks appear at the top,
     * while lesser-known, older, or derivative versions descend naturally down the list.
     */
    fun rankResults(
        results: List<SearchResult>,
        query: String,
        suggestedIds: Set<String> = emptySet()
    ): List<SearchResult> {
        if (results.size <= 1) return results
        val intent = analyzeQuery(query)

        val deduped = LinkedHashMap<String, SearchResult>(results.size)
        for (item in results) {
            val existing = deduped[item.videoId]
            if (existing == null) {
                deduped[item.videoId] = item
            } else {
                val mergedType = if (existing.type == "song" || item.type == "song") "song" else existing.type
                val mergedUploader = when {
                    existing.uploader.isNotBlank() && !TrackNormalizer.isMetadataNoiseToken(existing.uploader) -> existing.uploader
                    item.uploader.isNotBlank() && !TrackNormalizer.isMetadataNoiseToken(item.uploader) -> item.uploader
                    else -> ""
                }
                val mergedThumb = existing.thumbnailUrl.ifBlank { item.thumbnailUrl }
                deduped[item.videoId] = existing.copy(
                    type = mergedType,
                    uploader = mergedUploader,
                    thumbnailUrl = mergedThumb,
                    views = maxOf(existing.views, item.views),
                    recencyScore = maxOf(existing.recencyScore, item.recencyScore),
                    durationSeconds = if (existing.durationSeconds > 0) existing.durationSeconds else item.durationSeconds,
                    albumId = existing.albumId ?: item.albumId,
                    albumName = existing.albumName ?: item.albumName,
                    artistId = existing.artistId ?: item.artistId
                )
            }
        }

        val indexed = deduped.values.toList()
        return indexed
            .mapIndexed { originalIdx, item -> item to scoreResult(item, originalIdx, intent, suggestedIds) }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    private fun scoreResult(
        item: SearchResult,
        originalIdx: Int,
        intent: QueryIntent,
        suggestedIds: Set<String>
    ): Double {
        val normTitle = TrackNormalizer.normalizeTitle(item.title)
        val normArtist = TrackNormalizer.normalizeArtist(item.uploader)
        val rawLower = item.title.lowercase()
        val derivative = isUnsolicitedDerivative(rawLower, intent)
        var score = 0.0

        // 1. Subject Relevance: suggestionIds rescues synonyms/movies/charts (e.g. GTAVI -> GTA 6) without distorting fame order
        val baseRatio = matchedTokenRatio(item, intent.coreTokens)
        val effectiveTokenRatio = if (baseRatio < 0.5 && item.videoId in suggestedIds && !derivative) {
            1.0
        } else {
            baseRatio
        }
        score += effectiveTokenRatio * 24.0

        if (intent.coreQuery.isNotBlank() && normTitle == intent.coreQuery) {
            score += 18.0
        } else if (intent.coreQuery.isNotBlank() && normTitle.contains(intent.coreQuery)) {
            score += 8.0
        }
        if (intent.coreQuery.isNotBlank() && (normArtist == intent.coreQuery || normArtist.contains(intent.coreQuery))) {
            score += 10.0
        }

        // Prefer official studio audio tracks over video uploads or unsolicited derivatives
        if (item.type == "song") score += 4.0
        if (item.uploader.endsWith("- Topic", ignoreCase = true) || !item.albumId.isNullOrBlank()) {
            score += 4.0
        }

        // Demote unsolicited derivatives, or boost explicitly requested variant (e.g. "remix", "slowed", "live")
        if (derivative) {
            score -= 42.0
        } else if (matchesRequestedVariant(rawLower, intent)) {
            score += 28.0
        }

        // 2. Popularity / Fame (primary ordering axis among relevant hits: +14 pts per 10x views)
        val fameScore = if (item.views > 0L) {
            log10((item.views + 1L).toDouble()) * 14.0
        } else if (item.type == "song" && (item.uploader.endsWith("- Topic", ignoreCase = true) || !item.albumId.isNullOrBlank())) {
            28.0
        } else {
            0.0
        }
        score += fameScore

        // 3. Recency / Release year (weighted gently so mega-hits stay ahead while newer hits edge ties on "latest")
        val recencyWeight = if (intent.preferLatest) 12.0 else 4.0
        score += item.recencyScore.coerceIn(0f, 1f).toDouble() * recencyWeight

        // 4. Tiny tiebreak preserving upstream YT rank when views & relevance match identically
        score += (3.0 - originalIdx * 0.12).coerceAtLeast(0.0)
        return score
    }

    private fun matchedTokenRatio(item: SearchResult, tokens: List<String>): Double {
        if (tokens.isEmpty()) return 1.0
        val haystack = "${TrackNormalizer.normalizeTitle(item.title)} ${TrackNormalizer.normalizeArtist(item.uploader)} ${TrackNormalizer.normalizeTitle(item.albumName.orEmpty())}"
        val words = haystack.split(' ').filter { it.isNotBlank() }
        val matched = tokens.count { token ->
            words.any { word -> word == token || (token.length >= 3 && word.startsWith(token)) }
        }
        return matched.toDouble() / tokens.size.toDouble()
    }

    private fun matchesRequestedVariant(rawLower: String, intent: QueryIntent): Boolean {
        return (intent.wantsRemix && REMIX_VARIANT_REGEX.containsMatchIn(rawLower)) ||
            (intent.wantsCover && COVER_VARIANT_REGEX.containsMatchIn(rawLower)) ||
            (intent.wantsSlowed && SLOWED_DERIVATIVE_REGEX.containsMatchIn(rawLower)) ||
            (intent.wantsLofi && LOFI_DERIVATIVE_REGEX.containsMatchIn(rawLower)) ||
            (intent.wantsInstrumental && INSTRUMENTAL_VARIANT_REGEX.containsMatchIn(rawLower)) ||
            (intent.wantsLive && LIVE_QUERY_REGEX.containsMatchIn(rawLower))
    }

    private fun isUnsolicitedDerivative(rawLower: String, intent: QueryIntent): Boolean {
        return (!intent.wantsRemix && REMIX_DERIVATIVE_REGEX.containsMatchIn(rawLower)) ||
            (!intent.wantsCover && COVER_DERIVATIVE_REGEX.containsMatchIn(rawLower)) ||
            (!intent.wantsSlowed && SLOWED_DERIVATIVE_REGEX.containsMatchIn(rawLower)) ||
            (!intent.wantsLofi && LOFI_DERIVATIVE_REGEX.containsMatchIn(rawLower)) ||
            (!intent.wantsInstrumental && INSTRUMENTAL_DERIVATIVE_REGEX.containsMatchIn(rawLower)) ||
            (!intent.wantsLive && LIVE_DERIVATIVE_REGEX.containsMatchIn(rawLower))
    }
}
