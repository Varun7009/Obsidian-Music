@file:OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class)
package com.varun.obsidian.core.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.varun.obsidian.core.data.repository.PlaylistRepository
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.ui.optimizedHazeEffect
import com.varun.obsidian.features.player.LocalPlayerMorphSettled
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LikeButtonViewModel @Inject constructor(
    private val playlistRepository: PlaylistRepository
) : ViewModel() {
    val likedVideoIds: Flow<Set<String>> = playlistRepository.likedVideoIds

    fun toggleLike(track: SearchResult, isLiked: Boolean) {
        viewModelScope.launch {
            if (isLiked) {
                playlistRepository.unlikeTrack(track.videoId, track.type)
            } else {
                playlistRepository.likeTrack(track)
            }
        }
    }
}

internal fun isCollectionTrackForUnlike(track: SearchResult): Boolean {
    val cleanId = track.videoId.trim()
    return track.type == "playlist" ||
        track.type == "album" ||
        cleanId.startsWith("VL") ||
        cleanId.startsWith("PL") ||
        cleanId.startsWith("MPRE") ||
        cleanId.startsWith("OLAK")
}

@Composable
fun LikeButton(
    track: SearchResult,
    modifier: Modifier = Modifier,
    iconSize: Dp = 24.dp,
    showBackground: Boolean = false,
    unlikedColor: Color = Color.Gray,
    likedColor: Color = Color.White,
    hazeState: HazeState? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    viewModel: LikeButtonViewModel = hiltViewModel()
) {
    val likedVideoIds by viewModel.likedVideoIds.collectAsState(initial = emptySet())
    val isLiked = likedVideoIds.contains(track.videoId)
    var showUnlikeConfirm by remember { mutableStateOf(false) }

    val handleTap = {
        onClick?.invoke()
        if (isLiked && isCollectionTrackForUnlike(track)) {
            showUnlikeConfirm = true
        } else {
            viewModel.toggleLike(track, isLiked)
        }
    }
    
    val scale by animateFloatAsState(
        targetValue = if (isLiked) 1.2f else 1.0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "like_scale"
    )

    val content = @Composable {
        Icon(
            imageVector = if (isLiked) Icons.Filled.Favorite else Icons.Rounded.FavoriteBorder,
            contentDescription = "Like",
            tint = if (isLiked) likedColor else unlikedColor,
            modifier = Modifier
                .size(iconSize)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
        )
    }

    val morphSettledState = LocalPlayerMorphSettled.current
    if (showBackground) {
        val buttonSize = iconSize + 22.dp
        Box(
            modifier = modifier
                .size(buttonSize)
                .clip(CircleShape)
                .then(
                    if (hazeState != null) {
                        Modifier.optimizedHazeEffect(
                            state = hazeState,
                            style = HazeStyle(
                                backgroundColor = Color.Transparent,
                                tints = listOf(
                                    HazeTint(if (isLiked) likedColor.copy(alpha = 0.15f) else Color.White.copy(alpha = 0.08f))
                                ),
                                blurRadius = 24.dp,
                                noiseFactor = 0f,
                                fallbackTint = HazeTint(Color.Transparent)
                            )
                        ) {
                            val settled = morphSettledState?.value ?: true
                            inputScale = HazeInputScale.Fixed(0.5f)
                            blurEnabled = settled
                            canDrawArea = { settled }
                        }
                    } else Modifier
                )
                .background(if (isLiked) likedColor.copy(alpha = 0.15f) else Color.White.copy(alpha = 0.06f), CircleShape)
                .pressableScale(hapticsEnabled = false)
                .tapHapticClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = enabled,
                    onClick = handleTap
                ),
            contentAlignment = Alignment.Center
        ) {
            content()
        }
    } else {
        Box(
            modifier = modifier
                .pressableScale(hapticsEnabled = false)
                .tapHapticClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = enabled,
                    onClick = handleTap
                ),
            contentAlignment = Alignment.Center
        ) {
            content()
        }
    }

    if (showUnlikeConfirm) {
        val kindLabel = if (track.type == "album" || track.videoId.trim().startsWith("MPRE") || track.videoId.trim().startsWith("OLAK")) {
            "album"
        } else {
            "playlist"
        }
        ObsidianDialog(
            visible = true,
            onDismissRequest = { showUnlikeConfirm = false },
            title = "Remove from Library?",
            message = "Unliking '${track.title}' will remove this $kindLabel from your Library. Any downloaded copy stays in Downloads.",
            confirmText = "Remove",
            dismissText = "Cancel",
            isDestructive = true,
            hazeState = hazeState,
            onConfirm = {
                showUnlikeConfirm = false
                viewModel.toggleLike(track, isLiked = true)
            }
        )
    }
}
