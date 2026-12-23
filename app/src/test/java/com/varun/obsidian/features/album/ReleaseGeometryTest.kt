package com.varun.obsidian.features.album

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseGeometryTest {
    @Test
    fun heroResolvesFromActualLayoutBoundsInBothOrientations() {
        assertEquals(347.8f, ReleaseGeometry.heroHeight(320.dp, 640.dp).value, .1f)
        assertEquals(240f, ReleaseGeometry.heroHeight(720.dp, 400.dp).value, .05f)
        assertEquals(300f, ReleaseGeometry.heroHeight(540.dp, 500.dp).value, .05f)
    }

    @Test
    fun numberedRowKeepsActualAlbumArtworkAndGutterFootprint() {
        assertEquals(68.dp, ReleaseGeometry.rowHeight)
        assertEquals(52.dp, ReleaseGeometry.trackArt)
        assertEquals(28.dp, ReleaseGeometry.trackNumber)
        assertEquals(1, ReleaseGeometry.rowCount(0.dp))
        assertEquals(3, ReleaseGeometry.rowCount(175.dp))
        assertEquals(10, ReleaseGeometry.rowCount(1200.dp))
    }
}
