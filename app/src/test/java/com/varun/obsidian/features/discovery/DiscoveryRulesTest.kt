package com.varun.obsidian.features.discovery

import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.features.home.domain.model.HomeTrack
import org.junit.Assert.*
import org.junit.Test
import com.varun.obsidian.core.data.repository.AudioStreamRepository.ResolvedYouTubeStream
import com.varun.obsidian.core.data.repository.AudioStreamRepository.SelectionHelper
import com.varun.obsidian.core.sources.StreamFormat

class DiscoveryRulesTest {
    @Test fun inwardGestureMustBeDeliberateAndHorizontal() {
        assertTrue(discoveryPullCommits(-36f, 5f, 34f))
        assertFalse(discoveryPullCommits(-25f, 1f, 34f))
        assertFalse(discoveryPullCommits(-40f, 34f, 34f))
        assertFalse(discoveryPullCommits(48f, 1f, 34f))
    }

    @Test fun prefersFamiliarArtistAndOmitsSavedAndDuplicateRecordings() {
        fun track(id: String, title: String, artist: String) = HomeTrack(id, title, artist, "", 130, true, "song")
        val items = listOf(track("new1", "Different", "Else"), track("new2", "New song", "A"),
            track("alt", "New song", "A"), track("saved", "Saved song", "A"), track("alt-saved", "Saved song", "A"))
        val signals = listOf(DiscoveryAffinity("saved", "Saved song", "A", liked = true))
        assertEquals(listOf("new2", "new1"), rankDiscoveryTracks(items, signals).map { it.videoId })
    }

    @Test fun skipsRecentHistoryByIdAndRecordingButKeepsNewTracksFromStarredArtists() {
        fun track(id: String, title: String, artist: String) = HomeTrack(id, title, artist, "", 130, true, "song")
        val tracks = listOf(track("heard", "First", "A"), track("duplicate", "First", "A"),
            track("plain", "Other", "B"), track("liked-artist", "New one", "A"))
        val recent = listOf(DiscoveryHistory("heard", "First", "A"))
        assertEquals(listOf("liked-artist", "plain"),
            rankDiscoveryTracks(tracks, emptyList(), recent = recent, favorites = setOf("A")).map { it.videoId })
    }

    private fun song(id: String, artist: String = id, length: Int = 180) =
        HomeTrack(id, id, artist, "", length, true, "song")

    @Test fun skipsAcrossArtistsChangeTopicAndCompletionResetsExploration() {
        val taste = DiscoveryTaste()
        val tracks = listOf(song("trusted"), song("new"), song("also"))
        val topics = mapOf("trusted" to "rock", "new" to "jazz", "also" to "rock")
        fun ranked() = rankDiscoveryTracks(tracks, favorites = setOf("trusted"), taste = taste, topics = topics)
        repeat(2) { taste.advance(song("s$it"), "rock", 0, false) }
        assertEquals("trusted", ranked().first().videoId)
        taste.advance(song("s3"), "rock", 2300, false)
        assertEquals("new", ranked().first().videoId)
        taste.advance(song("new"), "jazz", 29_900, false)
        assertFalse(taste.explore)
        assertTrue(taste.topics.getValue("jazz") > taste.topics.getValue("rock"))
    }

    @Test fun waitingDoesNotCountAsInterestAndSavingBeatsQuickSkip() {
        val taste = DiscoveryTaste()
        taste.advance(song("pending"), "indie", 0, false)
        assertTrue(taste.artists.isEmpty())
        assertTrue(taste.topics.isEmpty())
        taste.advance(song("saved"), "indie", 250, true)
        assertTrue(taste.artists.getValue("saved") > 0)
        assertFalse(taste.explore)
    }

    @Test fun followsSingleCreditAndExcludesAllPlaylistAndHistoryVariants() {
        assertEquals(listOf("A", "B", "C"), discoveryArtists("A, B feat. C & a - Topic"))
        val candidates = listOf(song("one", "A, B"), song("two", "C"), song("three", "B"),
            song("short", "B", 14), song("four", "B & A"))
        val history = (0..400).map { DiscoveryHistory("h$it", "title $it", "X") } +
            DiscoveryHistory("other", "four (Official Audio)", "A, B")
        val saved = (0..400).map { DiscoveryAffinity("p$it", "title $it", "Y", false) } +
            DiscoveryAffinity("three", "renamed", "Other", false, true)
        assertEquals(listOf("one"), rankDiscoveryTracks(candidates, saved, history, setOf("B"),
            followingOnly = true).map { it.videoId })
    }

    @Test fun inventoryCapsAtOneHundredAndAvoidsConsecutiveArtists() {
        val songs = (0..150).map { song("song$it", if (it % 3 == 0) "A" else "B") }
        val ranked = rankDiscoveryTracks(songs, favorites = setOf("A"))
        assertEquals(100, ranked.size)
        assertEquals(listOf("A", "B", "A"), ranked.take(3).map { it.artist })
        assertEquals(100, ranked.distinctBy { it.videoId }.size)
    }

    @Test fun rejectsTooShortSongsAndKeepsUnknownLengthUntilSourceResolves() {
        val tracks = listOf(song("short", length = 29), song("ok", length = 30), song("unknown", length = 0))
        assertEquals(listOf("ok", "unknown"), rankDiscoveryTracks(tracks).map { it.videoId })
    }

    @Test fun discoveryExcludesSeenBeforeCappingSoFreshTailCanFill() {
        val candidates = (0..49).map { HomeTrack("song-$it", "Title $it", "Band", "", 150, true, "song") }
        val seen = candidates.take(40).mapTo(hashSetOf()) { it.videoId }
        val next = rankDiscoveryTracks(candidates, emptyList(), excludedIds = seen)
        assertEquals((40..49).map { "song-$it" }, next.map { it.videoId })
    }

    @Test fun sampleUsesDeterministicRealDurationAndNeverCrossesTheFileEnd() {
        assertEquals(30_000L..60_000L, selectDiscoverySample(100_000L))
        assertEquals(20_000L..50_000L, selectDiscoverySample(60_000L))
        assertEquals(4_000L..34_000L, selectDiscoverySample(35_000L))
        assertEquals(0L..30_000L, selectDiscoverySample(30_000L))
        assertNull(selectDiscoverySample(29_999L))
        assertNull(selectDiscoverySample(0L))
        for (ms in 30_000L..180_000L step 37L) {
            val range = requireNotNull(selectDiscoverySample(ms))
            assertEquals(30_000L, range.last - range.first)
            assertTrue(range.first >= 0 && range.last <= ms)
        }
    }

    @Test fun promotionExpandsStandbyBufferAndProtectsTheCurrentSong() {
        assertEquals(3000L, discoveryBufferLimitMs(true))
        assertTrue(discoveryBufferLimitMs(false) > discoveryBufferLimitMs(true))
        assertFalse(discoveryCanPreload(3200, 20_000, false))
        assertTrue(discoveryCanPreload(3800, 20_000, false))
        assertFalse(discoveryCanPreload(3800, 20_000, true))
        assertTrue(discoveryCanPreload(7100, 20_000, true))
        assertTrue(discoveryCanPreload(900, 900, true))
    }

    @Test fun poorNetworkAndStallsLowerQualityWithoutFlapping() {
        assertTrue(discoveryLowBandwidth(280_000L, 0, false))
        assertTrue(discoveryLowBandwidth(3_000_000L, 3000L, false))
        assertTrue(discoveryLowBandwidth(500_000L, 0, true))
        assertFalse(discoveryLowBandwidth(500_000L, 0, false))
        assertFalse(discoveryLowBandwidth(800_000L, 0, true))
    }

    @Test fun previewRenditionsDoNotMutateMusicPlaybackOrder() {
        fun stream(rate: Int) = ResolvedYouTubeStream("url$rate", StreamFormat(kbps = rate))
        val tracks = listOf(stream(256), stream(128), stream(64), stream(96))
        assertSame(tracks, SelectionHelper.previewOrder(tracks, null))
        assertEquals(128, SelectionHelper.previewOrder(tracks, 160).first().format.kbps)
        assertEquals(64, SelectionHelper.previewOrder(tracks, 96).first().format.kbps)
        assertEquals(256, tracks.first().format.kbps)
        assertEquals(4, SelectionHelper.previewOrder(tracks, 96).size)
    }

    @Test fun engagementUsesThirtySecondClipLength() {
        val taste = DiscoveryTaste()
        taste.advance(song("half"), "dance", 15_000, false)
        taste.advance(song("full"), "dance", 26_000, false)
        assertTrue(taste.artists.getValue("full") > taste.artists.getValue("half"))
    }

    @Test fun onlyLocalProvidersAreEligibleForPreviewReads() {
        assertTrue(canReadDiscoveryAudio("file", null))
        assertTrue(canReadDiscoveryAudio("content", "media"))
        assertTrue(canReadDiscoveryAudio("content", "com.android.externalstorage.documents"))
        assertFalse(canReadDiscoveryAudio("https", "provider"))
        assertFalse(canReadDiscoveryAudio("content", "some.cloud.documents"))
        assertFalse(canReadDiscoveryAudio("file", "remote-host"))
    }

    @Test fun repeatedPairYieldsBoundedClipAndDoesNotGuessWithoutEvidence() {
        fun line(at: Long, text: String) = LyricLine(at, at + 1500L, text)
        val lines = listOf(line(14_000, "Catch the light"), line(17_000, "Through the waves"),
            line(20_000, "Something else happens"), line(47_000, "Catch the light!"), line(50_000, "Through the waves."))
        assertEquals(13_750L..43_750L, discoveryChorus(lines, 80_000L))
        assertNull(discoveryChorus(lines.take(3), 80_000L))
        assertNull(discoveryChorus(lines, 30_000L))
        assertNull(discoveryChorus(lines + line(98_000, "Words from a different recording"), 80_000L))
        assertNull(discoveryChorus(lines.take(3) + line(22_000, "Catch the light!"), 80_000L))
    }
}
