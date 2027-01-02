package com.varun.obsidian.core.playback

import androidx.media3.common.MimeTypes
import java.util.Locale

/**
 * Manifest and stream container detection.
 */
object StreamContainer {
    private const val MAX_REMEMBERED = 64
    private const val REOPEN_PARAMETER = "manifest_reopen"
    private val declared = boundedLruMap<String, String>(MAX_REMEMBERED)
    private val serving = boundedLruMap<String, String>(MAX_REMEMBERED)
    private val alternatives = boundedLruMap<String, Boolean>(MAX_REMEMBERED)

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
        synchronized(declared) { declared[url] = mime }
    }

    fun manifestMimeOf(url: String): String? {
        synchronized(declared) { declared[url] }?.let { return it }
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
        synchronized(serving) { serving[mediaId] = url }
    }

    fun lastServedUrl(mediaId: String): String? = synchronized(serving) { serving[mediaId] }

    fun mediaIdForUrl(url: String): String? = synchronized(serving) {
        serving.entries.firstOrNull { it.value == url }?.key
    }

    fun manifestServing(mediaId: String): String? = lastServedUrl(mediaId)?.let(::manifestMimeOf)

    fun recordAlternative(mediaId: String, isAlternative: Boolean) {
        synchronized(alternatives) { alternatives[mediaId] = isAlternative }
    }

    fun isAlternative(mediaId: String, uri: String = ""): Boolean {
        if (uri.contains("direct=1") || uri.contains("fallback=1")) return false
        if (uri.contains("q=hifi")) return true
        return synchronized(alternatives) { alternatives[mediaId] == true }
    }

    fun clear(mediaId: String) {
        synchronized(serving) { serving.remove(mediaId) }
        synchronized(alternatives) { alternatives.remove(mediaId) }
    }

    fun clearAll() {
        synchronized(serving) { serving.clear() }
        synchronized(alternatives) { alternatives.clear() }
        synchronized(declared) { declared.clear() }
    }

    fun markedForManifestReopen(uri: String, mime: String): String {
        val transport = when (mime) {
            MimeTypes.APPLICATION_MPD -> "dash"
            MimeTypes.APPLICATION_M3U8 -> "hls"
            else -> return uri
        }
        val clean = withoutManifestReopen(uri)
        val fragmentAt = clean.indexOf('#')
        val base = if (fragmentAt >= 0) clean.substring(0, fragmentAt) else clean
        val fragment = if (fragmentAt >= 0) clean.substring(fragmentAt) else ""
        val separator = if ('?' in base) '&' else '?'
        return "$base$separator$REOPEN_PARAMETER=$transport$fragment"
    }

    /** Strips any inherited manifest_reopen / manifest_ticket query params from [uri]. */
    fun withoutManifestReopen(uri: String): String {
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
                part.isNotBlank() && key != REOPEN_PARAMETER && key != "manifest_ticket"
            }
        return if (kept.isEmpty()) "$base$fragment" else "$base?${kept.joinToString("&")}$fragment"
    }
}
