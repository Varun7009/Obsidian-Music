package com.varun.obsidian.features.discovery

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.varun.obsidian.core.components.fadingEdge
import com.varun.obsidian.core.ui.backdropEffect
import com.varun.obsidian.features.home.domain.model.HomeTrack
import com.varun.obsidian.features.search.VoiceSearchManager
import com.varun.obsidian.features.search.VoiceSearchState
import dev.chrisbanes.haze.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val searchFade = Brush.verticalGradient(
    0f to Color.Black, 0.76f to Color.Black, 0.85f to Color(0xC9000000),
    0.95f to Color(0x34000000), 1f to Color.Transparent,
)
private val searchShade = Brush.verticalGradient(
    0f to Color(0x78000000), 0.54f to Color(0x8F000000), 1f to Color(0xB0000000),
)
private val searchFrost = HazeStyle(
    blurRadius = 28.dp, backgroundColor = Color(0xFF101017),
    tint = HazeTint(Color.Transparent), noiseFactor = 0f,
    fallbackTint = HazeTint(Color(0xDB101017)),
)

@OptIn(ExperimentalHazeApi::class)
@Composable
internal fun DiscoverySearchTopBarAndOverlay(
    following: Boolean,
    hasTracks: Boolean,
    searchOpen: Boolean,
    searchPresent: Boolean,
    searchState: DiscoverySearchState,
    backdrop: HazeState?,
    reducedEffects: Boolean,
    blurCutoffPx: Float?,
    onTitleClick: () -> Unit,
    onOpenSearch: () -> Unit,
    onCloseSearch: () -> Unit,
    onClosed: () -> Unit,
    onOpenPreferences: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSubmitQuery: (String) -> Unit,
    onSelectResult: (HomeTrack) -> Unit,
    onBackClick: () -> Unit,
    onNotice: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val morph = remember { Animatable(0f) }
    val depth = remember { Animatable(0f) }
    val closeComplete by rememberUpdatedState(onClosed)
    val submit: (String) -> Unit = {
        onSubmitQuery(it)
        focusManager.clearFocus()
        keyboard?.hide()
    }

    // Both directions start at the current progress, including a back press mid-flight.
    LaunchedEffect(searchOpen, reducedEffects) {
        if (!searchPresent) return@LaunchedEffect
        if (searchOpen) {
            launch {
                snapshotFlow { morph.value }.first { it >= 0.74f }
                withFrameNanos { }
                focus.requestFocus()
                keyboard?.show()
            }
            if (reducedEffects) {
                morph.snapTo(1f)
                depth.snapTo(0f)
            } else {
                depth.snapTo(0f)
                // Overlap the gentle inward tuck and smooth return right as the box reaches its place
                // so there is never an abrupt stop-then-bounce seam.
                val settleJob = launch {
                    snapshotFlow { morph.value }.first { it >= 0.78f }
                    depth.animateTo(-0.62f, tween(190, easing = FastOutSlowInEasing))
                    depth.animateTo(
                        0f,
                        spring(dampingRatio = 0.68f, stiffness = 130f, visibilityThreshold = 0.008f),
                    )
                }
                morph.animateTo(
                    1f,
                    tween(SEARCH_OPEN_MS, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)),
                )
                settleJob.join()
            }
        } else {
            focusManager.clearFocus()
            keyboard?.hide()
            if (reducedEffects) {
                depth.snapTo(0f)
                morph.snapTo(0f)
            } else {
                val ms = (SEARCH_CLOSE_MS * morph.value).roundToInt().coerceAtLeast(1)
                launch { depth.animateTo(0f, tween(minOf(ms, 110))) }
                morph.animateTo(0f, tween(ms, easing = LinearEasing))
            }
            closeComplete()
        }
    }

    val screenDensity = LocalDensity.current
    val progress = remember { { morph.value } }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val cutoff = with(screenDensity) {
            discoverySearchCutoffPx(maxHeight.toPx(), blurCutoffPx, density).toDp()
        }
        if (searchPresent) {
            // A constant-radius sample of the complete paused reel. Mask the entire
            // composite (including the pre-Android 12 fallback) before the metadata.
            Box(
                Modifier.fillMaxWidth().height(cutoff)
                    .graphicsLayer { alpha = searchPhase(progress(), 0f, 0.78f) }
                    .fadingEdge(searchFade)
                    .then(if (backdrop != null && !reducedEffects) {
                        Modifier.backdropEffect(backdrop, searchFrost, useStyleFallback = true) {
                            inputScale = HazeInputScale.Fixed(0.35f)
                        }
                    } else Modifier.background(Color(0xDC101017)))
                    .background(searchShade)
            )
            Box(Modifier.fillMaxSize().clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null,
                onClickLabel = "Dismiss search", onClick = { if (searchOpen) onCloseSearch() },
            ))
            if (searchState.query.isNotBlank()) {
                // Use the actual available height above both the IME and reel metadata.
                Box(Modifier.fillMaxSize().imePadding()) {
                    Box(
                        Modifier.fillMaxWidth().height(cutoff).statusBarsPadding()
                            .padding(top = 56.dp + with(screenDensity) { 50.toDp() })
                            .padding(horizontal = 18.dp)
                            .graphicsLayer {
                                alpha = searchPhase(progress(), 0.42f, 0.97f)
                                translationY = (1f - alpha) * 22f
                                searchSoftFocus(if (reducedEffects) 0f else (1f - alpha) * 4f)
                            }
                    ) {
                        DiscoveryFloatingSearchResults(
                            searchState, reducedEffects, enabled = searchOpen,
                            onSelectResult = onSelectResult,
                        )
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().statusBarsPadding().height(64.dp)) {
            val width = maxWidth.value
            val lens = remember(width) {
                derivedStateOf { discoverySearchLens(width, morph.value, depth.value) }
            }
            if (searchPresent) {
                DiscoverySearchGlass(backdrop, reducedEffects, { lens.value }, progress, Modifier.fillMaxSize())
            }

            val showOriginal by remember { derivedStateOf { morph.value < 0.49f } }
            if (showOriginal) {
                Text(
                    if (following) "Following" else "Discover",
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = 72.dp, end = 112.dp)
                        .graphicsLayer {
                            alpha = 1f - searchPhase(progress(), 0.04f, 0.40f)
                            translationX = -8.dp.toPx() * (1f - alpha)
                            searchSoftFocus((1f - alpha) * 7f)
                        }.clickable(enabled = hasTracks && !searchPresent, role = Role.Button,
                            onClickLabel = "Go to the first song", onClick = onTitleClick)
                        .padding(vertical = 8.dp),
                    style = MaterialTheme.typography.titleLarge, color = Color.White,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                IconButton(
                    onClick = onOpenPreferences, enabled = !searchPresent,
                    modifier = Modifier.align(Alignment.CenterEnd).padding(end = 12.dp).size(48.dp)
                        .graphicsLayer {
                            alpha = 1f - searchPhase(progress(), 0.02f, 0.46f)
                            scaleX = 0.80f + 0.20f * alpha
                            scaleY = scaleX
                            searchSoftFocus((1f - alpha) * 8f)
                        },
                ) {
                    Icon(Icons.Rounded.Tune, "Discovery preferences", tint = Color.White)
                }
            }

            Box(
                Modifier.align(Alignment.CenterStart).size(48.dp).graphicsLayer {
                    val frame = lens.value
                    translationX = (frame.left + frame.height / 2f - 24f) * this.density
                    scaleX = frame.height / 48f
                    scaleY = scaleX
                    searchSoftFocus(if (reducedEffects) 0f else searchMidMorphBlurDp(progress()) * 0.33f)
                }.clickable(
                    interactionSource = remember { MutableInteractionSource() }, indication = null,
                    role = Role.Button, enabled = !searchPresent || searchOpen,
                ) {
                    when {
                        !searchPresent -> onOpenSearch()
                        searchState.query.isNotBlank() -> submit(searchState.query)
                        else -> { focus.requestFocus(); keyboard?.show() }
                    }
                }, contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Search, if (searchPresent) "Search" else "Open Discover search", tint = Color.White)
            }
            if (searchPresent) {
                SearchInput(
                    query = searchState.query, enabled = searchOpen, focus = focus,
                    onQueryChange = onQueryChange, onSubmit = submit, onNotice = onNotice,
                    progress = progress, reducedEffects = reducedEffects,
                    modifier = Modifier.align(Alignment.Center).fillMaxWidth()
                        .padding(start = 110.dp, end = 12.dp).height(48.dp)
                        .graphicsLayer {
                            // Keep the trailing microphone fixed. Only the leading edge
                            // follows the glass, so typing never changes the lens geometry.
                            val dx = (lens.value.left - 64f) * this.density
                            transformOrigin = TransformOrigin(1f, 0.5f)
                            scaleX = (1f - dx / size.width.coerceAtLeast(1f)).coerceIn(0.5f, 1.06f)
                        }
                )
            }
            IconButton(
                onClick = { if (searchOpen) onCloseSearch() else if (!searchPresent) onBackClick() },
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 12.dp).size(48.dp),
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack,
                    if (searchPresent) "Close search" else "Close Discover", tint = Color.White)
            }
        }
    }
}

@Composable
private fun SearchInput(
    query: String,
    enabled: Boolean,
    focus: FocusRequester,
    onQueryChange: (String) -> Unit,
    onSubmit: (String) -> Unit,
    onNotice: (String) -> Unit,
    progress: () -> Float,
    reducedEffects: Boolean,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val voice = remember(context) { VoiceSearchManager(context.applicationContext) }
    val state by voice.state.collectAsStateWithLifecycle()
    val listening = state is VoiceSearchState.Listening
    val amplitude by voice.voiceAmplitude.collectAsStateWithLifecycle()
    val micScale = animateFloatAsState(
        if (listening) 1.06f + amplitude * 0.16f else 1f,
        if (reducedEffects) snap() else tween(95), label = "Discover microphone",
    )
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (enabled) {
            if (granted) voice.startListening() else onNotice("Microphone permission is required for voice search.")
        }
    }
    DisposableEffect(voice) { onDispose { voice.cleanup() } }
    LaunchedEffect(state, enabled) {
        if (!enabled) {
            voice.reset()
            return@LaunchedEffect
        }
        when (val current = state) {
            is VoiceSearchState.Listening -> if (current.partialText.isNotBlank()) onQueryChange(current.partialText)
            is VoiceSearchState.Success -> { onSubmit(current.text); voice.reset() }
            is VoiceSearchState.Error -> { onNotice(current.message); voice.reset() }
            else -> Unit
        }
    }
    val interactive by remember { derivedStateOf { progress() >= 0.67f } }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).graphicsLayer {
            alpha = searchPhase(progress(), 0.49f, 0.82f)
            searchSoftFocus(if (reducedEffects) 0f else (1f - alpha) * 7f)
        }, contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(if (listening) "Listening…" else "Search songs",
                    color = Color.White.copy(alpha = 0.64f), style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = query, onValueChange = onQueryChange, enabled = enabled && interactive,
                singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium),
                cursorBrush = SolidColor(Color.White),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit(query) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus)
                    .semantics { contentDescription = "Song search" },
            )
        }
        if (query.isNotEmpty()) {
            IconButton(
                onClick = { voice.reset(); onQueryChange(""); focus.requestFocus(); keyboard?.show() },
                enabled = enabled && interactive,
                modifier = Modifier.size(36.dp).graphicsLayer {
                    alpha = searchPhase(progress(), 0.56f, 0.84f)
                    searchSoftFocus(if (reducedEffects) 0f else (1f - alpha) * 6f)
                },
            ) {
                Icon(Icons.Rounded.Close, "Clear search", tint = Color.White.copy(alpha = 0.78f),
                    modifier = Modifier.size(18.dp))
            }
        }
        IconButton(
            enabled = enabled && interactive && state !is VoiceSearchState.Processing,
            onClick = {
                keyboard?.hide()
                if (listening) voice.stopListening()
                else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED) voice.startListening()
                else permission.launch(Manifest.permission.RECORD_AUDIO)
            },
            modifier = Modifier.size(48.dp).graphicsLayer {
                alpha = searchPhase(progress(), 0.60f, 0.95f)
                scaleX = (0.80f + 0.20f * alpha) * micScale.value
                scaleY = scaleX
                searchSoftFocus(if (reducedEffects) 0f else (1f - alpha) * 8f)
            },
        ) {
            Icon(Icons.Rounded.Mic, if (listening) "Stop voice search" else "Voice search",
                tint = if (listening) Color(0xFFFF6E9F) else Color.White, modifier = Modifier.size(21.dp))
        }
    }
}
