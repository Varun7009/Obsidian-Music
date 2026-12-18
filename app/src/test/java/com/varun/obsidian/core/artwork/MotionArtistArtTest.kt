package com.varun.obsidian.core.artwork

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MotionArtistArtTest {

    @Test
    fun artistSearchCandidates_preservesFullBandNameAndAddsPrimaryArtistFallback() {
        assertEquals(
            listOf("Mumford & Sons", "Mumford"),
            MotionArtistArtRepository.artistSearchCandidates("Mumford & Sons - Official"),
        )
        assertEquals(
            listOf("Karan Aujla & Ikky", "Karan Aujla"),
            MotionArtistArtRepository.artistSearchCandidates("Karan Aujla & Ikky"),
        )
        assertEquals(
            listOf("Drake feat. 21 Savage", "Drake"),
            MotionArtistArtRepository.artistSearchCandidates("Drake feat. 21 Savage - Topic"),
        )
        assertEquals(
            listOf("Billie Eilish"),
            MotionArtistArtRepository.artistSearchCandidates("Billie Eilish"),
        )
    }

    @Test
    fun parseArtistHeaderJson_extractsSquareArtistMotionVideoAndLogo() {
        val json = """
            [
              {
                "data": {
                  "artistDetailHeader": {
                    "artistLogo": {
                      "dictionary": {
                        "url": "https://is1-ssl.mzstatic.com/image/thumb/logo/{w}x{h}bb.{f}",
                        "width": 800,
                        "height": 200
                      }
                    },
                    "artwork": {
                      "dictionary": {
                        "url": "https://is1-ssl.mzstatic.com/image/thumb/hero/{w}x{h}bb.{f}",
                        "width": 1600,
                        "height": 1600,
                        "bgColor": "102030",
                        "textColor1": "F0F1F2"
                      }
                    },
                    "videoArtwork": {
                      "dictionary": {
                        "motionArtistSquare1x1": {
                          "video": "https://mvod.itunes.apple.com/artist_loop_square.m3u8",
                          "previewFrame": {
                            "bgColor": "112233",
                            "textColor1": "FFFFFF"
                          }
                        }
                      }
                    }
                  }
                }
              }
            ]
        """.trimIndent()

        val art = MotionArtistArtRepository.parseArtistHeaderJson(json)
        assertNotNull(art)
        assertEquals("https://mvod.itunes.apple.com/artist_loop_square.m3u8", art!!.videoUrl)
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/hero/1200x1200bb.jpg", art.heroUrl)
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/logo/1000x250bb.png", art.logoUrl)
        assertEquals(0xFF112233.toInt(), art.background)
        assertEquals(0xFFFFFFFF.toInt(), art.accent)
    }

    @Test
    fun parseArtistHeaderJson_handlesMissingArtistLogoAndEditorialTallVideoWithPreviewHeroFallback() {
        val json = """
            {
              "sections": [
                {
                  "items": [
                    {
                      "contentDescriptor": { "kind": "artist" },
                      "editorialVideo": {
                        "motionArtistTall": {
                          "video": "https://mvod.itunes.apple.com/artist_tall_loop.m3u8",
                          "previewFrame": {
                            "url": "https://is1-ssl.mzstatic.com/image/thumb/tall/{w}x{h}bb.{f}",
                            "width": 900,
                            "height": 1600,
                            "bgColor": "050607"
                          }
                        }
                      }
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val art = MotionArtistArtRepository.parseArtistHeaderJson(json)
        assertNotNull(art)
        assertEquals("https://mvod.itunes.apple.com/artist_tall_loop.m3u8", art!!.videoUrl)
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/tall/1200x2133bb.jpg", art.heroUrl)
        assertNull(art.logoUrl)
        assertEquals(0xFF050607.toInt(), art.background)
    }

    @Test
    fun parseArtistHeaderJson_ignoresNonArtistObjects() {
        val json = """
            {
              "items": [
                {
                  "contentDescriptor": { "kind": "song" },
                  "artwork": {
                    "url": "https://is1-ssl.mzstatic.com/image/thumb/song/{w}x{h}bb.{f}",
                    "width": 600,
                    "height": 600
                  },
                  "videoArtwork": {
                    "motionDetailSquare": {
                      "video": "https://mvod.itunes.apple.com/track_only_loop.m3u8"
                    }
                  }
                }
              ]
            }
        """.trimIndent()

        assertNull(MotionArtistArtRepository.parseArtistHeaderJson(json))
    }
}
