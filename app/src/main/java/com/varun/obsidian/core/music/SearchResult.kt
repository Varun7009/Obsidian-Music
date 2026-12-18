package com.varun.obsidian.core.music

import androidx.compose.runtime.Immutable
import androidx.media3.common.MediaItem

@Immutable
data class SearchResult(
    val videoId: String,
    val title: String,
    val uploader: String,
    val thumbnailUrl: String,
    val views: Long = 0,
    val type: String = "song", // "song", "artist", "album", "playlist", "video"
    val playableId: String? = null,
    val canonicalId: String = generateCanonicalId(title, uploader),
    val language: String = "en",
    val qualityScore: Int = 0,
    val durationSeconds: Int = 0,
    val recencyScore: Float = 0f,
    val trendingScore: Float = 0f,
    val subtitle: String? = null,
    val albumId: String? = null,
    val albumName: String? = null,
    val artistId: String? = null,
    val artistBrowseIds: Map<String, String> = emptyMap(),
    // Provider recording metadata. A missing badge or a UI locale is not evidence.
    val isrc: String? = null,
    val isExplicit: Boolean? = null,
    val recordingLanguage: String? = null
) {
    val isVideo: Boolean get() = type.equals("video", ignoreCase = true)
}

val MediaItem.isVideo: Boolean
    get() = localConfiguration?.uri?.getQueryParameter("m") == "1" ||
        mediaMetadata.extras?.getBoolean("isVideo") == true

@Immutable
data class TrackLinks(
    val videoId: String,
    val title: String,
    val artist: String,
    val artistId: String? = null,
    val albumId: String? = null,
    val albumName: String? = null,
    val artistBrowseIds: Map<String, String> = emptyMap()
)

private val variantTags = Regex(
    """(?i)\((?:feat\..*?|ft\..*?|remix|remastered|re-recorded|live|acoustic|instrumental|sped up|slowed(?: \+ reverb)?|radio edit|extended mix|karaoke|cover)\)|\[feat\..*?]|- topic|official video|official audio|lyrics|hq|4k"""
)
private val nonRecordingCharacters = Regex("""[^\p{L}\p{M}\p{N}]""")
private val topicSuffix = Regex("(?i) - topic$")

fun generateCanonicalId(rawTitle: String, artist: String): String {
    // Retain combining marks and non-Latin scripts. Stripping them collapsed unrelated recordings.
    val title = rawTitle.lowercase().replace(variantTags, "").replace(nonRecordingCharacters, "")
    val cleanArtist = artist.lowercase().replace(topicSuffix, "").replace(nonRecordingCharacters, "")
    return "$title::$cleanArtist"
}
