package com.varun.obsidian.core.social.discord

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class DiscordRpcPayloadBuilderTest {

    @Test
    fun pkcePairAndAuthorizeUrl_useS256AndExactRedirectUri() {
        val pkce = DiscordRpcPayloadBuilder.generatePkcePair()
        assertTrue(pkce.codeVerifier.length >= 43)
        assertTrue(pkce.state.length >= 16)
        val expectedChallenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(pkce.codeVerifier.toByteArray(Charsets.US_ASCII))
        )
        assertEquals(expectedChallenge, pkce.codeChallenge)

        val url = DiscordRpcPayloadBuilder.buildOAuthAuthorizeUrl(pkce.state, pkce.codeChallenge)
        assertTrue(url.startsWith("https://discord.com/oauth2/authorize?"))
        assertTrue(url.contains("client_id=1557456005737226270"))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("scope=identify"))
        assertFalse(url.contains("sdk.social_layer_presence"))
        assertFalse(url.contains("openid"))
        assertTrue(url.contains("discord-1557456005737226270%3A%2Fauthorize%2Fcallback"))

        assertFalse(DiscordRpcPayloadBuilder.hasPresenceScope("identify"))
        assertFalse(DiscordRpcPayloadBuilder.hasPresenceScope(null))
        assertTrue(DiscordRpcPayloadBuilder.hasPresenceScope("openid identify sdk.social_layer_presence"))

        assertTrue(DiscordRpcPayloadBuilder.isMatchingRedirect("discord-1557456005737226270", "/authorize/callback"))
        assertFalse(DiscordRpcPayloadBuilder.isMatchingRedirect("discord-999", "/authorize/callback"))
        assertFalse(DiscordRpcPayloadBuilder.isMatchingRedirect("discord-1557456005737226270", "/other"))
    }

    @Test
    fun linkedAuthorizationRequiresEveryGrant() {
        val pair = DiscordRpcPayloadBuilder.generatePkcePair(linked = true)
        val url = DiscordRpcPayloadBuilder.buildOAuthAuthorizeUrl(pair.state, pair.codeChallenge, pair.scopes)
        assertTrue(url.contains("scope=identify+openid+sdk.social_layer_presence"))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(DiscordRpcPayloadBuilder.hasLinkedPresenceGrant("openid sdk.social_layer_presence identify"))
        assertFalse(DiscordRpcPayloadBuilder.hasLinkedPresenceGrant("identify"))
        assertFalse(DiscordRpcPayloadBuilder.hasLinkedPresenceGrant("openid sdk.social_layer_presence"))
        assertFalse(DiscordRpcPayloadBuilder.hasLinkedPresenceGrant("identify openid"))
    }

    @Test
    fun clampPresenceField_handlesSingleCharAndLongTitles() {
        val single = DiscordRpcPayloadBuilder.clampPresenceField("I")
        assertEquals(2, single.length)
        assertTrue(single.startsWith("I"))

        val longText = "A".repeat(200)
        val clamped = DiscordRpcPayloadBuilder.clampPresenceField(longText)
        assertEquals(128, clamped.length)
        assertTrue(clamped.endsWith("…"))

        assertEquals("", DiscordRpcPayloadBuilder.clampPresenceField("   "))
    }

    @Test
    fun assetNormalizersAndValidators_workSafely() {
        assertEquals(
            "mp:external/hash/https/lh3.googleusercontent.com/cover.jpg",
            DiscordRpcPayloadBuilder.normalizeExternalAssetPath("external/hash/https/lh3.googleusercontent.com/cover.jpg"),
        )
        assertEquals(
            "mp:external/already",
            DiscordRpcPayloadBuilder.normalizeExternalAssetPath("mp:external/already"),
        )
        assertNull(DiscordRpcPayloadBuilder.normalizeExternalAssetPath("   "))

        assertTrue(DiscordRpcPayloadBuilder.isValidYouTubeVideoId("dQw4w9WgXcQ"))
        assertFalse(DiscordRpcPayloadBuilder.isValidYouTubeVideoId("local_123"))
        assertFalse(DiscordRpcPayloadBuilder.isValidExternalImageUrl("content://media/1"))
        assertTrue(DiscordRpcPayloadBuilder.isValidExternalImageUrl("https://lh3.googleusercontent.com/art.jpg"))
    }

    @Test
    fun headlessSessionPayload_setsType2AndroidTimersArtworkButtonAndToken() {
        val track = DiscordNowPlaying(
            videoId = "dQw4w9WgXcQ",
            title = "Sweater Weather",
            artist = "The Neighbourhood",
            album = "I Love You.",
            artworkUrl = "https://lh3.googleusercontent.com/art.jpg",
            positionMs = 30_000L,
            durationMs = 240_000L,
            isPlaying = true,
        )
        val json = JSONObject(
            DiscordRpcPayloadBuilder.buildHeadlessSessionPayload(
                track = track,
                config = DiscordRpcConfig(enabled = true, showArtwork = true, showTimestamps = true, showButtons = true),
                resolvedLargeImage = "mp:external/abc/cover",
                existingSessionToken = "hs_123",
                nowMs = 1_000_000L,
            )
        )
        assertEquals("hs_123", json.getString("token"))
        val activity = json.getJSONArray("activities").getJSONObject(0)
        assertEquals(DiscordRpcPayloadBuilder.ACTIVITY_TYPE_LISTENING, activity.getInt("type"))
        assertEquals(DiscordRpcPayloadBuilder.APPLICATION_ID, activity.getString("application_id"))
        assertEquals("android", activity.getString("platform"))
        assertEquals("Obsidian Music", activity.getString("name"))
        assertEquals("Sweater Weather", activity.getString("details"))
        assertEquals("The Neighbourhood", activity.getString("state"))
        assertEquals(970_000L, activity.getJSONObject("timestamps").getLong("start"))
        assertEquals(1_210_000L, activity.getJSONObject("timestamps").getLong("end"))
        assertEquals("mp:external/abc/cover", activity.getJSONObject("assets").getString("large_image"))
        assertEquals("obsidian_logo", activity.getJSONObject("assets").getString("small_image"))
        assertEquals("Listen on Obsidian", activity.getJSONArray("buttons").getString(0))
        assertEquals(
            "https://obsidian-website-chi.vercel.app/?v=dQw4w9WgXcQ",
            activity.getJSONObject("metadata").getJSONArray("button_urls").getString(0),
        )
    }

    @Test
    fun localPausedTrackAndDeletePayload_handleFallbackAndCleanup() {
        val track = DiscordNowPlaying(
            videoId = "local_42",
            title = "X",
            artist = "Local Artist",
            positionMs = 10_000L,
            durationMs = 120_000L,
            isPlaying = false,
        )
        val json = JSONObject(
            DiscordRpcPayloadBuilder.buildHeadlessSessionPayload(
                track = track,
                config = DiscordRpcConfig(enabled = true, showWhenPaused = true, showButtons = true),
                resolvedLargeImage = null,
                existingSessionToken = null,
                nowMs = 500_000L,
            )
        )
        assertFalse(json.has("token"))
        val activity = json.getJSONArray("activities").getJSONObject(0)
        assertEquals(2, activity.getString("details").length)
        assertTrue(activity.getString("state").startsWith("Paused ·"))
        assertFalse(activity.has("timestamps"))
        assertFalse(activity.has("buttons"))
        assertEquals("obsidian_logo", activity.getJSONObject("assets").getString("large_image"))

        val del = JSONObject(DiscordRpcPayloadBuilder.buildHeadlessDeletePayload("hs_999"))
        assertEquals("hs_999", del.getString("token"))
    }

    @Test
    fun songLinkUrlAndExtractor_roundTripAndValidate() {
        val url = DiscordRpcPayloadBuilder.buildSongLinkUrl("dQw4w9WgXcQ")
        assertEquals("https://obsidian-website-chi.vercel.app/?v=dQw4w9WgXcQ", url)
        assertEquals("dQw4w9WgXcQ", DiscordRpcPayloadBuilder.extractSongVideoId(url))
        assertEquals(
            "dQw4w9WgXcQ",
            DiscordRpcPayloadBuilder.extractSongVideoId("https://obsidian-website-chi.vercel.app/play?v=dQw4w9WgXcQ&ref=discord"),
        )
        assertEquals(
            "dQw4w9WgXcQ",
            DiscordRpcPayloadBuilder.extractSongVideoId("obsidian://play?v=dQw4w9WgXcQ"),
        )
        assertNull(DiscordRpcPayloadBuilder.extractSongVideoId("https://obsidian-website-chi.vercel.app/"))
        assertNull(DiscordRpcPayloadBuilder.extractSongVideoId("https://example.com/?v=dQw4w9WgXcQ"))
        assertNull(DiscordRpcPayloadBuilder.extractSongVideoId("https://obsidian-website-chi.vercel.app/?v=bad"))
        assertNull(DiscordRpcPayloadBuilder.buildSongLinkUrl("local_file_123"))
    }
}
