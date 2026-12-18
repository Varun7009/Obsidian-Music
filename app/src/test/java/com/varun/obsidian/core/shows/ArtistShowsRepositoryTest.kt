package com.varun.obsidian.core.shows

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistShowsRepositoryTest {

    @Test
    fun selectBestArtistPath_prefersExactMatchWithUpcomingEventsAndSkipsTribute() {
        val html = """
            <ul>
              <li class="artist">
                <a href="/artists/999111-coldplay-tribute"><strong>Coldplay Tribute Band</strong></a>
                4 upcoming events
              </li>
              <li class="artist">
                <a href="/artists/111222-coldplay-clone"><strong>Coldplay</strong></a>
                0 upcoming events
              </li>
              <li class="artist">
                <a href="/artists/197928-coldplay"><strong>Coldplay</strong></a>
                12 upcoming events
              </li>
            </ul>
        """.trimIndent()

        val selected = ArtistShowsRepository.selectBestArtistPath(html, "Coldplay - Topic")
        assertEquals("/artists/197928-coldplay", selected)
    }

    @Test
    fun parseMusicEventsFromHtml_extractsFullMetadataUpgradesUrlsAndFiltersUnrelated() {
        val html = """
            <html><head>
            <script type="application/ld+json">
            [
              {
                "@context": "http://schema.org",
                "@type": "MusicEvent",
                "name": "Ed Sheeran @ Nubank Parque",
                "url": "https://www.songkick.com/concerts/43186026-ed-sheeran-at-nubank-parque?utm_medium=organic&utm_source=microformat",
                "image": "http://images.sk-static.com/images/media/profile_images/artists/2083334/huge_avatar",
                "location": {
                  "@type": "Place",
                  "name": "Nubank Parque",
                  "address": {
                    "@type": "PostalAddress",
                    "streetAddress": "Av. Francisco Matarazzo, 1705",
                    "addressLocality": "São Paulo",
                    "addressRegion": "SP",
                    "addressCountry": "Brazil"
                  },
                  "geo": {
                    "@type": "GeoCoordinates",
                    "latitude": -23.52581,
                    "longitude": -46.67896
                  }
                },
                "eventStatus": "https://schema.org/EventScheduled",
                "startDate": "2026-12-05T20:45:00",
                "endDate": "2026-12-05",
                "performer": [
                  {"@type": "MusicGroup", "name": "Ed Sheeran"},
                  {"@type": "MusicGroup", "name": "Isaac Slade"}
                ],
                "description": "Ed Sheeran live tour stop &amp; guests",
                "offers": [
                  {"@type": "Offer", "url": "http://www.songkick.com/concerts/43186026?utm_medium=organic"}
                ]
              },
              {
                "@context": "http://schema.org",
                "@type": "MusicEvent",
                "name": "Unrelated Indie Show @ Club",
                "url": "https://www.songkick.com/concerts/9999999-unrelated",
                "location": {
                  "@type": "Place",
                  "name": "Club X",
                  "address": {"@type": "PostalAddress", "addressLocality": "Austin", "addressCountry": "US"}
                },
                "startDate": "2026-12-10",
                "performer": [{"@type": "MusicGroup", "name": "Random Opening Band"}]
              }
            ]
            </script>
            </head></html>
        """.trimIndent()

        val result = ArtistShowsRepository.parseMusicEventsFromHtml(
            html = html,
            targetArtistName = "Ed Sheeran",
            artistUrl = "https://www.songkick.com/artists/2083334-ed-sheeran",
            today = LocalDate.of(2026, 12, 4)
        )

        assertTrue(result.hasUpcoming)
        assertEquals(1, result.shows.size)
        val show = result.shows.first()
        assertEquals("Ed Sheeran @ Nubank Parque", show.title)
        assertEquals("DEC", show.badgeMonth)
        assertEquals("5", show.badgeDay)
        assertEquals("Dec 5, 2026", show.formattedShortDate)
        assertEquals("8:45 PM", show.formattedTime)
        assertEquals("Nubank Parque", show.venueName)
        assertEquals("São Paulo", show.city)
        assertEquals("Brazil", show.country)
        assertEquals(listOf("Ed Sheeran", "Isaac Slade"), show.lineup)
        assertEquals("Ed Sheeran live tour stop & guests", show.description)
        assertEquals("https://images.sk-static.com/images/media/profile_images/artists/2083334/huge_avatar", show.imageUrl)
        assertEquals("https://www.songkick.com/concerts/43186026", show.ticketUrl)
        assertEquals("https://www.songkick.com/concerts/43186026-ed-sheeran-at-nubank-parque", show.eventUrl)
        assertEquals(-23.52581, show.latitude!!, 0.0001)
        assertEquals(-46.67896, show.longitude!!, 0.0001)
        assertEquals("Upcoming", show.statusLabel)
    }

    @Test
    fun parseMusicEventsFromHtml_returnsOnlyUpcomingSortedAscendingAndExcludesPastAndCancelled() {
        val mixedHtml = """
            <script type="application/ld+json">
            [
              {
                "@type": "MusicEvent",
                "name": "Later Concert",
                "startDate": "2027-04-16",
                "location": {"@type": "Place", "name": "Empire Polo Club", "address": {"addressLocality": "Indio", "addressCountry": "US"}},
                "performer": [{"name": "Dua Lipa"}]
              },
              {
                "@type": "MusicEvent",
                "name": "Sooner Concert",
                "startDate": "2026-12-20",
                "location": {"@type": "Place", "name": "O2 Arena", "address": {"addressLocality": "London", "addressCountry": "UK"}},
                "performer": [{"name": "Dua Lipa"}]
              },
              {
                "@type": "MusicEvent",
                "name": "Cancelled Concert",
                "startDate": "2027-01-10",
                "eventStatus": "https://schema.org/EventCancelled",
                "location": {"@type": "Place", "name": "Arena B", "address": {"addressLocality": "Berlin", "addressCountry": "Germany"}},
                "performer": [{"name": "Dua Lipa"}]
              },
              {
                "@type": "MusicEvent",
                "name": "Postponed Future Show",
                "startDate": "2027-02-01",
                "eventStatus": "https://schema.org/EventPostponed",
                "location": {"@type": "Place", "name": "Forum", "address": {"addressLocality": "Milan", "addressCountry": "Italy"}},
                "performer": [{"name": "Dua Lipa"}]
              },
              {
                "@type": "MusicEvent",
                "name": "Old Show Should Be Excluded",
                "startDate": "2024-05-01",
                "location": {"@type": "Place", "name": "Old Venue", "address": {"addressLocality": "Paris", "addressCountry": "France"}},
                "performer": [{"name": "Dua Lipa"}]
              }
            ]
            </script>
        """.trimIndent()

        val upcomingRes = ArtistShowsRepository.parseMusicEventsFromHtml(
            html = mixedHtml,
            targetArtistName = "Dua Lipa",
            today = LocalDate.of(2026, 12, 4)
        )
        assertTrue(upcomingRes.hasUpcoming)
        assertEquals(
            listOf("Sooner Concert", "Postponed Future Show", "Later Concert"),
            upcomingRes.shows.map { it.title }
        )
        assertEquals("Postponed", upcomingRes.shows[1].statusLabel)

        val pastOnlyHtml = """
            <script type="application/ld+json">
            [
              {
                "@type": "MusicEvent",
                "name": "Older Show",
                "startDate": "2025-03-10",
                "location": {"@type": "Place", "name": "Arena A", "address": {"addressLocality": "Mumbai", "addressCountry": "India"}},
                "performer": [{"name": "Arijit Singh"}]
              },
              {
                "@type": "MusicEvent",
                "name": "Finished Concert",
                "startDate": "2026-12-03",
                "location": {"@type": "Place", "name": "Etihad Arena", "address": {"addressLocality": "Abu Dhabi", "addressCountry": "UAE"}},
                "performer": [{"name": "Arijit Singh"}]
              }
            ]
            </script>
        """.trimIndent()

        val pastRes = ArtistShowsRepository.parseMusicEventsFromHtml(
            html = pastOnlyHtml,
            targetArtistName = "Arijit Singh",
            today = LocalDate.of(2026, 12, 4)
        )
        assertFalse(pastRes.hasUpcoming)
        assertTrue(pastRes.shows.isEmpty())
    }

    @Test
    fun parseMusicEventsFromHtml_handlesMalformedJsonAndProtocolRelativeUrlsGracefully() {
        val malformed = """
            <script type="application/ld+json">{broken json</script>
            <script type="application/ld+json">{}</script>
        """.trimIndent()
        val res = ArtistShowsRepository.parseMusicEventsFromHtml(malformed, "Taylor Swift")
        assertTrue(res.shows.isEmpty())
        assertFalse(res.hasUpcoming)

        assertEquals(
            "https://images.sk-static.com/foo.jpg",
            ArtistShowsRepository.normalizeWebUrl("//images.sk-static.com/foo.jpg")
        )
        assertNull(ArtistShowsRepository.normalizeWebUrl("null"))
        assertNotNull(
            ArtistShowsRepository.formatShowDateForTest(
                startIso = "2026-12-03",
                endIso = "2026-12-06",
                today = LocalDate.of(2026, 12, 4)
            )?.takeIf { it.second } // Multi-day event ongoing through Dec 6 is still upcoming on Dec 4
        )
    }
}
