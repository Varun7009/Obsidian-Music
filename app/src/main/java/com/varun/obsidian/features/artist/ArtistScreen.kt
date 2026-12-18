package com.varun.obsidian.features.artist

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.varun.obsidian.features.category.FolderUiState
import com.varun.obsidian.features.category.FolderViewModel

@Composable
fun ArtistScreen(
    browseId: String,
    onNavigateBack: () -> Unit,
    onAlbumNavigate: (String) -> Unit
) {
    val viewModel: FolderViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    com.varun.obsidian.core.utils.RobustImmersiveMode(enabled = true)

    LaunchedEffect(browseId) {
        viewModel.openArtist(browseId)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = Color(0xFF000000)
    ) { _ ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF000000))
        ) {
            when (val state = uiState) {
                is FolderUiState.Loading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }
                is FolderUiState.Error -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(text = state.message, color = Color.Gray)
                    }
                }
                is FolderUiState.Success -> {
                    SharedArtistProfileContent(
                        artistName = state.title,
                        artistImageUrl = state.thumbnailUrl,
                        results = state.tracks,
                        latestRelease = state.latestRelease,
                        albums = state.albums,
                        singles = state.singles,
                        featuredOn = state.featuredOn,
                        similarArtists = state.similarArtists,
                        description = state.description,
                        subscriberCountText = state.subscriberCountText,
                        monthlyListenerCount = state.monthlyListenerCount,
                        viewsText = state.viewsText,
                        currentTrackId = playbackState.currentMediaItem?.mediaId,
                        isPlaying = playbackState.isPlaying,
                        isFavorite = state.isFavorite,
                        onFavoriteClick = { viewModel.toggleFavoriteArtist() },
                        onBackClick = onNavigateBack,
                        onAlbumClick = onAlbumNavigate,
                        onArtistClick = { target -> viewModel.openArtist(target) },
                        onTrackClick = { track ->
                            viewModel.playTrack(track, state.tracks)
                        },
                        onShuffleClick = {
                            val startTrack = state.tracks.randomOrNull() ?: state.tracks.firstOrNull()
                            startTrack?.let { track ->
                                viewModel.playTrack(track, state.tracks, shuffle = true)
                            }
                        }
                    )
                }
            }
        }
    }
}
