package com.varun.obsidian.features.category

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CategoryShelfLayoutTest {
    @Test fun emptyServerGroupsUseFallbackWhilePopulatedGroupsKeepContentAndOrder() {
        val blank = com.varun.obsidian.core.music.HomeSection("Empty", emptyList())
        val real = com.varun.obsidian.core.music.HomeSection(
            "Popular",
            listOf(com.varun.obsidian.core.music.SearchResult(
                videoId = "test", title = "Song", uploader = "Artist", thumbnailUrl = ""
            ))
        )
        assertEquals(emptyList<com.varun.obsidian.core.music.HomeSection>(), categoryDisplayableShelves(listOf(blank)))
        assertEquals(listOf(real, real), categoryDisplayableShelves(listOf(blank, real, blank, real)))
    }

    @Test fun shelvesWithTheSameServerTitleHaveDistinctKeys() {
        assertNotEquals(categoryShelfKey(0, "Popular"), categoryShelfKey(1, "Popular"))
        assertNotEquals(categoryShelfKey(2, ""), categoryShelfKey(3, ""))
    }

    @Test fun loadingSlotCountStaysBoundedAtUnusualViewportWidths() {
        assertEquals(1, categoryPlaceholderSlots(14f, 16f, 166f))
        assertEquals(3, categoryPlaceholderSlots(395f, 16f, 166f))
        assertEquals(16, categoryPlaceholderSlots(9000f, 16f, 166f))
        assertEquals(3, categoryPlaceholderSlots(Float.POSITIVE_INFINITY, 16f, 166f))
        assertEquals(3, categoryPlaceholderSlots(395f, 16f, 0f))
    }
}
