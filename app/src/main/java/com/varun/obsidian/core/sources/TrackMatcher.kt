package com.varun.obsidian.core.sources

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Decides whether one music source's track is the same recording as another's,
 * and what to put into search queries.
 */
object TrackMatcher {

    data class Target(
        val title: String,
        val artist: String = "",
        val durationSec: Int? = null,
        val album: String? = null,
        val isExplicit: Boolean? = null,
        val isVideo: Boolean = false,
        val isDirectYouTube: Boolean = false,
        val isrc: String? = null,
    )

    // ── Queries ──────────────────────────────────────────────────────────────

    private val CJK_REGEX = Regex("""[\p{IsHan}\p{IsHiragana}\p{IsKatakana}\p{IsHangul}]""")
    private val CYRILLIC_REGEX = Regex("""\p{IsCyrillic}""")

    private val KNOWN_DISTRIBUTOR_LABELS = setOf(
        "t-series", "tseries", "zee music", "zeemusic", "sony music", "sonymusic",
        "yrf", "yash raj", "yashraj", "tips official", "tips music", "tipsofficial", "tipsmusic",
        "speed records", "speedrecords", "saregama", "aditya music", "adityamusic",
        "lahari music", "laharimusic", "geet mp3", "geetmp3", "desire music", "white hill",
        "whitehill", "eros now", "erosnow", "shemaroo", "venus", "ishtar", "pen movies",
        "pen music", "think music", "thinkmusic", "anand audio", "anandaudio", "muzik247",
        "manorama music", "sathyam videos", "divo", "times music", "timesmusic",
        "universal music", "universalmusic", "warner music", "warnermusic", "svf",
        "junglee music", "jungleemusic", "desi music factory", "vyrl", "jjust music",
        "filmi gaane", "filmigaane", "bollywood classics", "bollywoodclassics",
        "goldmines", "ultra bollywood", "ultramusic", "rajshri", "worldwide records", "wave music"
    )

    fun isDistributorLabel(artist: String?): Boolean {
        if (artist.isNullOrBlank()) return false
        val clean = normalize(artist).lowercase(Locale.ROOT).trim()
        val alphanumeric = clean.replace(Regex("""[^a-z0-9]"""), "")
        if (alphanumeric.isEmpty()) return false
        return KNOWN_DISTRIBUTOR_LABELS.any { label ->
            val labelAlpha = label.replace(Regex("""[^a-z0-9]"""), "")
            alphanumeric == labelAlpha || alphanumeric.contains(labelAlpha)
        } || alphanumeric.endsWith("vevo") ||
            alphanumeric.endsWith("records") ||
            alphanumeric.endsWith("official") ||
            alphanumeric.endsWith("company")
    }

    private val VIDEO_TAG_REGEX = Regex(
        """[\(\[\{]\s*(?:official\s*(?:music\s*)?video|video|official\s*audio|audio|lyric(?:s)?(?:\s*video)?|full\s*(?:video\s*)?song|hd|4k|hq|visualizer|remastered?|extended|deluxe(?:\s+edition|\s+version)?|bonus\s+track|radio\s+edit|single\s+version|original\s+mix|(?:with|feat\.?|ft\.?)\s+[^)\]\}]+|from\s+[^)\]\}]+)\s*[\)\]\}]""",
        RegexOption.IGNORE_CASE
    )

    private val TRAILING_DASH_TAG_REGEX = Regex(
        """\s*[-–—]\s*(?:\d{4}\s*)?remaster(?:ed)?(?:\s*\d{4})?|\s*[-–—]\s*(?:radio\s+edit|single\s+version|original\s+mix|\d{4}\s+mix)""",
        RegexOption.IGNORE_CASE
    )

    fun cleanTitle(title: String, artist: String = ""): String {
        // Normalize underscores before regex tag & dash parsing so APIs using Snake_Case match cleanly
        var t = title.replace('_', ' ')
        // Strip video tag and metadata parentheses/brackets e.g. (Official Music Video), [Lyric Video], (with Justin Bieber)
        t = t.replace(VIDEO_TAG_REGEX, " ")
        // Strip trailing remaster / edit dashes e.g. - 2011 Remaster, - Radio Edit
        t = t.replace(TRAILING_DASH_TAG_REGEX, " ")

        // Split by major YouTube section delimiters (pipes, bullets, slashes)
        val firstSection = t.split(Regex("""[|•·/]{1,2}""")).firstOrNull()?.trim() ?: t

        // Check if first section contains a dash dividing artist and title
        val dashParts = firstSection.split(Regex("""\s+[-–—]\s+"""))
        val candidateTitle = when (dashParts.size) {
            2 -> {
                val p0 = dashParts[0].trim()
                val p1 = dashParts[1].trim()
                val aNorm = normalize(artist).lowercase(Locale.ROOT)
                val p0Norm = normalize(p0).lowercase(Locale.ROOT)
                val p1Norm = normalize(p1).lowercase(Locale.ROOT)
                when {
                    // "Artist - Title" e.g. "The Weeknd - Blinding Lights"
                    aNorm.isNotBlank() && (p0Norm == aNorm || p0Norm.contains(aNorm) || aNorm.contains(p0Norm)) -> p1
                    // "Title - Artist" e.g. "Kesariya - Arijit Singh"
                    aNorm.isNotBlank() && (p1Norm == aNorm || p1Norm.contains(aNorm) || aNorm.contains(p1Norm)) -> p0
                    // "Title - Movie" e.g. "Kesariya - Brahmastra"
                    else -> p0
                }
            }
            else -> firstSection
        }

        // Strip trailing boilerplate words like "Song", "Lyrical Video", subtitle/upload noise, etc.
        val cleaned = candidateTitle
            .replace(
                Regex("""(?i)\b(?:subtitulad[oa]s?(?:\s+(?:en|al)\s+espa[nñ]ol)?|traducid[oa]s?(?:\s+(?:en|al)\s+espa[nñ]ol)?|con\s+letras?|sub\.?\s*espa[nñ]ol)\b"""),
                " "
            )
            .replace(Regex("""(?i)\b(?:song|lyrical|full song)\b"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

        return cleaned.ifBlank { title.trim() }
    }

    /**
     * Verifies if two titles share high token overlap (>= 60%), preventing
     * completely different songs from matching while allowing variations in punctuation,
     * feat/with artists, and formatting tags.
     *
     * STRICT ALTERED RECORDING GATE: Never match an unrequested remix, cover, slowed+reverb,
     * live, or altered recording with an original track!
     */
    fun isTitleSimilar(targetTitle: String, candidateTitle: String, minOverlapRatio: Double = 0.6): Boolean {
        val targetAltered = extractAlteredVersions(targetTitle)
        val candidateAltered = extractAlteredVersions(candidateTitle)
        val unwantedAltered = candidateAltered - targetAltered
        if (unwantedAltered.isNotEmpty()) return false

        val missingAltered = targetAltered - candidateAltered
        if (missingAltered.isNotEmpty()) return false

        val tTokens = tokenizeTitle(cleanTitle(targetTitle))
        val cTokens = tokenizeTitle(cleanTitle(candidateTitle))
        if (tTokens.isEmpty() || cTokens.isEmpty()) return false
        val overlap = tTokens.intersect(cTokens).size
        val minSize = minOf(tTokens.size, cTokens.size)
        return (overlap.toDouble() / minSize.toDouble()) >= minOverlapRatio
    }

    fun tokenizeTitle(title: String): Set<String> {
        val norm = normalize(title).lowercase(Locale.ROOT)
        return norm.split(Regex("""[\s\p{Punct}]+"""))
            .filter { it.isNotBlank() && it !in STRIP_KEYWORDS }
            .toSet()
    }

    fun queries(target: Target): List<String> {
        val clean = cleanTitle(target.title, target.artist)
        val cleanParsed = searchableTitle(clean, target.artist)
        val fullParsed = searchableTitle(target.title, target.artist)
        val artist = primaryArtist(target.artist)
        val isLabel = isDistributorLabel(target.artist)

        val list = mutableListOf<String>()
        val hasSpecificArtist = artist.isNotBlank() && !isLabel

        if (cleanParsed.isNotBlank()) {
            if (hasSpecificArtist) {
                list.add("$cleanParsed $artist")
            } else {
                list.add(cleanParsed)
            }
        }
        val cleanWordCount = cleanParsed.split(' ').count { it.isNotBlank() }
        if (fullParsed.isNotBlank() && fullParsed != cleanParsed && cleanWordCount < 2) {
            if (hasSpecificArtist) {
                list.add("$fullParsed $artist")
            } else {
                list.add(fullParsed)
            }
        }
        return list.distinct()
    }

    internal fun searchableTitle(title: String, artist: String = ""): String =
        parseTitle(title, artist).let { (it.words + it.versions).joinToString(" ") }

    private val INITIALS_PREFIX_REGEX = Regex("""^(?:[A-Za-z]\s*\.\s*){1,4}[A-Za-z]?$""")

    internal fun primaryArtist(artist: String): String {
        val cleaned = normalize(artist.replace('_', ' ').replace(Regex("""\s*-\s*Topic\b""", RegexOption.IGNORE_CASE), ""))
        val parts = cleaned.split(ARTIST_SEPARATORS).map { it.trim() }.filter { it.isNotBlank() }
        if (parts.isEmpty()) return ""
        val first = parts[0]
        // Keep surname attached when an initial prefix like "K.J • Yesudas" gets split at a middle delimiter.
        val merged = if (parts.size > 1 && INITIALS_PREFIX_REGEX.matches(first)) {
            "$first ${parts[1]}"
        } else {
            first
        }
        return merged.replace(Regex("""\s+"""), " ").trim().trimEnd('.')
    }

    fun sharesArtist(wanted: String, got: String): Boolean {
        val want = artistNames(wanted)
        val have = artistNames(got)
        return want.isNotEmpty() && have.isNotEmpty() &&
            want.any { w -> have.any { h -> sameArtist(w, h) } }
    }

    const val DURATION_LIMIT_SEC = 18
    const val VIDEO_DURATION_LIMIT_SEC = 75
    const val MIN_FULL_TRACK_SEC = 45

    private val PREVIEW_MARKERS = listOf(
        "preview", "sample", "snippet", "teaser", "ringtone", "30s", "30sec"
    )

    private val MEME_PRANK_MARKERS = listOf(
        "meme", "memes", "prank", "pranks", "reel", "reels",
        "instagram", "insta", "tiktok", "funny", "viral",
        "sound effect", "sfx", "whatsapp", "status video", "#shorts"
    )

    fun isMemeOrPrankCandidate(candidateTitle: String, targetTitle: String): Boolean {
        val candLower = candidateTitle.lowercase(Locale.ROOT)
        val targetLower = targetTitle.lowercase(Locale.ROOT)
        return MEME_PRANK_MARKERS.any { marker ->
            val pattern = if (marker.startsWith("#") || marker.contains(" ")) {
                candLower.contains(marker) && !targetLower.contains(marker)
            } else {
                Regex("""\b${Regex.escape(marker)}\b""").containsMatchIn(candLower) &&
                    !Regex("""\b${Regex.escape(marker)}\b""").containsMatchIn(targetLower)
            }
            pattern
        }
    }

    fun isPreviewSnippet(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val lower = text.lowercase(Locale.ROOT)
        return PREVIEW_MARKERS.any { marker ->
            lower.contains(marker)
        }
    }

    fun isPreviewUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase(Locale.ROOT)
        return lower.contains("p.scdn.co") ||
            lower.contains("audio-preview") ||
            lower.contains("dzcdn.net/preview") ||
            lower.contains("/preview/") ||
            lower.contains("preview.mp3") ||
            lower.contains("preview-")
    }

    // ── Judging ─────────────────────────────────────────────────────────────

    fun best(candidates: List<SourceCandidate>, target: Target): SourceCandidate? =
        ranked(candidates, target).firstOrNull()

    fun ranked(candidates: List<SourceCandidate>, target: Target): List<SourceCandidate> =
        candidates
            .mapNotNull { candidate -> score(candidate, target)?.let { candidate to it } }
            .sortedByDescending { it.second }
            .map { it.first }

    fun score(candidate: SourceCandidate, target: Target): Int? {
        val hasBothIsrc = !target.isrc.isNullOrBlank() && !candidate.isrc.isNullOrBlank()
        val sameIsrc = hasBothIsrc && target.isrc.equals(candidate.isrc, ignoreCase = true)
        if (hasBothIsrc && !sameIsrc) return null

        val cleanTargetTitle = cleanTitle(target.title, target.artist)
        val cleanCandidateTitle = cleanTitle(candidate.title, candidate.artist)
        val wanted = parseTitle(target.title, target.artist)
        val wantedClean = parseTitle(cleanTargetTitle, target.artist)
        val got = parseTitle(candidate.title, candidate.artist)
        val gotClean = parseTitle(cleanCandidateTitle, candidate.artist)
        if (got.core.isBlank() && gotClean.core.isBlank()) return null
        if (wanted.core.isBlank() && wantedClean.core.isBlank()) return null

        val isTitleMatch = when {
            wanted.core == got.core || wantedClean.core == got.core ||
                (gotClean.core.isNotBlank() && (wanted.core == gotClean.core || wantedClean.core == gotClean.core)) -> true
            wanted.core.length <= 3 || got.core.length <= 3 -> false
            else -> {
                val tTokens = (wantedClean.words.ifEmpty { wanted.words }).toSet()
                val cTokens = (gotClean.words.ifEmpty { got.words }).toSet()
                if (tTokens.isEmpty() || cTokens.isEmpty()) {
                    false
                } else {
                    val overlap = tTokens.intersect(cTokens).size
                    val minSize = minOf(tTokens.size, cTokens.size)
                    val maxSize = maxOf(tTokens.size, cTokens.size)
                    (overlap.toDouble() / minSize.toDouble()) >= 0.75 &&
                        (overlap.toDouble() / maxSize.toDouble()) >= 0.60
                }
            }
        }
        if (!isTitleMatch) return null

        if (wanted.versions != got.versions && wantedClean.versions != got.versions &&
            wantedClean.versions != gotClean.versions) return null

        // Reject preview snippets, sample clips, and meme/reel/prank uploads
        if (isPreviewSnippet(candidate.title) || isPreviewSnippet(candidate.trackId)) {
            return null
        }
        if (isMemeOrPrankCandidate(candidate.title, target.title)) {
            return null
        }

        val candDuration = candidate.durationSec ?: secondsOf(candidate.durationText)

        // Strict 30s preview check: reject candidate <= 45s unless target explicitly expects a short interlude
        if (candDuration != null && candDuration <= MIN_FULL_TRACK_SEC) {
            val targetDuration = target.durationSec
            if (targetDuration == null || targetDuration > MIN_FULL_TRACK_SEC) {
                return null
            }
        }

        // Language & Script Isolation:
        // Reject Chinese/Japanese/Korean (CJK) candidates if target is Latin/Hindi, and vice-versa
        val targetHasCjk = CJK_REGEX.containsMatchIn(target.title) || CJK_REGEX.containsMatchIn(target.artist)
        val candHasCjk = CJK_REGEX.containsMatchIn(candidate.title) || CJK_REGEX.containsMatchIn(candidate.artist)
        if (!targetHasCjk && candHasCjk) return null
        if (targetHasCjk && !candHasCjk) return null

        val targetHasCyrillic = CYRILLIC_REGEX.containsMatchIn(target.title) || CYRILLIC_REGEX.containsMatchIn(target.artist)
        val candHasCyrillic = CYRILLIC_REGEX.containsMatchIn(candidate.title) || CYRILLIC_REGEX.containsMatchIn(candidate.artist)
        if (!targetHasCyrillic && candHasCyrillic) return null
        if (targetHasCyrillic && !candHasCyrillic) return null

        // Strict Artist Gate
        val targetArtistBlank = target.artist.isBlank()
        val candidateArtistBlank = candidate.artist.isBlank()
        val isTargetLabel = isDistributorLabel(target.artist)
        val isCandidateLabel = isDistributorLabel(candidate.artist)
        val candArtistTokens = artistNames(candidate.artist)
        val targetArtistTokens = artistNames(target.artist)
        val targetTitleNorm = normalize(target.title).lowercase(Locale.ROOT)
        val candidateTitleNorm = normalize(candidate.title).lowercase(Locale.ROOT)
        val titleWordsSet = (wanted.words + wantedClean.words).map { it.lowercase(Locale.ROOT) }.toSet()

        val artistInTargetTitle = candArtistTokens.any { a ->
            a.length >= 3 && !titleWordsSet.contains(a) && (
                targetTitleNorm.contains(a) ||
                a.split(" ").any { part -> part.length >= 4 && !titleWordsSet.contains(part) && targetTitleNorm.contains(part) }
            )
        }

        val targetArtistInCandTitle = targetArtistTokens.any { a ->
            a.length >= 3 && (
                candidateTitleNorm.contains(a) ||
                candidate.title.contains(a, ignoreCase = true) ||
                a.split(" ").any { part -> part.length >= 4 && (candidateTitleNorm.contains(part) || candidate.title.contains(part, ignoreCase = true)) }
            )
        }

        val creditedArtistScore = artistScore(target.artist, candidate.artist)
        val hasArtistMatch = creditedArtistScore != null || (isCandidateLabel && targetArtistInCandTitle)

        val isVideoCand = candidate.title.contains("video", ignoreCase = true) || candidate.format?.contains("video", ignoreCase = true) == true
        val allowVideoDrift = hasArtistMatch || isVideoCand

        // Severe duration mismatch guard (relaxed for music videos with cinematic intros)
        if (target.durationSec != null && candDuration != null && isSevereMismatch(target.durationSec, candDuration, allowVideoDrift)) {
            return null
        }

        val duration = durationScore(
            target.durationSec,
            candDuration,
            allowVideoDrift = allowVideoDrift,
        ) ?: return null

        val artistScoreVal: Int = when {
            candidateArtistBlank -> {
                if (!targetArtistBlank && !isTargetLabel) return null
                0
            }
            isTargetLabel -> {
                // When target is a distributor channel like T-Series/Sony Music, the real artist/singer
                // MUST appear in the target video title!
                if (!artistInTargetTitle) return null
                100
            }
            isCandidateLabel -> {
                // When candidate is uploaded by a distributor/label channel (T-Series, Sony Music, Saregama, etc.),
                // the real target artist must appear in candidate title or have artist overlap!
                if (creditedArtistScore != null) {
                    creditedArtistScore
                } else if (targetArtistInCandTitle) {
                    100
                } else {
                    return null
                }
            }
            targetArtistBlank -> {
                if (!artistInTargetTitle) return null
                100
            }
            else -> {
                // Target has a specific, known artist
                val credited = creditedArtistScore ?: run {
                    if (targetArtistInCandTitle) 100 else null
                } ?: return null
                credited
            }
        }

        val isrcBonus = if (sameIsrc) 500 else 0
        val atmosBonus = if (candidate.isDolbyAtmos && SourceResolver.preferencesManager?.dolbyAtmos == true) 300 else 0
        val qualityBonus = when {
            candidate.sourceQuality.equals("HI_RES_LOSSLESS", ignoreCase = true) -> 60
            candidate.isLossless || candidate.sourceQuality.equals("LOSSLESS", ignoreCase = true) -> 20
            else -> 0
        }
        return 1000 + isrcBonus + artistScoreVal + duration + atmosBonus + qualityBonus
    }

    private fun withinSeconds(got: Int?, wanted: Int?, maxDiffSec: Int): Boolean {
        if (got == null || wanted == null) return false
        return abs(got - wanted) <= maxDiffSec
    }

    fun secondsOf(duration: String?): Int? {
        if (duration.isNullOrBlank()) return null
        duration.toIntOrNull()?.let { return it }
        val parts = duration.split(':')
        return when (parts.size) {
            2 -> {
                val m = parts[0].trim().toIntOrNull() ?: return null
                val s = parts[1].trim().toIntOrNull() ?: return null
                m * 60 + s
            }
            3 -> {
                val h = parts[0].trim().toIntOrNull() ?: return null
                val m = parts[1].trim().toIntOrNull() ?: return null
                val s = parts[2].trim().toIntOrNull() ?: return null
                h * 3600 + m * 60 + s
            }
            else -> null
        }
    }

    // ── Internal Helpers ──────────────────────────────────────────────────

    internal data class TitleParts(
        val words: List<String>,
        val versions: Set<String>,
        val context: List<String>,
    ) {
        val core: String get() = words.joinToString(" ")
    }

    val VERSION_KEYWORDS = setOf(
        "remix", "mix", "live", "acoustic", "instrumental", "karaoke",
        "slowed", "reverb", "speed", "sped", "edit", "unplugged",
        "orchestral", "extended", "clean", "radio", "cover", "covers",
        "tribute", "parody", "remake", "mashup", "lofi", "lo-fi",
        "flip", "rework", "session", "dance", "club", "bass boosted", "8d"
    )

    val ALTERED_RECORDING_KEYWORDS = setOf(
        "remix", "mix", "live", "acoustic", "instrumental", "karaoke",
        "slowed", "reverb", "speed", "sped", "unplugged",
        "orchestral", "cover", "covers", "tribute", "parody",
        "remake", "mashup", "lofi", "lo-fi", "flip", "rework",
        "session", "dance", "club", "bass boosted", "8d"
    )

    fun extractAlteredVersions(title: String): Set<String> {
        val norm = normalize(title).lowercase(Locale.ROOT)
        val tokenRegex = Regex("""[\p{L}\p{M}\p{N}]+""")
        val tokens = tokenRegex.findAll(norm).map { it.value }.toSet()
        val found = mutableSetOf<String>()
        for (v in ALTERED_RECORDING_KEYWORDS) {
            if (v.contains(" ") || v.contains("-")) {
                if (norm.contains(v)) found.add(v)
            } else if (v in tokens) {
                found.add(v)
            }
        }
        return found
    }

    fun extractVersions(title: String): Set<String> {
        val norm = normalize(title).lowercase(Locale.ROOT)
        val tokenRegex = Regex("""[\p{L}\p{M}\p{N}]+""")
        val tokens = tokenRegex.findAll(norm).map { it.value }.toSet()
        val found = mutableSetOf<String>()
        for (v in VERSION_KEYWORDS) {
            if (v.contains(" ") || v.contains("-")) {
                if (norm.contains(v)) found.add(v)
            } else if (v in tokens) {
                found.add(v)
            }
        }
        return found
    }

    private val STRIP_KEYWORDS = setOf(
        "official", "audio", "video", "music", "lyric", "lyrics", "hd", "4k", "hq", "full"
    )

    private fun parseTitle(title: String, artist: String): TitleParts {
        val norm = normalize(title)
            .lowercase(Locale.ROOT)
            // Keep apostrophe contractions ("what's", "don't") intact instead of splitting "'s" into a separate token
            .replace(Regex("""(?<=[\p{L}\p{N}])['’\u02BC`](?=[\p{L}\p{N}])"""), "")
        // Clean brackets e.g. (Official Music Video), [Lyric Video]
        val words = mutableListOf<String>()
        val versions = mutableSetOf<String>()
        val context = mutableListOf<String>()

        val tokenRegex = Regex("""[\p{L}\p{N}]+""")
        val tokens = tokenRegex.findAll(norm).map { it.value }.toList()

        for (token in tokens) {
            when {
                token in VERSION_KEYWORDS -> versions.add(token)
                token in STRIP_KEYWORDS -> context.add(token)
                else -> words.add(token)
            }
        }

        return TitleParts(words = words, versions = versions, context = context)
    }

    private fun normalize(text: String): String =
        Normalizer.normalize(text.replace('_', ' '), Normalizer.Form.NFD)
            .replace(Regex("""\p{M}"""), "")
            .trim()

    private val ARTIST_SEPARATORS = Regex("""[,;&/•|]|\b(?:feat|ft|featuring|with|and|x)\b""", RegexOption.IGNORE_CASE)

    fun artistNames(artist: String): Set<String> =
        normalize(artist.replace('_', ' ').replace(Regex("""\s*-\s*Topic\b""", RegexOption.IGNORE_CASE), ""))
            .split(ARTIST_SEPARATORS)
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotBlank() }
            .toSet()

    private fun sameArtist(a: String, b: String): Boolean {
        if (a == b) return true
        val aAlpha = a.replace(Regex("""[^a-z0-9]"""), "").replace(Regex("""(vevo|official)$"""), "")
        val bAlpha = b.replace(Regex("""[^a-z0-9]"""), "").replace(Regex("""(vevo|official)$"""), "")
        if (aAlpha.isEmpty() || bAlpha.isEmpty()) return false
        if (aAlpha == bAlpha) return true
        val aTokens = a.split(Regex("""\s+""")).filter { it.isNotBlank() }.toSet()
        val bTokens = b.split(Regex("""\s+""")).filter { it.isNotBlank() }.toSet()
        if (aTokens.isEmpty() || bTokens.isEmpty()) return false
        val overlap = aTokens.intersect(bTokens).size
        return overlap > 0 && overlap == minOf(aTokens.size, bTokens.size)
    }

    private fun artistScore(wanted: String, got: String): Int? {
        val want = artistNames(wanted)
        val have = artistNames(got)
        if (want.isEmpty() || have.isEmpty()) return 0
        val overlap = want.count { w -> have.any { h -> sameArtist(w, h) } }
        return if (overlap > 0) overlap * 100 else null
    }

    fun isSevereMismatch(expectedSec: Int?, actualSec: Int?, allowVideoDrift: Boolean = false): Boolean {
        if (expectedSec == null || actualSec == null) return false
        val limit = if (allowVideoDrift) VIDEO_DURATION_LIMIT_SEC else DURATION_LIMIT_SEC
        return abs(actualSec - expectedSec) > limit
    }

    private fun durationScore(wantedSec: Int?, gotSec: Int?, allowVideoDrift: Boolean): Int? {
        if (wantedSec == null || gotSec == null) return 0
        if (isSevereMismatch(wantedSec, gotSec, allowVideoDrift)) return null
        val diff = abs(wantedSec - gotSec)
        val maxSlack = if (allowVideoDrift) VIDEO_DURATION_LIMIT_SEC else 15
        if (diff > maxSlack) return null
        return (maxSlack - diff) * 10
    }
}
