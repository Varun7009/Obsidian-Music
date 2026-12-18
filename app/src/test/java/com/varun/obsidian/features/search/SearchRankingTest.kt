package com.varun.obsidian.features.search

import com.varun.obsidian.core.music.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.async

class SearchRankingTest {
    @Test fun containerTypesNeverBecomeSongsAndValidVideoPrefixesAreAllowed() {
        assertEquals("playlist", catalogType("RDAMVM12345678901", "playlist"))
        assertEquals("album", catalogType("OLAK5uy_example", "song"))
        assertEquals("artist", catalogType("UC1234567890123456789012", "song"))
        assertEquals("playlist", catalogType("VLPL12345678901234", "video"))
        assertEquals("album", catalogType("12345678901", "album"))
        assertEquals("song", catalogType("PL123456789", "song"))
        assertEquals("video", catalogType("UC123456789", "video"))
        assertEquals("unknown", catalogType("notanid", "song"))
    }

    @Test fun searchCeilingSurvivesCancelledWaiters() = kotlinx.coroutines.runBlocking {
        val requests = SearchRequests()
        var active = 0
        var peak = 0
        val jobs = List(40) {
            async {
                requests.run {
                    active++
                    peak = maxOf(peak, active)
                    try { kotlinx.coroutines.yield() } finally { active-- }
                }
            }
        }
        kotlinx.coroutines.yield()
        jobs.last().cancel()
        jobs.forEach { it.join() }
        assertEquals(3, peak)
        assertEquals(0, active)
        assertEquals(1, requests.run { 1 })
    }


    private fun song(
        id: String,
        title: String,
        artist: String = "Artist",
        views: Long = 0L,
        recency: Float = 0f,
        type: String = "song",
        albumId: String? = null
    ) = SearchResult(
        videoId = id,
        title = title,
        uploader = artist,
        thumbnailUrl = "https://example.com/$id.jpg",
        views = views,
        type = type,
        recencyScore = recency,
        albumId = albumId
    )

    @Test
    fun `analyzeQuery strips filler tokens and detects editorial and latest intent`() {
        val hindiLatest = SearchRanking.analyzeQuery("hindi latest songs")
        assertTrue(hindiLatest.preferLatest)
        assertTrue(hindiLatest.wantsEditorialOrSoundtrack)
        assertEquals("hindi", hindiLatest.coreQuery)

        val movie = SearchRanking.analyzeQuery("dhurandhar songs")
        assertFalse(movie.preferLatest)
        assertEquals(listOf("dhurandhar"), movie.coreTokens)
        assertEquals("dhurandhar", movie.coreQuery)

        val gta = SearchRanking.analyzeQuery("gta 6 songs")
        assertTrue(gta.wantsEditorialOrSoundtrack)
        assertEquals(listOf("gta", "6"), gta.coreTokens)
        assertEquals("gta 6", gta.coreQuery)

        val artist = SearchRanking.analyzeQuery("karan aujla songs")
        assertEquals(listOf("karan", "aujla"), artist.coreTokens)
        assertEquals("karan aujla", artist.coreQuery)
    }

    @Test
    fun `hasStrongMatches detects sparse vs relevant song lists`() {
        val unrelated = listOf(
            song("1", "Random Track A", "Someone", views = 500_000L),
            song("2", "Random Track B", "Someone", views = 200_000L)
        )
        assertFalse(SearchRanking.hasStrongMatches(unrelated, "dhurandhar songs", minCount = 3))

        val relevant = listOf(
            song("1", "Dhurandhar Title Track", "Artist A"),
            song("2", "Dhurandhar Anthem", "Artist B"),
            song("3", "Dhurandhar Theme", "Artist C")
        )
        assertTrue(SearchRanking.hasStrongMatches(relevant, "dhurandhar songs", minCount = 3))
    }

    @Test
    fun `rankResults prioritizes famous recent official hits over obscure older or derivative uploads`() {
        val obscureCover = song(
            id = "cover",
            title = "Blinding Lights (Acoustic Cover)",
            artist = "Random Bedroom Singer",
            views = 12_000L,
            recency = 0.2f
        )
        val olderLive = song(
            id = "older",
            title = "Blinding Lights",
            artist = "The Weeknd",
            views = 5_000_000L,
            recency = 0.3f
        )
        val megaHit = song(
            id = "hit",
            title = "Blinding Lights",
            artist = "The Weeknd",
            views = 1_200_000_000L,
            recency = 0.85f,
            albumId = "MPRE123"
        )
        val recentLesser = song(
            id = "lesser",
            title = "Blinding Lights Remix",
            artist = "DJ Nobody",
            views = 80_000L,
            recency = 0.9f
        )

        val ranked = SearchRanking.rankResults(
            listOf(obscureCover, olderLive, recentLesser, megaHit),
            "blinding lights"
        )

        assertEquals(listOf("hit", "older", "obscureCover".let { "cover" }, "lesser").take(2), ranked.take(2).map { it.videoId })
        assertEquals("hit", ranked.first().videoId)
        assertTrue(ranked.indexOfFirst { it.videoId == "older" } < ranked.indexOfFirst { it.videoId == "cover" })
        assertTrue(ranked.indexOfFirst { it.videoId == "older" } < ranked.indexOfFirst { it.videoId == "lesser" })
    }

    @Test
    fun `rankResults favors newer tracks when latest intent is present and deduplicates ids`() {
        val oldModerate = song(
            id = "old",
            title = "Softly",
            artist = "Karan Aujla",
            views = 25_000_000L,
            recency = 0.1f
        )
        val newHitDuplicateLow = song(
            id = "new_hit",
            title = "Winning Speech",
            artist = "Karan Aujla",
            views = 10_000L,
            recency = 1.0f,
            type = "video"
        )
        val newHitHigh = song(
            id = "new_hit",
            title = "Winning Speech",
            artist = "Karan Aujla",
            views = 85_000_000L,
            recency = 1.0f,
            type = "song"
        )

        val ranked = SearchRanking.rankResults(
            listOf(oldModerate, newHitDuplicateLow, newHitHigh),
            "karan aujla latest songs"
        )

        assertEquals(2, ranked.size)
        assertEquals("new_hit", ranked.first().videoId)
        assertEquals("song", ranked.first().type)
        assertEquals(85_000_000L, ranked.first().views)
    }

    @Test
    fun `rankResults respects explicit remix intent`() {
        val official = song("orig", "Tum Hi Ho", "Arijit Singh", views = 200_000_000L, recency = 0.5f)
        val remix = song("rmx", "Tum Hi Ho (DJ Remix)", "DJ Shadow", views = 18_000_000L, recency = 0.8f)

        val ranked = SearchRanking.rankResults(listOf(official, remix), "tum hi ho remix")
        assertEquals("rmx", ranked.first().videoId)
    }

    @Test
    fun `rankResults promotes high-play suggestion entities over zero-view literal spam and merges metadata`() {
        val literalSpam = song(
            id = "spam",
            title = "GTA 6 Song",
            artist = "ComedySongs",
            views = 0L,
            recency = 0.5f
        )
        val suggestedOfficialLowMeta = song(
            id = "gtavi_hit",
            title = "Flower In A Hurricane [From GTAVI: Original Score]",
            artist = "Justice, Tame Impala, SZA & Grand Theft Auto VI",
            views = 64_000_000L,
            recency = 0f,
            type = "song",
            albumId = null
        )
        val searchDuplicateWithAlbum = song(
            id = "gtavi_hit",
            title = "Flower In A Hurricane [From GTAVI: Original Score]",
            artist = "Justice",
            views = 0L,
            recency = 0.85f,
            type = "song",
            albumId = "MPREgtavi"
        )

        val ranked = SearchRanking.rankResults(
            results = listOf(literalSpam, suggestedOfficialLowMeta, searchDuplicateWithAlbum),
            query = "gta 6 songs",
            suggestedIds = setOf("gtavi_hit")
        )

        assertEquals(2, ranked.size)
        assertEquals("gtavi_hit", ranked.first().videoId)
        assertEquals(64_000_000L, ranked.first().views)
        assertEquals("MPREgtavi", ranked.first().albumId)
        assertEquals(0.85f, ranked.first().recencyScore, 0.001f)
    }

    @Test
    fun `rankResults orders artist and song results strictly from highest views to lowest views`() {
        val starboy = song("starboy", "Starboy", "The Weeknd", views = 4_100_000_000L)
        val blinding = song("blinding", "Blinding Lights", "The Weeknd", views = 3_700_000_000L)
        val theHills = song("hills", "The Hills", "The Weeknd", views = 2_800_000_000L)
        val reminder = song("reminder", "Reminder", "The Weeknd", views = 1_000_000_000L)
        val saoPaulo = song("saopaulo", "São Paulo", "The Weeknd & Anitta", views = 290_000_000L)
        val hongKongVideo = song("hk", "The Weeknd - HONG KONG (No Crowd Version)", "The Weeknd", views = 1_900_000L, type = "video")

        val ranked = SearchRanking.rankResults(
            results = listOf(saoPaulo, hongKongVideo, reminder, theHills, blinding, starboy),
            query = "the weeknd",
            suggestedIds = setOf("starboy", "reminder", "saopaulo", "hk")
        )

        assertEquals(
            listOf("starboy", "blinding", "hills", "reminder", "saopaulo", "hk"),
            ranked.map { it.videoId }
        )
    }

    @Test
    fun `rankResults demotes unsolicited instrumental and live versions below original hit`() {
        val instrumental = song("inst", "Blinding Lights (Instrumental)", "The Weeknd", views = 7_900_000L)
        val live = song("live", "Blinding Lights (Live)", "The Weeknd", views = 2_600_000L)
        val fanCover = song("cov", "Blinding Lights", "Random Cover Band", views = 1_100_000L)
        val original = song("orig", "Blinding Lights", "The Weeknd", views = 3_700_000_000L)

        val ranked = SearchRanking.rankResults(
            results = listOf(instrumental, live, fanCover, original),
            query = "blinding lights",
            suggestedIds = setOf("orig", "inst", "live")
        )

        assertEquals("orig", ranked.first().videoId)
        assertTrue(ranked.indexOfFirst { it.videoId == "cov" } < ranked.indexOfFirst { it.videoId == "inst" })
    }
}
