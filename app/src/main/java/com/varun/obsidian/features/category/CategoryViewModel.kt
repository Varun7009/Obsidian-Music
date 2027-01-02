package com.varun.obsidian.features.category

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.varun.obsidian.core.music.HomeSection
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.SearchFilter
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.playback.PlaybackController
import com.varun.obsidian.core.playback.QueueSourceType
import dagger.hilt.android.lifecycle.HiltViewModel
import com.varun.obsidian.core.data.repository.PlaylistRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** An upstream page containing only empty groups must use the established song fallback. */
internal fun categoryDisplayableShelves(sections: List<HomeSection>): List<HomeSection> =
    sections.filter { it.items.isNotEmpty() }

sealed class CategoryUiState {
    object Loading : CategoryUiState()
    data class ShelvesSuccess(
        val title: String,
        val sections: List<HomeSection>
    ) : CategoryUiState()
    data class CategorySuccess(
        val title: String,
        val results: List<SearchResult>
    ) : CategoryUiState()
    data class ArtistSuccess(
        val artistName: String,
        val artistImageUrl: String,
        val results: List<SearchResult>,
        val latestRelease: SearchResult? = null,
        val albums: List<SearchResult> = emptyList(),
        val isFavorite: Boolean = false,
        val playlistId: Long? = null
    ) : CategoryUiState()
    data class Error(val message: String) : CategoryUiState()
}

@HiltViewModel
class CategoryViewModel @Inject constructor(
    private val musicService: MusicService,
    private val playlistRepository: PlaylistRepository,
    private val playbackController: PlaybackController
) : ViewModel() {

    private val _uiState = MutableStateFlow<CategoryUiState>(CategoryUiState.Loading)
    val uiState: StateFlow<CategoryUiState> = _uiState.asStateFlow()
    val playbackState = playbackController.playbackState

    companion object {
        private val NON_MUSIC_KEYWORDS = listOf(
            "episode", "ep.", "ep #", "ep1", "ep2", "podcast", "talk show",
            "audiobook", "speech", "interview", "commentary", "reaction",
            "voiceover", "asmr", "full episode", "ch.", "chapter", "voice note",
            "speaking", "lecture", "news", "voice", "talk"
        )

        private val EXCLUDED_JUNK_KEYWORDS = listOf(
            "nursery", "rhymes", "rhyme", "balgeet", "cocomelon", "chuchu", 
            "kids song", "cartoon", "lullaby", "baby song", "children poem", "toddler",
            "kids rhymes", "learning song", "alphabet song", "counting song"
        )
    }

    private fun isMusicTrack(result: SearchResult): Boolean {
        if (result.type == "podcast" || result.type == "episode" || result.type == "audiobook") return false
        val titleLower = result.title.lowercase()
        val artistLower = result.uploader.lowercase()
        for (kw in NON_MUSIC_KEYWORDS) {
            if (titleLower.contains(kw) || artistLower.contains(kw)) return false
        }
        for (kw in EXCLUDED_JUNK_KEYWORDS) {
            if (titleLower.contains(kw) || artistLower.contains(kw)) return false
        }
        if (result.durationSeconds > 900 && result.type != "song") return false
        return true
    }

    
    fun toggleFavoriteArtist() {
        val currentState = _uiState.value as? CategoryUiState.ArtistSuccess ?: return
        viewModelScope.launch {
            if (currentState.isFavorite && currentState.playlistId != null) {
                playlistRepository.removeArtistFavoritePlaylist(currentState.playlistId, currentState.artistName)
                _uiState.value = currentState.copy(isFavorite = false, playlistId = null)
            } else {
                val newPlaylistId = playlistRepository.createArtistFavoritePlaylist(
                    title = currentState.artistName,
                    tracks = currentState.results
                )
                _uiState.value = currentState.copy(isFavorite = newPlaylistId > 0, playlistId = newPlaylistId.takeIf { it > 0 })
            }
        }
    }


    fun loadCategory(name: String, browseId: String? = null, params: String? = null) {
        viewModelScope.launch {
            _uiState.value = CategoryUiState.Loading
            com.varun.obsidian.core.network.AdaptiveLoadManager.awaitTurn(
                com.varun.obsidian.core.network.AdaptiveLoadManager.LoadPriority.ARTWORK_ACTIVE
            )
            try {
                val cleanName = name.trim()
                if (!browseId.isNullOrBlank()) {
                    val page = musicService.getMoodGenreShelves(browseId, params)
                    val displayable = categoryDisplayableShelves(page.sections)
                    if (displayable.isNotEmpty()) {
                        _uiState.value = CategoryUiState.ShelvesSuccess(
                            title = cleanName,
                            sections = displayable
                        )
                        return@launch
                    }
                }
                val lower = cleanName.lowercase()

                val searchQueries = when {
                    lower.contains("manele") -> listOf("Top Manele Noi", "Manele Vechi si Noi", "Manele Hits")
                    lower.contains("român") || lower.contains("romanian") || lower.contains("romania") -> 
                        listOf("Top Hits Romania", "Muzica Romaneasca Noua", "Trending Romania Music")
                    lower.contains("trap românesc") || lower.contains("rap românesc") || lower.contains("trap romanesc") || lower.contains("rap romanesc") -> 
                        listOf("Trap Romanesc", "Rap Romanesc Hits")
                    lower.contains("populară") || lower.contains("populara") -> 
                        listOf("Muzica Populara Romaneasca", "Petrecere si Folclor")
                    lower.contains("hindi") -> listOf("Latest Hindi Songs", "Top Hindi Songs", "Trending Hindi Songs")
                    lower.contains("punjabi") -> listOf("Latest Punjabi Songs", "Top Punjabi Songs", "Trending Punjabi Hits")
                    lower.contains("tamil") -> listOf("Latest Tamil Songs", "Top Tamil Songs", "Trending Tamil Songs")
                    lower.contains("telugu") -> listOf("Latest Telugu Songs", "Top Telugu Songs", "Trending Telugu Songs")
                    lower.contains("malayalam") -> listOf("Latest Malayalam Songs", "Top Malayalam Songs", "Trending Malayalam Songs")
                    lower.contains("bhojpuri") -> listOf("Latest Bhojpuri Songs", "Top Bhojpuri Hits")
                    lower.contains("pop") -> listOf("Top Pop Hits", "Latest Pop Songs", "Global Pop Hits")
                    lower.contains("hip-hop") || lower.contains("hip hop") || lower.contains("rap") -> 
                        listOf("Top Hip-Hop Songs", "Latest Rap Hits", "Hip-Hop Trending")
                    lower.contains("new release") -> listOf("New Releases", "Latest Music Releases", "Brand New Hits")
                    lower.contains("chart") -> listOf("Top Charts Music", "Top 50 Hits", "Trending Global Charts")
                    lower.contains("lo-fi") || lower.contains("lofi") -> listOf("Lofi Chill Beats", "Lofi Songs", "Late Night Lofi")
                    lower.contains("workout") -> listOf("Gym Workout Motivation Music", "Workout Hits", "Fitness EDM")
                    lower.contains("romantic") || lower.contains("mood") || lower.contains("love") -> 
                        listOf("Top Romantic Songs", "Love Songs Hits", "Feel Good Romance")
                    lower.contains("party") || lower.contains("dance") || lower.contains("edm") -> 
                        listOf("Party Dance Hits", "Club Hits", "Dance EDM Hits")
                    lower.contains("rock") || lower.contains("metal") -> listOf("Top Rock Hits", "Classic Rock Songs", "Alternative Rock")
                    lower.contains("indie") -> listOf("Indie Pop Hits", "Top Indie Songs", "Acoustic Indie")
                    lower.contains("bhakti") || lower.contains("devotional") || lower.contains("spiritual") -> 
                        listOf("Top Bhakti Songs", "Spiritual Hits", "Devotional Songs")
                    lower.contains("country") -> listOf("Top Country Hits", "Latest Country Songs", "Country Music")
                    lower.contains("r&b") || lower.contains("soul") -> listOf("Top R&B Songs", "R&B Soul Hits", "Modern R&B")
                    lower.contains("latin") || lower.contains("reggaeton") -> listOf("Top Reggaeton Hits", "Latin Pop Hits", "Viva Latino")
                    lower.contains("k-pop") || lower.contains("kpop") -> listOf("Top K-Pop Hits", "Latest K-Pop Songs", "K-Pop Global")
                    lower.contains("j-pop") || lower.contains("jpop") || lower.contains("anime") -> listOf("Top J-Pop Hits", "Anime Hits", "Latest J-Pop")
                    else -> listOf("Top $cleanName Songs", "Latest $cleanName Songs", "$cleanName Hits")
                }

                // Concurrently fetch songs from multiple targeted queries
                val deferredResults = searchQueries.map { q ->
                    async {
                        try {
                            musicService.searchYouTubeMusic(q, null, SearchFilter.SONGS.params).results
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            try {
                                musicService.searchYouTubeMusic(q).results
                            } catch (e2: Exception) {
                                if (e2 is kotlinx.coroutines.CancellationException) throw e2
                                emptyList()
                            }
                        }
                    }
                }

                val allResults = deferredResults.awaitAll().flatten()
                val validMusicTracks = allResults
                    .filter { isMusicTrack(it) }
                    .distinctBy { it.videoId }

                if (validMusicTracks.isNotEmpty()) {
                    _uiState.value = CategoryUiState.CategorySuccess(
                        title = cleanName,
                        results = validMusicTracks
                    )
                } else {
                    // Fallback search
                    val fallbackResponse = musicService.searchYouTubeMusic("$cleanName songs")
                    val fallbackTracks = fallbackResponse.results.filter { isMusicTrack(it) }.distinctBy { it.videoId }
                    if (fallbackTracks.isNotEmpty()) {
                        _uiState.value = CategoryUiState.CategorySuccess(
                            title = cleanName,
                            results = fallbackTracks
                        )
                    } else {
                        _uiState.value = CategoryUiState.Error("No tracks found for $cleanName")
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _uiState.value = CategoryUiState.Error(e.message ?: "Failed to load $name")
            }
        }
    }

    fun playTrack(result: SearchResult, shuffle: Boolean = false, onMiniPlayerShow: () -> Unit, onError: (String) -> Unit) {
        val baseList = when (val state = _uiState.value) {
            is CategoryUiState.CategorySuccess -> state.results
            is CategoryUiState.ArtistSuccess -> state.results
            else -> emptyList()
        }
        val tracksList = if (baseList.isNotEmpty() && baseList.none { it.videoId == result.videoId }) {
            listOf(result) + baseList
        } else {
            baseList
        }

        if (tracksList.isNotEmpty()) {
            try {
                // NEVER pre-shuffle here: the bounded session materializes the shuffle.
                // The queue is always the source's original order.
                val startIndex = tracksList.indexOf(result).coerceAtLeast(0)
                val mediaItems = tracksList.map { musicService.buildMediaItem(it) }
                playbackController.playPlaylist(
                    mediaItems = mediaItems,
                    startIndex = startIndex,
                    sourceType = QueueSourceType.SEARCH,
                    sourceId = null,
                    shuffle = shuffle
                )
                onMiniPlayerShow()
            } catch (e: Exception) {
                onError("Failed to play track list: ${e.message}")
            }
        }
    }
}
