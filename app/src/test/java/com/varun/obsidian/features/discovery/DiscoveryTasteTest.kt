package com.varun.obsidian.features.discovery

import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.features.home.domain.model.HomeTrack
import org.junit.Assert.*
import org.junit.Test

class DiscoveryTasteTest {
    private fun song(id: String, name: String = id, artist: String = "Artist $id") =
        HomeTrack(id, name, artist, "", 180, true, "song")

    private fun likes(count: Int) = (1..count).map {
        DiscoveryAffinity("likedSong" + it.toString().padStart(2, '0'), "Song $it", "Band $it", true)
    }

    @Test fun tenthDistinctLikeActivatesTheMainProfile() {
        val nine = likes(9)
        val copies = nine + nine.first().copy(videoId = "duplicate", title = "Song 1 (Official Audio)")
        assertFalse(DiscoveryProfile(copies, emptyList(), emptySet()).likesFirst)
        val ten = DiscoveryProfile(likes(10), emptyList(), emptySet())
        assertTrue(ten.likesFirst)
        assertEquals(10, ten.radioSeeds().size)
        assertEquals("likedSong01", ten.radioSeeds().first().id)
    }

    @Test fun likesGuideNewArtistsWithoutRepeatingTheLikedRecordings() {
        val liked = likes(10)
        val history = (1..20).map { DiscoveryHistory("old$it", "Acoustic $it", "Familiar", 25) }
        val profile = DiscoveryProfile(liked, history, emptySet())
        val labels = liked.mapIndexed { i, signal -> signal.videoId to if (i < 8) "rock" else "indie" }.toMap()
        val scores = profile.styleScores(labels)
        assertTrue(scores.getValue("rock") > scores.getValue("indie"))
        assertTrue(scores.getValue("indie") > scores.getValue("acoustic"))
        val candidates = listOf(song("other", "Acoustic Session", "Familiar"), song("fresh"),
            song("likedSong01", "renamed"), song("alias", "Song 1", "Band 1"))
        val result = rankDiscoveryTracks(candidates, profile = profile, topics = labels + ("fresh" to "rock"))
        assertEquals(listOf("fresh", "other"), result.map { it.videoId })
    }

    @Test fun historyThenPlaylistThenColdStartStillProduceMusic() {
        val songs = listOf(song("plain"), song("second", "Jazz Live"), song("third", "Punjabi Beat"))
        val history = listOf(DiscoveryHistory("heard", "Jazz nights", "Quartet", 8))
        val saved = listOf(DiscoveryAffinity("added", "No genre in title", "Singer", false,
            playlist = "Punjabi favourites"))
        assertEquals("second", rankDiscoveryTracks(songs, saved, history).first().videoId)
        assertEquals("third", rankDiscoveryTracks(songs, saved).first().videoId)
        assertEquals(songs, rankDiscoveryTracks(songs))
    }

    @Test fun favoriteArtistAndRelatedSongsBeatUnrelatedCandidates() {
        val songs = listOf(song("plain"), song("radio"), song("collab", artist = "A & Favorite"))
        val ranked = rankDiscoveryTracks(songs, favorites = setOf("Favorite"), related = mapOf("radio" to 21))
        assertEquals(listOf("collab","radio","plain"), ranked.map { it.videoId })
    }

    @Test fun newStyleWinsAfterSkipsAndALikeButANewSessionReturnsToTheLibrary() {
        val taste = DiscoveryTaste()
        val profile = DiscoveryProfile(likes(10), emptyList(), setOf("Band 1"))
        val tracks = listOf(song("base", artist = "Band 1"), song("explore"), song("extra"))
        val labels = likes(10).associate { it.videoId to "pop" } +
            mapOf("base" to "pop", "explore" to "jazz", "extra" to "jazz")
        fun first(session: DiscoveryTaste) = rankDiscoveryTracks(tracks, profile = profile,
            topics = labels, taste = session.snapshot()).first().videoId
        assertEquals("base", first(taste))
        repeat(3) { taste.advance(song("skip$it"), "pop", 1700, false) }
        assertEquals("explore", first(taste))
        taste.react(song("another"), "jazz", 10)
        assertFalse(taste.explore)
        assertEquals("jazz", taste.focus)
        assertEquals("explore", first(taste))
        assertEquals("base", first(DiscoveryTaste()))
        repeat(5) { taste.advance(song("slow$it"), "jazz", 6200, false) }
        assertTrue(taste.explore)
        assertNull(taste.focus)
    }

    @Test fun occasionalDiscoveryDoesNotLeakIntoFollowing() {
        val taste = DiscoveryTaste()
        val songs = listOf(song("familiar", artist = "star"), song("different"))
        val labels = mapOf("familiar" to "pop", "different" to "soul")
        repeat(11) { taste.advance(song("kept$it"), "pop", 18_000, false) }
        assertFalse(taste.periodic)
        taste.advance(song("twelfth"), "pop", 18_000, false)
        assertTrue(taste.periodic)
        fun ranked(following: Boolean) = rankDiscoveryTracks(songs, favorites = setOf("star"), taste = taste,
            topics = labels, followingOnly = following)
        assertEquals("different", ranked(false).first().videoId)
        assertEquals(listOf("familiar"), ranked(true).map { it.videoId })
        taste.advance(song("next"), "soul", 18_000, false)
        assertFalse(taste.periodic)
    }

    @Test fun individualPortraitNeverRoutesToAnUnrelatedFirstSearchResult() {
        val wrong = SearchResult("UCwrong", "Other", "", "wrong", type = "artist")
        val right = SearchResult("UCright", "Second", "", "portrait", type = "artist")
        assertEquals(ArtistPortrait("Second", "UCright", "portrait"),
            matchDiscoveryArtist("Second", null, listOf(wrong, right)))
        assertEquals(ArtistPortrait("Second", "UCstored"),
            matchDiscoveryArtist("Second", "UCstored", listOf(wrong)))
        assertEquals(ArtistPortrait("Unknown", "Unknown"), matchDiscoveryArtist("Unknown", null, listOf(wrong)))
    }

    @Test fun clipPositionRestoresOnlyForTheSameTrackAndValidOffset() {
        val saved = DiscoveryCheckpoint("kept", 17_600L, 39_000L..69_000L)
        assertEquals(17_600L, saved.offsetFor("kept"))
        assertEquals(0L, saved.offsetFor("different"))
        assertEquals(0L, saved.copy(offsetMs = 30_000L).offsetFor("kept"))
        assertEquals(0L, saved.copy(offsetMs = -1L).offsetFor("kept"))
    }
}
