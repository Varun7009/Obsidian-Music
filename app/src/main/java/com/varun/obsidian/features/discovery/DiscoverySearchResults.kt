package com.varun.obsidian.features.discovery

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.varun.obsidian.core.components.fadingEdge
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.features.home.domain.model.HomeTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

private val resultFade = Brush.verticalGradient(
    0f to Color.Black, 0.85f to Color.Black, 1f to Color.Transparent,
)
private val resultShadow = Shadow(Color(0xB8000000), Offset(0f, 2f), 8f)
private val coverShape = RoundedCornerShape(12.dp)

private suspend fun loadCover(context: Context, track: HomeTrack): ImageBitmap? {
    val urls = listOfNotNull(
        ArtworkUtils.getFastThumbnailUrl(track.thumbnailUrl, 180)?.takeIf { it.isNotBlank() },
        "https://i.ytimg.com/vi/${track.videoId}/hqdefault.jpg",
    ).distinct()
    for (url in urls) {
        try {
            val request = ImageRequest.Builder(context).data(url).size(180).crossfade(false)
                .allowHardware(false).build()
            val image = withTimeoutOrNull(2_800L) { context.imageLoader.execute(request) } as? SuccessResult
            if (image != null) return image.drawable.toBitmap().asImageBitmap()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The alternate thumbnail can still be available.
        }
    }
    return null
}

// Decode in parallel, publish in rank order. A row holds the decoded cover until the
// query changes, so cache eviction or a second image request cannot reveal a blank tile.
internal suspend fun <T : Any> revealDiscoveryCovers(
    tracks: List<HomeTrack>,
    load: suspend (HomeTrack) -> T?,
    reveal: (HomeTrack, T) -> Unit,
) = coroutineScope {
    val permits = Semaphore(4)
    val requests = tracks.map { track -> async { permits.withPermit { load(track) } } }
    requests.forEachIndexed { index, request ->
        request.await()?.let { reveal(tracks[index], it) }
    }
}

@Composable
internal fun DiscoveryFloatingSearchResults(
    searchState: DiscoverySearchState,
    reducedEffects: Boolean,
    enabled: Boolean,
    onSelectResult: (HomeTrack) -> Unit,
) = key(searchState.resultGeneration) {
    val context = LocalContext.current
    val covers = remember { mutableStateListOf<Pair<HomeTrack, ImageBitmap>>() }
    var finished by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val entered = remember { mutableSetOf<String>() }
    LaunchedEffect(searchState.results, retry) {
        if (searchState.results.isEmpty()) return@LaunchedEffect
        finished = false
        revealDiscoveryCovers(searchState.results, { loadCover(context, it) }) { track, bitmap ->
            covers.add(track to bitmap)
        }
        finished = true
    }
    when {
        covers.isNotEmpty() -> {
            LazyColumn(
                modifier = Modifier.fillMaxSize().fadingEdge(resultFade),
                contentPadding = PaddingValues(top = 2.dp, bottom = 56.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                itemsIndexed(covers, key = { _, row -> row.first.videoId }) { index, (track, image) ->
                    DiscoveryResult(
                        track, image, index, enabled, reducedEffects, entered,
                        onClick = { onSelectResult(track) },
                    )
                }
            }
        }
        searchState.loading || (!finished && searchState.results.isNotEmpty()) -> {
            CircularProgressIndicator(
                Modifier.padding(top = 6.dp).size(20.dp), strokeWidth = 2.dp,
                color = Color.White, trackColor = Color.White.copy(alpha = 0.18f),
            )
        }
        finished -> TextButton(onClick = { retry++ }, enabled = enabled) {
            Text("Artwork unavailable. Try again", color = Color.White)
        }
        else -> Text(
            if (searchState.error) "Couldn’t search right now" else "No songs found",
            color = Color.White.copy(alpha = 0.88f),
            style = MaterialTheme.typography.bodyMedium.copy(shadow = resultShadow),
        )
    }
}

@Composable
private fun DiscoveryResult(
    track: HomeTrack,
    image: ImageBitmap,
    index: Int,
    enabled: Boolean,
    reducedEffects: Boolean,
    entered: MutableSet<String>,
    onClick: () -> Unit,
) {
    val entry = remember { Animatable(if (reducedEffects || track.videoId in entered) 1f else 0f) }
    LaunchedEffect(reducedEffects) {
        if (reducedEffects || !entered.add(track.videoId)) {
            entry.snapTo(1f)
        } else {
            delay(discoverySearchStaggerDelayMs(index))
            entry.animateTo(1f, spring(dampingRatio = 0.59f, stiffness = 160f, visibilityThreshold = 0.004f))
        }
    }
    val interactive by remember { derivedStateOf { entry.value > 0.45f } }
    Row(
        modifier = Modifier.fillMaxWidth().graphicsLayer {
            val p = entry.value
            alpha = searchPhase(p, 0.02f, 0.78f)
            translationY = (1f - p) * 50f
            scaleX = 0.972f + 0.028f * p
            scaleY = scaleX
            searchSoftFocus(if (reducedEffects) 0f else (1f - searchPhase(p, 0f, 0.87f)) * 8f)
        }.clickable(
            enabled = enabled && interactive, role = Role.Button, onClick = onClick,
            interactionSource = remember { MutableInteractionSource() }, indication = null,
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            bitmap = image, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(54.dp).shadow(5.dp, coverShape).clip(coverShape),
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                track.title, color = Color.White,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, shadow = resultShadow),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (track.artist.isNotBlank()) {
                Text(
                    track.artist, color = Color.White.copy(alpha = 0.76f),
                    style = MaterialTheme.typography.bodySmall.copy(shadow = resultShadow),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
