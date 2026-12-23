package com.varun.obsidian.features.discovery

import com.varun.obsidian.core.data.local.DownloadEntity
import com.varun.obsidian.features.home.domain.model.HomeTrack
import org.junit.Assert.*
import org.junit.Test

class DiscoveryLocalMatchTest {
    private fun track(id: String, title: String = "The Song", artist: String = "The Artist", duration: Int = 200) =
        HomeTrack(id, title, artist, "", duration, true, "song")
    private fun completed(id: String, title: String = "The Song", artist: String = "The Artist") =
        DownloadEntity(id, title, artist, "", localFilePath = "/storage/audio", status = "COMPLETED")

    @Test fun exactIdWinsAndUncompletedRowsDoNotBecomeCandidates() {
        val exact = completed("match", title = "Renamed")
        assertEquals(DiscoverLocalMatch(exact, true),
            matchDiscoverLocalAudio(track("match"), listOf(completed("alias"), exact)))
        assertNull(matchDiscoverLocalAudio(track("match"), listOf(exact.copy(status = "FAILED"))))
        assertNull(matchDiscoverLocalAudio(track("match"), listOf(exact.copy(localFilePath = null))))
    }

    @Test fun aliasesNeedUniqueExactEditionAndVerifiedDuration() {
        val alias = completed("alias", "THE SONG", "The Artist - Topic")
        assertEquals(DiscoverLocalMatch(alias, false), matchDiscoverLocalAudio(track("watch"), listOf(alias)))
        assertNull(matchDiscoverLocalAudio(track("watch"), listOf(alias, completed("second-match"))))
        assertNull(matchDiscoverLocalAudio(track("watch", title = "The Song (live)"), listOf(alias)))
        assertNull(matchDiscoverLocalAudio(track("watch", duration = 0), listOf(alias)))
        assertTrue(isExpectedDiscoverDuration(track("watch"), 200_900L, sameCatalogId = false))
        assertFalse(isExpectedDiscoverDuration(track("watch"), 203_000L, sameCatalogId = false))
        assertTrue(isExpectedDiscoverDuration(track("watch"), 203_000L, sameCatalogId = true))
        assertFalse(isExpectedDiscoverDuration(track("watch"), 12_000L, sameCatalogId = true))
    }

    @Test fun completedIdenticalEditionTakesItsOnlineDuplicatePlaceWithoutReorderingTheDeck() {
        val online = track("online")
        val local = track("local")
        val alternative = track("alternate", title = "The Song (live)")
        val next = track("next", title = "Next song")
        fun candidateKey(song: HomeTrack) = song.title.substringBefore(" (")
        assertEquals(listOf("local", "next"),
            preferDiscoverLocalRecording(listOf(online, next, local), setOf("local"), ::candidateKey).map { it.videoId })
        assertEquals(listOf("online", "next"),
            preferDiscoverLocalRecording(listOf(online, next, alternative), setOf("alternate"), ::candidateKey).map { it.videoId })
    }
}
