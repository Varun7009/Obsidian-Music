package com.varun.obsidian.core.playback

import androidx.media3.common.MimeTypes
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Manifest and stream container detection.
 */
object StreamContainer {
    private const val MAX_REMEMBERED = 64
    private const val REOPEN_PARAMETER = "manifest_reopen"
    private val declared = ConcurrentHashMap<String, String>()
    private val serving = ConcurrentHashMap<String, String>()
    private val alternatives = ConcurrentHashMap<String, Boolean>()

    private val EXTENSIONLESS_HLS_HINT = Regex(
        """(?:[?&](?:manifest_reopen|format|type|mime|transport|container)=|/)(?:hls|m3u8)(?:[/?&#]|$)""",
        RegexOption.IGNORE_CASE
    )
    private val EXTENSIONLESS_DASH_HINT = Regex(
        """(?:[?&](?:manifest_reopen|format|type|mime|transport|container)=|/)(?:dash|mpd)(?:[/?&#]|$)""",
        RegexOption.IGNORE_CASE
    )

    fun declare(url: String, transport: String) {
        val mime = when (transport.lowercase(Locale.ROOT).trim()) {
            "hls", "m3u8" -> MimeTypes.APPLICATION_M3U8
            "dash", "mpd" -> MimeTypes.APPLICATION_MPD
            else -> return
        }
        if (declared.size >= MAX_REMEMBERED) declared.clear()
        declared[url] = mime
    }

    fun manifestMimeOf(url: String): String? {
        declared[url]?.let { return it }
        val lower = url.lowercase(Locale.ROOT)
        if (lower.startsWith("data:")) {
            return when {
                lower.startsWith("data:application/dash+xml") || lower.startsWith("data:application/mpd") -> MimeTypes.APPLICATION_MPD
                lower.startsWith("data:application/vnd.apple.mpegurl") || lower.startsWith("data:application/x-mpegurl") -> MimeTypes.APPLICATION_M3U8
                else -> null
            }
        }
        val ext = url.substringBefore('?').substringAfterLast('.').lowercase(Locale.ROOT)
        if (ext == "m3u8") return MimeTypes.APPLICATION_M3U8
        if (ext == "mpd") return MimeTypes.APPLICATION_MPD
        if (EXTENSIONLESS_HLS_HINT.containsMatchIn(lower)) return MimeTypes.APPLICATION_M3U8
        if (EXTENSIONLESS_DASH_HINT.containsMatchIn(lower)) return MimeTypes.APPLICATION_MPD
        return null
    }

    fun isManifest(url: String): Boolean = manifestMimeOf(url) != null

    fun served(mediaId: String, url: String) {
        if (serving.size >= MAX_REMEMBERED) serving.clear()
        serving[mediaId] = url
    }

    fun lastServedUrl(mediaId: String): String? = serving[mediaId]

    fun mediaIdForUrl(url: String): String? = serving.entries.firstOrNull { it.value == url }?.key

    fun manifestServing(mediaId: String): String? = serving[mediaId]?.let(::manifestMimeOf)

    fun recordAlternative(mediaId: String, isAlternative: Boolean) {
        if (alternatives.size >= MAX_REMEMBERED) alternatives.clear()
        alternatives[mediaId] = isAlternative
    }

    fun isAlternative(mediaId: String, uri: String = ""): Boolean {
        if (uri.contains("direct=1") || uri.contains("fallback=1")) return false
        if (uri.contains("q=hifi")) return true
        return alternatives[mediaId] == true
    }

    fun clear(mediaId: String) {
        serving.remove(mediaId)
        alternatives.remove(mediaId)
    }

    fun clearAll() {
        serving.clear()
        alternatives.clear()
        declared.clear()
    }

    fun markedForManifestReopen(uri: String, mime: String): String {
        val transport = when (mime) {
            MimeTypes.APPLICATION_MPD -> "dash"
            MimeTypes.APPLICATION_M3U8 -> "hls"
            else -> return uri
        }
        val fragmentAt = uri.indexOf('#')
        val base = if (fragmentAt >= 0) uri.substring(0, fragmentAt) else uri
        val fragment = if (fragmentAt >= 0) uri.substring(fragmentAt) else ""
        val separator = if ('?' in base) '&' else '?'
        return "$base$separator$REOPEN_PARAMETER=$transport$fragment"
    }
}
