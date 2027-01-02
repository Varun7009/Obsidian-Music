package com.varun.obsidian.core.social.listentogether

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Enforces Obsidian Music-only Listen Together rooms on top of the relay transport.
 *
 * Wire usernames carry a compact 8-character ASCII verification tag (`#OBXXXXX`)
 * computed with HMAC-SHA256 so non-Obsidian clients are rejected automatically before
 * approval, while [displayUsername] strips the tag cleanly everywhere in the UI.
 */
object ObsidianRoomGuard {
    const val MAX_DISPLAY_NAME_LENGTH = 40

    private const val TAG_MARKER = "#OB"
    private const val TAG_HASH_LENGTH = 5
    private const val FULL_TAG_LENGTH = TAG_MARKER.length + TAG_HASH_LENGTH
    private const val HMAC_ALGO = "HmacSHA256"
    private const val HEX_CHARS = "0123456789ABCDEF"

    // App-scoped key bytes (not a user credential) used solely for room client verification.
    private val ROOM_GUARD_KEY = "ObsidianMusic::ListenTogether::RoomGuard::v1".toByteArray(Charsets.UTF_8)

    private val TAG_SUFFIX_REGEX = Regex("#OB[0-9A-F]{$TAG_HASH_LENGTH}$")

    fun tagForHost(rawUsername: String): String {
        val clean = cleanBaseName(rawUsername)
        val sig = computeTag("HOST|$clean")
        return "$clean$TAG_MARKER$sig"
    }

    fun tagForGuest(rawUsername: String, roomCode: String): String {
        val clean = cleanBaseName(rawUsername)
        val code = roomCode.trim().uppercase()
        val sig = computeTag("GUEST|$code|$clean")
        return "$clean$TAG_MARKER$sig"
    }

    fun isVerifiedHost(wireUsername: String): Boolean {
        val split = splitTag(wireUsername) ?: return false
        val (clean, tag) = split
        val expected = computeTag("HOST|$clean")
        return constantTimeEquals(tag, expected)
    }

    fun isVerifiedGuest(wireUsername: String, roomCode: String): Boolean {
        val split = splitTag(wireUsername) ?: return false
        val (clean, tag) = split
        val code = roomCode.trim().uppercase()
        if (code.isEmpty()) return false
        val expected = computeTag("GUEST|$code|$clean")
        return constantTimeEquals(tag, expected)
    }

    fun displayUsername(wireUsername: String): String {
        val trimmed = wireUsername.trim()
        val stripped = trimmed.replace(TAG_SUFFIX_REGEX, "").trim()
        return stripped.ifBlank { trimmed }
    }

    private fun cleanBaseName(rawUsername: String): String =
        rawUsername.trim()
            .replace(TAG_SUFFIX_REGEX, "")
            .trim()
            .take(MAX_DISPLAY_NAME_LENGTH)

    private fun splitTag(wireUsername: String): Pair<String, String>? {
        val trimmed = wireUsername.trim()
        if (trimmed.length <= FULL_TAG_LENGTH) return null
        val markerStart = trimmed.length - FULL_TAG_LENGTH
        if (!trimmed.startsWith(TAG_MARKER, startIndex = markerStart)) return null
        val clean = trimmed.substring(0, markerStart).trim()
        if (clean.isEmpty()) return null
        val tag = trimmed.substring(markerStart + TAG_MARKER.length).uppercase()
        if (tag.length != TAG_HASH_LENGTH || tag.any { it !in HEX_CHARS }) return null
        return clean to tag
    }

    private fun computeTag(payload: String): String {
        val mac = Mac.getInstance(HMAC_ALGO)
        mac.init(SecretKeySpec(ROOM_GUARD_KEY, HMAC_ALGO))
        val digest = mac.doFinal(payload.toByteArray(Charsets.UTF_8))
        val chars = CharArray(TAG_HASH_LENGTH)
        var bitPos = 0
        for (i in 0 until TAG_HASH_LENGTH) {
            val byteIdx = i / 2
            val value = if (i % 2 == 0) {
                (digest[byteIdx].toInt() ushr 4) and 0x0F
            } else {
                digest[byteIdx].toInt() and 0x0F
            }
            chars[i] = HEX_CHARS[value]
            bitPos += 4
        }
        return String(chars)
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
}
