package com.varun.obsidian.core.social.discord

import java.net.URI
import kotlin.math.abs

/** Only public listening metadata goes to the official Social SDK. */
internal data class DiscordLocalActivity(
    val trackId: String,
    val title: String,
    val artist: String,
    val artwork: String?,
    val artworkText: String?,
    val startMs: Long,
    val endMs: Long,
    val buttonUrl: String?,
    val qualityLabel: String = "",
) {
    fun equivalentTo(other: DiscordLocalActivity): Boolean =
        copy(startMs = other.startMs, endMs = other.endMs) == other &&
            (startMs == 0L) == (other.startMs == 0L) &&
            (endMs == 0L) == (other.endMs == 0L) &&
            abs(startMs - other.startMs) < SEEK_THRESHOLD_MS &&
            abs(endMs - other.endMs) < SEEK_THRESHOLD_MS

    companion object {
        private const val SEEK_THRESHOLD_MS = 1_000L
        private val PUBLIC_ARTWORK_HOSTS = setOf(
            "i.ytimg.com", "i1.ytimg.com", "i2.ytimg.com", "i3.ytimg.com", "i4.ytimg.com",
            "lh3.googleusercontent.com", "lh4.googleusercontent.com",
            "lh5.googleusercontent.com", "lh6.googleusercontent.com",
            "yt3.ggpht.com", "yt3.googleusercontent.com", "i.scdn.co",
        )

        internal fun publicArtwork(raw: String): String? = runCatching {
            val uri = URI(raw.trim())
            // Reject credentials, signed/query-bearing URLs, fragments,
            // internal servers, local files and unexpected CDN hosts.
            raw.trim().takeIf {
                uri.scheme.equals("https", ignoreCase = true) &&
                    uri.host?.lowercase() in PUBLIC_ARTWORK_HOSTS &&
                    uri.userInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
                    uri.port == -1 && !uri.path.isNullOrBlank() &&
                    it.length >= 10 && it.toByteArray(Charsets.UTF_8).size <= 300
            }
        }.getOrNull()

        fun create(track: DiscordNowPlaying, cfg: DiscordRpcConfig, nowMs: Long): DiscordLocalActivity? {
            if (!cfg.enabled || (!track.isPlaying && !cfg.showWhenPaused)) return null
            if (track.title.isBlank() && track.artist.isBlank()) return null
            val title = DiscordRpcPayloadBuilder.clampPresenceField(track.title.ifBlank { "Unknown Track" })
            val artist = track.artist.ifBlank { DiscordRpcPayloadBuilder.APP_NAME }
            val quality = track.qualityLabel.trim()
            val state = DiscordRpcPayloadBuilder.clampPresenceField(
                if (track.isPlaying) artist else "Paused - $artist"
            )
            val age = (nowMs - track.updatedAtMs).coerceAtLeast(0L)
            val position = (track.positionMs.coerceAtLeast(0L) + if (track.isPlaying) age else 0L)
                .let { if (track.durationMs > 0) it.coerceAtMost(track.durationMs) else it }
            val speed = track.playbackSpeed.takeIf { it.isFinite() && it in 0.25f..4.0f } ?: 1.0f
            val scaledPos = (position / speed).toLong()
            val scaledDuration = if (track.durationMs > 0) (track.durationMs / speed).toLong() else 0L
            val start = if (cfg.showTimestamps && track.isPlaying) (nowMs - scaledPos).coerceAtLeast(1L) else 0L
            val end = if (start > 0 && scaledDuration > 0) start + scaledDuration else 0L
            val artwork = if (cfg.showArtwork) publicArtwork(track.artworkUrl) else null
            val albumBase = track.album.ifBlank { title }
            val lineThree = quality.ifBlank { albumBase }
            return DiscordLocalActivity(
                trackId = track.videoId,
                title = title,
                artist = state,
                artwork = artwork,
                artworkText = artwork?.let {
                    DiscordRpcPayloadBuilder.clampPresenceField(lineThree)
                },
                startMs = start,
                endMs = end,
                buttonUrl = if (cfg.showButtons) DiscordRpcPayloadBuilder.buildSongLinkUrl(track.videoId) else null,
                qualityLabel = quality,
            )
        }
    }
}