package com.varun.obsidian.features.profile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.varun.obsidian.R
import com.varun.obsidian.core.components.ObsidianDialog
import com.varun.obsidian.core.components.ObsidianSwitch
import com.varun.obsidian.core.social.discord.DiscordConnectionState
import com.varun.obsidian.core.social.discord.DiscordRpcManager
import com.varun.obsidian.core.social.discord.DiscordRpcPayloadBuilder
import com.varun.obsidian.core.social.listentogether.ListenTogetherManager
import com.varun.obsidian.theme.ObsidianChrome

private val DiscordBlurple = Color(0xFF5865F2)

private enum class SocialSectionTab(val label: String) {
    DISCORD("Discord"),
    LISTEN_TOGETHER("Listen Together"),
}

@Composable
internal fun SocialSettingsContent(
    discordRpcManager: DiscordRpcManager,
    listenTogetherManager: ListenTogetherManager,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val account by discordRpcManager.account.collectAsStateWithLifecycle()
    val config by discordRpcManager.config.collectAsStateWithLifecycle()
    val connState by discordRpcManager.connectionState.collectAsStateWithLifecycle()
    val nowPlaying by discordRpcManager.nowPlaying.collectAsStateWithLifecycle()
    val deepLinkCode by listenTogetherManager.incomingDeepLinkCode.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableStateOf(SocialSectionTab.DISCORD) }
    var showDisconnectDialog by remember { mutableStateOf(false) }

    LaunchedEffect(deepLinkCode) {
        if (deepLinkCode != null) {
            selectedTab = SocialSectionTab.LISTEN_TOGETHER
            listenTogetherManager.consumeIncomingDeepLinkCode()
        }
    }

    LaunchedEffect(discordRpcManager) {
        discordRpcManager.authMessages.collect { msg ->
            onShowMessage(msg)
        }
    }

    val mutedInk = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54))
    val cardBg = ObsidianChrome.neutral(Color(0xFF141417), Color(0xFFEDE8DF))
    val statusColor = when (connState) {
        is DiscordConnectionState.LinkedEchoed,
        is DiscordConnectionState.Connected,
        is DiscordConnectionState.AcceptedNoEcho -> Color(0xFF22C55E)
        is DiscordConnectionState.Connecting,
        is DiscordConnectionState.WaitingForBrowser -> Color(0xFFF59E0B)
        is DiscordConnectionState.Error -> Color(0xFFEF4444)
        is DiscordConnectionState.Disconnected -> if (account != null && config.enabled) mutedInk else Color(0xFF6B7280)
    }
    val hasLinkedGrant = remember(account, connState, config) { discordRpcManager.hasLinkedGrant }
    val hasPresencePermission = remember(account, connState, config) { discordRpcManager.hasPresencePermission }
    val statusLabel = when (val s = connState) {
        is DiscordConnectionState.Connected,
        is DiscordConnectionState.LinkedEchoed,
        is DiscordConnectionState.AcceptedNoEcho -> ""
        is DiscordConnectionState.Connecting -> "Connecting…"
        is DiscordConnectionState.WaitingForBrowser -> "Finish authorizing in browser…"
        is DiscordConnectionState.Error -> s.message
        is DiscordConnectionState.Disconnected -> when {
            account == null -> "Not connected"
            !discordRpcManager.sdkSupported -> "Rich Presence unavailable on this device"
            !hasLinkedGrant -> "Authorize Rich Presence to share songs"
            !config.enabled -> "Paused"
            else -> "Ready — play a song to show on Discord"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Two-section switcher: Discord | Listen Together (RTL-safe Row)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(cardBg)
                .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SocialSectionTab.entries.forEach { tab ->
                val isSelected = selectedTab == tab
                val bgColor by animateColorAsState(
                    targetValue = if (isSelected) ObsidianChrome.ink else Color.Transparent,
                    label = "social_tab_bg",
                )
                val fgColor by animateColorAsState(
                    targetValue = if (isSelected) ObsidianChrome.background else mutedInk,
                    label = "social_tab_fg",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(bgColor)
                        .clickable { selectedTab = tab },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            fontSize = 13.5.sp,
                        ),
                        color = fgColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Crossfade(
            targetState = selectedTab,
            label = "social_section_crossfade",
        ) { tab ->
            when (tab) {
                SocialSectionTab.LISTEN_TOGETHER -> {
                    ListenTogetherSection(
                        manager = listenTogetherManager,
                        onShowMessage = onShowMessage,
                    )
                }
                SocialSectionTab.DISCORD -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
        // Discord Account Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(cardBg)
                .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.08f), RoundedCornerShape(20.dp))
                .padding(16.dp),
        ) {
            if (account != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.size(48.dp)) {
                        if (account!!.avatarUrl.isNotBlank()) {
                            AsyncImage(
                                model = account!!.avatarUrl,
                                contentDescription = account!!.displayName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape),
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .background(DiscordBlurple.copy(alpha = 0.22f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                DiscordLogoGlyph(tint = DiscordBlurple, eyeColor = cardBg, modifier = Modifier.size(24.dp))
                            }
                        }
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .align(Alignment.BottomEnd)
                                .clip(CircleShape)
                                .background(cardBg)
                                .padding(2.dp)
                                .clip(CircleShape)
                                .background(statusColor),
                        )
                    }

                    Spacer(Modifier.width(14.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = account!!.displayName,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                            ),
                            color = ObsidianChrome.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        if (statusLabel.isNotBlank()) {
                            Text(
                                text = statusLabel,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 12.5.sp,
                                ),
                                color = if (connState is DiscordConnectionState.Error) Color(0xFFF87171) else mutedInk,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if ((connState is DiscordConnectionState.Error && (connState as DiscordConnectionState.Error).authExpired) ||
                        (!hasLinkedGrant && discordRpcManager.sdkSupported)
                    ) {
                        TextButton(
                            onClick = { discordRpcManager.startOAuthLogin(context, linkedGrant = true) },
                            enabled = connState !is DiscordConnectionState.Connecting,
                        ) {
                            Text(
                                text = if (hasLinkedGrant) "Reconnect" else "Authorize",
                                color = DiscordBlurple,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    IconButton(onClick = { showDisconnectDialog = true }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Logout,
                            contentDescription = "Disconnect Discord",
                            tint = Color(0xFFEF4444),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(DiscordBlurple.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            DiscordLogoGlyph(tint = DiscordBlurple, eyeColor = cardBg, modifier = Modifier.size(26.dp))
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Discord Rich Presence",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                ),
                                color = ObsidianChrome.ink,
                            )
                            Text(
                                text = if (connState is DiscordConnectionState.WaitingForBrowser || connState is DiscordConnectionState.Connecting || connState is DiscordConnectionState.Error) {
                                    statusLabel
                                } else {
                                    "Show what you're listening to on your Discord profile"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (connState is DiscordConnectionState.Error) Color(0xFFF87171) else mutedInk,
                            )
                        }
                    }

                    Button(
                        onClick = { discordRpcManager.startOAuthLogin(context, linkedGrant = true) },
                        enabled = connState !is DiscordConnectionState.Connecting,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = DiscordBlurple,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                    ) {
                        if (connState is DiscordConnectionState.Connecting) {
                            CircularProgressIndicator(
                                color = Color.White,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "Connecting…",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.5.sp,
                            )
                        } else {
                            Text(
                                text = "Continue with Discord",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.5.sp,
                            )
                        }
                    }
                }
            }
        }

        // Live Discord Card Preview
        DiscordPresencePreviewCard(
            title = nowPlaying?.title?.takeIf { it.isNotBlank() } ?: "Sweater Weather",
            artist = nowPlaying?.artist?.takeIf { it.isNotBlank() } ?: "The Neighbourhood",
            artworkUrl = nowPlaying?.artworkUrl?.let { com.varun.obsidian.core.social.discord.DiscordLocalActivity.publicArtwork(it) }.orEmpty(),
            isPlaying = nowPlaying?.isPlaying ?: true,
            showArtwork = config.showArtwork,
            showTimestamps = config.showTimestamps,
            showButton = config.showButtons && (nowPlaying == null || DiscordRpcPayloadBuilder.isValidYouTubeVideoId(nowPlaying?.videoId)),
        )

        // Toggles section
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(cardBg)
                .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.06f), RoundedCornerShape(20.dp)),
        ) {
            SocialToggleRow(
                icon = Icons.Rounded.Album,
                title = "Enable Rich Presence",
                subtitle = when {
                    !discordRpcManager.sdkSupported -> "Official SDK unavailable for this device/build"
                    account == null -> "Continue with Discord above to connect and share songs"
                    !hasLinkedGrant -> "Tap Authorize above to grant linked-account Rich Presence"
                    else -> "Share songs directly with your linked Discord account"
                },
                checked = config.enabled,
                enabled = config.enabled || (account != null && hasPresencePermission && hasLinkedGrant && connState !is DiscordConnectionState.WaitingForBrowser && connState !is DiscordConnectionState.Connecting),
                onCheckedChange = { discordRpcManager.setEnabled(it) },
            )
            AnimatedVisibility(
                visible = account != null && config.enabled && hasPresencePermission,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column {
                    HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 16.dp))
                    SocialToggleRow(
                        icon = Icons.Rounded.Image,
                        title = "Show album artwork",
                        subtitle = "Uses public cover artwork only; app icon otherwise",
                        checked = config.showArtwork,
                        onCheckedChange = { enabled ->
                            discordRpcManager.updateDisplayConfig { it.copy(showArtwork = enabled) }
                        },
                    )
                    HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 16.dp))
                    SocialToggleRow(
                        icon = Icons.Rounded.Schedule,
                        title = "Show playback timer",
                        subtitle = "Live progress bar on Discord",
                        checked = config.showTimestamps,
                        onCheckedChange = { enabled ->
                            discordRpcManager.updateDisplayConfig { it.copy(showTimestamps = enabled) }
                        },
                    )
                    HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 16.dp))
                    SocialToggleRow(
                        icon = Icons.Rounded.Link,
                        title = "Show Obsidian button",
                        subtitle = "Adds a \"Listen on Obsidian\" link",
                        checked = config.showButtons,
                        onCheckedChange = { enabled ->
                            discordRpcManager.updateDisplayConfig { it.copy(showButtons = enabled) }
                        },
                    )
                    HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 16.dp))
                    SocialToggleRow(
                        icon = Icons.Rounded.PauseCircleOutline,
                        title = "Show while paused",
                        subtitle = "Keep track visible when playback pauses",
                        checked = config.showWhenPaused,
                        onCheckedChange = { enabled ->
                            discordRpcManager.updateDisplayConfig { it.copy(showWhenPaused = enabled) }
                        },
                    )
                }
            }
        }

        // Honest privacy notice
        Text(
            text = "Continue with Discord requests both account sign-in and linked-account Rich Presence permission in one step. Disable sharing or disconnect your account at any time. Discord activity visibility settings apply.",
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
            color = mutedInk.copy(alpha = 0.85f),
            modifier = Modifier.padding(horizontal = 4.dp),
        )
                    }
                }
            }
        }
    }

    if (showDisconnectDialog) {
        ObsidianDialog(
            useLightThemePalette = true,
            onDismissRequest = { showDisconnectDialog = false },
            containerColor = Color.Black,
            borderColor = Color.White.copy(alpha = 0.10f),
            title = "Disconnect Discord?",
            confirmText = "Disconnect",
            dismissText = "Cancel",
            onConfirm = {
                discordRpcManager.disconnectAndLogout()
                showDisconnectDialog = false
                onShowMessage("Discord disconnected.")
            },
            content = {
                Text(
                    text = "Your Discord OAuth session will be removed from this device and Obsidian will request that Discord clear your listening status.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ObsidianChrome.neutral(Color(0xFF9CA3AF), Color(0xFF5F5B54)),
                )
            },
        )
    }
}

@Composable
private fun DiscordPresencePreviewCard(
    title: String,
    artist: String,
    artworkUrl: String,
    isPlaying: Boolean,
    showArtwork: Boolean,
    showTimestamps: Boolean,
    showButton: Boolean,
) {
    val bg = ObsidianChrome.neutral(Color(0xFF111214), Color(0xFFE7E2D8))
    val muted = ObsidianChrome.neutral(Color(0xFFB5BAC1), Color(0xFF5F5B54))
    val buttonBg = ObsidianChrome.neutral(Color(0xFF4E5058), Color(0xFFD5CFC4))

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.08f), RoundedCornerShape(18.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "LISTENING TO OBSIDIAN MUSIC",
            color = muted,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.6.sp,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(62.dp)) {
                if (showArtwork && artworkUrl.isNotBlank()) {
                    AsyncImage(
                        model = artworkUrl,
                        contentDescription = title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(10.dp)),
                    )
                } else {
                    Image(
                        painter = painterResource(id = R.drawable.ic_notification),
                        contentDescription = "Obsidian Music",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF1E1F22)),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    color = ObsidianChrome.ink,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (isPlaying) artist else "Paused · $artist",
                    color = muted,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (showTimestamps && isPlaying) {
                    Spacer(Modifier.height(4.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.5.dp)
                            .clip(CircleShape)
                            .background(ObsidianChrome.ink.copy(alpha = 0.16f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.42f)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .background(ObsidianChrome.ink),
                        )
                    }
                }
            }
        }
        if (showButton) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(buttonBg),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Listen on Obsidian",
                    color = ObsidianChrome.neutral(Color.White, Color(0xFF1E1F22)),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun SocialToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) ObsidianChrome.ink else ObsidianChrome.ink.copy(alpha = 0.35f),
            modifier = Modifier.size(21.dp),
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                ),
                color = if (enabled) ObsidianChrome.ink else ObsidianChrome.ink.copy(alpha = 0.45f),
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        ObsidianSwitch(
            checked = checked,
            onCheckedChange = { if (enabled) onCheckedChange(it) },
            activeColor = ObsidianChrome.ink,
        )
    }
}

@Composable
private fun DiscordLogoGlyph(tint: Color, eyeColor: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.80f, h * 0.22f)
            cubicTo(w * 0.72f, h * 0.18f, w * 0.64f, h * 0.16f, w * 0.56f, h * 0.15f)
            lineTo(w * 0.54f, h * 0.20f)
            cubicTo(w * 0.51f, h * 0.195f, w * 0.49f, h * 0.195f, w * 0.46f, h * 0.20f)
            lineTo(w * 0.44f, h * 0.15f)
            cubicTo(w * 0.36f, h * 0.16f, w * 0.28f, h * 0.18f, w * 0.20f, h * 0.22f)
            cubicTo(w * 0.08f, h * 0.40f, w * 0.05f, h * 0.57f, w * 0.06f, h * 0.74f)
            cubicTo(w * 0.16f, h * 0.81f, w * 0.26f, h * 0.85f, w * 0.35f, h * 0.87f)
            lineTo(w * 0.40f, h * 0.79f)
            cubicTo(w * 0.36f, h * 0.77f, w * 0.33f, h * 0.76f, w * 0.30f, h * 0.74f)
            lineTo(w * 0.32f, h * 0.72f)
            cubicTo(w * 0.44f, h * 0.78f, w * 0.56f, h * 0.78f, w * 0.68f, h * 0.72f)
            lineTo(w * 0.70f, h * 0.74f)
            cubicTo(w * 0.67f, h * 0.76f, w * 0.64f, h * 0.77f, w * 0.60f, h * 0.79f)
            lineTo(w * 0.65f, h * 0.87f)
            cubicTo(w * 0.74f, h * 0.85f, w * 0.84f, h * 0.81f, w * 0.94f, h * 0.74f)
            cubicTo(w * 0.96f, h * 0.55f, w * 0.91f, h * 0.38f, w * 0.80f, h * 0.22f)
            close()
        }
        drawPath(path, color = tint)
        drawRoundRect(
            color = eyeColor,
            topLeft = Offset(w * 0.30f, h * 0.46f),
            size = Size(w * 0.14f, h * 0.18f),
            cornerRadius = CornerRadius(w * 0.07f, w * 0.07f),
        )
        drawRoundRect(
            color = eyeColor,
            topLeft = Offset(w * 0.56f, h * 0.46f),
            size = Size(w * 0.14f, h * 0.18f),
            cornerRadius = CornerRadius(w * 0.07f, w * 0.07f),
        )
    }
}
