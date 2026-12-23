package com.varun.obsidian.features.profile

import com.varun.obsidian.theme.obsidian
import com.varun.obsidian.theme.ObsidianChrome

import android.os.Build
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.varun.obsidian.R
import com.varun.obsidian.core.components.SwirlingLoader
import com.varun.obsidian.core.components.pressableScale
import com.varun.obsidian.core.components.tapHapticClickable
import com.varun.obsidian.core.updater.CheckResult
import com.varun.obsidian.core.updater.UpdateManager
import com.varun.obsidian.core.updater.UpdateState
import com.varun.obsidian.core.utils.animatedStatusBarsPadding
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ButtonFeedbackState {
    IDLE,
    SCANNING,
    ALREADY_LATEST,
    UPDATE_FOUND,
    CHECK_FAILED
}

@Composable
fun CheckUpdateScreen(
    onNavigateBack: () -> Unit,
    updateManager: UpdateManager
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val updateState by updateManager.updateState.collectAsStateWithLifecycle()
    val isChecking by updateManager.isChecking.collectAsStateWithLifecycle()
    val latestInfo by updateManager.latestInfo.collectAsStateWithLifecycle()

    val currentVersionName = remember {
        val name = com.varun.obsidian.BuildConfig.VERSION_NAME
        if (name.startsWith("v", ignoreCase = true)) name.substring(1) else name
    }

    val currentVersionCode = com.varun.obsidian.BuildConfig.VERSION_CODE

    var feedbackState by remember { mutableStateOf(ButtonFeedbackState.IDLE) }
    val bannerFile by updateManager.bannerManager.bannerFileFlow.collectAsStateWithLifecycle()
    val bannerTimestamp by updateManager.bannerManager.bannerTimestampFlow.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        // Automatically check for new updates and fresh banner in background on screen entry
        updateManager.checkForUpdates(currentVersionCode, postNotificationOnFound = false)
    }

    val availableInfo = (updateState as? UpdateState.UpdateAvailable)?.info
        ?: (updateState as? UpdateState.Downloaded)?.info

    val updateAvailable = availableInfo != null
    val displayedInfo = availableInfo ?: latestInfo

    val currentDateStr = remember {
        val sdf = SimpleDateFormat("d MMMM yyyy", Locale.ENGLISH)
        sdf.format(Date())
    }

    val isLandscape = androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }

    if (!isLandscape) {
    // ── PORTRAIT: FIXED 3-SECTION CONTAINER (NO FULL PAGE SCROLL) ──
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.obsidian.bgCanvas)
            .animatedStatusBarsPadding()
    ) {
        // Top Navigation Bar with Back Chevron
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .shadow(elevation = 6.dp, shape = CircleShape)
                    .clip(CircleShape)
                    .background(ObsidianChrome.primaryButton)
                    .clickable { onNavigateBack() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = ObsidianChrome.onPrimaryButton,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // ── 1. BANNER SECTION (Centered, small, shows full banner, curved edges, fixed) ──
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f) // Exact 2:1 ratio matching the 1280x640 banner
                    .clip(RoundedCornerShape(20.dp))
                    .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.12f), RoundedCornerShape(20.dp))
                    .background(Color(0xFF101116)),
                contentAlignment = Alignment.Center
            ) {
                if (bannerFile != null && bannerFile!!.exists()) {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(bannerFile)
                            .memoryCacheKey("${bannerFile!!.absolutePath}_$bannerTimestamp")
                            .diskCacheKey("${bannerFile!!.absolutePath}_$bannerTimestamp")
                            .crossfade(true)
                            .build(),
                        contentDescription = "Update Banner",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    Image(
                        painter = painterResource(id = R.drawable.update_banner_default),
                        contentDescription = "Update Banner",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        // ── 2. LAST UPDATE / WHAT'S NEW SECTION (HEADER STAYS FIXED, ONLY CONTENT SCROLLS) ──
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
        ) {
            // Fixed header title (stays as it is, non-scrollable)
            Text(
                text = if (updateAvailable) "What's New" else "Last Update",
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp
                ),
                color = ObsidianChrome.ink
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Scrollable content inside
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                FormattedChangelog(updateInfo = displayedInfo)

                Spacer(modifier = Modifier.height(16.dp))
            }
        }

        // ── 3. UPDATE INFORMATION + ADAPTIVE ACTION BUTTON (FIXED AT BOTTOM) ──
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(ObsidianChrome.background)
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp, top = 8.dp)
        ) {
            HorizontalDivider(
                color = ObsidianChrome.ink.copy(alpha = if (ObsidianChrome.lightMode) 0.21f else 0.12f),
                thickness = 0.8.dp,
                modifier = Modifier.padding(bottom = 14.dp)
            )

            Text(
                text = "Update information",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = ObsidianChrome.ink
            )

            Spacer(modifier = Modifier.height(8.dp))

            val versionDisplay = displayedInfo?.versionName ?: currentVersionName
            val buildCodeDisplay = if (displayedInfo != null) "${displayedInfo.versionCode}" else "$currentVersionCode"
            val sizeDisplay = displayedInfo?.size ?: "48.2 MB"
            val dateDisplay = displayedInfo?.releaseDate ?: currentDateStr

            InfoBullet(label = "Obsidian version", value = versionDisplay)
            InfoBullet(label = "Build code", value = buildCodeDisplay)
            InfoBullet(label = "Size", value = sizeDisplay)
            InfoBullet(label = "Update date", value = dateDisplay)

            Spacer(modifier = Modifier.height(18.dp))

            AdaptiveUpdateButton(
                updateState = updateState,
                isChecking = isChecking,
                feedbackState = feedbackState,
                onCheckClicked = {
                    coroutineScope.launch {
                        feedbackState = ButtonFeedbackState.SCANNING
                        val result = updateManager.checkForUpdates(currentVersionCode, postNotificationOnFound = false)

                        when (result) {
                            is CheckResult.UpToDate -> {
                                feedbackState = ButtonFeedbackState.ALREADY_LATEST
                                delay(2000)
                                feedbackState = ButtonFeedbackState.IDLE
                            }
                            is CheckResult.UpdateFound -> {
                                feedbackState = ButtonFeedbackState.UPDATE_FOUND
                            }
                            is CheckResult.Error -> {
                                feedbackState = ButtonFeedbackState.CHECK_FAILED
                                delay(2000)
                                feedbackState = ButtonFeedbackState.IDLE
                            }
                        }
                    }
                },
                onUpdateClicked = {
                    val info = availableInfo ?: return@AdaptiveUpdateButton
                    coroutineScope.launch {
                        updateManager.downloadAndInstallUpdate(info)
                    }
                },
                onInstallClicked = {
                    updateManager.installDownloadedApk()
                }
            )
        }
    }
    } else {
        // ── LANDSCAPE: 2-PANE BALANCED LAYOUT (Banner + Info Left, What's New Right) ──
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.obsidian.bgCanvas)
                .animatedStatusBarsPadding()
                .landscapeSafeHorizontalPadding()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .shadow(elevation = 6.dp, shape = CircleShape)
                        .clip(CircleShape)
                        .background(ObsidianChrome.primaryButton)
                        .clickable { onNavigateBack() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = ObsidianChrome.onPrimaryButton,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                // Left Pane: Banner + Update Info + Action Button
                Column(
                    modifier = Modifier
                        .weight(0.46f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 12.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(2f)
                            .clip(RoundedCornerShape(16.dp))
                            .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
                            .background(Color(0xFF101116)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (bannerFile != null && bannerFile!!.exists()) {
                            AsyncImage(
                                model = ImageRequest.Builder(context)
                                    .data(bannerFile)
                                    .memoryCacheKey("${bannerFile!!.absolutePath}_$bannerTimestamp")
                                    .diskCacheKey("${bannerFile!!.absolutePath}_$bannerTimestamp")
                                    .crossfade(true)
                                    .build(),
                                contentDescription = "Update Banner",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit
                            )
                        } else {
                            Image(
                                painter = painterResource(id = R.drawable.update_banner_default),
                                contentDescription = "Update Banner",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Column(modifier = Modifier.fillMaxWidth()) {
                        val versionDisplay = displayedInfo?.versionName ?: currentVersionName
                        val buildCodeDisplay = if (displayedInfo != null) "${displayedInfo.versionCode}" else "$currentVersionCode"
                        val sizeDisplay = displayedInfo?.size ?: "48.2 MB"
                        val dateDisplay = displayedInfo?.releaseDate ?: currentDateStr

                        InfoBullet(label = "Obsidian version", value = versionDisplay)
                        InfoBullet(label = "Build code", value = buildCodeDisplay)
                        InfoBullet(label = "Size", value = sizeDisplay)
                        InfoBullet(label = "Update date", value = dateDisplay)

                        Spacer(modifier = Modifier.height(12.dp))

                        AdaptiveUpdateButton(
                            updateState = updateState,
                            isChecking = isChecking,
                            feedbackState = feedbackState,
                            onCheckClicked = {
                                coroutineScope.launch {
                                    feedbackState = ButtonFeedbackState.SCANNING
                                    val result = updateManager.checkForUpdates(currentVersionCode, postNotificationOnFound = false)
                                    when (result) {
                                        is CheckResult.UpToDate -> {
                                            feedbackState = ButtonFeedbackState.ALREADY_LATEST
                                            delay(2000)
                                            feedbackState = ButtonFeedbackState.IDLE
                                        }
                                        is CheckResult.UpdateFound -> {
                                            feedbackState = ButtonFeedbackState.UPDATE_FOUND
                                        }
                                        is CheckResult.Error -> {
                                            feedbackState = ButtonFeedbackState.CHECK_FAILED
                                            delay(2000)
                                            feedbackState = ButtonFeedbackState.IDLE
                                        }
                                    }
                                }
                            },
                            onUpdateClicked = {
                                val info = availableInfo ?: return@AdaptiveUpdateButton
                                coroutineScope.launch { updateManager.downloadAndInstallUpdate(info) }
                            },
                            onInstallClicked = {
                                updateManager.installDownloadedApk()
                            }
                        )
                    }
                }

                // Right Pane: Scrollable Changelog
                Column(
                    modifier = Modifier
                        .weight(0.54f)
                        .fillMaxHeight()
                ) {
                    Text(
                        text = if (updateAvailable) "What's New" else "Last Update",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.3).sp
                        ),
                        color = ObsidianChrome.ink
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = 12.dp)
                    ) {
                        FormattedChangelog(updateInfo = displayedInfo)
                    }
                }
            }
        }
    }
}

@Composable
fun FormattedChangelog(
    updateInfo: com.varun.obsidian.core.updater.UpdateInfo?,
    modifier: Modifier = Modifier
) {
    val items = remember(updateInfo) {
        if (!updateInfo?.changelog.isNullOrEmpty()) {
            updateInfo!!.changelog!!
        } else if (!updateInfo?.releaseNotes.isNullOrBlank()) {
            com.varun.obsidian.core.updater.parseReleaseNotesToChangelog(updateInfo?.releaseNotes)
        } else {
            listOf(
                com.varun.obsidian.core.updater.ChangelogItem(
                    title = "Stability and reliability",
                    description = "Enhanced lossless streaming, native audio engine optimizations, and improved device behavior."
                ),
                com.varun.obsidian.core.updater.ChangelogItem(
                    title = "4K HD Widget Artwork",
                    description = "Crystal-clear high-definition artwork rendering on home screen widgets matching in-app fidelity."
                ),
                com.varun.obsidian.core.updater.ChangelogItem(
                    title = "Native Swirling Loader",
                    description = "Hardware-accelerated fluid swirling indicator across content loading states."
                ),
                com.varun.obsidian.core.updater.ChangelogItem(
                    title = "Performance & UI Polish",
                    description = "Smoother edge-to-edge transitions, rapid skip memory optimizations, and stability fixes."
                )
            )
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        items.forEach { item ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top
                ) {
                    Text(
                        text = "• ",
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = ObsidianChrome.ink
                    )
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.2).sp,
                            lineHeight = 21.sp
                        ),
                        color = ObsidianChrome.ink
                    )
                }

                if (!item.description.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = item.description,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Normal,
                            lineHeight = 20.sp
                        ),
                        color = ObsidianChrome.neutral(Color(0xFFD1D5DB), MaterialTheme.obsidian.textSecondary),
                        modifier = Modifier.padding(start = 14.dp)
                    )
                }
            }
        }

        val footerNotes = updateInfo?.additionalNotes
            ?: "To get the best from Obsidian, please keep your device up to date and regularly check for software updates."

        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = footerNotes,
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 12.5.sp,
                lineHeight = 18.sp
            ),
            color = ObsidianChrome.neutral(Color(0xFF8E95A5), MaterialTheme.obsidian.textSecondary)
        )
    }
}

@Composable
private fun InfoBullet(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.5.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = "• ",
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
            color = ObsidianChrome.neutral(Color(0xFF8E95A5), MaterialTheme.obsidian.textSecondary)
        )
        Text(
            text = "$label: ",
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, fontWeight = FontWeight.Normal),
            color = ObsidianChrome.neutral(Color(0xFF9E9EA7), MaterialTheme.obsidian.textSecondary)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
            color = ObsidianChrome.neutral(Color(0xFFE2E8F0), MaterialTheme.obsidian.textPrimary),
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
fun AdaptiveUpdateButton(
    updateState: UpdateState,
    isChecking: Boolean,
    feedbackState: ButtonFeedbackState,
    onCheckClicked: () -> Unit,
    onUpdateClicked: () -> Unit,
    onInstallClicked: () -> Unit,
    modifier: Modifier = Modifier
) {
    val statusFill = ObsidianChrome.neutral(Color(0xFF161820), MaterialTheme.obsidian.bgSurfaceElevated)
    val statusInk = MaterialTheme.obsidian.textPrimary
    Box(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)),
        contentAlignment = Alignment.Center
    ) {
        when {
            // State 1: Downloading in progress -> Expanded progress pill
            updateState is UpdateState.Downloading -> {
                val progress = updateState.progress
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(26.dp))
                        .background(statusFill)
                        .border(1.dp, statusInk.copy(alpha = 0.25f), RoundedCornerShape(26.dp))
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Downloading Update...",
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = statusInk
                        )
                        Text(
                            text = "${(progress * 100).toInt()}%",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = statusInk
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(CircleShape),
                        color = statusInk,
                        trackColor = statusInk.copy(alpha = 0.12f)
                    )
                }
            }

            // State 2: Download Complete -> Install Button with Blur crossfade
            updateState is UpdateState.Downloaded -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(CircleShape)
                        .background(ObsidianChrome.primaryButton)
                        .pressableScale(0.97f, hapticsEnabled = false)
                        .tapHapticClickable { onInstallClicked() },
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = ObsidianChrome.onPrimaryButton,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Install Update",
                            color = ObsidianChrome.onPrimaryButton,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        )
                    }
                }
            }

            // State 3: Update Available -> Single "Update Now" button (clean white pill with black text)
            updateState is UpdateState.UpdateAvailable -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(CircleShape)
                        .background(ObsidianChrome.primaryButton)
                        .pressableScale(0.97f, hapticsEnabled = false)
                        .tapHapticClickable { onUpdateClicked() },
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = null,
                            tint = ObsidianChrome.onPrimaryButton,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Update Now",
                            color = ObsidianChrome.onPrimaryButton,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        )
                    }
                }
            }

            // State 4: Already on latest version feedback (active for 2 seconds)
            feedbackState == ButtonFeedbackState.ALREADY_LATEST -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(CircleShape)
                        .background(statusFill)
                        .border(1.dp, statusInk.copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = statusInk,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Already on latest version",
                            color = statusInk,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp
                        )
                    }
                }
            }

            // State 5: Scanning active
            feedbackState == ButtonFeedbackState.SCANNING || isChecking -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(CircleShape)
                        .background(statusFill),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SwirlingLoader(
                            modifier = Modifier.size(20.dp),
                            color = statusInk
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "Checking for updates...",
                            color = statusInk,
                            fontWeight = FontWeight.Medium,
                            fontSize = 15.sp
                        )
                    }
                }
            }

            feedbackState == ButtonFeedbackState.CHECK_FAILED -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(CircleShape)
                        .background(statusFill)
                        .border(1.dp, statusInk.copy(alpha = 0.25f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Could not check for updates",
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        color = statusInk,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp
                    )
                }
            }

            // State 6: Default idle -> check for updates
            else -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(CircleShape)
                        .background(ObsidianChrome.primaryButton)
                        .pressableScale(0.97f, hapticsEnabled = false)
                        .tapHapticClickable { onCheckClicked() },
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = ObsidianChrome.onPrimaryButton,
                            modifier = Modifier.size(19.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Check For Update",
                            color = ObsidianChrome.onPrimaryButton,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        )
                    }
                }
            }
        }
    }
}
