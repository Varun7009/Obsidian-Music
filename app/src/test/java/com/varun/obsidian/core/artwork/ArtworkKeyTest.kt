package com.varun.obsidian.core.artwork

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Canonical identity tests: every URL/size/provider variant of the same album artwork must
 * resolve to ONE ArtworkKey so no surface can display a different image for the same track.
 */
class ArtworkKeyTest {

    @Test
    fun playerRequests4kWithoutChangingIdentityOrFallback() {
        val google = ArtworkKey.parse("https://lh3.googleusercontent.com/abc=w320-h320")!!
        val catalog = ArtworkKey.parse("https://is1-ssl.mzstatic.com/image/thumb/abc/100x100bb.jpg")!!
        val youtube = ArtworkKey.parse("https://i.ytimg.com/vi/abc/hqdefault.jpg")!!
        val local = ArtworkKey.parse("content://media/albumart/42")!!
        assertTrue(google.playerUrl().endsWith("=w3840-h3840-l90-rj"))
        assertTrue(catalog.playerUrl().endsWith("/3840x3840bb.jpg"))
        assertTrue(youtube.playerUrl().endsWith("/maxresdefault.jpg"))
        assertTrue(youtube.tierUrl(1024).endsWith("/sddefault.jpg"))
        assertEquals(local.value, local.playerUrl())
        for (key in listOf(google, catalog, youtube, local)) {
            assertEquals(key, ArtworkKey.parse(key.playerUrl()))
        }
    }

    // ── Google-lh3 variants (Home/Search/Player primary source) ─────────────────────

    @Test
    fun googleUrl_sizeVariants_sameKey() {
        val small = ArtworkKey.parse("https://lh3.googleusercontent.com/AbCdEf12345=w544-h544-l90-rj")
        val big = ArtworkKey.parse("https://lh3.googleusercontent.com/AbCdEf12345=w2048-h2048-l90-rj")
        assertEquals(small, big)
    }

    @Test
    fun googleUrl_variantFlags_sameKey() {
        val plain = ArtworkKey.parse("https://lh3.googleusercontent.com/AbCdEf12345=w60")
        val styled = ArtworkKey.parse("https://lh3.googleusercontent.com/AbCdEf12345=w544-h544-l90-rj")
        assertEquals(plain, styled)
    }

    @Test
    fun googleUrl_differentResources_differentKeys() {
        val a = ArtworkKey.parse("https://lh3.googleusercontent.com/Aaaa=w544-h544-l90-rj")
        val b = ArtworkKey.parse("https://lh3.googleusercontent.com/Bbbb=w544-h544-l90-rj")
        assertNotEquals(a, b)
    }

    // ── YouTube thumbnail variants ──────────────────────────────────────────────────

    @Test
    fun youtubeThumb_resolutionVariants_sameKey() {
        val hq = ArtworkKey.parse("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg")
        val maxres = ArtworkKey.parse("https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg")
        val mq = ArtworkKey.parse("https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg")
        assertEquals(hq, maxres)
        assertEquals(hq, mq)
    }

    @Test
    fun youtubeThumb_differentVideos_differentKeys() {
        val a = ArtworkKey.parse("https://i.ytimg.com/vi/aaaa/default.jpg")
        val b = ArtworkKey.parse("https://i.ytimg.com/vi/bbbb/default.jpg")
        assertNotEquals(a, b)
    }

    // ── Catalog mzstatic size variants ──────────────────────────────────────────────

    @Test
    fun catalogArtwork_sizeVariants_sameKey() {
        val small = ArtworkKey.parse("https://is1-ssl.mzstatic.com/image/thumb/Music/abc/source/100x100bb.jpg")
        val big = ArtworkKey.parse("https://is1-ssl.mzstatic.com/image/thumb/Music/abc/source/3000x3000bb.jpg")
        assertEquals(small, big)
    }

    // ── Deezer size variants ────────────────────────────────────────────────────────

    @Test
    fun deezerArtwork_sizeVariants_sameKey() {
        val small = ArtworkKey.parse("https://e-cdns-images.dzcdn.net/images/cover/abc/56x56-000000-80-0-0.jpg")
        val big = ArtworkKey.parse("https://e-cdns-images.dzcdn.net/images/cover/abc/1000x1000-000000-80-0-0.jpg")
        assertEquals(small, big)
    }

    // ── Identity invariants ─────────────────────────────────────────────────────────

    @Test
    fun nullOrBlankUrl_returnsNull() {
        assertEquals(null, ArtworkKey.parse(null))
        assertEquals(null, ArtworkKey.parse(""))
        assertEquals(null, ArtworkKey.parse("   "))
    }

    @Test
    fun localUri_becomesStableRawIdentity() {
        val a = ArtworkKey.parse("content://media/external/audio/albumart/42")
        val b = ArtworkKey.parse("content://media/external/audio/albumart/42")
        assertEquals(a, b)
    }

    @Test
    fun tierUrl_stableForSameKeyAndBucket() {
        val key = ArtworkKey.parse("https://lh3.googleusercontent.com/AbCdEf12345=w544-h544-l90-rj")!!
        assertEquals(key.tierUrl(1024), key.tierUrl(1024))
        assertTrue(key.tierUrl(1024).contains("w1024"))
    }

    @Test
    fun unknownHttpHost_fallsBackToExactUrlIdentity() {
        val url = "https://example.com/cover-a.jpg"
        assertEquals(ArtworkKey.parse(url), ArtworkKey.parse(url))
    }

    @Test
    fun deezerUrl_capsAt1400ToAvoidCdn403AndKeepsSameIdentity() {
        val deezer = ArtworkKey.parse("https://cdn-images.dzcdn.net/images/cover/0123456789abcdef/500x500-000000-80-0-0.jpg")!!
        val playerUrl = deezer.playerUrl()
        assertTrue("Expected Deezer URL to cap at 1400x1400, got: $playerUrl", playerUrl.contains("/1400x1400-"))
        assertEquals(deezer, ArtworkKey.parse(playerUrl))
    }

    @Test
    fun coilBitmapLoader_buildsOrderedTierFallbacksAndRespectsNegativeCacheTtl() {
        val ytUrl = "https://i.ytimg.com/vi/abc12345678/maxresdefault.jpg"
        val candidates = com.varun.obsidian.core.playback.CoilBitmapLoader.buildCandidateUrls(
            rawUri = ytUrl,
            localResolver = { if (it == ytUrl) "file:///covers/local.jpg" else null }
        )
        assertEquals(
            listOf(
                "https://i.ytimg.com/vi/abc12345678/hqdefault.jpg",
                "https://i.ytimg.com/vi/abc12345678/mqdefault.jpg",
                ytUrl,
                "file:///covers/local.jpg"
            ),
            candidates
        )

        val negativeCache = mutableMapOf<String, Long>()
        val t0 = 100_000L
        com.varun.obsidian.core.playback.CoilBitmapLoader.recordNegativeFailure(negativeCache, "k1", t0)
        assertTrue(com.varun.obsidian.core.playback.CoilBitmapLoader.isNegativelyCached(negativeCache, "k1", t0 + 10_000L))
        assertEquals(false, com.varun.obsidian.core.playback.CoilBitmapLoader.isNegativelyCached(negativeCache, "k1", t0 + 61_000L))
    }

    @Test
    fun artworkUtils_filtersNonAudioArtworkUrisAndCachesNegativeProbes() {
        assertFalse(com.varun.obsidian.core.utils.ArtworkUtils.isEligibleLocalAudioArtworkUri(""))
        assertFalse(com.varun.obsidian.core.utils.ArtworkUtils.isEligibleLocalAudioArtworkUri("https://example.com/art.jpg"))
        assertFalse(com.varun.obsidian.core.utils.ArtworkUtils.isEligibleLocalAudioArtworkUri("obsidian-artwork://track1"))
        assertFalse(com.varun.obsidian.core.utils.ArtworkUtils.isEligibleLocalAudioArtworkUri("content://media/external/audio/albumart/99"))
        assertFalse(com.varun.obsidian.core.utils.ArtworkUtils.isEligibleLocalAudioArtworkUri("file:///storage/emulated/0/Music/cover.jpg"))

        assertTrue(com.varun.obsidian.core.utils.ArtworkUtils.isEligibleLocalAudioArtworkUri("file:///storage/emulated/0/Music/song.flac"))
        assertTrue(com.varun.obsidian.core.utils.ArtworkUtils.isEligibleLocalAudioArtworkUri("content://media/external/audio/media/42"))
        assertTrue(com.varun.obsidian.core.utils.ArtworkUtils.isEligibleLocalAudioArtworkUri("/storage/emulated/0/Music/song.mp3"))

        val probeCache = mutableMapOf<String, Long>()
        val t0 = 50_000L
        com.varun.obsidian.core.utils.ArtworkUtils.recordNegativeProbe(probeCache, "content://media/external/audio/media/42", t0)
        assertTrue(com.varun.obsidian.core.utils.ArtworkUtils.isNegativeProbeCached(probeCache, "content://media/external/audio/media/42", t0 + 5_000L))
        assertFalse(com.varun.obsidian.core.utils.ArtworkUtils.isNegativeProbeCached(probeCache, "content://media/external/audio/media/42", t0 + 61_000L))
    }
}
