package com.varun.obsidian.core.download

import com.varun.obsidian.core.data.lyrics.LyricLine
import com.varun.obsidian.core.music.TrackLinks
import com.varun.obsidian.core.sources.TrackMatcher
import com.varun.obsidian.core.utils.CatalogMetadataMatcher
import com.varun.obsidian.core.utils.CatalogTrackMetadata
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadMetadataResolverTest {

    @Test
    fun catalogMatcher_skipsKaraokeSpoofAtIndexZeroAndSelectsRealTrack() {
        val results = JSONArray().apply {
            put(
                JSONObject().apply {
                    put("kind", "song")
                    put("trackName", "Blinding Lights (Karaoke Version)")
                    put("artistName", "Karaoke Stars")
                    put("collectionName", "Top Karaoke Hits")
                    put("primaryGenreName", "Karaoke")
                    put("releaseDate", "2020-02-01T08:00:00Z")
                    put("trackTimeMillis", 200_000L)
                    put("artworkUrl100", "https://is1-ssl.mzstatic.com/image/thumb/karaoke/100x100bb.jpg")
                }
            )
            put(
                JSONObject().apply {
                    put("kind", "song")
                    put("trackName", "Blinding Lights")
                    put("artistName", "The Weeknd")
                    put("collectionName", "After Hours")
                    put("collectionArtistName", "The Weeknd")
                    put("primaryGenreName", "R&B/Soul")
                    put("releaseDate", "2019-11-29T08:00:00Z")
                    put("trackNumber", 9)
                    put("trackCount", 14)
                    put("discNumber", 1)
                    put("discCount", 1)
                    put("trackTimeMillis", 200_040L)
                    put("artworkUrl100", "https://is1-ssl.mzstatic.com/image/thumb/real/100x100bb.jpg")
                }
            )
        }

        val match = CatalogMetadataMatcher.selectBestCatalogMatch(
            results = results,
            queryTitle = "Blinding Lights (Official Video)",
            queryArtist = "The Weeknd - Topic",
            durationSec = 200,
        )

        assertNotNull(match)
        assertEquals("Blinding Lights", match!!.title)
        assertEquals("The Weeknd", match.artist)
        assertEquals("After Hours", match.album)
        assertEquals("R&B/Soul", match.genre)
        assertEquals("2019", match.releaseYear)
        assertEquals(9, match.trackNumber)
        assertEquals(14, match.trackCount)
        assertEquals(1, match.discNumber)
        assertEquals(1, match.discCount)
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/real/100x100bb.jpg", match.artworkUrl)
    }

    @Test
    fun catalogMatcher_rejectsWrongArtistAndBadDurationMismatch() {
        val results = JSONArray().apply {
            put(
                JSONObject().apply {
                    put("kind", "song")
                    put("trackName", "Midnight City")
                    put("artistName", "Different Artist")
                    put("collectionName", "Cover Album")
                    put("trackTimeMillis", 244_000L)
                    put("artworkUrl100", "https://is1-ssl.mzstatic.com/image/thumb/wrong/100x100bb.jpg")
                }
            )
            put(
                JSONObject().apply {
                    put("kind", "song")
                    put("trackName", "Midnight City")
                    put("artistName", "M83")
                    put("collectionName", "Short Edit")
                    put("trackTimeMillis", 90_000L)
                    put("artworkUrl100", "https://is1-ssl.mzstatic.com/image/thumb/short/100x100bb.jpg")
                }
            )
        }

        val match = CatalogMetadataMatcher.selectBestCatalogMatch(
            results = results,
            queryTitle = "Midnight City",
            queryArtist = "M83",
            durationSec = 244,
        )

        assertNull(match)
    }

    @Test
    fun mergeMetadata_enrichesDistributorChannelAndNoisyVideoTitleWithoutDownloadsAlbumPollution() {
        val merged = DownloadMetadataResolver.mergeMetadata(
            videoId = "BddP6PYo2gs",
            rawTitle = "Kesariya (Official Video) | Arijit Singh",
            rawArtist = "T-Series",
            callerMeta = null,
            targetMeta = TrackMatcher.Target(
                title = "Kesariya (Official Video)",
                artist = "SonyMusicIndiaVEVO",
                durationSec = 268,
            ),
            trackLinks = TrackLinks(
                videoId = "BddP6PYo2gs",
                title = "Kesariya",
                artist = "Pritam, Arijit Singh, Amitabh Bhattacharya",
                albumName = "Brahmastra (Original Motion Picture Soundtrack)",
            ),
            catalogMeta = CatalogTrackMetadata(
                title = "Kesariya",
                artist = "Pritam & Arijit Singh",
                album = "Brahmāstra (Original Motion Picture Soundtrack)",
                albumArtist = "Pritam",
                genre = "Bollywood",
                releaseYear = "2022",
                trackNumber = 1,
                trackCount = 5,
                discNumber = 1,
                discCount = 1,
                artworkUrl = "https://is1-ssl.mzstatic.com/image/thumb/kesariya/100x100bb.jpg",
            ),
            fetchedLyrics = "[00:12.34] Mujhko itna bataaye koi",
        )

        assertEquals("Kesariya", merged.title)
        assertEquals("Pritam, Arijit Singh, Amitabh Bhattacharya", merged.artist)
        assertEquals("Brahmāstra (Original Motion Picture Soundtrack)", merged.album)
        assertEquals("Pritam", merged.albumArtist)
        assertEquals("Bollywood", merged.genre)
        assertEquals("2022", merged.year)
        assertEquals(1, merged.trackNumber)
        assertEquals(5, merged.totalTracks)
        assertEquals(1, merged.discNumber)
        assertEquals(1, merged.totalDiscs)
        assertEquals("[00:12.34] Mujhko itna bataaye koi", merged.lyrics)
    }

    @Test
    fun mergeMetadata_neverFallsBackToPlaylistFolderNameWhenAlbumUnknown() {
        val merged = DownloadMetadataResolver.mergeMetadata(
            videoId = "abc123def45",
            rawTitle = "Unreleased Demo",
            rawArtist = "Indie Artist - Topic",
            callerMeta = null,
        )

        assertEquals("Unreleased Demo", merged.title)
        assertEquals("Indie Artist", merged.artist)
        assertEquals("", merged.album)
        assertEquals("Indie Artist", merged.albumArtist)
    }

    @Test
    fun formatLyricsAndHelpers_produceStandardLrcYearAndMediaStoreTrack() {
        val formattedSynced = DownloadMetadataResolver.formatLyricsForTag(
            listOf(
                LyricLine(timeMs = 12_340L, text = "First line"),
                LyricLine(timeMs = 65_080L, text = "Second line"),
            )
        )
        assertEquals("[01:05.08] Second line", formattedSynced.lines()[1])
        assertTrue(formattedSynced.startsWith("[00:12.34] First line"))

        assertEquals("2021", AudioTagWriter.extractYear("2021-09-03T07:00:00Z"))
        assertEquals(2005, DownloadMetadataResolver.encodeMediaStoreTrackNumber(trackNumber = 5, discNumber = 2))
        assertEquals(5, DownloadMetadataResolver.encodeMediaStoreTrackNumber(trackNumber = 5, discNumber = null))
        assertEquals(
            "Midnight City - M83.opus",
            DownloadMetadataResolver.buildOutputFileName("Midnight City", "M83 - Topic", "opus"),
        )
    }
}
