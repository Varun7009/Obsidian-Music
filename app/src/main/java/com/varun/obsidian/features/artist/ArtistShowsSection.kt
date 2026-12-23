package com.varun.obsidian.features.artist

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ConfirmationNumber
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.varun.obsidian.core.components.obsidianClickable
import com.varun.obsidian.core.components.pressableScale
import com.varun.obsidian.core.shows.ArtistShow
import com.varun.obsidian.core.shows.ArtistShowsResult
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.theme.ObsidianChrome
import com.varun.obsidian.theme.SectionHeadingFontFamily
import kotlin.math.roundToInt

private val CardCornerDp = 16.dp
private val CardWidthDp = 212.dp
private val CardImageHeightDp = 124.dp
private val ExpandedCornerDp = 22.dp
private val ExpandedImageHeightDp = 204.dp

/**
 * Horizontal carousel of live upcoming / recent artist shows at the bottom of the Artist page.
 */
@Composable
fun ArtistShowsSection(
    showsResult: ArtistShowsResult,
    fallbackArtistImageUrl: String,
    accentColor: Color,
    hiddenShowId: String?,
    rootCoordinates: LayoutCoordinates?,
    onShowSelected: (ArtistShow, Rect?) -> Unit,
    modifier: Modifier = Modifier
) {
    if (showsResult.shows.isEmpty()) return

    val context = LocalContext.current
    val performHaptic = com.varun.obsidian.core.components.rememberObsidianHaptics()
    val heading = "Upcoming Shows"
    val light = ObsidianChrome.lightMode

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = if (light) 16.dp else 18.dp, end = if (light) 16.dp else 18.dp, top = 6.dp, bottom = if (light) 8.dp else 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = heading,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontFamily = SectionHeadingFontFamily,
                    fontWeight = if (light) FontWeight.SemiBold else FontWeight.Bold
                ),
                color = if (light) ObsidianChrome.lightInk else Color.White
            )
            if (!showsResult.artistUrl.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .then(if (light) Modifier.heightIn(min = 48.dp) else Modifier)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            performHaptic(com.varun.obsidian.core.components.HapticProfile.TAP)
                            openExternalUrl(context, showsResult.artistUrl)
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "${showsResult.shows.size} ${if (showsResult.shows.size == 1) "date" else "dates"}",
                        style = MaterialTheme.typography.labelLarge,
                        color = accentColor
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = "View full tour",
                        tint = accentColor,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = if (light) 16.dp else 18.dp),
            horizontalArrangement = Arrangement.spacedBy(if (light) 8.dp else 12.dp)
        ) {
            items(showsResult.shows, key = { it.id }) { show ->
                ArtistShowCard(
                    show = show,
                    fallbackArtistImageUrl = fallbackArtistImageUrl,
                    accentColor = accentColor,
                    isHiddenForMorph = hiddenShowId == show.id,
                    rootCoordinates = rootCoordinates,
                    onClick = { bounds -> onShowSelected(show, bounds) }
                )
            }
        }
    }
}

@Composable
private fun ArtistShowCard(
    show: ArtistShow,
    fallbackArtistImageUrl: String,
    accentColor: Color,
    isHiddenForMorph: Boolean,
    rootCoordinates: LayoutCoordinates?,
    onClick: (Rect?) -> Unit
) {
    val light = ObsidianChrome.lightMode
    val performHaptic = com.varun.obsidian.core.components.rememberObsidianHaptics()
    var cardCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    Column(
        modifier = Modifier
            .width(if (light) 184.dp else CardWidthDp)
            .onGloballyPositioned { coords -> cardCoords = coords }
            .graphicsLayer { alpha = if (isHiddenForMorph) 0f else 1f }
            .clip(RoundedCornerShape(CardCornerDp))
            .background(if (light) ObsidianChrome.lightRaised else Color.White.copy(alpha = 0.06f))
            .border(1.dp, if (light) Color.Black.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.11f), RoundedCornerShape(CardCornerDp))
            .pressableScale(pressedScale = 0.96f, hapticsEnabled = false)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    performHaptic(com.varun.obsidian.core.components.HapticProfile.CONFIRM)
                    val coords = cardCoords?.takeIf { it.isAttached }
                    val root = rootCoordinates?.takeIf { it.isAttached }
                    val bounds = when {
                        coords != null && root != null -> root.localBoundingBoxOf(coords, clipBounds = false)
                        coords != null -> coords.boundsInRoot()
                        else -> null
                    }
                    onClick(bounds)
                }
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (light) 96.dp else CardImageHeightDp)
        ) {
            ShowArtworkImage(
                primaryUrl = show.imageUrl,
                fallbackUrl = fallbackArtistImageUrl,
                contentDescription = show.title,
                modifier = Modifier.fillMaxSize()
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Black.copy(alpha = 0.12f),
                            0.55f to Color.Transparent,
                            1.0f to Color.Black.copy(alpha = 0.72f)
                        )
                    )
            )

            // Compact calendar badge top-left
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black.copy(alpha = 0.68f))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            ) {
                Text(
                    text = show.badgeMonth,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp
                    ),
                    color = if (light) Color.White else accentColor
                )
                Text(
                    text = show.badgeDay,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.ExtraBold
                    ),
                    color = Color.White
                )
            }

            // Status pill bottom-left over gradient scrim
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            show.isCancelledOrPostponed -> Color(0xFFB71C1C).copy(alpha = 0.85f)
                            show.isUpcoming -> accentColor.copy(alpha = 0.24f)
                            else -> Color.White.copy(alpha = 0.14f)
                        }
                    )
                    .border(
                        width = 0.75.dp,
                        color = if (show.isUpcoming && !show.isCancelledOrPostponed) {
                            accentColor.copy(alpha = 0.55f)
                        } else {
                            Color.White.copy(alpha = 0.20f)
                        },
                        shape = CircleShape
                    )
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = show.statusLabel,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = Color.White
                )
            }
        }

        // WHEN + WHERE metadata footer cleanly below image
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = if (light) 8.dp else 11.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            // WHEN
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.CalendarMonth,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = if (show.formattedTime != null) {
                        "${show.formattedShortDate} · ${show.formattedTime}"
                    } else {
                        show.formattedShortDate
                    },
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (light) ObsidianChrome.lightInk else Color.White.copy(alpha = 0.94f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // WHERE
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.LocationOn,
                    contentDescription = null,
                    tint = if (light) ObsidianChrome.lightMuted else Color.White.copy(alpha = 0.65f),
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(13.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = show.venueName,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (light) ObsidianChrome.lightInk else Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val placeLine = listOfNotNull(
                        show.city.takeIf { it.isNotEmpty() },
                        show.country
                    ).joinToString(", ").ifEmpty { show.title }
                    Text(
                        text = placeLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (light) ObsidianChrome.lightMuted else Color.White.copy(alpha = 0.66f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Floating bounds-aware morph overlay transforming a tapped [ArtistShow] card directly
 * into a detailed rounded rectangle sheet and reversing back on dismissal.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ArtistShowMorphOverlay(
    show: ArtistShow?,
    sourceBounds: Rect?,
    isExpanded: Boolean,
    fallbackArtistImageUrl: String,
    accentColor: Color,
    backgroundColor: Color,
    onDismissRequest: () -> Unit,
    onCollapseFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    var latchedShow by remember { mutableStateOf<ArtistShow?>(null) }
    var latchedBounds by remember { mutableStateOf<Rect?>(null) }
    val progress = remember { Animatable(0f) }
    val performHaptic = com.varun.obsidian.core.components.rememberObsidianHaptics()
    val context = LocalContext.current

    LaunchedEffect(show?.id, isExpanded) {
        if (show != null && isExpanded) {
            latchedShow = show
            latchedBounds = sourceBounds
            progress.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.84f,
                    stiffness = Spring.StiffnessMediumLow
                )
            )
        } else if (latchedShow != null) {
            progress.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = 0.90f,
                    stiffness = Spring.StiffnessMediumLow
                )
            )
            latchedShow = null
            latchedBounds = null
            onCollapseFinished()
        }
    }

    val activeShow = latchedShow ?: return
    val p = progress.value.coerceIn(0f, 1f)

    BackHandler(enabled = isExpanded) {
        performHaptic(com.varun.obsidian.core.components.HapticProfile.TAP)
        onDismissRequest()
    }

    val surfaceBg = remember(backgroundColor) {
        backgroundColor.copy(alpha = 0.42f).compositeOver(Color(0xFF111216))
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val containerW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val containerH = constraints.maxHeight.toFloat().coerceAtLeast(1f)

        val targetW = with(density) {
            minOf(containerW - 32.dp.toPx(), 430.dp.toPx()).coerceAtLeast(220.dp.toPx().coerceAtMost(containerW))
        }
        val targetH = with(density) {
            minOf(containerH * 0.84f, 560.dp.toPx(), (containerH - 24.dp.toPx()).coerceAtLeast(200.dp.toPx()))
        }
        val targetLeft = (containerW - targetW) / 2f
        val targetTop = (containerH - targetH) / 2f

        val startW = with(density) { latchedBounds?.width ?: CardWidthDp.toPx() }
        val startH = with(density) { latchedBounds?.height ?: (CardImageHeightDp + 94.dp).toPx() }
        val startLeft = latchedBounds?.left ?: ((containerW - startW) / 2f)
        val startTop = latchedBounds?.top ?: ((containerH - startH) / 2f)

        val currentLeft = lerp(startLeft, targetLeft, p)
        val currentTop = lerp(startTop, targetTop, p)
        val currentW = lerp(startW, targetW, p).coerceAtLeast(1f)
        val currentH = lerp(startH, targetH, p).coerceAtLeast(1f)
        val currentCornerDp = lerp(CardCornerDp.value, ExpandedCornerDp.value, p).dp
        val currentImageHeightDp = lerp(CardImageHeightDp.value, ExpandedImageHeightDp.value, p).dp

        val previewAlpha = (1f - (p * 3.4f)).coerceIn(0f, 1f)
        val detailAlpha = ((p - 0.18f) / 0.52f).coerceIn(0f, 1f)

        // Dimmed backdrop scrim
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.74f * p))
                .pointerInput(isExpanded) {
                    detectTapGestures {
                        if (isExpanded) {
                            performHaptic(com.varun.obsidian.core.components.HapticProfile.TAP)
                            onDismissRequest()
                        }
                    }
                }
                .pointerInput(isExpanded) {
                    detectVerticalDragGestures { change, _ ->
                        change.consume()
                    }
                }
        )

        // Morphing Rounded Rectangle Container
        val shape = RoundedCornerShape(currentCornerDp)
        Column(
            modifier = Modifier
                .offset { IntOffset(currentLeft.roundToInt(), currentTop.roundToInt()) }
                .size(
                    width = with(density) { currentW.toDp() },
                    height = with(density) { currentH.toDp() }
                )
                .graphicsLayer {
                    shadowElevation = (26.dp.toPx() * p)
                    this.shape = shape
                    this.clip = true
                }
                .background(surfaceBg, shape)
                .border(1.dp, Color.White.copy(alpha = 0.14f), shape)
                .pointerInput(Unit) { detectTapGestures { } }
        ) {
            // Morphing top banner artwork
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(currentImageHeightDp)
            ) {
                ShowArtworkImage(
                    primaryUrl = activeShow.imageUrl,
                    fallbackUrl = fallbackArtistImageUrl,
                    contentDescription = activeShow.title,
                    modifier = Modifier.fillMaxSize()
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color.Black.copy(alpha = 0.25f),
                                0.55f to Color.Transparent,
                                1.0f to surfaceBg
                            )
                        )
                )

                // Top-left status badge inside expanded modal
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(14.dp)
                        .graphicsLayer { alpha = detailAlpha }
                        .clip(CircleShape)
                        .background(
                            when {
                                activeShow.isCancelledOrPostponed -> Color(0xFFB71C1C).copy(alpha = 0.88f)
                                activeShow.isUpcoming -> accentColor.copy(alpha = 0.26f)
                                else -> Color.Black.copy(alpha = 0.62f)
                            }
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                        .padding(horizontal = 11.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = activeShow.statusLabel.uppercase(),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.7.sp
                        ),
                        color = Color.White
                    )
                }

                // Top-right close button
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp)
                        .size(34.dp)
                        .graphicsLayer { alpha = detailAlpha }
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.56f))
                        .border(1.dp, Color.White.copy(alpha = 0.20f), CircleShape)
                        .obsidianClickable {
                            performHaptic(com.varun.obsidian.core.components.HapticProfile.TAP)
                            onDismissRequest()
                        }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close show details",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Body area crossfades cleanly between compact card footer and full details
            Box(
                contentAlignment = Alignment.TopCenter,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                if (previewAlpha > 0.01f) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .graphicsLayer { alpha = previewAlpha },
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = activeShow.formattedShortDate,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = accentColor,
                            maxLines = 1
                        )
                        Text(
                            text = activeShow.venueName,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (detailAlpha > 0.01f) {
                    val scrollState = rememberScrollState()
                    val targetWidthDp = with(density) { targetW.toDp() }
                    Column(
                        modifier = Modifier
                            .requiredWidth(targetWidthDp)
                            .fillMaxHeight()
                            .verticalScroll(scrollState)
                            .padding(horizontal = 18.dp)
                            .padding(top = 4.dp, bottom = 18.dp)
                            .graphicsLayer {
                                val settleScale = lerp(0.95f, 1f, detailAlpha)
                                scaleX = settleScale
                                scaleY = settleScale
                                alpha = detailAlpha
                                translationY = (1f - detailAlpha) * 14.dp.toPx()
                            },
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text(
                            text = activeShow.title,
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontFamily = SectionHeadingFontFamily,
                                fontWeight = FontWeight.Bold
                            ),
                            color = Color.White
                        )

                        // WHEN block
                        ShowDetailInfoRow(
                            icon = Icons.Rounded.CalendarMonth,
                            accentColor = accentColor,
                            label = "When",
                            primary = activeShow.formattedFullDateTime,
                            secondary = activeShow.endDateIso
                                ?.takeIf { it != activeShow.startDateIso.substringBefore('T') }
                                ?.let { "Ends $it" }
                        )

                        // WHERE block
                        ShowDetailInfoRow(
                            icon = Icons.Rounded.LocationOn,
                            accentColor = accentColor,
                            label = "Where",
                            primary = activeShow.venueName,
                            secondary = activeShow.fullAddress.takeIf { it != activeShow.venueName }
                        )

                        // Lineup / Performers
                        if (activeShow.lineup.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Group,
                                        contentDescription = null,
                                        tint = accentColor,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = "Lineup",
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                        color = Color.White.copy(alpha = 0.72f)
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    activeShow.lineup.forEach { performer ->
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(Color.White.copy(alpha = 0.08f))
                                                .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                        ) {
                                            Text(
                                                text = performer,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = Color.White
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Extra Description if informative
                        val desc = activeShow.description
                        if (!desc.isNullOrBlank()) {
                            Text(
                                text = desc,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.70f),
                                lineHeight = 19.sp
                            )
                        }

                        // Action Buttons
                        val actionUrl = activeShow.ticketUrl ?: activeShow.eventUrl
                        val geoUri = buildGeoUri(activeShow)
                        if (actionUrl != null || geoUri != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (actionUrl != null) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center,
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(accentColor.copy(alpha = 0.22f))
                                            .border(1.dp, accentColor.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                                            .pressableScale(pressedScale = 0.96f, hapticsEnabled = false)
                                            .obsidianClickable {
                                                openExternalUrl(context, actionUrl)
                                            }
                                            .padding(vertical = 12.dp, horizontal = 12.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.ConfirmationNumber,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(17.dp)
                                        )
                                        Spacer(Modifier.width(7.dp))
                                        Text(
                                            text = if (activeShow.isUpcoming) "Tickets & Info" else "Event Details",
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                            color = Color.White,
                                            maxLines = 1
                                        )
                                    }
                                }

                                if (geoUri != null) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Color.White.copy(alpha = 0.08f))
                                            .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(12.dp))
                                            .pressableScale(pressedScale = 0.96f, hapticsEnabled = false)
                                            .obsidianClickable {
                                                openExternalUrl(context, geoUri)
                                            }
                                            .padding(vertical = 12.dp, horizontal = 14.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Map,
                                            contentDescription = "Open venue on map",
                                            tint = Color.White,
                                            modifier = Modifier.size(17.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "Map",
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                            color = Color.White
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShowDetailInfoRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accentColor: Color,
    label: String,
    primary: String,
    secondary: String?
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .border(1.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(accentColor.copy(alpha = 0.18f))
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = accentColor,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = label.uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 10.sp,
                    letterSpacing = 0.6.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = Color.White.copy(alpha = 0.56f)
            )
            Text(
                text = primary,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White
            )
            if (!secondary.isNullOrBlank()) {
                Text(
                    text = secondary,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.72f)
                )
            }
        }
    }
}

@Composable
private fun ShowArtworkImage(
    primaryUrl: String?,
    fallbackUrl: String,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var forceFallback by remember(primaryUrl, fallbackUrl) {
        mutableStateOf(primaryUrl.isNullOrBlank())
    }
    val urlToLoad = if (forceFallback || primaryUrl.isNullOrBlank()) fallbackUrl else primaryUrl

    val model = remember(urlToLoad) {
        if (urlToLoad.isBlank()) {
            null
        } else {
            ImageRequest.Builder(context)
                .data(ArtworkUtils.getFastThumbnailUrl(urlToLoad, 720) ?: urlToLoad)
                .crossfade(true)
                .build()
        }
    }

    if (model == null) {
        Box(modifier = modifier.background(Color.White.copy(alpha = 0.08f)))
        return
    }

    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        onSuccess = { success ->
            val d = success.result.drawable
            if (d.intrinsicWidth <= 16 || d.intrinsicHeight <= 16) {
                if (!forceFallback && fallbackUrl.isNotBlank()) {
                    forceFallback = true
                }
            }
        },
        onError = {
            if (!forceFallback && fallbackUrl.isNotBlank()) {
                forceFallback = true
            }
        },
        modifier = modifier.background(Color.White.copy(alpha = 0.08f))
    )
}

private fun buildGeoUri(show: ArtistShow): String? {
    val label = Uri.encode("${show.venueName}, ${show.city}".trim(' ', ','))
    val lat = show.latitude
    val lon = show.longitude
    return when {
        lat != null && lon != null -> "geo:$lat,$lon?q=$lat,$lon($label)"
        show.venueName.isNotBlank() || show.city.isNotBlank() -> "geo:0,0?q=$label"
        else -> null
    }
}

private fun openExternalUrl(context: android.content.Context, rawUrl: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(rawUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
