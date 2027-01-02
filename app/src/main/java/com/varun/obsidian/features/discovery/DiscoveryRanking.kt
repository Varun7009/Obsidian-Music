package com.varun.obsidian.features.discovery

import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.music.generateCanonicalId
import com.varun.obsidian.features.home.domain.model.HomeTrack

private val separator = Regex("""(?i)[,;、，•]|\s+(?:feat(?:uring)?\.?|ft\.?|x|&|and|with)\s+""")
private val suffix = Regex("""(?i)\s+-\s+topic$""")
private val preservedBandNames = setOf(
    "simon & garfunkel",
    "simon and garfunkel",
    "above & beyond",
    "above and beyond",
    "florence and the machine",
    "florence & the machine",
    "mumford & sons",
    "mumford and sons",
    "hall & oates",
    "daryl hall & john oates",
    "earth, wind & fire",
    "earth wind & fire",
    "crosby, stills & nash",
    "crosby, stills, nash & young",
    "tom petty and the heartbreakers",
    "nick cave and the bad seeds",
    "bob marley & the wailers",
    "bob marley and the wailers",
    "sly & the family stone",
    "belle and sebastian",
    "tegan and sara",
    "chase & status",
    "kool & the gang",
    "brooks & dunn",
    "dan + shay",
    "selena gomez & the scene",
    "marina and the diamonds",
    "edward sharpe and the magnetic zeros",
    "huey lewis and the news",
    "echo & the bunnymen",
    "siouxsie and the banshees",
)
internal fun artistKey(name: String) = name.trim().replace(suffix, "").lowercase()
internal fun discoveryArtists(credit: String): List<String> {
    val cleaned = credit.trim().replace(suffix, "")
    if (cleaned.lowercase() in preservedBandNames) return listOf(cleaned)
    return cleaned.split(separator)
        .map { it.trim().replace(suffix, "") }
        .filter(String::isNotBlank)
        .distinctBy(::artistKey)
}

internal fun recordingKey(title: String, artist: String) =
    generateCanonicalId(title, discoveryArtists(artist).map(::artistKey).sorted().joinToString(","))
internal fun recordingKey(track: HomeTrack) = recordingKey(track.title, track.artist)

internal val discoveryTopics = listOf("pop", "hip hop", "indie", "dance", "rock", "r&b",
    "electronic", "acoustic", "chill", "soul", "jazz", "classical", "romantic", "workout", "lofi",
    "bollywood", "punjabi", "gujarati", "hindi", "tamil", "telugu", "k-pop", "latin", "country",
    "folk", "metal", "blues", "devotional", "reggae", "sad", "party", "instrumental", "afrobeats")
private val topicPattern = Regex("""(?i)\b(""" + discoveryTopics.joinToString("|") + """|hip-hop|hiphop|rap|edm|lo-fi|kpop|rnb|singer/songwriter|alternative)\b""")
internal fun discoveryTopic(text: String): String? =
    when (val match = topicPattern.find(text)?.value?.lowercase()) {
        "hip-hop", "hiphop", "rap" -> "hip hop"
        "kpop" -> "k-pop"
        "rnb" -> "r&b"
        "alternative" -> "indie"
        "singer/songwriter" -> "acoustic"
        "edm" -> "electronic"
        "lo-fi" -> "lofi"
        else -> match
    }

internal data class DiscoveryAffinity(val videoId: String, val title: String, val artist: String, val liked: Boolean,
                                     val artistCollection: Boolean = false, val playlist: String = "")
internal data class DiscoveryHistory(val videoId: String, val title: String, val artist: String, val plays: Int = 1)

internal const val LIKED_THRESHOLD = 10

internal data class StyleSeed(
    val id: String, val title: String, val artist: String, val topic: String?, val weight: Int,
)

internal class DiscoveryProfile(
    affinities: List<DiscoveryAffinity>, history: List<DiscoveryHistory>, favorites: Set<String>,
) {
    val knownIds = hashSetOf<String>()
    val knownRecords = hashSetOf<String>()
    val artistScores = mutableMapOf<String, Int>()
    val followed = favorites.mapTo(hashSetOf(), ::artistKey)
    val saved = affinities.filterNot { it.artistCollection }.mapTo(hashSetOf()) { it.videoId }
    val likes = affinities.asSequence().filter { it.liked && it.videoId.isNotBlank() && it.title.isNotBlank() }
        .distinctBy { it.videoId }.distinctBy { recordingKey(it.title, it.artist) }.toList()
    val likesFirst = likes.size >= LIKED_THRESHOLD
    val samples: List<StyleSeed>

    init {
        val likedIds = likes.mapTo(hashSetOf()) { it.videoId }
        val candidates = mutableListOf<StyleSeed>()
        fun include(id: String, title: String, artist: String, weight: Int, hint: String = "") {
            knownIds += id
            knownRecords += recordingKey(title, artist)
            if (weight <= 0) return
            val topic = discoveryTopic(hint) ?: discoveryTopic(title)
            candidates += StyleSeed(id, title, artist, topic, weight)
            discoveryArtists(artist).forEach {
                val key = artistKey(it)
                val ceiling = if (id in likedIds) 26 else if (likesFirst) 7 else 15
                val before = artistScores[key] ?: 0
                artistScores[key] = maxOf(before, (before + weight).coerceAtMost(ceiling))
            }
        }
        // Keep exclusions complete even when a title has multiple provider IDs.
        affinities.distinctBy { Triple(it.videoId, it.liked, it.artistCollection) }.forEach {
            val weight = when {
                it.artistCollection || it.liked -> 0
                likesFirst -> 1
                else -> 3
            }
            include(it.videoId, it.title, it.artist, weight, it.playlist)
        }
        history.forEachIndexed { index, item ->
            val weight = if (likesFirst) 1 else item.plays.coerceIn(1, 5) + if (index < 24) 4 else 1
            include(item.videoId, item.title, item.artist, weight)
        }
        likes.forEachIndexed { index, item ->
            include(item.videoId, item.title, item.artist, (if (likesFirst) 16 else 9) + if (index < 10) 3 else 0)
        }
        samples = candidates.sortedByDescending { it.weight }.distinctBy { it.id }.take(60)
    }

    fun styleScores(labels: Map<String, String>): Map<String, Int> {
        val weights = mutableMapOf<String, Int>()
        val other = mutableMapOf<String, Int>()
        val recentLikes = likes.take(60).mapTo(hashSetOf()) { it.videoId }
        for (sample in samples) {
            val topic = labels[sample.id] ?: sample.topic ?: continue
            val dest = if (sample.id in recentLikes) weights else other
            dest[topic] = (dest[topic] ?: 0) + sample.weight
        }
        val peak = weights.values.maxOrNull()?.coerceAtLeast(1) ?: 1
        return (weights.keys + other.keys).associateWith { topic ->
            val liked = weights[topic] ?: 0
            val bonus = when {
                liked == 0 -> 0
                likesFirst -> 10 + (18 * liked / peak)
                else -> minOf(18, liked)
            }
            bonus + minOf(if (likesFirst) 6 else 18, other[topic] ?: 0)
        }
    }

    fun radioSeeds(): List<StyleSeed> {
        val usable = samples.filter { AudioStreamRepository.isValidYouTubeVideoId(it.id) }
        val distinctArtists = usable.distinctBy { artistKey(it.artist) }
        return (distinctArtists + usable).distinctBy { it.id }.take(18)
    }

    fun accepts(track: HomeTrack) = track.type == "song" && track.title.isNotBlank() &&
        track.videoId.isNotBlank() && (track.durationSeconds <= 0 || track.durationSeconds * 1_000L >= DISCOVER_SAMPLE_MS) &&
        !AudioStreamRepository.isCollectionBrowseId(track.videoId) && track.videoId !in knownIds &&
        recordingKey(track) !in knownRecords
}

internal class DiscoveryTaste {
    val artists = mutableMapOf<String, Int>()
    val topics = mutableMapOf<String, Int>()
    private var skips = 0
    private var shortListens = 0
    var focus: String? = null
        private set
    var periodic = false
    private var seen = 0
    var explore = false
        private set
    var lastTopic: String? = null
        private set

    fun snapshot() = DiscoveryTaste().also {
        it.artists.putAll(artists)
        it.topics.putAll(topics)
        it.explore = explore
        it.focus = focus
        it.periodic = periodic
        it.lastTopic = lastTopic
    }

    fun restore(savedArtists: Map<String, Int>, savedTopics: Map<String, Int>, savedFocus: String?) {
        artists.clear()
        savedArtists.forEach { (key, value) ->
            if (key.isNotBlank() && value != 0) artists[key] = value.coerceIn(-24, 24)
        }
        topics.clear()
        savedTopics.forEach { (key, value) ->
            if (key.isNotBlank() && value != 0) topics[key] = value.coerceIn(-24, 24)
        }
        focus = savedFocus?.takeIf { it.isNotBlank() && (topics[it] ?: 0) > 0 }
    }

    fun react(track: HomeTrack, topic: String?, weight: Int) {
        discoveryArtists(track.artist).map(::artistKey).forEach {
            artists[it] = ((artists[it] ?: 0) + weight).coerceIn(-24, 24)
        }
        if (topic != null) topics[topic] = ((topics[topic] ?: 0) + weight).coerceIn(-24, 24)
        if (weight >= 9 && topic != null) focus = topic
        if (topic == focus && weight <= -10) focus = null
        if (weight > 0) {
            skips = 0
            shortListens = 0
            explore = false
        }
    }

    fun advance(
        track: HomeTrack,
        topic: String?,
        playedMs: Long,
        engaged: Boolean,
        clipDurationMs: Long = DISCOVER_SAMPLE_MS,
    ) {
        if (topic != null) lastTopic = topic
        periodic = ++seen % 12 == 0 && !engaged
        val safeClipMs = clipDurationMs.coerceAtLeast(1_000L)
        val strongMs = discoveryStrongListenMs(safeClipMs)
        val skipThresholdMs = minOf(7_500L, safeClipMs * 2L / 5L)
        val quickSkipMs = minOf(3_000L, safeClipMs / 4L)
        val midListenMs = safeClipMs / 2L
        when {
            engaged || playedMs >= strongMs -> react(track, topic, if (engaged) 9 else 6)
            playedMs < skipThresholdMs -> {
                // Scrolling past a loading card signals exploration, not a dislike.
                if (playedMs > 0) react(track, topic, if (playedMs < quickSkipMs) -2 else -1)
                skips = if (playedMs < quickSkipMs) skips + 1 else 0
                if (++shortListens >= 5 || skips >= 3) {
                    shortListens = 0
                    explore = true
                    focus = null
                    skips = 0
                }
            }
            else -> {
                shortListens = 0
                skips = 0
                explore = false
                if (playedMs >= midListenMs) react(track, topic, 2)
            }
        }
    }
}

internal fun rankDiscoveryTracks(
    candidates: List<HomeTrack>, affinities: List<DiscoveryAffinity> = emptyList(),
    recent: List<DiscoveryHistory> = emptyList(), favorites: Set<String> = emptySet(),
    excludedIds: Set<String> = emptySet(), excludedRecordings: Set<String> = emptySet(),
    profile: DiscoveryProfile = DiscoveryProfile(affinities, recent, favorites),
    taste: DiscoveryTaste = DiscoveryTaste(), topics: Map<String, String> = emptyMap(),
    previous: HomeTrack? = null, followingOnly: Boolean = false,
    related: Map<String, Int> = emptyMap(),
): List<HomeTrack> {
    data class Rated(val track: HomeTrack, val artists: List<String>, val base: Int, val score: Int)
    val styles = profile.styleScores(topics)
    val pool = candidates.asSequence()
        .filter { profile.accepts(it) && it.videoId !in excludedIds && recordingKey(it) !in excludedRecordings }
        .distinctBy { it.videoId }.distinctBy(::recordingKey)
        .mapNotNull { track ->
            val artists = discoveryArtists(track.artist).map(::artistKey)
            val followed = artists.any { it in profile.followed }
            if (followingOnly && !followed) return@mapNotNull null
            val topic = topics[track.videoId] ?: discoveryTopic(track.title)
            val familiar = artists.maxOfOrNull { profile.artistScores[it] ?: 0 } ?: 0
            val affinity = artists.maxOfOrNull { taste.artists[it] ?: 0 } ?: 0
            val preference = taste.topics[topic] ?: 0
            val alternate = topic != null && topic != taste.lastTopic && preference >= 0
            val change = when {
                taste.explore && alternate -> 105
                taste.explore && topic == taste.lastTopic && topic != null -> -35
                topic != null && topic == taste.focus -> 65
                else -> 0
            }
            val base = familiar + (if (followed) 24 else 0) + change + (if (track.isOfficial) 1 else 0) +
                (styles[topic] ?: 0) + (related[track.videoId] ?: 0) +
                preference.coerceIn(-12, 12) + affinity.coerceIn(-8, 8)
            Rated(track, artists, base, base + affinity + preference)
        }.sortedByDescending { it.score }.take(100).toMutableList()
    val result = mutableListOf<HomeTrack>()
    var last = previous?.let { discoveryArtists(it.artist).map(::artistKey) }.orEmpty()
    while (pool.isNotEmpty()) {
        val surprise = if (result.isEmpty() && (taste.periodic || taste.explore) && !followingOnly) {
            pool.indexOfFirst { item ->
                val topic = topics[item.track.videoId] ?: discoveryTopic(item.track.title)
                topic != null && topic != taste.lastTopic && topic != taste.focus &&
                    topic !in styles && (taste.topics[topic] ?: 0) >= 0 && item.artists.none { it in last }
            }
        } else -1
        val diverse = pool.indexOfFirst { item -> item.artists.none { it in last } }
        val next = pool.removeAt(if (surprise >= 0) surprise else diverse.coerceAtLeast(0))
        result += next.track
        last = next.artists
    }
    return result
}
