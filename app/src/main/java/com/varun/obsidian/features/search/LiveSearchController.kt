package com.varun.obsidian.features.search

import com.varun.obsidian.core.music.SearchFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Coordinates debounced live search requests and guarantees that stale results from
 * superseded queries are never delivered.
 */
internal class LiveSearchController<T>(
    private val scope: CoroutineScope,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val minQueryLength: Int = DEFAULT_MIN_QUERY_LENGTH,
    private val onSearchStarting: () -> Unit = {},
    private val executeSearch: suspend (query: String, filter: SearchFilter) -> T,
    private val onResult: (query: String, filter: SearchFilter, result: T) -> Unit,
    private val onError: (query: String, filter: SearchFilter, error: Throwable) -> Unit = { _, _, _ -> },
) {
    companion object {
        const val DEFAULT_DEBOUNCE_MS = 350L
        const val DEFAULT_MIN_QUERY_LENGTH = 2
    }

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private var activeJob: Job? = null
    private var generation: Long = 0L

    fun onQueryChanged(query: String, filter: SearchFilter) {
        val trimmed = query.trim()
        activeJob?.cancel()
        activeJob = null
        generation++

        if (trimmed.length < minQueryLength) {
            _isSearching.value = false
            return
        }

        val requestGeneration = generation
        activeJob = scope.launch {
            delay(debounceMs)
            ensureActive()
            if (requestGeneration != generation) return@launch

            _isSearching.value = true
            onSearchStarting()
            try {
                val result = executeSearch(trimmed, filter)
                ensureActive()
                if (requestGeneration != generation) return@launch
                _isSearching.value = false
                onResult(trimmed, filter, result)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (requestGeneration != generation) return@launch
                _isSearching.value = false
                onError(trimmed, filter, t)
            }
        }
    }

    fun cancel() {
        activeJob?.cancel()
        activeJob = null
        generation++
        _isSearching.value = false
    }
}
