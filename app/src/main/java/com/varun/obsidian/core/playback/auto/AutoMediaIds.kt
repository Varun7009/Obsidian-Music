package com.varun.obsidian.core.playback.auto

/**
 * Unambiguous, reversible MediaId scheme for Obsidian Music's Android Auto browse tree.
 *
 * Uses pure-Kotlin RFC 4648 URL-safe Base64 (no padding) so encoding/decoding works identically
 * on minSdk 24+, avoids API-33 URLDecoder/URLEncoder(String, Charset) calls, and is unit-testable
 * on the JVM without Android framework stubs.
 */
object AutoMediaIds {
    const val ROOT = "obsidian:root"
    const val RECENT_ROOT = "obsidian:recent"

    const val TAB_HOME = "obsidian:tab:home"
    const val TAB_LIBRARY = "obsidian:tab:library"
    const val TAB_DOWNLOADS = "obsidian:tab:downloads"
    const val TAB_HISTORY = "obsidian:tab:history"

    const val HOME_SHELF_PREFIX = "obsidian:home_shelf:"
    const val PLAYLIST_PREFIX = "obsidian:playlist:"
    const val DOWNLOADS_ALL = "obsidian:downloads:all"
    const val LOCAL_FOLDERS = "obsidian:local:folders"
    const val LOCAL_FOLDER_PREFIX = "obsidian:local:folder:"

    const val PLAY_HOME_PREFIX = "obsidian:play:home:"
    const val PLAY_PLAYLIST_PREFIX = "obsidian:play:playlist:"
    const val PLAY_DOWNLOAD_PREFIX = "obsidian:play:download:"
    const val PLAY_LOCAL_PREFIX = "obsidian:play:local:"
    const val PLAY_HISTORY_PREFIX = "obsidian:play:history:"
    const val PLAY_SEARCH_PREFIX = "obsidian:play:search:"

    fun homeShelf(shelfId: String): String = "$HOME_SHELF_PREFIX${encodeUrlSafeBase64(shelfId)}"

    fun playlist(playlistId: Long): String = "$PLAYLIST_PREFIX$playlistId"

    fun localFolder(folderPath: String): String = "$LOCAL_FOLDER_PREFIX${encodeUrlSafeBase64(folderPath)}"

    fun playHome(shelfId: String, videoId: String): String =
        "$PLAY_HOME_PREFIX${encodeUrlSafeBase64(shelfId)}:$videoId"

    fun playPlaylist(playlistId: Long, videoId: String): String =
        "$PLAY_PLAYLIST_PREFIX$playlistId:$videoId"

    fun playDownload(videoId: String): String = "$PLAY_DOWNLOAD_PREFIX$videoId"

    fun playLocal(folderPath: String, mediaId: String): String =
        "$PLAY_LOCAL_PREFIX${encodeUrlSafeBase64(folderPath)}:${encodeUrlSafeBase64(mediaId)}"

    fun playHistory(videoId: String): String = "$PLAY_HISTORY_PREFIX$videoId"

    fun playSearch(videoId: String): String = "$PLAY_SEARCH_PREFIX$videoId"

    fun isAutoId(mediaId: String?): Boolean = mediaId?.startsWith("obsidian:") == true

    fun parse(mediaId: String?): ParsedAutoId {
        if (mediaId.isNullOrBlank()) return ParsedAutoId.Unknown("")
        return when {
            mediaId == ROOT -> ParsedAutoId.Root
            mediaId == RECENT_ROOT -> ParsedAutoId.RecentRoot
            mediaId == TAB_HOME -> ParsedAutoId.TabHome
            mediaId == TAB_LIBRARY -> ParsedAutoId.TabLibrary
            mediaId == TAB_DOWNLOADS -> ParsedAutoId.TabDownloads
            mediaId == TAB_HISTORY -> ParsedAutoId.TabHistory
            mediaId == DOWNLOADS_ALL -> ParsedAutoId.DownloadsAll
            mediaId == LOCAL_FOLDERS -> ParsedAutoId.LocalFolders
            mediaId.startsWith(HOME_SHELF_PREFIX) -> {
                val encoded = mediaId.removePrefix(HOME_SHELF_PREFIX)
                val shelfId = decodeUrlSafeBase64(encoded)
                if (shelfId.isNullOrEmpty()) ParsedAutoId.Unknown(mediaId)
                else ParsedAutoId.HomeShelf(shelfId)
            }
            mediaId.startsWith(PLAYLIST_PREFIX) -> {
                val playlistId = mediaId.removePrefix(PLAYLIST_PREFIX).toLongOrNull()
                if (playlistId == null) ParsedAutoId.Unknown(mediaId)
                else ParsedAutoId.Playlist(playlistId)
            }
            mediaId.startsWith(LOCAL_FOLDER_PREFIX) -> {
                val encoded = mediaId.removePrefix(LOCAL_FOLDER_PREFIX)
                val folderPath = decodeUrlSafeBase64(encoded)
                if (folderPath.isNullOrEmpty()) ParsedAutoId.Unknown(mediaId)
                else ParsedAutoId.LocalFolder(folderPath)
            }
            mediaId.startsWith(PLAY_HOME_PREFIX) -> {
                val rest = mediaId.removePrefix(PLAY_HOME_PREFIX)
                val sep = rest.lastIndexOf(':')
                if (sep <= 0 || sep == rest.lastIndex) return ParsedAutoId.Unknown(mediaId)
                val shelfId = decodeUrlSafeBase64(rest.substring(0, sep))
                val videoId = rest.substring(sep + 1)
                if (shelfId.isNullOrEmpty() || videoId.isBlank()) ParsedAutoId.Unknown(mediaId)
                else ParsedAutoId.PlayHome(shelfId, videoId)
            }
            mediaId.startsWith(PLAY_PLAYLIST_PREFIX) -> {
                val rest = mediaId.removePrefix(PLAY_PLAYLIST_PREFIX)
                val sep = rest.indexOf(':')
                if (sep <= 0 || sep == rest.lastIndex) return ParsedAutoId.Unknown(mediaId)
                val playlistId = rest.substring(0, sep).toLongOrNull()
                val videoId = rest.substring(sep + 1)
                if (playlistId == null || videoId.isBlank()) ParsedAutoId.Unknown(mediaId)
                else ParsedAutoId.PlayPlaylist(playlistId, videoId)
            }
            mediaId.startsWith(PLAY_DOWNLOAD_PREFIX) -> {
                val videoId = mediaId.removePrefix(PLAY_DOWNLOAD_PREFIX)
                if (videoId.isBlank()) ParsedAutoId.Unknown(mediaId)
                else ParsedAutoId.PlayDownload(videoId)
            }
            mediaId.startsWith(PLAY_LOCAL_PREFIX) -> {
                val rest = mediaId.removePrefix(PLAY_LOCAL_PREFIX)
                val sep = rest.indexOf(':')
                if (sep <= 0 || sep == rest.lastIndex) return ParsedAutoId.Unknown(mediaId)
                val folderPath = decodeUrlSafeBase64(rest.substring(0, sep))
                val decodedMediaId = decodeUrlSafeBase64(rest.substring(sep + 1))
                if (folderPath.isNullOrEmpty() || decodedMediaId.isNullOrEmpty()) {
                    ParsedAutoId.Unknown(mediaId)
                } else {
                    ParsedAutoId.PlayLocal(folderPath, decodedMediaId)
                }
            }
            mediaId.startsWith(PLAY_HISTORY_PREFIX) -> {
                val videoId = mediaId.removePrefix(PLAY_HISTORY_PREFIX)
                if (videoId.isBlank()) ParsedAutoId.Unknown(mediaId)
                else ParsedAutoId.PlayHistory(videoId)
            }
            mediaId.startsWith(PLAY_SEARCH_PREFIX) -> {
                val videoId = mediaId.removePrefix(PLAY_SEARCH_PREFIX)
                if (videoId.isBlank()) ParsedAutoId.Unknown(mediaId)
                else ParsedAutoId.PlaySearch(videoId)
            }
            mediaId.startsWith("obsidian:") -> ParsedAutoId.Unknown(mediaId)
            else -> ParsedAutoId.RawTrack(mediaId)
        }
    }

    private const val BASE64_URL_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    private val BASE64_DECODE_TABLE = IntArray(256) { -1 }.apply {
        BASE64_URL_ALPHABET.forEachIndexed { index, ch -> this[ch.code] = index }
        // Accept standard Base64 chars too for resilience.
        this['+'.code] = 62
        this['/'.code] = 63
    }

    fun encodeUrlSafeBase64(input: String): String {
        val bytes = input.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) return ""
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val hasB1 = i + 1 < bytes.size
            val hasB2 = i + 2 < bytes.size
            val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0

            out.append(BASE64_URL_ALPHABET[b0 ushr 2])
            out.append(BASE64_URL_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            if (hasB1) {
                out.append(BASE64_URL_ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
            }
            if (hasB2) {
                out.append(BASE64_URL_ALPHABET[b2 and 0x3F])
            }
            i += 3
        }
        return out.toString()
    }

    fun decodeUrlSafeBase64(encoded: String): String? {
        if (encoded.isEmpty()) return ""
        val clean = encoded.trimEnd('=')
        if (clean.length % 4 == 1) return null
        val out = ByteArray((clean.length * 3) / 4)
        var outIndex = 0
        var i = 0
        while (i < clean.length) {
            val c0 = clean[i].code
            val c1 = if (i + 1 < clean.length) clean[i + 1].code else -1
            val c2 = if (i + 2 < clean.length) clean[i + 2].code else -1
            val c3 = if (i + 3 < clean.length) clean[i + 3].code else -1

            val v0 = if (c0 in 0..255) BASE64_DECODE_TABLE[c0] else -1
            val v1 = if (c1 in 0..255) BASE64_DECODE_TABLE[c1] else -1
            if (v0 < 0 || v1 < 0) return null

            val v2 = if (c2 >= 0) {
                if (c2 !in 0..255) return null
                BASE64_DECODE_TABLE[c2].also { if (it < 0) return null }
            } else 0
            val v3 = if (c3 >= 0) {
                if (c3 !in 0..255) return null
                BASE64_DECODE_TABLE[c3].also { if (it < 0) return null }
            } else 0

            out[outIndex++] = ((v0 shl 2) or (v1 ushr 4)).toByte()
            if (c2 >= 0) {
                out[outIndex++] = (((v1 and 0x0F) shl 4) or (v2 ushr 2)).toByte()
            }
            if (c3 >= 0) {
                out[outIndex++] = (((v2 and 0x03) shl 6) or v3).toByte()
            }
            i += 4
        }
        return String(out, 0, outIndex, Charsets.UTF_8)
    }
}

sealed class ParsedAutoId {
    data object Root : ParsedAutoId()
    data object RecentRoot : ParsedAutoId()
    data object TabHome : ParsedAutoId()
    data object TabLibrary : ParsedAutoId()
    data object TabDownloads : ParsedAutoId()
    data object TabHistory : ParsedAutoId()
    data object DownloadsAll : ParsedAutoId()
    data object LocalFolders : ParsedAutoId()
    data class HomeShelf(val shelfId: String) : ParsedAutoId()
    data class Playlist(val playlistId: Long) : ParsedAutoId()
    data class LocalFolder(val folderPath: String) : ParsedAutoId()

    data class PlayHome(val shelfId: String, val videoId: String) : ParsedAutoId()
    data class PlayPlaylist(val playlistId: Long, val videoId: String) : ParsedAutoId()
    data class PlayDownload(val videoId: String) : ParsedAutoId()
    data class PlayLocal(val folderPath: String, val mediaId: String) : ParsedAutoId()
    data class PlayHistory(val videoId: String) : ParsedAutoId()
    data class PlaySearch(val videoId: String) : ParsedAutoId()
    data class RawTrack(val rawId: String) : ParsedAutoId()
    data class Unknown(val rawId: String) : ParsedAutoId()
}
