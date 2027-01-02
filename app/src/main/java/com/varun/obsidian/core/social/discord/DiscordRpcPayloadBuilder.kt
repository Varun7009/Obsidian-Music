package com.varun.obsidian.core.social.discord

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

data class DiscordPkcePair(
    val codeVerifier: String,
    val codeChallenge: String,
    val state: String,
    val scopes: String = DiscordRpcPayloadBuilder.OAUTH_SCOPES,
)

/**
 * Pure Kotlin Discord OAuth2 (PKCE) & Rich Presence payload builders.
 * Zero Android dependencies so every edge case is directly unit-testable.
 */
object DiscordRpcPayloadBuilder {
    const val APPLICATION_ID = "1557456005737226270"
    const val APP_NAME = "Obsidian Music"
    const val APP_WEBSITE_HOST = "obsidian-website-chi.vercel.app"
    const val APP_WEBSITE_URL = "https://$APP_WEBSITE_HOST/"
    const val FALLBACK_ASSET_KEY = "obsidian_logo"

    const val REDIRECT_SCHEME = "discord-$APPLICATION_ID"
    const val REDIRECT_PATH = "/authorize/callback"
    const val REDIRECT_URI = "$REDIRECT_SCHEME:$REDIRECT_PATH"
    const val OAUTH_SCOPES = "identify"
    const val PRESENCE_SCOPE = "sdk.social_layer_presence"
    const val LINKED_SCOPES = "identify openid $PRESENCE_SCOPE"
    fun hasLinkedPresenceGrant(scope: String?): Boolean {
        val granted = scope.orEmpty().split(Regex("\\s+")).toSet()
        return setOf("identify", "openid", PRESENCE_SCOPE).all { it in granted }
    }

    const val OAUTH_AUTHORIZE_URL = "https://discord.com/oauth2/authorize"
    const val OAUTH_TOKEN_URL = "https://discord.com/api/v10/oauth2/token"
    const val USERS_ME_URL = "https://discord.com/api/v10/users/@me"

    const val ACTIVITY_TYPE_LISTENING = 2

    private val YOUTUBE_VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private val secureRandom = SecureRandom()

    fun generatePkcePair(linked: Boolean = false): DiscordPkcePair {
        val verifierBytes = ByteArray(48).also(secureRandom::nextBytes)
        val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(verifierBytes)
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        val stateBytes = ByteArray(24).also(secureRandom::nextBytes)
        val state = Base64.getUrlEncoder().withoutPadding().encodeToString(stateBytes)
        return DiscordPkcePair(
            codeVerifier = verifier,
            codeChallenge = challenge,
            state = state,
            scopes = if (linked) LINKED_SCOPES else OAUTH_SCOPES,
        )
    }

    fun buildOAuthAuthorizeUrl(state: String, codeChallenge: String, scopes: String = OAUTH_SCOPES): String {
        fun enc(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())
        return "$OAUTH_AUTHORIZE_URL" +
            "?response_type=code" +
            "&client_id=${enc(APPLICATION_ID)}" +
            "&scope=${enc(scopes)}" +
            "&redirect_uri=${enc(REDIRECT_URI)}" +
            "&state=${enc(state)}" +
            "&code_challenge=${enc(codeChallenge)}" +
            "&code_challenge_method=S256" +
            "&prompt=consent"
    }

    fun isMatchingRedirect(scheme: String?, path: String?): Boolean {
        if (!scheme.equals(REDIRECT_SCHEME, ignoreCase = true)) return false
        val cleanPath = path.orEmpty()
        return cleanPath == REDIRECT_PATH || cleanPath.startsWith("$REDIRECT_PATH/")
    }

    fun hasPresenceScope(scopeString: String?): Boolean =
        scopeString
            ?.split(Regex("\\s+"))
            ?.any { it.equals(PRESENCE_SCOPE, ignoreCase = true) } == true

    /**
     * Discord requires Rich Presence `details`/`state`/`large_text` strings to be
     * between 2 and 128 characters. Shorter values are padded with a zero-width space
     * so single-letter titles like "I" or "X" still display cleanly without API errors.
     */
    fun clampPresenceField(raw: String, maxLen: Int = 128): String {
        val cleaned = raw.trim().replace(Regex("\\s+"), " ")
        if (cleaned.isEmpty()) return ""
        val trimmed = if (cleaned.length > maxLen) cleaned.take(maxLen - 1).trimEnd() + "…" else cleaned
        return if (trimmed.length == 1) "$trimmed\u200B" else trimmed
    }

    fun isValidYouTubeVideoId(mediaId: String?): Boolean =
        !mediaId.isNullOrBlank() && YOUTUBE_VIDEO_ID_REGEX.matches(mediaId.trim())

    fun buildSongLinkUrl(videoId: String?): String? {
        val clean = videoId?.trim().orEmpty()
        if (!isValidYouTubeVideoId(clean)) return null
        return "$APP_WEBSITE_URL?v=$clean"
    }

    fun extractSongVideoId(uriString: String?): String? {
        val raw = uriString?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val path = uri.path.orEmpty().lowercase()
        val isWebsiteSongLink = (scheme == "https" || scheme == "http") &&
            host == APP_WEBSITE_HOST &&
            (path.isEmpty() || path == "/" || path == "/play" || path == "/watch")
        val isCustomSongLink = scheme == "obsidian" && host == "play"
        if (!isWebsiteSongLink && !isCustomSongLink) return null
        val query = uri.rawQuery ?: return null
        val vParam = query.split('&')
            .asSequence()
            .mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) return@mapNotNull null
                val key = runCatching { URLDecoder.decode(pair.substring(0, idx), Charsets.UTF_8.name()) }.getOrNull()
                    ?: return@mapNotNull null
                val value = runCatching { URLDecoder.decode(pair.substring(idx + 1), Charsets.UTF_8.name()) }.getOrNull()
                    ?: return@mapNotNull null
                if (key == "v") value else null
            }
            .firstOrNull()
        return vParam?.trim()?.takeIf { isValidYouTubeVideoId(it) }
    }

    fun isValidExternalImageUrl(url: String?): Boolean {
        val u = url?.trim().orEmpty()
        if (!u.startsWith("https://") && !u.startsWith("http://")) return false
        return u.length in 10..2048
    }

    fun normalizeExternalAssetPath(rawPath: String?): String? {
        val clean = rawPath?.trim()?.removePrefix("/") ?: return null
        if (clean.isEmpty()) return null
        return if (clean.startsWith("mp:")) clean else "mp:$clean"
    }

    fun buildAvatarUrl(userId: String, avatarHash: String?): String {
        if (userId.isBlank() || avatarHash.isNullOrBlank() || avatarHash == "null") return ""
        val ext = if (avatarHash.startsWith("a_")) "gif" else "png"
        return "https://cdn.discordapp.com/avatars/$userId/$avatarHash.$ext?size=128"
    }

    fun buildActivityObject(
        track: DiscordNowPlaying,
        config: DiscordRpcConfig,
        resolvedLargeImage: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): JSONObject {
        val details = clampPresenceField(track.title.ifBlank { "Unknown Track" })
        val state = clampPresenceField(track.artist.ifBlank { APP_NAME })

        val activity = JSONObject()
            .put("name", APP_NAME)
            .put("type", ACTIVITY_TYPE_LISTENING)
            .put("application_id", APPLICATION_ID)
            .put("platform", "android")
            .put("details", details)
            .put("state", if (track.isPlaying) state else clampPresenceField("Paused · $state"))

        if (track.isPlaying && config.showTimestamps && track.durationMs > 0L) {
            val safePos = track.positionMs.coerceIn(0L, track.durationMs)
            val startMs = nowMs - safePos
            val endMs = startMs + track.durationMs
            activity.put(
                "timestamps",
                JSONObject()
                    .put("start", startMs)
                    .put("end", endMs)
            )
        } else if (track.isPlaying && config.showTimestamps) {
            activity.put(
                "timestamps",
                JSONObject().put("start", nowMs - track.positionMs.coerceAtLeast(0L))
            )
        }

        val largeImg = if (config.showArtwork && !resolvedLargeImage.isNullOrBlank()) {
            resolvedLargeImage
        } else {
            FALLBACK_ASSET_KEY
        }
        val largeText = clampPresenceField(
            track.qualityLabel.trim().ifBlank {
                track.album.takeIf { it.isNotBlank() } ?: track.title.ifBlank { APP_NAME }
            }
        )
        activity.put(
            "assets",
            JSONObject()
                .put("large_image", largeImg)
                .put("large_text", largeText)
                .put("small_image", FALLBACK_ASSET_KEY)
                .put("small_text", APP_NAME)
        )

        buildSongLinkUrl(track.videoId)?.takeIf { config.showButtons }?.let { songUrl ->
            activity.put("buttons", JSONArray().put("Listen on Obsidian"))
            activity.put(
                "metadata",
                JSONObject().put("button_urls", JSONArray().put(songUrl))
            )
        }
        return activity
    }

    fun buildHeadlessSessionPayload(
        track: DiscordNowPlaying,
        config: DiscordRpcConfig,
        resolvedLargeImage: String?,
        existingSessionToken: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val body = JSONObject()
            .put(
                "activities",
                JSONArray().put(buildActivityObject(track, config, resolvedLargeImage, nowMs))
            )
        if (!existingSessionToken.isNullOrBlank()) {
            body.put("token", existingSessionToken)
        }
        return body.toString()
    }

    fun buildHeadlessDeletePayload(sessionToken: String): String =
        JSONObject()
            .put("token", sessionToken)
            .toString()
}
