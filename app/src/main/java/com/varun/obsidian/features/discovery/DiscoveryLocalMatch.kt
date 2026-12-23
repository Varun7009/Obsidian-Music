package com.varun.obsidian.features.discovery

import com.varun.obsidian.core.data.local.DownloadEntity
import com.varun.obsidian.core.data.local.DownloadState
import com.varun.obsidian.features.home.domain.model.HomeTrack
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

private val spacing = Regex("[\\p{Z}\\s]+")
private fun strictRecordingField(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT).replace(spacing, " ")

private fun strictArtist(artist: String) = strictRecordingField(artist).removeSuffix(" - topic").trim()

internal fun completedDiscoverAudio(row: DownloadEntity): Boolean =
    row.status == DownloadState.COMPLETED.name && !row.localFilePath.isNullOrBlank()

internal data class DiscoverLocalMatch(val download: DownloadEntity, val sameCatalogId: Boolean)

/** Do not treat Discover's broad title/artist dedupe ID as a recording identifier. */
internal fun matchDiscoverLocalAudio(track: HomeTrack, rows: List<DownloadEntity>): DiscoverLocalMatch? {
    val completed = rows.filter(::completedDiscoverAudio)
    completed.firstOrNull { it.videoId == track.videoId }?.let { return DiscoverLocalMatch(it, true) }
    if (track.durationSeconds <= 0) return null
    val title = strictRecordingField(track.title)
    val artist = strictArtist(track.artist)
    if (title.isBlank() || artist.isBlank() || artist == "unknown") return null
    val match = completed.filter { strictRecordingField(it.title) == title && strictArtist(it.artist) == artist }
        .distinctBy { it.videoId }.singleOrNull() ?: return null
    return DiscoverLocalMatch(match, false)
}

internal fun isExpectedDiscoverDuration(track: HomeTrack, actualMs: Long, sameCatalogId: Boolean): Boolean =
    actualMs >= DISCOVER_SAMPLE_MS && (sameCatalogId ||
        (track.durationSeconds > 0 && abs(actualMs - track.durationSeconds.toLong() * 1_000L) <= 1_500L))

internal fun preferDiscoverLocalRecording(
    candidates: List<HomeTrack>, completedIds: Set<String>, recordingKey: (HomeTrack) -> String,
): List<HomeTrack> {
    val chosen = linkedMapOf<String, HomeTrack>()
    candidates.forEach { track ->
        val key = recordingKey(track)
        val earlier = chosen[key]
        if (earlier == null || (track.videoId in completedIds && earlier.videoId !in completedIds &&
                strictRecordingField(track.title) == strictRecordingField(earlier.title) &&
                strictArtist(track.artist) == strictArtist(earlier.artist))) chosen[key] = track
    }
    return chosen.values.toList()
}
