package com.varun.obsidian.core.data.repository

import com.varun.obsidian.core.music.ImportReconciliation
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.SearchResult
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistSyncAndSpotifyScraperTest {

    @Test
    fun spotifyScraper_extractsNextDataRegardlessOfAttributes_andParsesTracksItemsFallback() {
        val html = """
            <html><head></head><body>
            <script type="application/json" id="__NEXT_DATA__">
              {
                "props": {
                  "pageProps": {
                    "state": {
                      "data": {
                        "entity": {
                          "name": "Late Night Mix",
                          "tracks": {
                            "items": [
                              {
                                "track": {
                                  "name": "Starlight",
                                  "uri": "spotify:track:1111111111111111111111",
                                  "duration_ms": 210000,
                                  "explicit": false,
                                  "artists": [{"name": "Artist One"}],
                                  "album": {"name": "Night Album"}
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  }
                }
              }
            </script>
            </body></html>
        """.trimIndent()

        val json = SpotifyScraper.extractNextDataJson(html)
        assertNotNull(json)
        val parsed = runBlocking {
            SpotifyScraper.parseNextData(
                SpotifyTarget(SpotifyEntityType.PLAYLIST, "37i9dQZF1DX0XUsuxWHRQd", "https://open.spotify.com/playlist/37i9dQZF1DX0XUsuxWHRQd"),
                json!!,
            )
        }
        assertEquals("Late Night Mix", parsed.title)
        assertEquals(1, parsed.tracks.size)
        assertEquals("Starlight", parsed.tracks[0].title)
        assertEquals("Artist One", parsed.tracks[0].artist)
    }

    @Test
    fun youtubePlaylistParser_accountsForDuplicatesUnavailableAndContinuationRowsWithZeroUnaccounted() {
        fun validRow(id: String, title: String) = JSONObject(
            """
            {
              "musicResponsiveListItemRenderer": {
                "playlistItemData": {"videoId": "$id"},
                "flexColumns": [
                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "$title"}]}}},
                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Artist"}]}}}
                ]
              }
            }
            """.trimIndent()
        )
        val unavailableRow = JSONObject("""{"musicResponsiveListItemRenderer": {"flexColumns": []}}""")
        val unresolvedRow = JSONObject("""{"musicResponsiveListItemRenderer": {"playlistItemData": {"videoId": "bad12345678"}}}""")
        val continuationRow = JSONObject("""{"continuationItemRenderer": {"continuationEndpoint": {"continuationCommand": {"token": "abc"}}}}""")

        val items = JSONArray().apply {
            put(validRow("track111111", "Song One"))
            put(validRow("track111111", "Song One Duplicate"))
            put(unavailableRow)
            put(unresolvedRow)
            put(continuationRow)
        }

        val out = mutableListOf<YouTubePlaylistRepository.ScrapedTrack>()
        val seen = HashSet<String>()
        val stats = YouTubePlaylistRepository.TrackParseStats()

        YouTubePlaylistRepository.parseTrackItemsInto(items, out, seen, stats)

        assertEquals(listOf("track111111", "track111111"), out.map { it.videoId })
        assertEquals(4, stats.rawRows) // continuationItemRenderer excluded
        assertEquals(0, stats.duplicates)
        assertEquals(1, stats.unavailable)
        assertEquals(1, stats.unresolved)

        val reconciliation = ImportReconciliation(
            source = stats.rawRows,
            processed = stats.rawRows,
            imported = out.size,
            alreadyExisting = stats.duplicates,
            unavailable = stats.unavailable,
            unresolved = stats.unresolved,
        )
        assertEquals(0, reconciliation.unaccounted)
        assertTrue(reconciliation.fullyAccounted)
    }

    @Test
    fun allUnplayablePlaylistRowsAreTreatedAsTemporaryBlockNotUnavailableTracks() {
        assertTrue(YouTubePlaylistRepository.allRowsTemporarilyBlocked(rawRows = 150, unavailable = 150, parsedCount = 0))
        assertFalse(YouTubePlaylistRepository.allRowsTemporarilyBlocked(rawRows = 150, unavailable = 149, parsedCount = 0))
        assertFalse(YouTubePlaylistRepository.allRowsTemporarilyBlocked(rawRows = 150, unavailable = 150, parsedCount = 1))
        assertFalse(YouTubePlaylistRepository.allRowsTemporarilyBlocked(rawRows = 0, unavailable = 0, parsedCount = 0))
    }

    @Test
    fun parseYouTubeImportTarget_distinguishesPlaylistsSingleTracksAndTransientMixes() {
        assertEquals(
            YouTubePlaylistRepository.YouTubeImportTarget.Playlist("PL1234567890"),
            YouTubePlaylistRepository.parseYouTubeImportTarget("https://www.youtube.com/playlist?list=PL1234567890")
        )
        assertEquals(
            YouTubePlaylistRepository.YouTubeImportTarget.Playlist("OLAK5uy_abc123"),
            YouTubePlaylistRepository.parseYouTubeImportTarget("https://music.youtube.com/playlist?list=OLAK5uy_abc123")
        )
        assertEquals(
            YouTubePlaylistRepository.YouTubeImportTarget.Track("dQw4w9WgXcQ"),
            YouTubePlaylistRepository.parseYouTubeImportTarget("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        )
        assertEquals(
            YouTubePlaylistRepository.YouTubeImportTarget.Track("dQw4w9WgXcQ"),
            YouTubePlaylistRepository.parseYouTubeImportTarget("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVMdQw4w9WgXcQ&si=xyz")
        )
        assertEquals(
            YouTubePlaylistRepository.YouTubeImportTarget.Playlist("LM"),
            YouTubePlaylistRepository.parseYouTubeImportTarget("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=LM")
        )
        assertEquals(
            YouTubePlaylistRepository.YouTubeImportTarget.Playlist("LM"),
            YouTubePlaylistRepository.parseYouTubeImportTarget("https://music.youtube.com/playlist?list=LM")
        )
        assertEquals(
            YouTubePlaylistRepository.YouTubeImportTarget.Playlist("LM"),
            YouTubePlaylistRepository.parseYouTubeImportTarget("VLLM")
        )
        assertEquals(
            YouTubePlaylistRepository.YouTubeImportTarget.Track("dQw4w9WgXcQ"),
            YouTubePlaylistRepository.parseYouTubeImportTarget("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=WL")
        )
        assertEquals(
            YouTubePlaylistRepository.YouTubeImportTarget.Track("dQw4w9WgXcQ"),
            YouTubePlaylistRepository.parseYouTubeImportTarget("https://youtu.be/dQw4w9WgXcQ?si=123")
        )
        assertEquals(
            YouTubePlaylistRepository.YouTubeImportTarget.Track("dQw4w9WgXcQ"),
            YouTubePlaylistRepository.parseYouTubeImportTarget("https://www.youtube.com/shorts/dQw4w9WgXcQ")
        )
        assertNull(YouTubePlaylistRepository.parseYouTubeImportTarget("not a valid link"))
    }

    @Test
    fun parseTrackItemsInto_parsesRegularYouTubePlaylistVideoRendererAndSkipsDeleted() {
        val webTrack = JSONObject(
            """
            {
              "playlistVideoRenderer": {
                "videoId": "abcDEF12345",
                "title": {"runs": [{"text": "Midnight City"}]},
                "shortBylineText": {"runs": [{"text": "M83 - Topic"}]},
                "isPlayable": true,
                "thumbnail": {"thumbnails": [{"url": "https://i.ytimg.com/vi/abcDEF12345/hqdefault.jpg"}]}
              }
            }
            """.trimIndent()
        )
        val deletedWebTrack = JSONObject(
            """
            {
              "playlistVideoRenderer": {
                "videoId": "delDEF12345",
                "title": {"simpleText": "[Deleted video]"},
                "isPlayable": false
              }
            }
            """.trimIndent()
        )
        val items = JSONArray().apply {
            put(webTrack)
            put(deletedWebTrack)
        }
        val out = mutableListOf<YouTubePlaylistRepository.ScrapedTrack>()
        val stats = YouTubePlaylistRepository.TrackParseStats()

        YouTubePlaylistRepository.parseTrackItemsInto(items, out, HashSet(), stats)

        assertEquals(1, out.size)
        assertEquals("abcDEF12345", out[0].videoId)
        assertEquals("Midnight City", out[0].title)
        assertEquals("M83", out[0].artist)
        assertEquals(1, stats.unavailable)
    }

    @Test
    fun spotifyScraper_trackEntity_doesNotCopyTrackNameIntoAlbum() {
        val root = JSONObject(
            """
            {
              "props": {
                "pageProps": {
                  "state": {
                    "data": {
                      "entity": {
                        "name": "Levitating",
                        "duration": 203000,
                        "explicit": false,
                        "uri": "spotify:track:39LLxExYz6ewLAcYrzQQyP",
                        "artists": [{"name": "Dua Lipa"}],
                        "albumOfTrack": {"name": "Future Nostalgia"}
                      }
                    }
                  }
                }
              }
            }
            """.trimIndent()
        )
        val parsed = runBlocking {
            SpotifyScraper.parseNextData(
                SpotifyTarget(SpotifyEntityType.TRACK, "39LLxExYz6ewLAcYrzQQyP", "https://open.spotify.com/track/39LLxExYz6ewLAcYrzQQyP"),
                root
            )
        }
        assertEquals(1, parsed.tracks.size)
        assertEquals("Levitating", parsed.tracks[0].title)
        assertEquals("Dua Lipa", parsed.tracks[0].artist)
        assertEquals("Future Nostalgia", parsed.tracks[0].album)
    }

    @Test
    fun parseTrackItemsInto_skipsGreyedOutRows() {
        val greyedOut = JSONObject(
            """
            {
              "musicResponsiveListItemRenderer": {
                "musicItemRendererDisplayPolicy": "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT",
                "playlistItemData": {"videoId": "grey1234567"},
                "flexColumns": [
                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Lecture 1"}]}}},
                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "College"}]}}}
                ]
              }
            }
            """.trimIndent()
        )
        val officialTrack = JSONObject(
            """
            {
              "musicResponsiveListItemRenderer": {
                "playlistItemData": {"videoId": "song7654321"},
                "flexColumns": [
                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Starboy"}]}}},
                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "The Weeknd"}]}}}
                ]
              }
            }
            """.trimIndent()
        )
        val items = JSONArray().apply {
            put(greyedOut)
            put(officialTrack)
        }
        val out = mutableListOf<YouTubePlaylistRepository.ScrapedTrack>()
        val stats = YouTubePlaylistRepository.TrackParseStats()

        YouTubePlaylistRepository.parseTrackItemsInto(items, out, HashSet(), stats)

        assertEquals(1, out.size)
        assertEquals("song7654321", out[0].videoId)
        assertEquals(1, stats.unavailable)
        assertTrue(MusicService.hasNonMusicKeyword("CS03 - Computer Fundamentals & Emerging Technology", ""))
        assertTrue(MusicService.hasNonMusicKeyword("Top Youtuber Master", ""))
        assertFalse(MusicService.hasNonMusicKeyword("Sleep On The Floor", "The Lumineers"))
    }

    @Test
    fun spotifyScraper_extractsSessionTokenAndKeepsMetadataPlayableFalseTrack() {
        val html = """
            <html><body>
            <script id="__NEXT_DATA__" type="application/json">
            {
              "props": {
                "pageProps": {
                  "state": {
                    "settings": { "session": { "accessToken": "tok_from_next_data" } },
                    "data": { "entity": { "name": "Test", "trackList": [] } }
                  }
                }
              }
            }
            </script>
            </body></html>
        """.trimIndent()
        val json = SpotifyScraper.extractNextDataJson(html)
        assertEquals("tok_from_next_data", SpotifyScraper.extractSessionToken(json, html))

        val regionBlockedRow = JSONObject(
            """
            {
              "__typename": "Track",
              "uri": "spotify:track:3333333333333333333333",
              "name": "Regional Hit",
              "artists": {"items": [{"profile": {"name": "Indian Artist"}}]},
              "playability": {"playable": false},
              "trackDuration": {"totalMilliseconds": 210000}
            }
            """.trimIndent()
        )
        val parsed = SpotifyScraper.parseRow(regionBlockedRow, 0)
        assertFalse("Valid track metadata must remain matchable even when Spotify region-blocks playability", parsed.unavailable)
        assertEquals("Regional Hit", parsed.title)
        assertEquals("Indian Artist", parsed.artist)
    }
}
