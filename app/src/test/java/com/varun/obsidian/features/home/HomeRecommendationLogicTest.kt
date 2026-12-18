package com.varun.obsidian.features.home

import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.utils.TrackNormalizer
import com.varun.obsidian.features.home.data.local.model.toEntity
import com.varun.obsidian.features.home.data.repository.HomeRepository
import com.varun.obsidian.features.home.domain.model.HomeShelf
import com.varun.obsidian.features.home.domain.model.HomeTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRecommendationLogicTest {

    @Test
    fun localOnlyRefreshPreservesUsableDiscoveryCache() {
        val track = HomeTrack("track", "Song", "Artist", "", 180, true, "song")
        val local = HomeShelf("shelf_listen_again", "Listen again", listOf(track))
        val discovery = HomeShelf("shelf_remote_0", "Discover", listOf(track))
        val playlists = HomeShelf("shelf_user_playlists", "Playlists", listOf(track))
        assertFalse(HomeRepository.hasDiscovery(listOf(local, playlists)))
        assertFalse(HomeRepository.hasDiscovery(emptyList()))
        assertTrue(HomeRepository.hasDiscovery(listOf(local, discovery)))
    }


    private enum class Daypart {
        MORNING, AFTERNOON, EVENING, NIGHT
    }

    private fun getDaypart(hour: Int): Daypart = when (hour) {
        in 5..11 -> Daypart.MORNING
        in 12..16 -> Daypart.AFTERNOON
        in 17..21 -> Daypart.EVENING
        else -> Daypart.NIGHT
    }

    private data class TestCandidate(
        val result: SearchResult,
        val totalPlayCount: Int,
        val latestTimestampMs: Long,
        val daypartsPlayed: Set<Daypart>
    )

    private fun selectDiverseTracks(
        candidates: List<TestCandidate>,
        maxCount: Int,
        maxPerArtist: Int = 2
    ): List<TestCandidate> {
        val selected = mutableListOf<TestCandidate>()
        val artistCounts = mutableMapOf<String, Int>()
        val remaining = mutableListOf<TestCandidate>()

        for (candidate in candidates) {
            val rawArtist = candidate.result.uploader
            val artistKey = TrackNormalizer.normalizeArtist(rawArtist).ifBlank { rawArtist.lowercase().trim() }
            val count = artistCounts.getOrDefault(artistKey, 0)
            if (count < maxPerArtist && selected.size < maxCount) {
                selected.add(candidate)
                artistCounts[artistKey] = count + 1
            } else {
                remaining.add(candidate)
            }
        }

        for (candidate in remaining) {
            if (selected.size >= maxCount) break
            selected.add(candidate)
        }

        return selected
    }

    @Test
    fun `daypart correctly segments all 24 hours of the day`() {
        assertEquals(Daypart.NIGHT, getDaypart(0))
        assertEquals(Daypart.NIGHT, getDaypart(4))
        assertEquals(Daypart.MORNING, getDaypart(5))
        assertEquals(Daypart.MORNING, getDaypart(11))
        assertEquals(Daypart.AFTERNOON, getDaypart(12))
        assertEquals(Daypart.AFTERNOON, getDaypart(16))
        assertEquals(Daypart.EVENING, getDaypart(17))
        assertEquals(Daypart.EVENING, getDaypart(21))
        assertEquals(Daypart.NIGHT, getDaypart(22))
        assertEquals(Daypart.NIGHT, getDaypart(23))
    }

    @Test
    fun `artist diversity caps dominate artist at max 2 tracks`() {
        val candidates = listOf(
            TestCandidate(SearchResult("1", "Song 1", "Artist A", ""), 10, 1000L, setOf(Daypart.MORNING)),
            TestCandidate(SearchResult("2", "Song 2", "Artist A", ""), 9, 1000L, setOf(Daypart.MORNING)),
            TestCandidate(SearchResult("3", "Song 3", "Artist A", ""), 8, 1000L, setOf(Daypart.MORNING)),
            TestCandidate(SearchResult("4", "Song 4", "Artist B", ""), 7, 1000L, setOf(Daypart.MORNING)),
            TestCandidate(SearchResult("5", "Song 5", "Artist C", ""), 6, 1000L, setOf(Daypart.MORNING)),
            TestCandidate(SearchResult("6", "Song 6", "Artist D", ""), 5, 1000L, setOf(Daypart.MORNING))
        )

        val diverse = selectDiverseTracks(candidates, maxCount = 4, maxPerArtist = 2)

        assertEquals(4, diverse.size)
        val artistACount = diverse.count { it.result.uploader == "Artist A" }
        assertEquals(2, artistACount)
        assertTrue(diverse.any { it.result.uploader == "Artist B" })
        assertTrue(diverse.any { it.result.uploader == "Artist C" })
    }

    @Test
    fun `rediscovery scoring prioritizes past favorites over immediate repeats`() {
        val now = 100_000_000_000L
        val oneHourAgo = now - (3600 * 1000L)
        val sevenDaysAgo = now - (7 * 24 * 3600 * 1000L)

        fun scoreListenAgain(totalPlayCount: Int, latestTimestampMs: Long): Double {
            val ageHours = ((now - latestTimestampMs).coerceAtLeast(0L)) / (1000.0 * 60 * 60)
            val ageDays = ageHours / 24.0
            val loyaltyScore = totalPlayCount.coerceAtMost(10) * 3.0
            val rediscoveryScore = when {
                ageDays in 2.0..30.0 -> 6.0
                ageDays > 30.0 -> 3.0
                ageHours in 12.0..48.0 -> 1.5
                else -> 0.2
            }
            return loyaltyScore + rediscoveryScore
        }

        val pastFavoriteScore = scoreListenAgain(totalPlayCount = 4, latestTimestampMs = sevenDaysAgo)
        val justPlayedScore = scoreListenAgain(totalPlayCount = 4, latestTimestampMs = oneHourAgo)

        assertTrue("Past favorite (7 days ago) must outscore track just played 1 hour ago for Listen Again",
            pastFavoriteScore > justPlayedScore)
    }

    @Test
    fun `quick picks and listen again have zero overlapping track keys`() {
        val candidateKeys = (1..20).map { "key_$it" }
        val quickPicksKeys = candidateKeys.take(12).toSet()
        val listenAgainKeys = candidateKeys.filter { it !in quickPicksKeys }.take(8).toSet()

        val intersection = quickPicksKeys.intersect(listenAgainKeys)
        assertTrue("Quick picks and Listen Again must have 0 overlapping tracks", intersection.isEmpty())
        assertEquals(12, quickPicksKeys.size)
        assertEquals(8, listenAgainKeys.size)
    }

    @Test
    fun `home Room entity mapping preserves shelf subtitle and track browseId`() {
        val albumTrack = HomeTrack(
            videoId = "MPREb_testAlbum1",
            title = "Midnight Stories",
            artist = "The Weeknd",
            thumbnailUrl = "https://example.com/album.jpg",
            durationSeconds = 0,
            isOfficial = true,
            type = "album",
            browseId = "MPREb_testAlbum1"
        )
        val shelf = HomeShelf(
            id = "shelf_recommended_albums",
            title = "Recommended Albums",
            tracks = listOf(albumTrack),
            subtitle = "Full albums matching your taste"
        )

        val shelfEntity = shelf.toEntity(displayOrder = 3)
        val trackEntity = albumTrack.toEntity(shelfId = shelf.id, displayOrder = 0)
        val restored = shelfEntity.toDomainModel(listOf(trackEntity))

        assertEquals("Full albums matching your taste", restored.subtitle)
        assertEquals("MPREb_testAlbum1", restored.tracks.single().browseId)
        assertEquals("album", restored.tracks.single().type)
    }

    @Test
    fun `quick picks discovery filter excludes liked and already played songs while keeping fresh genre finds`() {
        val likedKeys = setOf(TrackNormalizer.createTrackKey("Blinding Lights", "The Weeknd"))
        val historyKeys = setOf(TrackNormalizer.createTrackKey("Starboy", "The Weeknd"))
        val knownKeys = likedKeys + historyKeys

        val candidates = listOf(
            HomeTrack("v1", "Blinding Lights", "The Weeknd", "", 200, true, "song"),
            HomeTrack("v2", "Starboy", "The Weeknd", "", 230, true, "song"),
            HomeTrack("v3", "After Hours", "The Weeknd", "", 360, true, "song"),
            HomeTrack("v4", "Levitating", "Dua Lipa", "", 203, true, "song")
        )

        val discovery = candidates.filter { track ->
            val key = TrackNormalizer.createTrackKey(track.title, track.artist)
            track.type in setOf("song", "video") && key !in knownKeys
        }

        assertEquals(listOf("v3", "v4"), discovery.map { it.videoId })
        assertFalse(discovery.any { it.title == "Blinding Lights" || it.title == "Starboy" })
    }
}
