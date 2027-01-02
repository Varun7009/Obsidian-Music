package com.varun.obsidian.features.discovery

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.varun.obsidian.core.components.HapticProfile
import com.varun.obsidian.core.components.ObsidianHaptics
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.features.home.domain.model.HomeTrack

// Strictly monochrome OLED black palette — zero blue tint, zero translucent color wash.
private val PureBlack = Color(0xFF000000)
private val PopupScrim = Color(0xDC000000)
private val SurfaceRaised = Color(0xFF111111)
private val SurfaceActive = Color(0xFF1C1C1C)
private val SurfaceScrubber = Color(0xFF0A0A0A)
private val ScrubberWindowFill = Color(0xFF181818)
private val BorderHairline = Color(0xFF242424)
private val BorderStrong = Color(0xFF3A3A3A)
private val DividerNeutral = Color(0xFF1C1C1C)
private val TextPrimary = Color(0xFFFFFFFF)
private val TextSecondary = Color(0xFFA0A0A0)
private val TextMuted = Color(0xFF6B6B6B)
private val BarOutside = Color(0xFF2E2E2E)
private val BarAhead = Color(0xFF6E6E6E)
private val BestMarkerInactive = Color(0xFF7E7E7E)

@Composable
internal fun DiscoveryPreferencesDarkOverlay(
    track: HomeTrack?,
    preview: DiscoveryTransport,
    clipSeconds: Int,
    following: Boolean,
    weights: Map<String, Int>,
    onOpenTimeline: () -> Unit,
    onSelectFollowing: (Boolean) -> Unit,
    onAdjustTopic: (String, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val clipSummary = remember(track?.videoId, clipSeconds, preview.activeRange, preview.isCustomRange, preview.bestPartSource, preview.failed) {
        when {
            track == null -> "No active song"
            preview.failed -> "${clipSeconds}s · Preview unavailable"
            preview.activeRange != null -> {
                val rangeText = "${formatDiscoveryClock(preview.activeRange.first)} – ${formatDiscoveryClock(preview.activeRange.last)}"
                val modeText = if (preview.isCustomRange) "Custom" else "Best part"
                "${clipSeconds}s · $rangeText · $modeText"
            }
            else -> "${clipSeconds}s clip"
        }
    }

    BackHandler(onBack = onDismiss)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PopupScrim)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(PureBlack)
                .border(1.dp, BorderHairline, RoundedCornerShape(24.dp))
                .verticalScroll(rememberScrollState())
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(horizontal = 18.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Minimal header.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "Preferences",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = TextPrimary,
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(SurfaceRaised)
                        .border(0.75.dp, BorderHairline, CircleShape),
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = "Close preferences",
                        tint = TextPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Dedicated "Adjust timeline" button that opens the separate black Timeline popup.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(SurfaceRaised)
                    .border(1.dp, BorderHairline, RoundedCornerShape(16.dp))
                    .clickable(enabled = track != null, role = Role.Button, onClick = onOpenTimeline)
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(SurfaceActive)
                        .border(0.75.dp, BorderStrong, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = if (track != null) TextPrimary else TextMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        "Adjust timeline",
                        color = if (track != null) TextPrimary else TextMuted,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        clipSummary,
                        color = TextSecondary,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = if (track != null) TextSecondary else TextMuted,
                    modifier = Modifier.size(20.dp),
                )
            }

            HorizontalDivider(color = DividerNeutral)

            // Feed mode selector.
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "Feed",
                    color = TextSecondary,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                )
                listOf(false to "For you", true to "Following · favorite artists").forEach { (isFollowing, label) ->
                    val selected = following == isFollowing
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) SurfaceActive else PureBlack)
                            .border(
                                width = 0.75.dp,
                                color = if (selected) BorderStrong else BorderHairline,
                                shape = RoundedCornerShape(12.dp),
                            )
                            .clickable(role = Role.RadioButton) {
                                onSelectFollowing(isFollowing)
                                onDismiss()
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            label,
                            color = if (selected) TextPrimary else TextSecondary,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                        if (selected) {
                            Icon(
                                Icons.Rounded.Check,
                                contentDescription = "Selected",
                                tint = TextPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = DividerNeutral)

            // Mix preferences / topic weights.
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Mix preferences",
                    color = TextSecondary,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                )
                Text(
                    "Likes, saves and listening time shape your mix. Quick skips steer Discover elsewhere.",
                    color = TextMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 200.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(SurfaceRaised)
                    .border(0.75.dp, BorderHairline, RoundedCornerShape(14.dp)),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                items(discoveryTopics, key = { it }) { topic ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            topic.replaceFirstChar { it.uppercase() },
                            modifier = Modifier.weight(1f),
                            color = TextPrimary,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(-1 to "Less", 1 to "More").forEach { (value, label) ->
                                val active = weights[topic] == value
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(if (active) TextPrimary else PureBlack)
                                        .border(
                                            width = 0.75.dp,
                                            color = if (active) TextPrimary else BorderHairline,
                                            shape = CircleShape,
                                        )
                                        .clickable(role = Role.Button) { onAdjustTopic(topic, value) }
                                        .padding(horizontal = 11.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        label,
                                        color = if (active) PureBlack else TextSecondary,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Button(
                onClick = onDismiss,
                shape = CircleShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = TextPrimary,
                    contentColor = PureBlack,
                ),
            ) {
                Text("Done", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold))
            }
        }
    }
}

@Composable
internal fun DiscoveryTimelinePopup(
    track: HomeTrack,
    preview: DiscoveryTransport,
    clipSeconds: Int,
    reducedEffects: Boolean,
    onResetTimeline: () -> Unit,
    onOpenInstagramStory: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val artModel = remember(context, track.thumbnailUrl) {
        ArtworkUtils.buildFastThumbnailModel(context, track.thumbnailUrl, sizePx = 128)
    }

    val effectiveDurationMs = preview.fullDurationMs.takeIf { it > 0L }
        ?: (track.durationSeconds.coerceAtLeast(0) * 1_000L)
    val clipMs = discoveryClipDurationMs(clipSeconds)
    val maxStartMs = (effectiveDurationMs - clipMs).coerceAtLeast(0L)
    var isDragging by remember(track.videoId) { mutableStateOf(false) }
    var dragStartFraction by remember(track.videoId) { mutableFloatStateOf(0f) }
    var pendingStartMs by remember(track.videoId, clipSeconds) { mutableStateOf<Long?>(null) }

    val committedStartMs = preview.activeRange?.first
        ?: preview.bestPartRange?.first
        ?: 0L
    if (pendingStartMs != null && kotlin.math.abs((preview.activeRange?.first ?: Long.MIN_VALUE) - pendingStartMs!!) < 150L) {
        pendingStartMs = null
    }
    val effectiveCommittedStartMs = pendingStartMs ?: committedStartMs

    val committedStartFraction = if (maxStartMs > 0L) {
        (effectiveCommittedStartMs.toFloat() / maxStartMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    val animatedStartFraction by animateFloatAsState(
        targetValue = if (isDragging) dragStartFraction else committedStartFraction,
        animationSpec = if (isDragging || reducedEffects) snap() else spring(
            dampingRatio = 0.72f,
            stiffness = 260f,
        ),
        label = "discover_timeline_window",
    )

    val displayStartMs = if (maxStartMs > 0L) {
        (animatedStartFraction * maxStartMs).toLong().coerceIn(0L, maxStartMs)
    } else 0L
    val displayEndMs = (displayStartMs + minOf(clipMs, effectiveDurationMs)).coerceAtMost(
        effectiveDurationMs.coerceAtLeast(clipMs)
    )

    val windowFraction = if (effectiveDurationMs > 0L) {
        (clipMs.toFloat() / effectiveDurationMs.toFloat()).coerceIn(0.08f, 1f)
    } else 1f

    val bestStartFraction = if (effectiveDurationMs > 0L && preview.bestPartRange != null) {
        (preview.bestPartRange.first.toFloat() / effectiveDurationMs.toFloat()).coerceIn(0f, 1f)
    } else null
    val bestEndFraction = if (effectiveDurationMs > 0L && preview.bestPartRange != null) {
        (preview.bestPartRange.last.toFloat() / effectiveDurationMs.toFloat()).coerceIn(0f, 1f)
    } else null

    val waveformBars = remember(track.videoId, preview.heatmap) {
        discoveryTimelineBars(68, preview.heatmap)
    }

    val canEdit = preview.activeRange != null && !preview.failed && effectiveDurationMs > 0L
    val statusText = when {
        preview.failed -> "Preview unavailable"
        !canEdit -> "Finding best part…"
        isDragging || preview.isCustomRange -> "Custom clip"
        else -> bestPartLabel(preview.bestPartSource)
    }

    BackHandler(onBack = onBack)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xE6000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onBack,
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(PureBlack)
                .border(1.dp, BorderHairline, RoundedCornerShape(24.dp))
                .verticalScroll(rememberScrollState())
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(horizontal = 18.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Popup header with Back arrow returning to Preferences.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(
                            role = androidx.compose.ui.semantics.Role.Button,
                            onClickLabel = "Back to preferences",
                            onClick = {
                                ObsidianHaptics.perform(view, HapticProfile.TAP)
                                onBack()
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(SurfaceRaised)
                            .border(0.75.dp, BorderHairline, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back to preferences",
                            tint = TextPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    "Timeline",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(SurfaceRaised)
                        .border(0.75.dp, BorderHairline, CircleShape)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        "${clipSeconds}s",
                        color = TextSecondary,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    )
                }
                Spacer(Modifier.width(8.dp))
                IconButton(
                    onClick = {
                        ObsidianHaptics.perform(view, HapticProfile.TAP)
                        onOpenInstagramStory()
                    },
                    enabled = canEdit,
                    modifier = Modifier
                        .size(36.dp)
                        .semantics { contentDescription = "Share to Instagram Story" }
                        .clip(CircleShape)
                        .background(SurfaceRaised)
                        .border(0.75.dp, BorderHairline, CircleShape),
                ) {
                    InstagramLogoGlyph(
                        tint = if (canEdit) TextPrimary else TextMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Active track header + matte play/pause control.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(SurfaceRaised)
                    .border(0.75.dp, BorderHairline, RoundedCornerShape(16.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AsyncImage(
                    model = artModel ?: track.thumbnailUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceActive),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        track.title,
                        color = TextPrimary,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        track.artist,
                        color = TextSecondary,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                IconButton(
                    onClick = preview.toggle,
                    enabled = preview.available,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(SurfaceActive)
                        .border(0.75.dp, BorderStrong, CircleShape),
                ) {
                    Icon(
                        imageVector = if (preview.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (preview.playing) "Pause preview" else "Play preview",
                        tint = if (preview.available) TextPrimary else TextMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // Clip length selector: 5, 10, 15, 30 seconds in a minimal monochrome segmented pill.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Clip length",
                    color = TextSecondary,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(CircleShape)
                        .background(SurfaceRaised)
                        .border(0.75.dp, BorderHairline, CircleShape)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    DISCOVERY_CLIP_DURATIONS_SEC.forEach { seconds ->
                        val active = clipSeconds == seconds
                        val fits = effectiveDurationMs <= 0L || effectiveDurationMs >= seconds * 1_000L
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(36.dp)
                                .semantics { this.selected = active }
                                .clip(CircleShape)
                                .background(if (active) TextPrimary else Color.Transparent)
                                .clickable(enabled = fits && !active, role = Role.RadioButton) {
                                    ObsidianHaptics.perform(view, HapticProfile.TAP)
                                    preview.applyDuration(seconds)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "${seconds}s",
                                color = when {
                                    active -> PureBlack
                                    fits -> TextSecondary
                                    else -> Color(0xFF424242)
                                },
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }

            // Trimmer readout & monochrome waveform.
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        statusText,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                        color = if (canEdit && !isDragging && !preview.isCustomRange) TextPrimary else TextSecondary,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (effectiveDurationMs > 0L) {
                            "${formatDiscoveryClock(displayStartMs)} – ${formatDiscoveryClock(displayEndMs)}"
                        } else {
                            "Loading…"
                        },
                        color = TextPrimary,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(74.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(SurfaceScrubber)
                        .border(0.75.dp, BorderHairline, RoundedCornerShape(14.dp))
                        .padding(horizontal = 8.dp, vertical = 10.dp)
                        .semantics {
                            contentDescription = "Clip start"
                            stateDescription = formatDiscoveryClock(displayStartMs)
                            if (canEdit && maxStartMs > 0L) {
                                progressBarRangeInfo = ProgressBarRangeInfo(displayStartMs.toFloat(), 0f..maxStartMs.toFloat())
                                setProgress { ms ->
                                    preview.previewWindow(ms.toLong().coerceIn(0L, maxStartMs), true)
                                    true
                                }
                            }
                        }
                        .pointerInput(track.videoId, maxStartMs, windowFraction, canEdit) {
                            if (!canEdit || maxStartMs <= 0L) return@pointerInput
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val totalW = size.width.toFloat().coerceAtLeast(1f)
                                val winW = (totalW * windowFraction).coerceAtLeast(32.dp.toPx()).coerceAtMost(totalW)
                                val travelW = (totalW - winW).coerceAtLeast(1f)
                                val currentLeft = animatedStartFraction * travelW
                                val insideWindow = down.position.x in (currentLeft - 12.dp.toPx())..(currentLeft + winW + 12.dp.toPx())
                                val grabOffset = if (insideWindow) down.position.x - currentLeft else winW / 2f
                                isDragging = true
                                dragStartFraction = ((down.position.x - grabOffset) / travelW).coerceIn(0f, 1f)
                                down.consume()
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) {
                                            val chosenStart = (dragStartFraction * maxStartMs).toLong().coerceIn(0L, maxStartMs)
                                            pendingStartMs = chosenStart
                                            isDragging = false
                                            ObsidianHaptics.perform(view, HapticProfile.CONFIRM)
                                            preview.previewWindow(chosenStart, true)
                                            break
                                        }
                                        change.consume()
                                        dragStartFraction = ((change.position.x - grabOffset) / travelW).coerceIn(0f, 1f)
                                    }
                                } finally {
                                    isDragging = false
                                }
                            }
                        },
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val playFraction = if (isDragging) 0f else (preview.position.longValue.toFloat() /
                            clipMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
                        val width = size.width
                        val height = size.height
                        val barCount = waveformBars.size.coerceAtLeast(1)
                        val step = width / barCount.toFloat()
                        val barWidth = (step * 0.56f).coerceIn(2f, 5.dp.toPx())
                        val centerY = height * 0.46f
                        val maxBarH = height * 0.70f
                        val winW = (width * windowFraction).coerceAtLeast(32.dp.toPx()).coerceAtMost(width)
                        val travelW = (width - winW).coerceAtLeast(0f)
                        val winLeft = travelW * animatedStartFraction.coerceIn(0f, 1f)
                        val winRight = winLeft + winW
                        val playheadX = winLeft + winW * playFraction

                        // Neutral monochrome best-part underline marker along the bottom edge.
                        if (bestStartFraction != null && bestEndFraction != null) {
                            val bLeft = (width * bestStartFraction).coerceIn(0f, (width - 8f).coerceAtLeast(0f))
                            val bRight = (width * bestEndFraction).coerceIn((bLeft + 8f).coerceAtMost(width), width)
                            drawRoundRect(
                                color = if (!preview.isCustomRange) TextPrimary else BestMarkerInactive,
                                topLeft = Offset(bLeft, height - 3.dp.toPx()),
                                size = Size((bRight - bLeft).coerceAtLeast(6f), 2.5.dp.toPx()),
                                cornerRadius = CornerRadius(2.dp.toPx()),
                            )
                        }

                        // Solid matte charcoal window fill beneath bars.
                        drawRoundRect(
                            color = ScrubberWindowFill,
                            topLeft = Offset(winLeft, 0f),
                            size = Size(winW, height - 7.dp.toPx()),
                            cornerRadius = CornerRadius(8.dp.toPx()),
                        )

                        waveformBars.forEachIndexed { idx, amp ->
                            val xCenter = idx * step + step / 2f
                            val barH = (maxBarH * amp).coerceAtLeast(6f)
                            val inWindow = xCenter in winLeft..winRight
                            val color = when {
                                !inWindow -> BarOutside
                                xCenter <= playheadX -> TextPrimary
                                else -> BarAhead
                            }
                            drawRoundRect(
                                color = color,
                                topLeft = Offset(xCenter - barWidth / 2f, centerY - barH / 2f),
                                size = Size(barWidth, barH),
                                cornerRadius = CornerRadius(barWidth / 2f),
                            )
                        }

                        val frameH = height - 7.dp.toPx()
                        val strokeW = 1.75.dp.toPx()
                        drawRoundRect(
                            color = TextPrimary,
                            topLeft = Offset(winLeft, 0f),
                            size = Size(winW, frameH),
                            cornerRadius = CornerRadius(8.dp.toPx()),
                            style = Stroke(width = strokeW),
                        )
                        val gripW = 3.5.dp.toPx()
                        val gripH = frameH * 0.42f
                        val gripY = (frameH - gripH) / 2f
                        drawRoundRect(
                            color = TextPrimary,
                            topLeft = Offset(winLeft - 1f, gripY),
                            size = Size(gripW, gripH),
                            cornerRadius = CornerRadius(2.dp.toPx()),
                        )
                        drawRoundRect(
                            color = TextPrimary,
                            topLeft = Offset(winRight - gripW + 1f, gripY),
                            size = Size(gripW, gripH),
                            cornerRadius = CornerRadius(2.dp.toPx()),
                        )
                    }
                }

                // Track endpoints + Reset timeline button (snaps back to best part).
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "0:00",
                        color = TextMuted,
                        style = MaterialTheme.typography.labelSmall,
                    )
                    TextButton(
                        onClick = {
                            ObsidianHaptics.perform(view, HapticProfile.CONFIRM)
                            onResetTimeline()
                        },
                        enabled = canEdit,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier
                            .height(34.dp)
                            .clip(CircleShape)
                            .background(if (preview.isCustomRange) SurfaceActive else SurfaceRaised)
                            .border(
                                width = 0.75.dp,
                                color = if (preview.isCustomRange) BorderStrong else BorderHairline,
                                shape = CircleShape,
                            ),
                    ) {
                        Icon(
                            Icons.Rounded.RestartAlt,
                            contentDescription = null,
                            tint = if (preview.isCustomRange) TextPrimary else TextSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "Reset timeline",
                            color = if (preview.isCustomRange) TextPrimary else TextSecondary,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                        )
                    }
                    Text(
                        if (effectiveDurationMs > 0L) formatDiscoveryClock(effectiveDurationMs) else "--:--",
                        color = TextMuted,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }

            Button(
                onClick = onBack,
                shape = CircleShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = TextPrimary,
                    contentColor = PureBlack,
                ),
            ) {
                Text("Done", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold))
            }
        }
    }
}
