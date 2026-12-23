package com.varun.obsidian.features.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiscoveryPersistenceTest {

    @Test
    fun tasteRoundTripRestoresWeightsAndValidFocus() {
        val taste = DiscoveryTaste()
        taste.restore(
            savedArtists = decodeDiscoveryWeights(encodeDiscoveryWeights(mapOf("daft punk" to 18, "noise" to -40, "zero" to 0))),
            savedTopics = decodeDiscoveryWeights(encodeDiscoveryWeights(mapOf("electronic" to 14, "pop" to -10))),
            savedFocus = "electronic",
        )
        assertEquals(18, taste.artists["daft punk"])
        assertEquals(-24, taste.artists["noise"])
        assertNull(taste.artists["zero"])
        assertEquals(14, taste.topics["electronic"])
        assertEquals("electronic", taste.focus)

        taste.restore(emptyMap(), mapOf("pop" to -5), "pop")
        assertNull(taste.focus)
    }

    @Test
    fun radioContinuationAdvancesResetsDryCountAndStopsOnLoopOrDryLimit() {
        val fresh = nextRadioContinuationStep(prevToken = "t1", nextToken = "t2", addedCount = 8, priorDryPages = 1)
        assertEquals(RadioContinuationStep("t2", 0), fresh)

        val dryOnce = nextRadioContinuationStep(prevToken = "t2", nextToken = "t3", addedCount = 0, priorDryPages = 0)
        assertEquals(RadioContinuationStep("t3", 1), dryOnce)

        val dryTwice = nextRadioContinuationStep(prevToken = "t3", nextToken = "t4", addedCount = 0, priorDryPages = 1)
        assertEquals(RadioContinuationStep(null, 2), dryTwice)

        val looped = nextRadioContinuationStep(prevToken = "t4", nextToken = "t4", addedCount = 10, priorDryPages = 0)
        assertEquals(RadioContinuationStep(null, 0), looped)

        val ended = nextRadioContinuationStep(prevToken = "t4", nextToken = null, addedCount = 10, priorDryPages = 0)
        assertEquals(RadioContinuationStep(null, 0), ended)
    }

    @Test
    fun radioTokenEncodingCapsToMostRecentTwelve() {
        val input = (1..15).associate { "seed$it" to "tok$it" }
        val decoded = decodeDiscoveryTokens(encodeDiscoveryTokens(input))
        assertEquals(12, decoded.size)
        assertNull(decoded["seed1"])
        assertEquals("tok15", decoded["seed15"])
    }
}
