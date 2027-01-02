package com.varun.obsidian.core.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicServiceJsonGuardTest {

    @Test
    fun catalogLocaleRecognizesLegacyLanguagesAndRejectsInvalidRegionCharacters() {
        assertEquals("IL", MusicService.normalizeRegionCode(" il "))
        assertEquals("US", MusicService.normalizeRegionCode("12"))
        assertEquals("US", MusicService.normalizeRegionCode("\u05d0\u05d1"))
        assertEquals("he", MusicService.normalizeLanguageCode("iw"))
        assertEquals("he", MusicService.normalizeLanguageCode("he"))
        assertEquals("id", MusicService.normalizeLanguageCode("in"))
        assertEquals("yi", MusicService.normalizeLanguageCode("ji"))
        assertEquals("en", MusicService.normalizeLanguageCode(""))
        assertEquals("ar", MusicService.normalizeLanguageCode("AR"))
        assertTrue(MusicService.shouldFallbackToGlobalRegion("IL", true, "he"))
        assertTrue(MusicService.shouldFallbackToGlobalRegion("US", true, "he"))
        assertFalse(MusicService.shouldFallbackToGlobalRegion("IL", false, "he"))
    }

    @Test
    fun noAnonymousRetriesForTransportErrorsThrottlingOrServerFailures() {
        for (code in listOf(null, 429, 500, 503)) {
            assertFalse(MusicService.shouldRetryAnonymously(code, true, true))
        }
    }


    @Test
    fun parseJsonObjectSafe_rejectsHtmlInterstitialsBlankAndBrokenPayloads() {
        assertNull(MusicService.parseJsonObjectSafe(null))
        assertNull(MusicService.parseJsonObjectSafe(""))
        assertNull(MusicService.parseJsonObjectSafe("   \n\t  "))
        assertNull(
            MusicService.parseJsonObjectSafe(
                "<html><head><meta http-equiv=\"refresh\" content=\"0;url=https://consent.youtube.com/\"></head></html>"
            )
        )
        assertNull(MusicService.parseJsonObjectSafe("<!DOCTYPE html><html><body>Too Many Requests</body></html>"))
        assertNull(MusicService.parseJsonObjectSafe("[1, 2, 3]"))
        assertNull(MusicService.parseJsonObjectSafe("{broken json"))
    }

    @Test
    fun parseJsonObjectSafe_parsesValidLeadingWhitespaceJsonObject() {
        val parsed = MusicService.parseJsonObjectSafe("  \n {\"contents\":{\"ok\":true}}")
        assertNotNull(parsed)
        assertEquals(true, parsed!!.getJSONObject("contents").getBoolean("ok"))
    }

    @Test
    fun regionNormalizationAndGlobalFallback_triggersUsOnlyWhenNonUsResultIsEmpty() {
        assertEquals("US", MusicService.normalizeRegionCode(null))
        assertEquals("US", MusicService.normalizeRegionCode(""))
        assertEquals("US", MusicService.normalizeRegionCode("001"))
        assertEquals("IN", MusicService.normalizeRegionCode(" in "))

        assertTrue(MusicService.shouldFallbackToGlobalRegion("RU", isEmptyResult = true))
        assertTrue(MusicService.shouldFallbackToGlobalRegion("IN", isEmptyResult = true))
        assertFalse(MusicService.shouldFallbackToGlobalRegion("IN", isEmptyResult = false))
        assertFalse(MusicService.shouldFallbackToGlobalRegion("US", isEmptyResult = true))
        assertFalse(MusicService.shouldFallbackToGlobalRegion("us", isEmptyResult = true))
    }

    @Test
    fun resolveEffectiveCookie_attachesConsentCookieWhenSignedOutOrAnonymous() {
        assertEquals("SOCS=CAI", MusicService.resolveEffectiveCookie(null))
        assertEquals("SOCS=CAI", MusicService.resolveEffectiveCookie("   "))
        assertEquals("SOCS=CAI", MusicService.resolveEffectiveCookie("SAPISID=abc", forceAnonymous = true))
        assertEquals("SAPISID=abc; SOCS=CAI", MusicService.resolveEffectiveCookie("SAPISID=abc"))
        assertEquals("SAPISID=abc; SOCS=existing", MusicService.resolveEffectiveCookie("SAPISID=abc; SOCS=existing"))
    }

    @Test
    fun repeatedCatalog400sTripPauseThresholdAndResetOutsideWindow() {
        assertEquals(1, MusicService.nextCatalog400Count(0, 0L, 1_000L))
        assertEquals(2, MusicService.nextCatalog400Count(1, 1_000L, 2_000L))
        assertEquals(1, MusicService.nextCatalog400Count(5, 1_000L, 1_000L + MusicService.CATALOG_400_WINDOW_MS + 1))
        assertTrue(MusicService.shouldPauseCatalogFor400(MusicService.CATALOG_400_PAUSE_THRESHOLD))
        assertFalse(MusicService.shouldPauseCatalogFor400(MusicService.CATALOG_400_PAUSE_THRESHOLD - 1))
    }

    @Test
    fun classifyArtistShelf_recognizesLocalizedHeadersAndMoreButtonParams() {
        assertEquals(
            MusicService.ArtistShelfKind.ALBUMS,
            MusicService.classifyArtistShelf(shelfTitle = "Álbumes")
        )
        assertEquals(
            MusicService.ArtistShelfKind.ALBUMS,
            MusicService.classifyArtistShelf(shelfTitle = "अल्बम")
        )
        assertEquals(
            MusicService.ArtistShelfKind.SINGLES,
            MusicService.classifyArtistShelf(shelfTitle = "Sencillos y EP")
        )
        assertEquals(
            MusicService.ArtistShelfKind.FEATURED_ON,
            MusicService.classifyArtistShelf(shelfTitle = "Aparece en")
        )
        assertEquals(
            MusicService.ArtistShelfKind.SIMILAR_ARTISTS,
            MusicService.classifyArtistShelf(shelfTitle = "Artistas similares")
        )
        // Unknown language header still classifies cleanly via moreContentButton pageType/params
        assertEquals(
            MusicService.ArtistShelfKind.SINGLES,
            MusicService.classifyArtistShelf(
                shelfTitle = "Wydania",
                moreBrowsePageType = "MUSIC_PAGE_TYPE_ARTIST_DISCOGRAPHY",
                moreBrowseParams = "ggMINegYIAhoCAQI"
            )
        )
        assertEquals(
            MusicService.ArtistShelfKind.ALBUMS,
            MusicService.classifyArtistShelf(
                shelfTitle = "Wydania",
                moreBrowsePageType = "MUSIC_PAGE_TYPE_ARTIST_DISCOGRAPHY",
                moreBrowseParams = "ggMINegYARoCAQI"
            )
        )
    }

    @Test
    fun normalizeArtistAlbums_preservesCollaborationsAndLocalizedReleaseLabels() {
        assertEquals("Arijit Singh", MusicService.normalizeArtistReleaseUploader("Álbum", "Arijit Singh"))
        assertEquals("Arijit Singh", MusicService.normalizeArtistReleaseUploader("EP", "Arijit Singh"))
        assertEquals("Arijit Singh", MusicService.normalizeArtistReleaseUploader("2024", "Arijit Singh"))
        assertEquals("Pritam", MusicService.normalizeArtistReleaseUploader("Pritam", "Arijit Singh"))

        val input = listOf(
            SearchResult(videoId = "MPRE1", title = "Collab OST", uploader = "Pritam", thumbnailUrl = "", type = "album"),
            SearchResult(videoId = "MPRE2", title = "Hindi Release", uploader = "अल्बम", thumbnailUrl = "", type = "album"),
            SearchResult(videoId = "MPRE3", title = "Compilation", uploader = "Various Artists", thumbnailUrl = "", type = "album"),
        )
        val filtered = com.varun.obsidian.features.category.FolderViewModel.normalizeArtistAlbums(input, "Arijit Singh")
        assertEquals(2, filtered.size)
        assertEquals("Pritam", filtered[0].uploader)
        assertEquals("Arijit Singh", filtered[1].uploader)
    }

    @Test
    fun resolveArtistBrowseId_prefersNonTopicAndExtractsFromSongArtistIdWhenSearchMisses() {
        assertEquals(
            "Arijit Singh",
            com.varun.obsidian.features.category.FolderViewModel.extractPrimaryArtistName("Arijit Singh, Pritam & Irshad Kamil")
        )
        assertEquals(
            "The Weeknd",
            com.varun.obsidian.features.category.FolderViewModel.extractPrimaryArtistName("The Weeknd feat. Daft Punk")
        )

        val artistHits = listOf(
            SearchResult(videoId = "UCtopic123", title = "Arijit Singh - Topic", uploader = "", thumbnailUrl = "", type = "artist"),
            SearchResult(videoId = "UCofficial456", title = "Arijit Singh", uploader = "", thumbnailUrl = "", type = "artist"),
        )
        assertEquals(
            "UCofficial456",
            com.varun.obsidian.features.category.FolderViewModel.resolveArtistBrowseId("Arijit Singh", artistHits)
        )

        val genericSongs = listOf(
            SearchResult(
                videoId = "vid12345678",
                title = "Tum Hi Ho",
                uploader = "Arijit Singh",
                thumbnailUrl = "",
                type = "song",
                artistId = "UCofficial456"
            )
        )
        assertEquals(
            "UCofficial456",
            com.varun.obsidian.features.category.FolderViewModel.resolveArtistBrowseId("Arijit Singh", emptyList(), genericSongs)
        )
    }

    @Test
    fun extractSectionShelves_unwrapsItemSectionAndGridRenderersAndMatchesEpHeaders() {
        assertEquals(MusicService.ArtistShelfKind.SINGLES, MusicService.classifyArtistShelf("EPs"))
        assertEquals(MusicService.ArtistShelfKind.SINGLES, MusicService.classifyArtistShelf("EP"))
        assertEquals(MusicService.ArtistShelfKind.SONGS_OR_OTHER, MusicService.classifyArtistShelf("Sleep"))

        val wrappedSection = org.json.JSONObject(
            """
            {
              "itemSectionRenderer": {
                "contents": [
                  {"gridRenderer": {"items": [{"musicTwoRowItemRenderer": {}}]}},
                  {"musicCarouselShelfRenderer": {"contents": []}}
                ]
              }
            }
            """.trimIndent()
        )
        val unwrapped = MusicService.extractSectionShelves(wrappedSection)
        assertEquals(2, unwrapped.size)
        assertNotNull(unwrapped[0].optJSONArray("items"))
        assertNotNull(unwrapped[1].optJSONArray("contents"))
    }

    @Test
    fun formatArtistsDisplay_formatsTwoWithAmpersandAndUnlimitedWithOxfordAmpersand() {
        assertEquals("Unknown", MusicService.formatArtistsDisplay(emptyList()))
        assertEquals("Arijit Singh", MusicService.formatArtistsDisplay(listOf("Arijit Singh")))
        assertEquals("Artist 1 & Artist 2", MusicService.formatArtistsDisplay(listOf("Artist 1", "Artist 2")))
        assertEquals(
            "Artist 1, Artist 2 & Artist 3",
            MusicService.formatArtistsDisplay(listOf("Artist 1", "Artist 2", "Artist 3"))
        )
        assertEquals(
            "A, B, C, D & E",
            MusicService.formatArtistsDisplay(listOf("A", "B", "C", "D", "E"))
        )
    }

    @Test
    fun webRemixBrowseGuards_useValidLibraryLandingAndSkipAnonymousRetryOnHttp400() {
        assertEquals("FEmusic_library_landing", MusicService.USER_LIBRARY_LANDING_BROWSE_ID)
        assertTrue(MusicService.isAuthRequiredBrowseId("FEmusic_library_landing"))
        assertTrue(MusicService.isAuthRequiredBrowseId("FEmusic_liked_playlists"))
        assertFalse(MusicService.isAuthRequiredBrowseId("FEmusic_home"))

        assertFalse(MusicService.shouldRetryAnonymously(httpStatusCode = 400, allowAnonymousRetry = true, hasUserCookie = true))
        assertFalse(MusicService.shouldRetryAnonymously(httpStatusCode = 404, allowAnonymousRetry = true, hasUserCookie = true))
        assertFalse(MusicService.shouldRetryAnonymously(httpStatusCode = 401, allowAnonymousRetry = false, hasUserCookie = true))
        assertTrue(MusicService.shouldRetryAnonymously(httpStatusCode = 403, allowAnonymousRetry = true, hasUserCookie = true))

        // GeoIP sentinels and unsupported music.youtube.com regions must sanitize safely to avoid HTTP 400
        assertEquals("GB", MusicService.normalizeRegionCode("uk"))
        assertEquals("US", MusicService.normalizeRegionCode("XX"))
        assertEquals("US", MusicService.normalizeRegionCode("EU"))
        assertEquals("US", MusicService.normalizeMusicRegionCode("SY"))
        assertEquals("US", MusicService.normalizeMusicRegionCode("ps"))
        assertEquals("US", MusicService.normalizeMusicRegionCode("xk"))
        assertEquals("GB", MusicService.normalizeMusicRegionCode("uk"))
        assertEquals("IN", MusicService.normalizeMusicRegionCode("IN"))
    }

    @Test
    fun localFolderScanner_paginationTerminatesCleanlyOnPartialOrUnpagedCursors() {
        assertTrue(LocalFolderScanner.shouldAdvancePage(cursorCount = 250, pageSize = 250))
        assertFalse(LocalFolderScanner.shouldAdvancePage(cursorCount = 249, pageSize = 250))
        assertFalse(LocalFolderScanner.shouldAdvancePage(cursorCount = 0, pageSize = 250))
        // If legacy provider ignored QUERY_ARG_LIMIT and returned > pageSize rows in pass 1, stop immediately
        assertFalse(LocalFolderScanner.shouldAdvancePage(cursorCount = 1500, pageSize = 250))

        // Nested ENETUNREACH / suppressed ConnectExceptions must be classified for 1-line logging
        val suppressedConnect = java.net.ConnectException("Failed to connect to music.youtube.com/142.251.154.4:443")
        val outer = RuntimeException("Operation failed").apply { addSuppressed(suppressedConnect) }
        assertTrue(com.varun.obsidian.core.utils.ObsidianLog.isTransientNetworkError(outer))
        assertFalse(com.varun.obsidian.core.utils.ObsidianLog.isTransientNetworkError(IllegalStateException("Unexpected schema bug")))
    }

    @Test
    fun parseSearchSuggestionsJson_parsesQueriesHistoryAndEntities() {
        val json = org.json.JSONObject(
            """
            {
              "contents": [
                {
                  "searchSuggestionsSectionRenderer": {
                    "contents": [
                      {
                        "searchSuggestionRenderer": {
                          "suggestion": { "runs": [ { "text": "blinding" }, { "text": " lights" } ] },
                          "navigationEndpoint": { "searchEndpoint": { "query": "blinding lights" } }
                        }
                      },
                      {
                        "searchSuggestionRenderer": {
                          "suggestion": { "runs": [ { "text": "Blinding Lights" } ] }
                        }
                      },
                      {
                        "historySuggestionRenderer": {
                          "suggestion": { "runs": [ { "text": "blinding lights live" } ] },
                          "navigationEndpoint": { "searchEndpoint": { "query": "blinding lights live" } }
                        }
                      }
                    ]
                  }
                },
                {
                  "searchSuggestionsSectionRenderer": {
                    "contents": [
                      {
                        "musicResponsiveListItemRenderer": {
                          "flexColumns": [
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Blinding Lights" } ] } } },
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Song • The Weeknd • 4.2B plays" } ] } } }
                          ],
                          "thumbnail": {
                            "musicThumbnailRenderer": {
                              "thumbnail": { "thumbnails": [ { "url": "https://example.com/art.jpg" } ] }
                            }
                          },
                          "navigationEndpoint": { "watchEndpoint": { "videoId": "J7p4bzqLvCw" } }
                        }
                      }
                    ]
                  }
                }
              ]
            }
            """.trimIndent()
        )

        val parsed = MusicService.parseSearchSuggestionsJson(json)
        assertEquals(listOf("blinding lights", "blinding lights live"), parsed.queries)
        assertEquals(1, parsed.entities.size)
        assertEquals("J7p4bzqLvCw", parsed.entities[0].videoId)
        assertEquals("Blinding Lights", parsed.entities[0].title)
        assertEquals("The Weeknd", parsed.entities[0].uploader)
        assertEquals("song", parsed.entities[0].type)

        val empty = MusicService.parseSearchSuggestionsJson(org.json.JSONObject("{}"))
        assertTrue(empty.queries.isEmpty())
        assertTrue(empty.entities.isEmpty())
    }

    @Test
    fun parseGoogleSuggestJson_parsesValidArrayAndRejectsMalformedInput() {
        val body = """["blinding",["blinding lights","Blinding Lights","blinding lights the weeknd"]]"""
        assertEquals(
            listOf("blinding lights", "blinding lights the weeknd"),
            MusicService.parseGoogleSuggestJson(body)
        )
        assertTrue(MusicService.parseGoogleSuggestJson(null).isEmpty())
        assertTrue(MusicService.parseGoogleSuggestJson("").isEmpty())
        assertTrue(MusicService.parseGoogleSuggestJson("<html>error</html>").isEmpty())
        assertTrue(MusicService.parseGoogleSuggestJson("[\"only_one\"]").isEmpty())
        assertTrue(MusicService.parseGoogleSuggestJson("[broken").isEmpty())
    }
}
