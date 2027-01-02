package com.varun.obsidian.core.social.discord

import org.junit.Assert.*
import org.junit.Test

class DiscordLocalActivityTest {
    private val now = 1_700_000_000_000L
    private val track = DiscordNowPlaying(
        videoId = "dQw4w9WgXcQ",
        title = "Title",
        artist = "Artist",
        album = "Album",
        artworkUrl = "https://lh3.googleusercontent.com/album=w500-h500",
        positionMs = 30_000,
        durationMs = 240_000,
        isPlaying = true,
        updatedAtMs = now,
    )
    private val enabled = DiscordRpcConfig(enabled = true)

    @Test fun optInRequiredAndPauseClearsByDefault() {
        assertNull(DiscordLocalActivity.create(track, DiscordRpcConfig(), now))
        assertNull(DiscordLocalActivity.create(track.copy(isPlaying = false), enabled, now))
        assertNull(DiscordLocalActivity.create(track.copy(title = "", artist = ""), enabled, now))
    }

    @Test fun playbackTimerProjectsPositionAtPublishTime() {
        val activity = DiscordLocalActivity.create(track, enabled, now + 2_000)!!
        assertEquals(now - 30_000, activity.startMs)
        assertEquals(now + 210_000, activity.endMs)
        assertEquals("Title", activity.title)
        assertEquals("Artist", activity.artist)
        assertEquals(track.artworkUrl, activity.artwork)
        assertEquals("Album", activity.artworkText)
        assertEquals("https://obsidian-website-chi.vercel.app/?v=dQw4w9WgXcQ", activity.buttonUrl)
    }

    @Test fun playPauseSeekAndTrackChangeAffectPublication() {
        val active = DiscordLocalActivity.create(track, enabled, now)!!
        val normalProgress = DiscordLocalActivity.create(
            track.copy(positionMs = 31_000, updatedAtMs = now + 1_000), enabled, now + 1_000
        )!!
        assertTrue(active.equivalentTo(normalProgress))
        val paused = DiscordLocalActivity.create(
            track.copy(isPlaying = false), enabled.copy(showWhenPaused = true), now
        )!!
        assertEquals("Paused - Artist", paused.artist)
        assertEquals(0L, paused.startMs)
        assertEquals(0L, paused.endMs)
        assertFalse(active.equivalentTo(paused))
        val seek = DiscordLocalActivity.create(track.copy(positionMs = 120_000), enabled, now)!!
        assertFalse(active.equivalentTo(seek))
        val nextTrack = DiscordLocalActivity.create(track.copy(videoId = "xQw4w9WgXcQ"), enabled, now)!!
        assertFalse(active.equivalentTo(nextTrack))
    }

    @Test fun userDisplayPreferencesAreHonored() {
        val activity = DiscordLocalActivity.create(
            track, enabled.copy(showTimestamps = false, showButtons = false, showArtwork = false), now
        )!!
        assertEquals(0L, activity.startMs)
        assertEquals(0L, activity.endMs)
        assertNull(activity.buttonUrl)
        assertNull(activity.artwork)
        assertNull(activity.artworkText)
        assertNull(DiscordLocalActivity.create(track.copy(videoId = "local_1"), enabled, now)!!.buttonUrl)
    }

    @Test fun artworkMustBePublicHttpsOnKnownHostWithNoCredentialsOrQuery() {
        for (url in listOf(
            "http://lh3.googleusercontent.com/cover",
            "https://username:secret@lh3.googleusercontent.com/cover",
            "https://lh3.googleusercontent.com/cover?token=abc",
            "https://lh3.googleusercontent.com/cover#private",
            "https://lh3.googleusercontent.com.evil.invalid/cover",
            "https://192.168.0.1/cover",
            "https://lh3.googleusercontent.com:8443/cover",
            "content://media/audio/12",
            "file:///storage/emulated/0/music/song.jpg",
        )) assertNull(url, DiscordLocalActivity.publicArtwork(url))
        assertEquals(track.artworkUrl, DiscordLocalActivity.publicArtwork(track.artworkUrl))
    }
    @Test fun artworkTooLongForOfficialSdkIsOmittedRatherThanTruncated() {
        val prefix = "https://i.ytimg.com/"
        val exact = prefix + "a".repeat(300 - prefix.length)
        assertEquals(exact, DiscordLocalActivity.publicArtwork(exact))
        assertNull(DiscordLocalActivity.publicArtwork(exact + "a"))
        assertNull(DiscordLocalActivity.create(track.copy(artworkUrl = exact + "a"), enabled, now)!!.artwork)
    }
}