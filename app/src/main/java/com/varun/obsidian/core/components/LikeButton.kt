@file:OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class)
package com.varun.obsidian.core.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.varun.obsidian.core.data.repository.PlaylistRepository
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.ui.backdropEffect
import com.varun.obsidian.core.ui.optimizedHazeEffect
import com.varun.obsidian.features.player.LocalPlayerButtonsBlurActive
import com.varun.obsidian.features.player.LocalPlayerMorphSettled
import com.varun.obsidian.theme.AnimationTokens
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
    viewModel: LikeButtonViewModel = hiltViewModel(),
    usePlayerHeaderShell: Boolean = false
) {
    val likedVideoIds by viewModel.likedVideoIds.collectAsState(initial = emptySet())
    val isLiked = likedVideoIds.contains(track.videoId)
    var showUnlikeConfirm by remember { mutableStateOf(false) }

    val performHaptic = rememberObsidianHaptics()
    val handleTap = {
        onClick?.invoke()
        if (isLiked && isCollectionTrackForUnlike(track)) {
            performHaptic(HapticProfile.TAP)
            showUnlikeConfirm = true
        } else {
            performHaptic(if (isLiked) HapticProfile.TOGGLE_OFF else HapticProfile.CONFIRM)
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
            contentDescription = if (usePlayerHeaderShell) null else "Like",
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
    if (usePlayerHeaderShell) {
        PlayerHeaderGlassAction(
            label = "Like",
            hazeState = hazeState,
            interactive = enabled,
            modifier = modifier,
            selectedTint = if (isLiked) likedColor else null,
            hapticsEnabled = false,
            onClick = handleTap,
            content = content,
        )
    } else if (showBackground) {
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
                .clickable(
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
                .clickable(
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

/** Shared full-player header glass and feedback; the circular face scales, not the hit area. */
@Composable
internal fun PlayerHeaderGlassAction(
    label: String,
    hazeState: HazeState?,
    interactive: Boolean,
    modifier: Modifier = Modifier,
    selectedTint: Color? = null,
    hapticsEnabled: Boolean = true,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (interactive && pressed) AnimationTokens.TapSquishScaleDown else 1f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 450f),
        label = "player_header_press",
    )
    val morphSettled = LocalPlayerMorphSettled.current
    val buttonsBlurActive = LocalPlayerButtonsBlurActive.current
    val headerGlassStyle = remember {
        HazeStyle(
            blurRadius = 24.dp,
            backgroundColor = Color.White.copy(alpha = 0.14f),
            tint = HazeTint(Color.White.copy(alpha = 0.10f)),
            noiseFactor = 0f,
            fallbackTint = HazeTint(Color.White.copy(alpha = 0.14f)),
        )
    }
    Box(
        modifier = modifier.size(48.dp).clip(CircleShape).then(
            if (interactive) Modifier
                .semantics { contentDescription = label }
                .then(
                    if (hapticsEnabled) Modifier.tapHapticClickable(
                        interactionSource = source,
                        indication = ripple(bounded = true, color = Color.White.copy(alpha = 0.24f)),
                        role = Role.Button,
                        onClick = onClick,
                    ) else Modifier.clickable(
                        interactionSource = source,
                        indication = ripple(bounded = true, color = Color.White.copy(alpha = 0.24f)),
                        role = Role.Button,
                        onClick = onClick,
                    )
                )
            else Modifier.clearAndSetSemantics { hideFromAccessibility() }
        ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(CircleShape)
                .then(
                    if (hazeState != null) {
                        Modifier
                            .backdropEffect(
                                state = hazeState,
                                style = headerGlassStyle,
                                useStyleFallback = true,
                            ) {
                                val active = buttonsBlurActive?.value ?: (morphSettled?.value ?: true)
                                inputScale = HazeInputScale.Fixed(0.5f)
                                blurEnabled = active
                                canDrawArea = { active }
                            }
                            .then(
                                if (selectedTint != null) {
                                    Modifier.background(selectedTint.copy(alpha = 0.16f), CircleShape)
                                } else {
                                    Modifier
                                }
                            )
                    } else {
                        Modifier.background(selectedTint?.copy(alpha = 0.24f) ?: Color.White.copy(alpha = 0.15f), CircleShape)
                    }
                ),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}
