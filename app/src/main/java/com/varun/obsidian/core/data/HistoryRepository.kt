package com.varun.obsidian.core.data

import com.varun.obsidian.core.data.local.HistoryDao
import com.varun.obsidian.core.data.local.HistoryEntity
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.utils.TrackNormalizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class HistoryItem(
    val result: SearchResult,
    val timestamp: String,
    val timestampMs: Long,
    val source: String = "home",
    val playCount: Int = 1
)

@Singleton
class HistoryRepository @Inject constructor(
    private val historyDao: HistoryDao
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    init {
        scope.launch {
            sanitizeHistoryDuplicates()
        }
    }

    // Convert Room flow to HistoryItem flow for existing UI compatibility
    val history: StateFlow<List<HistoryItem>> = historyDao.getRecentHistory(100)
        .map { entities -> 
            entities.map { HistoryItem(it.toSearchResult(), it.timestampStr, it.timestampMs, it.lastSource, it.playCount) }
        }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _recentSearches = MutableStateFlow<List<String>>(emptyList())
    val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()

    val totalPlayedCount: StateFlow<Int> = historyDao.getTotalPlayedCount()
        .map { it ?: 0 }
        .stateIn(scope, SharingStarted.Eagerly, 0)

    fun addTrack(result: SearchResult, source: String = "home") {
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                val timestamp = SimpleDateFormat("MMM dd, hh:mm a", Locale.getDefault()).format(Date(now))
                val previous = historyDao.getTrackById(result.videoId) ?: run {
                    val key = TrackNormalizer.createTrackKey(result.title, result.uploader)
                    historyDao.getAllHistory().firstOrNull {
                        TrackNormalizer.createTrackKey(it.title, it.uploader) == key
                    }
                }
                val count = (previous?.playCount ?: 0) + 1
                val origin = if (previous?.lastSource == "search") "search" else source
                historyDao.recordPlay(HistoryEntity.fromSearchResult(result, now, timestamp, count, origin), previous?.videoId)
            } catch (e: android.database.sqlite.SQLiteException) {
                com.varun.obsidian.core.utils.ObsidianLog.w("HistoryRepository", "Could not save playback history", e)
            }
        }
    }

    private suspend fun sanitizeHistoryDuplicates() {
        try {
            val all = historyDao.getAllHistory()
            if (all.size <= 1) return

            val grouped = all.groupBy { TrackNormalizer.createTrackKey(it.title, it.uploader) }
            for ((_, tracks) in grouped) {
                if (tracks.size > 1) {
                    val sorted = tracks.sortedByDescending { it.timestampMs }
                    val winner = sorted.first()
                    val duplicates = sorted.drop(1)
                    val combinedPlayCount = tracks.sumOf { it.playCount }

                    for (dup in duplicates) {
                        historyDao.deleteTrack(dup.videoId)
                    }

                    if (winner.playCount != combinedPlayCount) {
                        historyDao.insertOrUpdate(winner.copy(playCount = combinedPlayCount))
                    }
                }
            }
        } catch (e: Exception) {
            com.varun.obsidian.core.utils.ObsidianLog.w("HistoryRepository", "Failed to sanitize history duplicates", e)
        }
    }

    fun removeTrack(videoId: String) {
        scope.launch {
            historyDao.deleteTrack(videoId)
        }
    }

    suspend fun getTopArtists(limit: Int = 5): List<String> {
        val all = historyDao.getAllHistory()
        if (all.isEmpty()) return emptyList()

        // Group by normalized artist name to aggregate play counts across spelling/Topic variations
        val artistGroups = all.groupBy { TrackNormalizer.normalizeArtist(it.uploader) }
            .filterKeys { it.isNotBlank() }

        return artistGroups.entries
            .map { entry ->
                val totalPlays = entry.value.sumOf { it.playCount }
                val canonicalName = entry.value
                    .map { it.uploader.replace(Regex("""(?i)\s*-\s*topic\b"""), "").trim() }
                    .firstOrNull { it.isNotBlank() } ?: entry.key
                canonicalName to totalPlays
            }
            .sortedByDescending { it.second }
            .map { it.first }
            .distinct()
            .take(limit)
    }

    fun addSearchQuery(query: String) {
        val current = _recentSearches.value.toMutableList()
        current.remove(query)
        current.add(0, query)
        if (current.size > 10) {
            current.removeAt(current.size - 1)
        }
        _recentSearches.value = current
    }

    fun removeSearchQuery(query: String) {
        val current = _recentSearches.value.toMutableList()
        current.remove(query)
        _recentSearches.value = current
    }

    fun clearRecentSearches() {
        _recentSearches.value = emptyList()
    }

    fun clearHistory() {
        scope.launch {
            historyDao.clearHistory()
        }
    }
}
