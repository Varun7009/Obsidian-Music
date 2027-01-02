package com.varun.obsidian.core.components

import androidx.compose.ui.graphics.luminance

import androidx.compose.material3.MaterialTheme

import com.varun.obsidian.theme.ObsidianChrome

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import com.varun.obsidian.core.artwork.ArtworkKey
import com.varun.obsidian.core.artwork.ArtworkRepository
import com.varun.obsidian.core.artwork.ArtworkState
import com.varun.obsidian.core.utils.ArtworkUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/**
 * A luxury animated skeleton loader for music artwork cards.
 *
 * - Continuous diagonal linear gradient shimmer sweep (1400ms infinite loop).
 * - Gentle ambient breathing glow on a centered translucent music note icon.
 * - Prevents perceived latency and eliminates empty voids across all screen states,
 *   initial loading, track transitions, network delays, or missing covers.
 */
@Composable
fun MusicCardSkeleton(
    modifier: Modifier = Modifier,
    showIcon: Boolean = true,
    shape: Shape? = null
) {
    val transition = rememberInfiniteTransition(label = "music_card_skeleton")
    val translateAnim by transition.animateFloat(
        initialValue = -300f,
        targetValue = 1300f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "skeleton_sweep"
    )

    val iconAlpha by transition.animateFloat(
        initialValue = 0.20f,
        targetValue = 0.52f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "skeleton_icon_pulse"
    )

    val lightPlaceholder = ObsidianChrome.lightMode && MaterialTheme.colorScheme.background.luminance() > 0.5f
    val baseColor = if (lightPlaceholder) Color(0xFFE9E3D9) else Color(0xFF131622)
    val highlightColor = if (lightPlaceholder) Color(0xFFF6F2EA) else Color(0xFF262B3E)

    val shimmerBrush = Brush.linearGradient(
        colors = listOf(baseColor, highlightColor, baseColor),
        start = Offset(translateAnim - 350f, translateAnim - 350f),
        end = Offset(translateAnim, translateAnim)
    )

    Box(
        modifier = modifier
            .then(if (shape != null) Modifier.clip(shape) else Modifier)
            .background(shimmerBrush),
        contentAlignment = Alignment.Center
    ) {
        if (showIcon) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = if (lightPlaceholder) Color(0xFF625D54) else Color(0xFF8B94AB).copy(alpha = iconAlpha),
                modifier = Modifier.fillMaxSize(0.38f)
            )
        }
    }
}

/**
 * ViewModel bridge giving composables access to the singleton [ArtworkRepository] via Hilt.
 *
 * MUST be @HiltViewModel: without it Hilt generates no factory and `hiltViewModel()` falls
 * back to reflection on a no-arg constructor — which does not exist here, so the FIRST
 * composition of any artwork surface (e.g. the mini player when playback starts) crashed
 * with NoSuchMethodException.
 */
@HiltViewModel
class ArtworkViewModel @Inject constructor(
    val repository: ArtworkRepository
) : ViewModel()

/**
 * A high-performance progressive artwork component — the ONE artwork renderer for every
 * surface (Home, Search, Library, Queue, Mini Player, Full Player).
 *
 * Display sequence (architecture contract):
 *  1. Frame 0: elegant skeleton (or instant bitmap if the repository already resolved it).
 *  2. As soon as ANY usable resolution is ready → display it immediately, no waiting.
 *  3. In the background the repository resolves the highest-quality decode of the SAME artwork
 *     identity ([ArtworkKey]).
 *  4. When the higher-quality bitmap is fully decoded it REPLACES the displayed one silently —
 *     no crossfade, no zoom, no fade, no scale, no visible transition of any kind. The user
 *     perceives the same image getting sharper, never the artwork changing. Both tiers are
 *     built from one canonical key, so the composition is identical by construction.
 *  5. If the upgrade fails, the currently displayed artwork is RETAINED — never blank, never
 *     flashed back to a skeleton.
 *  6. Track-to-track artwork changes are identity changes ([key] differs): the new state simply
 *     takes over. Callers that animate track changes (player cover-flow) snapshot per track;
 *     this component itself only swaps content on identity change or same-identity upgrade.
 */
@Composable
fun ProgressiveArtworkCard(
    artworkUri: String?,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.Center,
    shape: Shape? = null,
    targetPx: Int = 1024,
    colorFilter: androidx.compose.ui.graphics.ColorFilter? = null,
    fullResolution: Boolean = false
) {
    if (artworkUri.isNullOrEmpty()) {
        // NO ARTWORK → intentional placeholder (not an error state).
        MusicCardSkeleton(modifier = modifier, showIcon = true, shape = shape)
        return
    }

    val context = LocalContext.current
    // Canonical identity: different URL variants of the same artwork collapse into one key, so
    // every surface observes the same state and shares the same Coil cache entries.
    val key = remember(artworkUri) { ArtworkKey.parse(artworkUri) }
    val viewModel: ArtworkViewModel = hiltViewModel()
    // Key by ArtworkKey so rapid skips never retain the previous song's bitmap across a single recomposition.
    val state = androidx.compose.runtime.key(key) {
        val collected by viewModel.repository.stateOf(key).collectAsStateWithLifecycle()
        LaunchedEffect(key, targetPx) {
            viewModel.repository.request(key, targetPx = targetPx)
        }
        collected
    }

    val shapeModifier = if (shape != null) Modifier.clip(shape) else Modifier

    val bitmap = when (val s = state) {
        is ArtworkState.Available -> s.bitmap
        is ArtworkState.Enhancing -> s.base
        is ArtworkState.HighResolutionReady -> s.bitmap
        is ArtworkState.Failed -> s.retained
        ArtworkState.Unavailable -> null
    }

    // Wait briefly before kicking off the secondary full-res upgrade so rapid skips do not
    // open and cancel live OkHttp BitmapFactoryDecoder streams mid-decode.
    val fullResReadyForKey by androidx.compose.runtime.produceState(
        initialValue = false,
        key1 = key,
        key2 = fullResolution
    ) {
        value = false
        if (fullResolution && key != null) {
            kotlinx.coroutines.delay(80L)
            value = true
        }
    }

    // Keep large decodes in Coil's bounded cache, out of shared transition state.
    // Key by artwork so a fast skip cannot show the previous song's successful painter.
    // When fullResolution is true, seed the loaded bitmap back into ArtworkRepository so the
    // mini player (pill / circle) immediately displays the exact same image with zero skeleton.
    val upgrade = if (fullResReadyForKey && key != null) androidx.compose.runtime.key(key) {
        val metrics = context.resources.displayMetrics
        val side = minOf(metrics.widthPixels, metrics.heightPixels).coerceIn(1, ArtworkKey.PLAYER_SOURCE_PX)
        val request = remember(context, key, side) {
            ImageRequest.Builder(context)
                .data(key.playerUrl())
                .size(side, side)
                .crossfade(false)
                .build()
        }
        val painter = rememberAsyncImagePainter(request, contentScale = contentScale)
        val successState = painter.state as? AsyncImagePainter.State.Success
        LaunchedEffect(key, successState) {
            val bmp = (successState?.result?.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            if (bmp != null && !bmp.isRecycled) {
                viewModel.repository.seedBitmap(key, bmp)
            }
        }
        successState?.painter
    } else null

    // Read-only Coil cache hit fallback (zero network traffic): lets the mini player instantly
    // show the exact same image the full-screen player already loaded even if ArtworkRepository
    // hasn't committed yet.
    val cacheHitPainter = if (upgrade == null && bitmap == null && key != null) androidx.compose.runtime.key(key) {
        val cacheOnlyRequest = remember(context, key) {
            ImageRequest.Builder(context)
                .data(key.playerUrl())
                .memoryCachePolicy(coil.request.CachePolicy.READ_ONLY)
                .diskCachePolicy(coil.request.CachePolicy.READ_ONLY)
                .networkCachePolicy(coil.request.CachePolicy.DISABLED)
                .allowHardware(false)
                .crossfade(false)
                .build()
        }
        val painter = rememberAsyncImagePainter(cacheOnlyRequest, contentScale = contentScale)
        (painter.state as? AsyncImagePainter.State.Success)?.painter
    } else null

    val syncBitmap = if (upgrade == null && bitmap == null && cacheHitPainter == null && key != null) {
        remember(key) { viewModel.repository.currentBitmap(key) }
    } else null

    val display = upgrade ?: (bitmap ?: syncBitmap)?.takeUnless { it.isRecycled }?.let {
        remember(it) { androidx.compose.ui.graphics.painter.BitmapPainter(it.asImageBitmap()) }
    } ?: cacheHitPainter
    if (display != null) {
        Image(
            painter = display,
            contentDescription = contentDescription,
            contentScale = contentScale,
            alignment = alignment,
            colorFilter = colorFilter,
            modifier = modifier.then(shapeModifier)
        )
    } else {
        // Loading (or identity failed to resolve any bitmap): shimmer skeleton.
        MusicCardSkeleton(modifier = modifier, showIcon = true, shape = shape)
    }
}

/**
 * Fast Coil-model thumbnail for dense lists (Home shelves, search rows, queue rows) where
 * per-row repository state is unnecessary. Uses the canonical fast tier so cache keys stay
 * consistent with the rest of the app.
 */
@Composable
fun FastThumbnail(
    artworkUri: String?,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    sizePx: Int = 300,
    cropLetterbox: Boolean = false
) {
    if (artworkUri.isNullOrEmpty()) {
        MusicCardSkeleton(modifier = modifier, showIcon = true)
        return
    }
    val context = LocalContext.current
    val model = remember(artworkUri, sizePx, cropLetterbox) {
        ArtworkUtils.buildFastThumbnailModel(context, artworkUri, sizePx, cropLetterbox)
    }
    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        contentScale = contentScale,
        modifier = modifier
    )
}
