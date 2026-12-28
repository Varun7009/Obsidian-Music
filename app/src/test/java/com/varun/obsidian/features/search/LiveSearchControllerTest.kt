package com.varun.obsidian.features.search

import com.varun.obsidian.core.music.SearchFilter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveSearchControllerTest {

    @Test
    fun `queries shorter than 2 characters do not trigger search`() = runTest {
        val executed = mutableListOf<String>()
        val controller = LiveSearchController<String>(
            scope = this,
            executeSearch = { query, _ ->
                executed += query
                query
            },
            onResult = { _, _, _ -> }
        )

        controller.onQueryChanged("", SearchFilter.ALL)
        controller.onQueryChanged("a", SearchFilter.ALL)
        controller.onQueryChanged("  b  ", SearchFilter.ALL)
        advanceTimeBy(1_000L)
        runCurrent()

        assertTrue(executed.isEmpty())
        assertFalse(controller.isSearching.value)
    }

    @Test
    fun `search triggers only after 350ms debounce for queries with 2 or more characters`() = runTest {
        val executed = mutableListOf<Pair<String, SearchFilter>>()
        val delivered = mutableListOf<String>()
        val controller = LiveSearchController<String>(
            scope = this,
            executeSearch = { query, filter ->
                executed += query to filter
                "results:$query"
            },
            onResult = { _, _, result ->
                delivered += result
            }
        )

        controller.onQueryChanged("da", SearchFilter.ALBUMS)
        advanceTimeBy(349L)
        runCurrent()
        assertTrue(executed.isEmpty())
        assertFalse(controller.isSearching.value)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf("da" to SearchFilter.ALBUMS), executed)
        assertEquals(listOf("results:da"), delivered)
        assertFalse(controller.isSearching.value)
    }

    @Test
    fun `rapid typing debounces and only searches the latest query`() = runTest {
        val executed = mutableListOf<String>()
        val delivered = mutableListOf<String>()
        val controller = LiveSearchController<String>(
            scope = this,
            executeSearch = { query, _ ->
                executed += query
                "results:$query"
            },
            onResult = { _, _, result ->
                delivered += result
            }
        )

        controller.onQueryChanged("da", SearchFilter.ALL)
        advanceTimeBy(200L)
        controller.onQueryChanged("daf", SearchFilter.ALL)
        advanceTimeBy(200L)
        controller.onQueryChanged("daft", SearchFilter.ALL)
        advanceTimeBy(349L)
        runCurrent()
        assertTrue(executed.isEmpty())

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf("daft"), executed)
        assertEquals(listOf("results:daft"), delivered)
    }

    @Test
    fun `cancels in-flight search on new query and never delivers stale results`() = runTest {
        val firstGate = CompletableDeferred<String>()
        val secondGate = CompletableDeferred<String>()
        var firstWasCancelled = false
        val delivered = mutableListOf<String>()
        var startedCount = 0

        val controller = LiveSearchController<String>(
            scope = this,
            onSearchStarting = { startedCount++ },
            executeSearch = { query, _ ->
                if (query == "first") {
                    try {
                        firstGate.await()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        firstWasCancelled = true
                        throw e
                    }
                } else {
                    secondGate.await()
                }
            },
            onResult = { query, _, result ->
                delivered += "$query:$result"
            }
        )

        controller.onQueryChanged("first", SearchFilter.ALL)
        advanceTimeBy(350L)
        runCurrent()
        assertTrue(controller.isSearching.value)
        assertEquals(1, startedCount)

        // User types a new query while the first network request is still in-flight
        controller.onQueryChanged("second", SearchFilter.ALL)
        runCurrent()
        assertTrue(firstWasCancelled)

        // Even if the first gate resolves after cancellation, it must never be delivered
        firstGate.complete("stale")
        runCurrent()
        assertTrue(delivered.isEmpty())

        advanceTimeBy(350L)
        runCurrent()
        assertTrue(controller.isSearching.value)
        assertEquals(2, startedCount)

        secondGate.complete("fresh")
        runCurrent()
        assertEquals(listOf("second:fresh"), delivered)
        assertFalse(controller.isSearching.value)
    }

    @Test
    fun `clearing or cancelling stops in-flight search and clears isSearching`() = runTest {
        val delivered = mutableListOf<String>()
        val controller = LiveSearchController<String>(
            scope = this,
            executeSearch = { query, _ ->
                delay(500L)
                query
            },
            onResult = { _, _, result ->
                delivered += result
            }
        )

        controller.onQueryChanged("midnight", SearchFilter.SONGS)
        advanceTimeBy(350L)
        runCurrent()
        assertTrue(controller.isSearching.value)

        // Clearing box (empty query) cancels in-flight search
        controller.onQueryChanged("", SearchFilter.SONGS)
        advanceTimeBy(1_000L)
        runCurrent()

        assertFalse(controller.isSearching.value)
        assertTrue(delivered.isEmpty())
    }
}
