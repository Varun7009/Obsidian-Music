package com.varun.obsidian.core.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackMatcherTest {

    @Test
    fun testExactTitleAndArtistMatch() {
        val target = TrackMatcher.Target(
            title = "Blinding Lights",
            artist = "The Weeknd",
            durationSec = 200
        )
        val candidate = SourceCandidate(
            trackId = "cand-1",
            title = "Blinding Lights",
            artist = "The Weeknd",
            durationSec = 200,
            isLossless = true
        )

        val score = TrackMatcher.score(candidate, target)
        assertNotNull("Score should not be null for exact match", score)
        assertTrue(score!! > 1000)

        val best = TrackMatcher.best(listOf(candidate), target)
        assertEquals("cand-1", best?.trackId)
    }

    @Test
    fun testRemixDoesNotMatchOriginal() {
        val target = TrackMatcher.Target(
            title = "Levitating",
            artist = "Dua Lipa",
            durationSec = 203
        )
        val remixCandidate = SourceCandidate(
            trackId = "cand-remix",
            title = "Levitating (The Blessed Madonna Remix)",
            artist = "Dua Lipa",
            durationSec = 250
        )

        val score = TrackMatcher.score(remixCandidate, target)
        assertNull("Remix must not match original when original was requested", score)
    }

    @Test
    fun testSearchQueriesGeneration() {
        val target = TrackMatcher.Target(
            title = "Starboy (Official Music Video)",
            artist = "The Weeknd feat. Daft Punk"
        )
        val queries = TrackMatcher.queries(target)
        assertTrue("Queries should not be empty", queries.isNotEmpty())
        assertTrue("Primary query should clean video tags", queries.any { it.contains("Starboy", ignoreCase = true) })
    }

    @Test
    fun testDurationToleranceWithinLimit() {
        val target = TrackMatcher.Target(
            title = "Save Your Tears",
            artist = "The Weeknd",
            durationSec = 215
        )
        val candidate = SourceCandidate(
            trackId = "cand-near",
            title = "Save Your Tears",
            artist = "The Weeknd",
            durationSec = 217 // 2 seconds diff
        )
        val score = TrackMatcher.score(candidate, target)
        assertNotNull("Close duration within slack should match", score)
    }

    @Test
    fun testExcessiveDurationDifferenceRejected() {
        val target = TrackMatcher.Target(
            title = "Save Your Tears",
            artist = "The Weeknd",
            durationSec = 215
        )
        val candidate = SourceCandidate(
            trackId = "cand-far",
            title = "Save Your Tears",
            artist = "The Weeknd",
            durationSec = 350 // >1 minute diff (e.g. extended version)
        )
        val score = TrackMatcher.score(candidate, target)
        assertNull("Huge duration discrepancy should be rejected", score)
    }

    @Test
    fun testSevereDurationMismatch() {
        // Normal 4-second drift should not be severe
        org.junit.Assert.assertFalse(TrackMatcher.isSevereMismatch(200, 204))
        // 45-second drift (>40s) is a severe mismatch
        org.junit.Assert.assertTrue(TrackMatcher.isSevereMismatch(200, 245))
        // Null inputs return false safe
        org.junit.Assert.assertFalse(TrackMatcher.isSevereMismatch(null, 200))
        org.junit.Assert.assertFalse(TrackMatcher.isSevereMismatch(200, null))
    }

    @Test
    fun testShort30SecondPreviewCandidateRejected() {
        val target = TrackMatcher.Target(
            title = "Blinding Lights",
            artist = "The Weeknd",
            durationSec = 200
        )
        val previewCandidate = SourceCandidate(
            trackId = "cand-preview",
            title = "Blinding Lights",
            artist = "The Weeknd",
            durationSec = 30 // Typical 30s preview snippet from API
        )
        val score = TrackMatcher.score(previewCandidate, target)
        assertNull("30-second preview clip must be rejected for full track", score)

        // Also rejected if target duration is null (safe fallback for unknown duration)
        val unknownTarget = TrackMatcher.Target(title = "Blinding Lights", artist = "The Weeknd")
        val scoreUnknown = TrackMatcher.score(previewCandidate, unknownTarget)
        assertNull("30-second preview clip must be rejected when target duration is unknown", scoreUnknown)
    }

    @Test
    fun testPreviewKeywordsAndUrlsDetected() {
        val target = TrackMatcher.Target(title = "Starboy", artist = "The Weeknd", durationSec = 230)
        val previewCandidate = SourceCandidate(
            trackId = "cand-snippet",
            title = "Starboy (Preview)",
            artist = "The Weeknd",
            durationSec = 230
        )
        assertNull("Candidate with preview in title should be rejected", TrackMatcher.score(previewCandidate, target))

        assertTrue(TrackMatcher.isPreviewUrl("https://p.scdn.co/mp3-preview/abc123xyz"))
        assertTrue(TrackMatcher.isPreviewUrl("https://cdns-preview-d.dzcdn.net/stream/c-d.mp3"))
        assertTrue(TrackMatcher.isPreviewUrl("https://audio-preview.spotifycdn.com/test"))
        org.junit.Assert.assertFalse(TrackMatcher.isPreviewUrl("https://rr1---sn-oxunx-a.googlevideo.com/videoplayback"))
    }

    @Test
    fun testHindiSongDoesNotMatchEnglishSongEvenWithSameDuration() {
        val target = TrackMatcher.Target(
            title = "Hero",
            artist = "Arijit Singh",
            durationSec = 210
        )
        val englishCandidate = SourceCandidate(
            trackId = "cand-enrique",
            title = "Hero",
            artist = "Enrique Iglesias",
            durationSec = 210, // Exact same duration!
            isLossless = true
        )

        val score = TrackMatcher.score(englishCandidate, target)
        assertNull("Hindi song must NEVER match English song with completely different artist", score)

        val best = TrackMatcher.best(listOf(englishCandidate), target)
        assertNull("Best match must be null when only unmatching artists exist", best)
    }

    @Test
    fun testYouTubeHindiTitleCleansAndMatchesAccurately() {
        val target = TrackMatcher.Target(
            title = "Kesariya - Brahmāstra | Ranbir | Alia | Pritam | Arijit Singh | Amitabh B",
            artist = "Arijit Singh",
            durationSec = 268
        )

        val clean = TrackMatcher.cleanTitle(target.title, target.artist)
        assertEquals("Kesariya", clean)

        val queries = TrackMatcher.queries(target)
        assertTrue("Queries should include clean title + artist", queries.any { it.startsWith("kesariya", ignoreCase = true) })

        val validCandidate = SourceCandidate(
            trackId = "cand-kesariya-lossless",
            title = "Kesariya",
            artist = "Pritam, Arijit Singh",
            durationSec = 268,
            isLossless = true
        )

        val score = TrackMatcher.score(validCandidate, target)
        assertNotNull("Score should match valid Hindi track with shared artist", score)
        assertTrue(score!! > 1000)

        val best = TrackMatcher.best(listOf(validCandidate), target)
        assertEquals("cand-kesariya-lossless", best?.trackId)
    }

    @Test
    fun testDistributorLabelRecognized() {
        assertTrue(TrackMatcher.isDistributorLabel("T-Series"))
        assertTrue(TrackMatcher.isDistributorLabel("Zee Music Company"))
        assertTrue(TrackMatcher.isDistributorLabel("Sony Music India"))
        org.junit.Assert.assertFalse(TrackMatcher.isDistributorLabel("Arijit Singh"))
        org.junit.Assert.assertFalse(TrackMatcher.isDistributorLabel("The Weeknd"))
    }

    @Test
    fun testDistributorLabelHindiSongDoesNotMatchEnglishSong() {
        val target = TrackMatcher.Target(
            title = "Rockstar",
            artist = "T-Series",
            durationSec = 220
        )
        val englishCandidate = SourceCandidate(
            trackId = "cand-post-malone",
            title = "Rockstar",
            artist = "Post Malone",
            durationSec = 220,
            isLossless = true
        )

        val score = TrackMatcher.score(englishCandidate, target)
        assertNull("Distributor channel track must NEVER match English artist not present in title", score)
        assertNull("Best match must be null for uncredited artist", TrackMatcher.best(listOf(englishCandidate), target))
    }

    @Test
    fun testDistributorLabelHindiSongMatchesValidHindiArtistInTitle() {
        val target = TrackMatcher.Target(
            title = "Kesariya - Brahmastra | Ranbir, Alia | Pritam, Arijit Singh",
            artist = "Sony Music India",
            durationSec = 268
        )
        val validCandidate = SourceCandidate(
            trackId = "cand-kesariya",
            title = "Kesariya",
            artist = "Arijit Singh, Pritam",
            durationSec = 268,
            isLossless = true
        )

        val score = TrackMatcher.score(validCandidate, target)
        assertNotNull("Should match valid candidate whose artist is credited in YouTube title", score)
        assertTrue(score!! > 1000)
        assertEquals("cand-kesariya", TrackMatcher.best(listOf(validCandidate), target)?.trackId)
    }

    @Test
    fun testDistributorLabelChannelVariantsRecognized() {
        assertTrue(TrackMatcher.isDistributorLabel("T-Series Apna Punjab"))
        assertTrue(TrackMatcher.isDistributorLabel("SonyMusicIndiaVEVO"))
        assertTrue(TrackMatcher.isDistributorLabel("Zee Music Classic"))
        assertTrue(TrackMatcher.isDistributorLabel("Saregama Hum Bhojpuri"))
        assertTrue(TrackMatcher.isDistributorLabel("YRF Music"))
        assertTrue(TrackMatcher.isDistributorLabel("Tips Official"))
    }

    @Test
    fun testBlankArtistDoesNotMatchForeignArtistWithoutTitleMention() {
        val target = TrackMatcher.Target(
            title = "Stay",
            artist = "",
            durationSec = 140
        )
        val cand = SourceCandidate(
            trackId = "cand-bieber",
            title = "Stay",
            artist = "The Kid LAROI, Justin Bieber",
            durationSec = 140,
            isLossless = true
        )
        val score = TrackMatcher.score(cand, target)
        assertNull("Blank target artist with no artist in title must not match foreign artist", score)
    }

    @Test
    fun testAkullIAmFlyingDoesNotMatchUnrelatedArtistWithTitleWord() {
        val target = TrackMatcher.Target(
            title = "I am flying",
            artist = "Akull",
            durationSec = 175
        )

        // Query must only contain the artist, never bare "I am flying"
        val queries = TrackMatcher.queries(target)
        for (q in queries) {
            assertTrue("Query for known artist must include artist name: '$q'", q.contains("akull", ignoreCase = true))
        }

        // Unrelated candidate whose artist happens to contain the title word "flying"
        val wrongCandidate = SourceCandidate(
            trackId = "cand-wrong-flying",
            title = "I am flying",
            artist = "Flying Colors",
            durationSec = 175,
            isLossless = true
        )
        val scoreWrong = TrackMatcher.score(wrongCandidate, target)
        assertNull("TrackMatcher must NEVER match an artist whose name is merely a word from the title", scoreWrong)

        // Chinese / CJK candidate must be rejected for non-CJK track
        val cjkCandidate = SourceCandidate(
            trackId = "cand-cjk",
            title = "I am flying 我在飞",
            artist = "张三",
            durationSec = 175,
            isLossless = true
        )
        val scoreCjk = TrackMatcher.score(cjkCandidate, target)
        assertNull("TrackMatcher must reject CJK candidate for Latin/Hindi target", scoreCjk)

        // Correct candidate by Akull
        val correctCandidate = SourceCandidate(
            trackId = "cand-correct-akull",
            title = "I am flying",
            artist = "Akull",
            durationSec = 175,
            isLossless = true
        )
        val scoreCorrect = TrackMatcher.score(correctCandidate, target)
        assertNotNull("TrackMatcher must match genuine track by Akull", scoreCorrect)
        assertEquals("cand-correct-akull", TrackMatcher.best(listOf(wrongCandidate, cjkCandidate, correctCandidate), target)?.trackId)
    }

    @Test
    fun testDifferentSongBySameArtistRejected() {
        // When user imports "One Dance" by Drake, a candidate for "God's Plan" by Drake must NEVER match!
        val target = TrackMatcher.Target(
            title = "One Dance",
            artist = "Drake",
            durationSec = 174
        )
        val differentSongCandidate = SourceCandidate(
            trackId = "cand-gods-plan",
            title = "God's Plan",
            artist = "Drake",
            durationSec = 198
        )
        val score = TrackMatcher.score(differentSongCandidate, target)
        assertNull("Completely different song by the same artist must NEVER score or match", score)
        org.junit.Assert.assertFalse("isTitleSimilar must return false for different song titles",
            TrackMatcher.isTitleSimilar(target.title, differentSongCandidate.title))
    }

    @Test
    fun testSpotifyTitleCleaningAndMatching() {
        // Target title from Spotify with featuring artist in parentheses
        val targetWithFeat = TrackMatcher.Target(
            title = "STAY (with Justin Bieber)",
            artist = "The Kid LAROI",
            durationSec = 141
        )
        val ytmCandidate = SourceCandidate(
            trackId = "cand-stay",
            title = "STAY",
            artist = "The Kid LAROI, Justin Bieber",
            durationSec = 141
        )
        val score = TrackMatcher.score(ytmCandidate, targetWithFeat)
        assertNotNull("Cleaned Spotify title with (with ...) should match candidate", score)
        assertTrue(score!! > 1000)

        // Target with remastered suffix from Spotify
        val targetRemastered = TrackMatcher.Target(
            title = "Bohemian Rhapsody - Remastered 2011",
            artist = "Queen",
            durationSec = 354
        )
        val candidateQueen = SourceCandidate(
            trackId = "cand-queen",
            title = "Bohemian Rhapsody",
            artist = "Queen",
            durationSec = 354
        )
        val scoreQueen = TrackMatcher.score(candidateQueen, targetRemastered)
        assertNotNull("Cleaned title with - Remastered 2011 must match canonical Bohemian Rhapsody", scoreQueen)
        assertTrue(scoreQueen!! > 1000)
    }

    @Test
    fun testTitleSimilarityHelper() {
        assertTrue(TrackMatcher.isTitleSimilar("Save Your Tears", "Save Your Tears (Official Audio)"))
        assertTrue(TrackMatcher.isTitleSimilar("Blinding Lights - Radio Edit", "Blinding Lights"))
        assertTrue(TrackMatcher.isTitleSimilar("STAY (with Justin Bieber)", "STAY"))
        org.junit.Assert.assertFalse(TrackMatcher.isTitleSimilar("One Dance", "God's Plan"))
        org.junit.Assert.assertFalse(TrackMatcher.isTitleSimilar("Starboy", "Blinding Lights"))
    }

    @Test
    fun testVevoChannelNameMatchesArtist() {
        val target = TrackMatcher.Target(
            title = "Blinding Lights",
            artist = "The Weeknd",
            durationSec = 200
        )
        val vevoCandidate = SourceCandidate(
            trackId = "cand-vevo",
            title = "Blinding Lights",
            artist = "TheWeekndVEVO",
            durationSec = 200
        )
        val score = TrackMatcher.score(vevoCandidate, target)
        assertNotNull("VEVO channel without space must match artist with space", score)
        assertTrue(score!! > 1000)
    }

    @Test
    fun testRecordLabelCandidateWithArtistInTitle() {
        val target = TrackMatcher.Target(
            title = "Kesariya",
            artist = "Arijit Singh",
            durationSec = 268
        )
        val labelCandidate = SourceCandidate(
            trackId = "cand-tseries",
            title = "Kesariya - Arijit Singh | Brahmāstra",
            artist = "Sony Music India",
            durationSec = 268
        )
        val score = TrackMatcher.score(labelCandidate, target)
        assertNotNull("Record label channel upload must match when target artist is in candidate title", score)
        assertTrue(score!! > 1000)
    }

    @Test
    fun testVideoIntroDriftAllowedForExactMatch() {
        val target = TrackMatcher.Target(
            title = "Starboy",
            artist = "The Weeknd",
            durationSec = 230
        )
        // Official music video with 30-second dialogue intro
        val videoCandidate = SourceCandidate(
            trackId = "cand-video-intro",
            title = "Starboy (Official Music Video)",
            artist = "The Weeknd",
            durationSec = 265 // 35s longer
        )
        val score = TrackMatcher.score(videoCandidate, target)
        assertNotNull("Video with intro drift within 45s must match exact title and artist", score)
    }

    @Test
    fun testAudioDurationToleranceRelaxed() {
        val target = TrackMatcher.Target(
            title = "After Hours",
            artist = "The Weeknd",
            durationSec = 360
        )
        // Audio stream with 28-second variation (e.g. silence or extended outro)
        val audioCandidate = SourceCandidate(
            trackId = "cand-audio-drift",
            title = "After Hours",
            artist = "The Weeknd",
            durationSec = 388 // 28s longer
        )
        val score = TrackMatcher.score(audioCandidate, target)
        assertNotNull("Audio track within 35s slack should match exact title and artist", score)
    }

    @Test
    fun testArtistInPipedCandidateTitleMatches() {
        val target = TrackMatcher.Target(
            title = "Kesariya",
            artist = "Arijit Singh",
            durationSec = 268
        )
        val pipedCandidate = SourceCandidate(
            trackId = "cand-piped",
            title = "Kesariya | Brahmāstra | Ranbir Kapoor | Alia Bhatt | Pritam | Arijit Singh",
            artist = "Sony Music India",
            durationSec = 268
        )
        val score = TrackMatcher.score(pipedCandidate, target)
        assertNotNull("Artist after multiple pipe delimiters in candidate title must match", score)
    }

    @Test
    fun testVideoIntroDriftUpTo60s() {
        val target = TrackMatcher.Target(
            title = "Kesariya",
            artist = "Arijit Singh",
            durationSec = 268
        )
        // Official music video with 55s narrative intro/credits
        val videoCandidate = SourceCandidate(
            trackId = "cand-long-intro",
            title = "Kesariya (Official Video) | Brahmāstra | Arijit Singh",
            artist = "Sony Music India",
            durationSec = 323 // 55s diff
        )
        val score = TrackMatcher.score(videoCandidate, target)
        assertNotNull("Music video with dialogue intro within 75s must match", score)
    }

    @Test
    fun testQuerySanitizationPreservesApostrophesInitialsAndDropsSubtitleNoise() {
        val drakeQueries = TrackMatcher.queries(TrackMatcher.Target(title = "What's Next", artist = "Drake"))
        assertEquals(listOf("whats next Drake"), drakeQueries)

        val initialsArtistQueries = TrackMatcher.queries(
            TrackMatcher.Target(
                title = "Nila Paithale (From \"Olympian Anthony Aadam\")",
                artist = "K.J • Yesudas"
            )
        )
        assertEquals(listOf("nila paithale K.J Yesudas"), initialsArtistQueries)

        val spanishUploadClean = TrackMatcher.cleanTitle("Woman John Lennon Subtitulada en espanol", "Mar Marquez")
        assertEquals("Woman John Lennon", spanishUploadClean)

        val featQueries = TrackMatcher.queries(
            TrackMatcher.Target(title = "Start Wit Me (feat. Gunna)", artist = "Roddy Ricch")
        )
        assertEquals(listOf("start wit me Roddy Ricch"), featQueries)
    }

    @Test
    fun testHiResLosslessCandidateOutranks16BitLosslessAndLossyCandidates() {
        val target = TrackMatcher.Target(
            title = "Random Access Memories",
            artist = "Daft Punk",
            durationSec = 240,
        )
        val aacCand = SourceCandidate(
            trackId = "aac",
            title = "Random Access Memories",
            artist = "Daft Punk",
            durationSec = 240,
            isLossless = false,
            sourceQuality = "HIGH",
        )
        val flac16Cand = SourceCandidate(
            trackId = "cd16",
            title = "Random Access Memories",
            artist = "Daft Punk",
            durationSec = 240,
            isLossless = true,
            sourceQuality = "LOSSLESS",
        )
        val hiRes24Cand = SourceCandidate(
            trackId = "hires24",
            title = "Random Access Memories",
            artist = "Daft Punk",
            durationSec = 240,
            isLossless = true,
            sourceQuality = "HI_RES_LOSSLESS",
        )
        val ranked = TrackMatcher.ranked(listOf(aacCand, flac16Cand, hiRes24Cand), target)
        assertEquals(listOf("hires24", "cd16", "aac"), ranked.map { it.trackId })
    }

    @Test
    fun testUnderscoreStyleTitlesAndIsrcCodeMatching() {
        val target = TrackMatcher.Target(
            title = "Blinding Lights",
            artist = "The Weeknd",
            durationSec = 200,
            isrc = "USUG11904206",
        )
        val underscoreCand = SourceCandidate(
            trackId = "u1",
            title = "The_Weeknd_-_Blinding_Lights_(Official_Audio)",
            artist = "The_Weeknd",
            durationSec = 201,
            isrc = "USUG11904206",
        )
        val wrongIsrcCand = underscoreCand.copy(trackId = "u2", isrc = "USUG11900000")

        val scoreGood = TrackMatcher.score(underscoreCand, target)
        assertNotNull("Underscore-styled candidate with matching ISRC must score", scoreGood)
        assertNull("Mismatched ISRC must be rejected", TrackMatcher.score(wrongIsrcCand, target))
    }
}
