package com.varun.obsidian.core.data.repository

import org.junit.Assert.*
import org.junit.Test

class RecommendationProfileTest {
    private fun song(i: Int, language: String?, title: String = "song $i", artist: String = "artist $i") =
        RecommendationTrack("id$i", title, artist, language = language)

    @Test fun hindiPlaylistExcludesUnknownEnglishAndReuploads() {
        val source = (1..100).map { song(it, "hi-IN") }
        val candidates = listOf(
            song(101, "en"), song(102, null, "Invisible"),
            song(103, "hi", "song 1 (Official Video)", "artist 1"),
            song(104, "hi", "Remix (Slowed + Reverb)"),
            song(105, null, "Tum Hi Ho"), song(106, "hi")
        )
        assertEquals(setOf("id105", "id106"), RecommendationProfile(source).rank(candidates, 20).toSet())
    }

    @Test fun mixedLanguageUsesWholeSourceAndBalancesEvenWhenCandidatesAreSorted() {
        for (size in listOf(10, 100, 500, 1000, 5000)) {
            val source = (1..size).map { song(it, if (it <= size * 7 / 10) "hi" else "en") }
            val candidates = (6001..6060).map { song(it, if (it <= 6030) "en" else "hi") }
            val ids = RecommendationProfile(source).rank(candidates, 20)
            assertEquals(20, ids.distinct().size)
            assertEquals(6, candidates.count { it.language == "en" && it.id in ids })
        }
    }

    @Test fun explicitLanguageOverridesScriptAndMultilingualReceivesPartialWeight() {
        for (language in listOf("gu","pa","ta","te","ml","mr","bn","he","es","en")) {
            val profile = RecommendationProfile(listOf(song(1, language, "दिल")))
            assertEquals(listOf("id3"), profile.rank(listOf(song(2,"hi"), song(3,"$language/hi")), 10))
        }
    }

    @Test fun avoidsSkipsCapsArtistsDiversifiesAndRewardsListening() {
        val profile = RecommendationProfile(listOf(song(1, "gu")))
        val pool = (2..10).map { song(it, "gu", artist = if (it < 9) "Popular" else "Other") }
        val ids = profile.rank(pool, 10, artistAffinity = mapOf("other" to 4), avoidIds = setOf("id10"))
        assertEquals("id9", ids.first())
        assertFalse("id10" in ids)
        assertEquals(4, ids.size)
    }

    @Test fun variantsRequireContextAndUnknownLanguageDoesNotDefaultToEnglish() {
        val profile = RecommendationProfile(listOf(song(1, null, "Music (Acoustic)")))
        val pool = listOf(song(2,"te","New (Acoustic)"), song(3,"es","Another (Live)"))
        assertEquals(listOf("id2"), profile.rank(pool, 10))
    }
}
