package com.varun.obsidian.core.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem

/**
 * Clean recovery for tracks that fail on an alternative (Addon / JioSaavn / Upgraded Hi-Res) source.
 * Converts the failed track to an explicit native YouTube stream request at the current position,
 * preventing song skipping and infinite retry loops.
 */
object PlaybackFallback {
    private const val DIRECT_YOUTUBE_PARAMETER = "direct"
    private const val FALLBACK_PARAMETER = "fallback"
    private const val MANIFEST_REOPEN_PARAMETER = "manifest_reopen"

    internal fun shouldSkipFallback(mediaId: String?, uriString: String): Boolean =
        com.varun.obsidian.core.data.repository.AudioStreamRepository.isLocalMediaId(mediaId) ||
            uriString.startsWith("content:", ignoreCase = true) ||
            uriString.startsWith("file:", ignoreCase = true)

    /**
     * Returns true when a deleted downloaded file should be forgotten and transparently
     * restreamed from YouTube instead of failing playback. Device-library (`local://`)
     * tracks return false because they have no remote stream behind them.
     */
    internal fun canRestreamMissingDownload(
        mediaId: String?,
        uriScheme: String?,
        isLocalLibraryId: Boolean,
        isValidRemoteVideoId: Boolean,
    ): Boolean {
        if (mediaId.isNullOrBlank() || isLocalLibraryId || !isValidRemoteVideoId) return false
        return uriScheme.equals("file", ignoreCase = true) || uriScheme.equals("content", ignoreCase = true)
    }

    fun isAlternative(uri: String, mediaId: String): Boolean {
        if (shouldSkipFallback(mediaId, uri)) return false
        if (uri.contains("$DIRECT_YOUTUBE_PARAMETER=1") || uri.contains("$FALLBACK_PARAMETER=1")) return false
        if (uri.contains("q=hifi")) return true
        if (StreamContainer.isAlternative(mediaId, uri)) return true
        return false
    }

    fun directYouTubeSourceUri(uri: String): String {
        val fragmentAt = uri.indexOf('#')
        val withoutFragment = if (fragmentAt >= 0) uri.substring(0, fragmentAt) else uri
        val fragment = if (fragmentAt >= 0) uri.substring(fragmentAt) else ""
        val queryAt = withoutFragment.indexOf('?')
        val base = if (queryAt >= 0) withoutFragment.substring(0, queryAt) else withoutFragment
        val kept = if (queryAt >= 0) {
            withoutFragment.substring(queryAt + 1)
                .split('&')
                .filter { part ->
                    val key = part.substringBefore('=')
                    key != DIRECT_YOUTUBE_PARAMETER &&
                        key != FALLBACK_PARAMETER &&
                        !key.startsWith("q") &&
                        key != MANIFEST_REOPEN_PARAMETER &&
                        key != "manifest_ticket"
                }
                .filter { it.isNotBlank() }
        } else {
            emptyList()
        }
        val params = kept + "$DIRECT_YOUTUBE_PARAMETER=1"
        return "$base?${params.joinToString("&")}$fragment"
    }

    /** Strips one-shot fallback flags so future replays/skips can search for Lossless/Atmos again. */
    fun withoutDirectFlags(uri: String): String {
        val fragmentAt = uri.indexOf('#')
        val withoutFragment = if (fragmentAt >= 0) uri.substring(0, fragmentAt) else uri
        val fragment = if (fragmentAt >= 0) uri.substring(fragmentAt) else ""
        val queryAt = withoutFragment.indexOf('?')
        if (queryAt < 0) return uri
        val base = withoutFragment.substring(0, queryAt)
        val kept = withoutFragment.substring(queryAt + 1)
            .split('&')
            .filter { part ->
                val key = part.substringBefore('=')
                part.isNotBlank() &&
                    key != DIRECT_YOUTUBE_PARAMETER &&
                    key != FALLBACK_PARAMETER &&
                    key != MANIFEST_REOPEN_PARAMETER &&
                    key != "manifest_ticket"
            }
        return if (kept.isEmpty()) "$base$fragment" else "$base?${kept.joinToString("&")}$fragment"
    }
}

fun MediaItem.toYouTubeFallbackMediaItem(): MediaItem? {
    val currentUri = localConfiguration?.uri ?: return null
    val uriStr = currentUri.toString()
    if (PlaybackFallback.shouldSkipFallback(mediaId, uriStr)) {
        return null
    }
    val cleanMetadata = mediaMetadata.buildUpon()
        .setExtras(Bundle(mediaMetadata.extras ?: Bundle()).apply {
            remove("EXTRA_QUALITY_UPGRADED")
        })
        .build()

    return buildUpon()
        .setUri(Uri.parse(PlaybackFallback.directYouTubeSourceUri(currentUri.toString())))
        .setMimeType(null)
        .setMediaMetadata(cleanMetadata)
        .build()
}
