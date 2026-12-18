package com.varun.obsidian.core

import com.varun.obsidian.core.components.clampOverscrollVelocity
import com.varun.obsidian.core.components.computeElasticRubberBand
import com.varun.obsidian.core.components.computeListItemOverscrollOffsetPx
import com.varun.obsidian.core.components.computeListItemTopClipPx
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.features.home.computeHomeFocalShelfIndex
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeDownloadYtOverscrollTest {

    @Test
    fun extractSectionShelves_unwrapsNestedItemSectionRenderer() {
        val gridObj = JSONObject().put("items", JSONArray())
        val innerItemSection = JSONObject().put(
            "itemSectionRenderer",
            JSONObject().put(
                "contents",
                JSONArray().put(JSONObject().put("gridRenderer", gridObj))
            )
        )
        val unwrapped = MusicService.extractSectionShelves(innerItemSection)
        assertEquals(1, unwrapped.size)
        assertTrue(unwrapped[0].has("items"))
    }

    @Test
    fun isAuthRequiredBrowseId_recognizesVllmAndLikedEndpoints() {
        assertTrue(MusicService.isAuthRequiredBrowseId("VLLM"))
        assertTrue(MusicService.isAuthRequiredBrowseId("FEmusic_liked_videos"))
        assertTrue(MusicService.isAuthRequiredBrowseId("FEmusic_liked_playlists"))
        assertTrue(MusicService.isAuthRequiredBrowseId("FEmusic_library_landing"))
    }

    @Test
    fun computeHomeFocalShelfIndex_startsCollapsedThenAdvancesOnScroll() {
        val visible = listOf(
            Triple(0, 0, 220),
            Triple(1, 240, 220),
            Triple(2, 480, 220)
        )
        assertEquals(-1, computeHomeFocalShelfIndex(0, 0, visible, 1000))
        assertEquals(-1, computeHomeFocalShelfIndex(0, 20, visible, 1000))
        assertEquals(1, computeHomeFocalShelfIndex(0, 80, visible, 1000))
        val scrolledPast = listOf(
            Triple(1, -180, 220),
            Triple(2, 60, 220),
            Triple(3, 300, 220)
        )
        assertEquals(3, computeHomeFocalShelfIndex(1, 180, scrolledPast, 1000))
    }

    @Test
    fun elasticOverscroll_rubberBandInvertsAndClampsFlingVelocity() {
        val maxPull = 140f
        val d1 = computeElasticRubberBand(0f, 40f, maxPull)
        val d2 = computeElasticRubberBand(d1, 40f, maxPull)
        assertTrue(d1 > 0f && d2 > d1 && d2 <= maxPull)
        // Pulling back unwinds without crossing 0
        assertEquals(0f, computeElasticRubberBand(15f, -30f, maxPull), 0.001f)
        // Velocity threshold & cap
        assertEquals(0f, clampOverscrollVelocity(80f, 2000f), 0.001f)
        assertEquals(2000f, clampOverscrollVelocity(20_000f, 2000f), 0.001f)
    }

    @Test
    fun elasticListOverscroll_pinsHeadersAndCascadesContentRows() {
        // Header items (< headerCount) stay at 0px on both top and bottom pulls
        assertEquals(0f, computeListItemOverscrollOffsetPx(100f, itemIndex = 0, headerCount = 2, firstVisibleContentIndex = 2, lastVisibleContentIndex = 6), 0.001f)
        assertEquals(0f, computeListItemOverscrollOffsetPx(-100f, itemIndex = 1, headerCount = 2, firstVisibleContentIndex = 2, lastVisibleContentIndex = 6), 0.001f)

        // Negligible overscroll produces zero displacement
        assertEquals(0f, computeListItemOverscrollOffsetPx(0.1f, itemIndex = 2, headerCount = 2, firstVisibleContentIndex = 2, lastVisibleContentIndex = 6), 0.001f)

        // Pulling down from top: lower content items progressively displace slightly more than top content item
        val topRow0 = computeListItemOverscrollOffsetPx(100f, itemIndex = 1, headerCount = 1, firstVisibleContentIndex = 1, lastVisibleContentIndex = 5)
        val topRow1 = computeListItemOverscrollOffsetPx(100f, itemIndex = 2, headerCount = 1, firstVisibleContentIndex = 1, lastVisibleContentIndex = 5)
        val topRow2 = computeListItemOverscrollOffsetPx(100f, itemIndex = 3, headerCount = 1, firstVisibleContentIndex = 1, lastVisibleContentIndex = 5)
        assertEquals(56f, topRow0, 0.001f)
        assertEquals(61.5f, topRow1, 0.001f)
        assertTrue(topRow0 > 0f && topRow1 > topRow0 && topRow2 > topRow1)

        // Pulling up from bottom: bottom-most item displaces most, upper items cascade smoothly with floor
        val botLast = computeListItemOverscrollOffsetPx(-100f, itemIndex = 5, headerCount = 1, firstVisibleContentIndex = 1, lastVisibleContentIndex = 5)
        val botPrev = computeListItemOverscrollOffsetPx(-100f, itemIndex = 4, headerCount = 1, firstVisibleContentIndex = 1, lastVisibleContentIndex = 5)
        val botFar = computeListItemOverscrollOffsetPx(-100f, itemIndex = 1, headerCount = 1, firstVisibleContentIndex = 1, lastVisibleContentIndex = 25)
        assertEquals(-94f, botLast, 0.001f)
        assertEquals(-88.5f, botPrev, 0.001f)
        assertEquals(-28f, botFar, 0.001f)
    }

    @Test
    fun elasticListOverscroll_clipsContentOnlyUnderVisibleHeaderOnUpwardPull() {
        // No visible header or downward pull => 0 clip
        assertEquals(0f, computeListItemTopClipPx(hasVisibleHeader = false, headerBottomPx = 500f, itemRestTopPx = 510f, overscrollOffsetPx = -40f), 0.001f)
        assertEquals(0f, computeListItemTopClipPx(hasVisibleHeader = true, headerBottomPx = 500f, itemRestTopPx = 510f, overscrollOffsetPx = 30f), 0.001f)

        // Row sliding above visible header clips exact overlapping portion
        assertEquals(30f, computeListItemTopClipPx(hasVisibleHeader = true, headerBottomPx = 500f, itemRestTopPx = 510f, overscrollOffsetPx = -40f), 0.001f)

        // Row remaining below visible header requires no clip
        assertEquals(0f, computeListItemTopClipPx(hasVisibleHeader = true, headerBottomPx = 500f, itemRestTopPx = 600f, overscrollOffsetPx = -40f), 0.001f)
    }
}
