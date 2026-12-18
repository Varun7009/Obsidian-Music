package com.varun.obsidian.core.data.repository

import com.varun.obsidian.core.utils.TrackNormalizer

internal data class RecommendationTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val language: String? = null,
    val genre: String? = null
)

private val words = Regex("""[\p{L}\p{M}]+""")
private val credits = Regex("""(?i)\s*(?:,|&|;|\bfeat\.? |\bft\.? | and )\s*""")
private val languageSeparators = Regex("""[/,;+\s]+""")
private val decade = Regex("""\b(?:19|20)\d{2}\b""")
private val variant = Regex("""\b(?:remix|instrumental|karaoke|slowed|reverb|sped up|remaster(?:ed)?|acoustic|cover)\b|(?:[(\[]| - )live\b""")
private val styles = setOf("dance", "pop", "classical", "folk", "rock", "jazz", "soul", "lofi", "romantic",
    "sad", "chill", "relaxing", "rap", "hiphop", "indie", "party", "electronic", "devotional", "metal", "blues")
private val labels = mapOf(
    "hindi" to "hi", "gujarati" to "gu", "punjabi" to "pa", "tamil" to "ta", "telugu" to "te",
    "malayalam" to "ml", "marathi" to "mr", "bengali" to "bn", "english" to "en", "kannada" to "kn",
    "hebrew" to "he", "french" to "fr", "spanish" to "es", "korean" to "ko", "japanese" to "ja"
)
private val transliteration = mapOf(
    "hi" to setOf("tum","tera","teri","dil","mera","meri","hai","ho","tujhe","pyaar","pyar","hum","mujhe","tumse","kya","zindagi"),
    "gu" to setOf("mane","tane","mari","tari","chhe","maru","taru","kem","tame"),
    "pa" to setOf("mainu","tainu","kudi","munda","jatt","da","di","nu","saanu"),
    "mr" to setOf("majha","majhi","tujha","tujhi","ahe","maza","mazhi"),
    "en" to setOf("the","you","your","with","love","my","me","and","for","are","this")
)

private fun RecommendationTrack.languages(tokens: Set<String>): Set<String> {
    // Only provider recording metadata is authoritative. The legacy SearchResult.language defaults to "en".
    val verified = language.orEmpty().lowercase().split(languageSeparators)
        .map { labels[it] ?: it.substringBefore('-').substringBefore('_') }
        .filter { it.length in 2..3 && it.all { c -> c in 'a'..'z' } && it !in setOf("und","mul","zxx") }
        .toSet()
    if (verified.isNotEmpty()) return verified
    val named = tokens.mapNotNull { labels[it] }.toSet()
    if (named.isNotEmpty()) return named
    val hints = transliteration.filterValues { hints -> hints.count { it in tokens } >= 2 }.keys
    if (hints.isNotEmpty()) return hints
    return title.mapNotNull { c ->
        when (c) {
            in '\u0A80'..'\u0AFF' -> "gu"
            in '\u0A00'..'\u0A7F' -> "pa"
            in '\u0B80'..'\u0BFF' -> "ta"
            in '\u0C00'..'\u0C7F' -> "te"
            in '\u0D00'..'\u0D7F' -> "ml"
            in '\u0C80'..'\u0CFF' -> "kn"
            in '\u0980'..'\u09FF' -> "bn"
            in '\u0900'..'\u097F' -> "deva" // Shared by Hindi, Marathi and other languages.
            in '\uAC00'..'\uD7AF' -> "ko"
            in '\u3040'..'\u30FF' -> "ja"
            in '\u0590'..'\u05FF' -> "he"
            else -> null
        }
    }.toSet()
}

private class Signals(track: RecommendationTrack) {
    val id = track.id
    val key = TrackNormalizer.createTrackKey(track.title, track.artist)
    val artists = track.artist.split(credits).map(TrackNormalizer::normalizeArtist)
        .filter { it.isNotBlank() && it != "unknown" }.distinct()
    val album = track.album.orEmpty().lowercase().trim()
    val variants = variant.findAll(track.title.lowercase()).map { it.value.trim(' ', '(', '[', '-') }.toSet()
    val languages: Set<String>
    val tags: Set<String>
    init {
        val text = (track.title + " " + album + " " + track.genre.orEmpty()).lowercase()
        val tokens = words.findAll(text).map { it.value }.toSet()
        languages = track.languages(tokens)
        tags = tokens.intersect(styles) + decade.findAll(text).map { it.value.take(3) }.toList()
    }
}

/** Built once per source. One vote per occurrence, split across multilingual recordings. */
internal class RecommendationProfile(source: List<RecommendationTrack>) {
    private val ids = hashSetOf<String>()
    private val keys = hashSetOf<String>()
    private val artists = hashSetOf<String>()
    private val albums = hashSetOf<String>()
    private val tags = hashSetOf<String>()
    private val variants = hashSetOf<String>()
    private val weights = mutableMapOf<String, Double>()
    private val strict: Boolean

    init {
        source.forEach { track ->
            val s = Signals(track)
            ids += s.id
            keys += s.key
            artists += s.artists
            if (s.album.isNotBlank()) albums += s.album
            tags += s.tags
            variants += s.variants
            s.languages.forEach { weights[it] = (weights[it] ?: 0.0) + 1.0 / s.languages.size }
        }
        val total = weights.values.sum()
        strict = total > 0 && total >= source.size * 0.5
        weights.keys.forEach { weights[it] = weights.getValue(it) / total }
    }

    private data class Candidate(val signal: Signals, val score: Int, val groups: Set<String>)

    fun rank(
        candidates: List<RecommendationTrack>,
        limit: Int,
        artistAffinity: Map<String, Int> = emptyMap(),
        avoidIds: Set<String> = emptySet(),
        artistCap: Int = 3
    ): List<String> {
        val pool = candidates.asSequence().filter { it.id !in ids && it.id !in avoidIds && it.title.isNotBlank() }
            .map(::Signals).filter { it.key !in keys && variants.containsAll(it.variants) }
            .mapNotNull { s ->
                val groups = s.languages.intersect(weights.keys)
                val sameAlbum = s.album in albums
                if (groups.isEmpty() && weights.isNotEmpty() &&
                    (s.languages.isNotEmpty() || strict && !sameAlbum)) return@mapNotNull null
                val score = (if (sameAlbum) 5 else 0) + (if (s.artists.any { it in artists }) 3 else 0) +
                    2 * s.tags.count { it in tags } + (s.artists.sumOf { artistAffinity[it] ?: 0 }).coerceIn(-5, 5)
                Candidate(s, score, groups)
            }.distinctBy { it.signal.id }.distinctBy { it.signal.key }.toMutableList()
        val counts = mutableMapOf<String, Int>()
        val served = mutableMapOf<String, Double>()
        val result = mutableListOf<String>()
        var previous: String? = null
        while (result.size < limit && pool.isNotEmpty()) {
            val best = pool.maxByOrNull { c ->
                val artist = c.signal.artists.firstOrNull()
                val deficit = c.groups.maxOfOrNull { weights.getValue(it) * (result.size + 1) - (served[it] ?: 0.0) } ?: 0.0
                deficit * 20 + c.score - (counts[artist] ?: 0) * 2 - (if (artist != null && artist == previous) 6 else 0)
            } ?: break
            pool.remove(best)
            result += best.signal.id
            previous = best.signal.artists.firstOrNull()
            previous?.let { artist ->
                counts[artist] = (counts[artist] ?: 0) + 1
                if (counts.getValue(artist) >= artistCap) pool.removeAll { it.signal.artists.firstOrNull() == artist }
            }
            best.groups.forEach { served[it] = (served[it] ?: 0.0) + 1.0 / best.groups.size }
        }
        return result
    }
}
