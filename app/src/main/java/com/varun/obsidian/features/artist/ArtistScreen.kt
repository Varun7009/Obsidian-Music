package com.varun.obsidian.features.artist

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import com.varun.obsidian.core.components.SkeletonBrush
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding
import com.varun.obsidian.theme.LocalBottomChromeClearance
import com.varun.obsidian.theme.ObsidianLayout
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
        containerColor = com.varun.obsidian.theme.ObsidianChrome.background
    ) { _ ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(com.varun.obsidian.theme.ObsidianChrome.background)
        ) {
            when (val state = uiState) {
                is FolderUiState.Loading -> {
                    ArtistLoadingSkeleton(onNavigateBack)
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

/** Artist first-load scaffold: same hero/action/first-song geometry, no guesses about optional shelves. */
@Composable
private fun ArtistLoadingSkeleton(onBack: () -> Unit) {
    val viewport = LocalConfiguration.current
    val geometry = ArtistProfileGeometry
    val heroHeight = geometry.heroHeight(viewport.screenWidthDp, viewport.screenHeightDp)
    val brush = SkeletonBrush()
    val page = com.varun.obsidian.theme.ObsidianChrome.background

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxWidth().height(heroHeight).background(brush).background(
                Brush.verticalGradient(
                    0.42f to Color.Transparent,
                    0.75f to page.copy(alpha = 0.58f),
                    1f to page,
                )
            )
        )
        Column(
            Modifier.fillMaxSize().landscapeSafeHorizontalPadding()
                .padding(bottom = LocalBottomChromeClearance.current)
                .semantics {
                    contentDescription = "Loading artist"
                    liveRegion = LiveRegionMode.Polite
                }
        ) {
            Box(Modifier.fillMaxWidth().height(heroHeight + geometry.titleOverlap)) {
                Box(
                    Modifier.align(Alignment.BottomCenter)
                        .padding(horizontal = geometry.titleHorizontalPadding, vertical = geometry.titleVerticalPadding)
                        .widthIn(max = 216.dp).fillMaxWidth(0.52f).height(32.dp)
                        .background(brush, RoundedCornerShape(8.dp))
                )
            }
            Row(
                Modifier.fillMaxWidth()
                    .padding(horizontal = geometry.actionHorizontalPadding, vertical = geometry.actionVerticalPadding),
                horizontalArrangement = Arrangement.spacedBy(geometry.actionGap, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(geometry.outerActionSize).background(brush, CircleShape))
                Box(Modifier.size(geometry.playActionSize).background(brush, CircleShape))
                Box(Modifier.size(geometry.outerActionSize).background(brush, CircleShape))
            }
            Spacer(Modifier.height(geometry.afterActions))
            Box(
                Modifier.padding(
                    start = geometry.sectionHeadingGutter,
                    end = geometry.sectionHeadingGutter,
                    top = geometry.sectionHeadingTop,
                    bottom = geometry.sectionHeadingBottom,
                ).width(108.dp).height(24.dp).background(brush, RoundedCornerShape(6.dp))
            )
            Column(
                Modifier.padding(horizontal = ObsidianLayout.inset)
                    .width(geometry.songsColumnWidth(viewport.screenWidthDp))
            ) {
                repeat(2) {
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = geometry.songHorizontalPadding, vertical = geometry.songVerticalPadding),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(geometry.songArtworkSize)
                                .background(brush, RoundedCornerShape(geometry.songArtworkRadius))
                        )
                        Spacer(Modifier.width(geometry.songArtworkGap))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.fillMaxWidth(0.58f).height(14.dp).background(brush, RoundedCornerShape(5.dp)))
                            Box(Modifier.fillMaxWidth(0.36f).height(10.dp).background(brush, RoundedCornerShape(4.dp)))
                        }
                    }
                }
            }
        }
        Box(
            Modifier.align(Alignment.TopStart).landscapeSafeHorizontalPadding()
                .padding(start = geometry.backGutter, top = geometry.backTop).zIndex(30f)
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(geometry.backFace)) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = com.varun.obsidian.theme.ObsidianChrome.detailInk,
                )
            }
        }
    }
}
