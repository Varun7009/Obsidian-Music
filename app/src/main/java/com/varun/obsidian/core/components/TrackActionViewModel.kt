package com.varun.obsidian.core.components

import com.varun.obsidian.core.utils.ObsidianLog
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.playback.PlaybackController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class TrackActionViewModel @Inject constructor(
    private val musicService: MusicService,
    private val playbackController: PlaybackController
) : ViewModel() {

    fun isQueued(trackId: String): Boolean {
        return playbackController.playbackState.value.queueItems.any { it.mediaId == trackId }
    }

    fun addToQueue(result: SearchResult) {
        viewModelScope.launch {
            try {
                val mediaItem = musicService.buildMediaItem(result)
                playbackController.addToQueue(mediaItem)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                com.varun.obsidian.core.utils.ObsidianLog.w("Obsidian", "Operation failed", e)
            }
        }
    }
    
    fun removeFromQueue(trackId: String) {
        playbackController.removeFromQueue(trackId)
    }
}
