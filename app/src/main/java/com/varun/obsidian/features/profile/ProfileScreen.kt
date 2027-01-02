package com.varun.obsidian.features.profile

import com.varun.obsidian.core.components.LightModalStyle
import com.varun.obsidian.theme.obsidian
import com.varun.obsidian.core.components.rememberSelectionFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import com.varun.obsidian.core.data.local.AppThemeMode
import com.varun.obsidian.theme.LocalBottomChromeClearance
import com.varun.obsidian.theme.ObsidianLayout
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.MusicNote

import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import com.varun.obsidian.theme.ObsidianChrome

import com.varun.obsidian.core.ui.backdropSource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import android.graphics.BlurMaskFilter
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb

import com.varun.obsidian.core.data.local.TrackTransitionStyle
import com.varun.obsidian.core.download.DownloadQuality
import com.varun.obsidian.core.components.ObsidianSwitch
import com.varun.obsidian.core.components.ObsidianDurationSlider
import com.varun.obsidian.core.components.elasticListOverscrollItem
import com.varun.obsidian.core.components.pressableScale
import com.varun.obsidian.core.components.tapHapticClickable
import com.varun.obsidian.core.components.rememberElasticListOverscroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.shadow
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.IntOffset
import kotlin.math.absoluteValue
import kotlin.math.roundToInt


import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.varun.obsidian.core.utils.animatedStatusBarsPadding
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.animation.core.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import com.varun.obsidian.core.music.lyrics.LyricsSource
import com.varun.obsidian.core.music.lyrics.translationLanguageName
import java.util.Locale
import com.varun.obsidian.core.playback.DolbyDetector
import com.varun.obsidian.core.playback.DolbyHardwareReport
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import com.varun.obsidian.R
import com.varun.obsidian.theme.SectionHeadingFontFamily
import com.varun.obsidian.core.data.local.UserAccountManager
import com.varun.obsidian.features.auth.YouTubeLoginDialog

@Composable
fun ProfileScreen(
    hazeState: dev.chrisbanes.haze.HazeState? = null,
    spotifyViewModel: SpotifyIntegrationViewModel = hiltViewModel(),
    dspManager: com.varun.obsidian.core.audio.dsp.JadooDspManager,
    onNavigateToAbout: () -> Unit,
    onNavigateToSources: () -> Unit = {},
    onNavigateToCheckUpdate: () -> Unit = {},
    onNavigateToEqualizer: () -> Unit = {},
    userAccountManager: UserAccountManager? = null,
    updateManager: com.varun.obsidian.core.updater.UpdateManager? = null
) {
    val context = LocalContext.current
    val accountManager = userAccountManager ?: remember(context) { UserAccountManager(context.applicationContext) }
    val account by accountManager.accountState.collectAsStateWithLifecycle()
    val needsRelogin by accountManager.needsRelogin.collectAsStateWithLifecycle()
    val appUpdateManager = updateManager
    val updateState by (appUpdateManager?.updateState ?: remember { kotlinx.coroutines.flow.MutableStateFlow(com.varun.obsidian.core.updater.UpdateState.Idle) }).collectAsStateWithLifecycle()

    var showLogoutDialog by remember { mutableStateOf(false) }
    var showLoginDialog by remember { mutableStateOf(false) }
    val linkImportState by spotifyViewModel.linkImportState.collectAsStateWithLifecycle()
    val importUrl by spotifyViewModel.importUrl.collectAsStateWithLifecycle()
    val ytLinkImportState by spotifyViewModel.ytLinkImportState.collectAsStateWithLifecycle()
    val ytImportUrl by spotifyViewModel.ytImportUrl.collectAsStateWithLifecycle()
    val selectedIntegrationTab by spotifyViewModel.selectedIntegrationTab.collectAsStateWithLifecycle()
    val pendingTrackForPlaylist by spotifyViewModel.pendingTrackForPlaylist.collectAsStateWithLifecycle()
    val userPlaylists by spotifyViewModel.playlists.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(linkImportState) {
        if (linkImportState is UiState.Success) {
            spotifyViewModel.resetLinkImportState()
            snackbarHostState.showSnackbar("Spotify playlist sync started in library!")
        }
    }

    LaunchedEffect(ytLinkImportState) {
        val state = ytLinkImportState
        if (state is UiState.Success) {
            val msg = state.data
            spotifyViewModel.resetYtLinkImportState()
            snackbarHostState.showSnackbar(msg)
        }
    }

    LaunchedEffect(account) {
        if (account != null && (account?.name == "YouTube User" || account?.avatarUrl.isNullOrBlank())) {
            accountManager.refreshAccountDetails()
        }
    }
    
    val localHazeState = remember { dev.chrisbanes.haze.HazeState() }
    val coroutineScope = rememberCoroutineScope()
    var pickingQualityTarget by remember { mutableStateOf<QualityTarget?>(null) }
    val wifiQuality by spotifyViewModel.userPreferencesManager.audioQualityWifiFlow.collectAsStateWithLifecycle()
    val cellularQuality by spotifyViewModel.userPreferencesManager.audioQualityCellularFlow.collectAsStateWithLifecycle()
    val metered by spotifyViewModel.userPreferencesManager.meteredConnectionFlow.collectAsStateWithLifecycle()
    val dolbyAtmos by spotifyViewModel.userPreferencesManager.dolbyAtmosFlow.collectAsStateWithLifecycle()
    val bitPerfectMode by spotifyViewModel.userPreferencesManager.bitPerfectModeFlow.collectAsStateWithLifecycle()
    val audioOutputStatus by com.varun.obsidian.core.audio.AudioOutputStatus.current.collectAsStateWithLifecycle()
    val dolbySupported = remember { com.varun.obsidian.core.audio.DeviceCodecs.playsDolbyAtmos }
    var showDownloadQualityDialog by remember { mutableStateOf(false) }
    val downloadQuality by spotifyViewModel.userPreferencesManager.downloadQualityFlow.collectAsStateWithLifecycle()
    val monochromeFocusQuality by spotifyViewModel.userPreferencesManager.monochromeFocusQualityFlow.collectAsStateWithLifecycle()
    val monochromeSessionToken by spotifyViewModel.userPreferencesManager.monochromeSessionTokenFlow.collectAsStateWithLifecycle()
    val monochromeSessionExpiresAtSec by spotifyViewModel.userPreferencesManager.monochromeSessionExpiresAtSecFlow.collectAsStateWithLifecycle()
    val monochromeSessionAlert by com.varun.obsidian.core.sources.monochrome.MonochromeSource.sessionRequiredAlert.collectAsStateWithLifecycle()
    val monochromeVerificationStatus by com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager.status.collectAsStateWithLifecycle()
    var showMonochromeFocusDialog by remember { mutableStateOf(false) }
    var showThemePicker by remember { mutableStateOf(false) }
    val themeMode by spotifyViewModel.userPreferencesManager.themeModeFlow.collectAsStateWithLifecycle()
    var monochromeExpiryTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(monochromeSessionToken, monochromeSessionExpiresAtSec) {
        if (monochromeSessionToken.isNotBlank() && monochromeSessionExpiresAtSec > 0L) {
            val remainingMs = ((monochromeSessionExpiresAtSec - 60L) - (System.currentTimeMillis() / 1000L)) * 1000L
            if (remainingMs > 0L) {
                kotlinx.coroutines.delay(remainingMs.coerceAtMost(6 * 60 * 60_000L))
                monochromeExpiryTick++
            }
        }
    }
    val hasValidMonochromeSession = remember(monochromeSessionToken, monochromeSessionExpiresAtSec, monochromeExpiryTick) {
        monochromeSessionToken.isNotBlank() &&
            (monochromeSessionExpiresAtSec == 0L || monochromeSessionExpiresAtSec - 60L > (System.currentTimeMillis() / 1000L))
    }
    fun verifyNativeLosslessIfNeeded() {
        com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager.notifySessionNeeded(
            reason = "quality_selected",
            bypassBackoff = true,
            resetInteractive = true,
        )
    }
    val showMonochromeCard = wifiQuality == com.varun.obsidian.core.settings.AudioQuality.MONOCHROME_LOSSLESS ||
        cellularQuality == com.varun.obsidian.core.settings.AudioQuality.MONOCHROME_LOSSLESS ||
        downloadQuality == DownloadQuality.MONOCHROME_LOSSLESS
    val downloadWifiOnly by spotifyViewModel.userPreferencesManager.downloadWifiOnlyFlow.collectAsStateWithLifecycle()
    val downloadDirectoryUri by spotifyViewModel.userPreferencesManager.downloadDirectoryUriFlow.collectAsStateWithLifecycle()
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: android.net.Uri? ->
        if (uri != null) {
            try {
                val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(uri, flags)
            } catch (e: Exception) {
                com.varun.obsidian.core.utils.ObsidianLog.w("ProfileScreen", "Failed to take persistable URI permission", e)
            }
            spotifyViewModel.userPreferencesManager.downloadDirectoryUri = uri.toString()
        }
    }
    val downloadPathDisplayName = remember(downloadDirectoryUri) {
        if (downloadDirectoryUri.isNullOrBlank()) {
            "Default (Obsidian Music)"
        } else {
            try {
                val uri = android.net.Uri.parse(downloadDirectoryUri)
                val docId = android.provider.DocumentsContract.getTreeDocumentId(uri)
                val clean = docId.substringAfterLast(':').substringAfterLast('/').ifBlank { "Custom" }
                "$clean / Obsidian Music"
            } catch (e: Exception) {
                "Custom / Obsidian Music"
            }
        }
    }
    var showAutomixPerformanceDialog by remember { mutableStateOf(false) }
    var showOutputPrecisionDialog by remember { mutableStateOf(false) }
    var showSpatialBitPerfectInfoDialog by remember { mutableStateOf(false) }
    var showSpotifyAuthDialog by remember { mutableStateOf(false) }
    var showLyricsSourcesDialog by remember { mutableStateOf(false) }
    var showTranslationDialog by remember { mutableStateOf(false) }
    var showAudioPipelineDialog by remember { mutableStateOf(false) }
    var showLyricsStyleDialog by remember { mutableStateOf(false) }
    var showTrackTransitionDialog by remember { mutableStateOf(false) }
    val syncedLyrics by spotifyViewModel.userPreferencesManager.syncedLyricsFlow.collectAsStateWithLifecycle()
    val lyricsBlur by spotifyViewModel.userPreferencesManager.lyricsBlurFlow.collectAsStateWithLifecycle()
    val reducedEffects by spotifyViewModel.userPreferencesManager.reducedEffectsFlow.collectAsStateWithLifecycle()
    val canvasOverCellular by spotifyViewModel.userPreferencesManager.canvasOverCellularFlow.collectAsStateWithLifecycle()
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                try {
                    context.contentResolver.openOutputStream(uri)?.use { os ->
                        val res = spotifyViewModel.backupManager.exportData(os)
                        if (res.isSuccess) {
                            snackbarHostState.showSnackbar("Exported listening history & feeds successfully!")
                        } else {
                            snackbarHostState.showSnackbar("Export failed: ${res.exceptionOrNull()?.message}")
                        }
                    }
                } catch (e: Exception) {
                    snackbarHostState.showSnackbar("Export error: ${e.message}")
                }
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                try {
                    context.contentResolver.openInputStream(uri)?.use { `is` ->
                        val res = spotifyViewModel.backupManager.importData(`is`)
                        if (res.isSuccess) {
                            snackbarHostState.showSnackbar(res.getOrNull() ?: "Data imported successfully!")
                        } else {
                            snackbarHostState.showSnackbar("Import failed: ${res.exceptionOrNull()?.message}")
                        }
                    }
                } catch (e: Exception) {
                    snackbarHostState.showSnackbar("Import error: ${e.message}")
                }
            }
        }
    }

    val prefsManager = spotifyViewModel.userPreferencesManager
    var activeSubPage by remember { mutableStateOf<SettingsSubPage?>(null) }

    BackHandler(enabled = activeSubPage != null) {
        activeSubPage = if (activeSubPage == SettingsSubPage.SPATIAL_8D_REVERB) {
            SettingsSubPage.PLAYBACK
        } else {
            null
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .backdropSource(state = localHazeState)
                .background(ObsidianChrome.background)
                .animatedStatusBarsPadding()
                .landscapeSafeHorizontalPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val currentSubPage = activeSubPage
                if (currentSubPage != null) {
                    IconButton(
                        onClick = {
                            activeSubPage = if (activeSubPage == SettingsSubPage.SPATIAL_8D_REVERB) {
                                SettingsSubPage.PLAYBACK
                            } else {
                                null
                            }
                        },
                        modifier = Modifier.padding(end = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = ObsidianChrome.ink
                        )
                    }
                }
                Text(
                    text = currentSubPage?.title ?: "Settings",
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontFamily = SectionHeadingFontFamily,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp
                    ),
                    color = ObsidianChrome.ink
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            val settingsListState = rememberLazyListState()
            LaunchedEffect(activeSubPage) {
                settingsListState.scrollToItem(0)
            }
            val settingsOverscroll = rememberElasticListOverscroll(settingsListState, headerCount = 0)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
            ) {
                CompositionLocalProvider(LocalOverscrollFactory provides settingsOverscroll.factory) {
                    LazyColumn(
                        state = settingsListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = LocalBottomChromeClearance.current),
                        verticalArrangement = Arrangement.spacedBy(24.dp)
                    ) {
                        if (activeSubPage == null) {
                        // ── USER PROFILE SECTION ──
                        item(key = "user_profile_section") {
                            Column(
                                modifier = Modifier
                                    .elasticListOverscrollItem(settingsOverscroll, "user_profile_section")
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        // List style on left show profile image and near it show name of user and below it minor accunt email id and on very right logout symbol in red
                        if (account != null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(ObsidianChrome.background)
                                    .border(
                                        1.dp,
                                        if (needsRelogin) Color(0xFFEF4444).copy(alpha = 0.55f) else ObsidianChrome.ink.copy(alpha = 0.10f),
                                        RoundedCornerShape(20.dp)
                                    )
                                    .clickable(enabled = needsRelogin) { showLoginDialog = true }
                                    .padding(16.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    // Left: circular profile image
                                    Box(
                                        modifier = Modifier
                                            .size(50.dp)
                                            .clip(CircleShape)
                                            .background(ObsidianChrome.neutral(Color(0xFF2E313D), Color(0xFFE7E1D7))),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (account?.avatarUrl?.isNotBlank() == true) {
                                            AsyncImage(
                                                model = account?.avatarUrl,
                                                contentDescription = "Profile Photo",
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.Crop
                                            )
                                        } else {
                                            Image(
                                                painter = painterResource(id = R.drawable.ic_profile_placeholder_white),
                                                contentDescription = null,
                                                contentScale = ContentScale.Fit,
                                                colorFilter = ColorFilter.tint(ObsidianChrome.ink),
                                                modifier = Modifier.size(24.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.width(14.dp))

                                    // Center: Name of user and below it minor account email ID
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = account?.name ?: "YouTube User",
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 16.sp
                                            ),
                                            color = ObsidianChrome.ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (needsRelogin) {
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = "Session expired — Sign in to YouTube again",
                                                style = MaterialTheme.typography.bodySmall.copy(
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Medium
                                                ),
                                                color = Color(0xFFF87171),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        } else if (account?.email?.isNotBlank() == true) {
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = account?.email ?: "",
                                                style = MaterialTheme.typography.bodySmall.copy(
                                                    fontSize = 13.sp
                                                ),
                                                color = Color(0xFF9E9EA7),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.width(8.dp))

                                    // Very right: logout symbol in red
                                    IconButton(
                                        onClick = { showLogoutDialog = true },
                                        modifier = Modifier.size(42.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.Logout,
                                            contentDescription = "Log Out",
                                            tint = Color(0xFFEF4444),
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }
                        } else {
                            // Guest: Sign in with YouTube card
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(ObsidianChrome.background)
                                    .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.10f), RoundedCornerShape(20.dp))
                                    .clickable { showLoginDialog = true }
                                    .padding(16.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .background(ObsidianChrome.neutral(Color(0xFF2E313D), Color(0xFFE7E1D7))),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Image(
                                            painter = painterResource(id = R.drawable.ic_profile_placeholder_white),
                                            contentDescription = null,
                                            contentScale = ContentScale.Fit,
                                            colorFilter = ColorFilter.tint(ObsidianChrome.ink),
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(14.dp))

                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Sign in with YouTube",
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 15.sp
                                            ),
                                            color = ObsidianChrome.ink
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = "Sync your music library & recommendations",
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontSize = 12.sp
                                            ),
                                            color = Color(0xFF9E9EA7)
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(10.dp))

                                    // Grey pill on right side in white text Sign In
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(ObsidianChrome.ink.copy(alpha = 0.12f))
                                            .pressableScale(0.95f, hapticsEnabled = false)
                                            .tapHapticClickable { showLoginDialog = true }
                                            .padding(horizontal = 14.dp, vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "Sign In",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = ObsidianChrome.ink
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // ── IMPORTANT: UPDATE AVAILABLE SECTION (Shown ONLY when update is available) ──
                if (updateState is com.varun.obsidian.core.updater.UpdateState.UpdateAvailable ||
                    updateState is com.varun.obsidian.core.updater.UpdateState.Downloading ||
                    updateState is com.varun.obsidian.core.updater.UpdateState.Downloaded) {
                    val availableInfo = (updateState as? com.varun.obsidian.core.updater.UpdateState.UpdateAvailable)?.info
                        ?: (updateState as? com.varun.obsidian.core.updater.UpdateState.Downloaded)?.info

                    item(key = "section_important_update") {
                        Column(
                            modifier = Modifier
                                .elasticListOverscrollItem(settingsOverscroll, "section_important_update")
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                        ) {
                            Text(
                                text = "IMPORTANT",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = SectionHeadingFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                ),
                                color = ObsidianChrome.ink,
                                modifier = Modifier.padding(start = 12.dp, bottom = 8.dp)
                            )

                            val ver = availableInfo?.versionName?.let { if (it.startsWith("v", true)) it else "V$it" } ?: "New"
                            val subtitleText = when (updateState) {
                                is com.varun.obsidian.core.updater.UpdateState.Downloading -> {
                                    val pct = ((updateState as com.varun.obsidian.core.updater.UpdateState.Downloading).progress * 100).toInt()
                                    "Downloading update ($pct%) • Tap to view"
                                }
                                is com.varun.obsidian.core.updater.UpdateState.Downloaded -> "Download complete • Tap to install"
                                else -> "Obsidian $ver is ready • Tap to see what's new"
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(ObsidianChrome.neutral(Color(0xFF22242B), ObsidianChrome.lightRaised))
                                    .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.12f), RoundedCornerShape(20.dp))
                                    .pressableScale(0.97f, hapticsEnabled = false)
                                    .tapHapticClickable { onNavigateToCheckUpdate() }
                                    .padding(horizontal = 16.dp, vertical = 14.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(46.dp)
                                            .clip(CircleShape)
                                            .background(ObsidianChrome.ink.copy(alpha = 0.1f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.SystemUpdate,
                                            contentDescription = "Update Available",
                                            tint = ObsidianChrome.ink,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(14.dp))

                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Update Available",
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 15.5.sp
                                            ),
                                            color = ObsidianChrome.ink
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = subtitleText,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontSize = 12.5.sp
                                            ),
                                            color = Color(0xFF9E9EA7),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(8.dp))

                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                        contentDescription = "Open Update",
                                        tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // ── SETTINGS CATEGORY PAGES (Minimal borderless transparent rows with hairline dividers) ──
                item(key = "section_settings_categories") {
                    Column(
                        modifier = Modifier
                            .elasticListOverscrollItem(settingsOverscroll, "section_settings_categories")
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .background(Color.Transparent)
                    ) {
                        SettingsCategoryRow(
                            title = "Playback",
                            onClick = { activeSubPage = SettingsSubPage.PLAYBACK }
                        )
                        HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))
                        SettingsCategoryRow(
                            title = "Audio Quality",
                            onClick = { activeSubPage = SettingsSubPage.AUDIO_QUALITY }
                        )
                        if (showMonochromeCard) {
                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))
                            val monochromeVerified = hasValidMonochromeSession && !monochromeSessionAlert
                            val monoStatusText = when {
                                monochromeVerified -> null
                                monochromeVerificationStatus == com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager.VerificationStatus.VERIFYING -> "Verifying..."
                                monochromeVerificationStatus == com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager.VerificationStatus.INTERACTIVE_REQUIRED -> "Verify needed"
                                else -> "Unverified"
                            }
                            val monoStatusColor = if (
                                monochromeVerificationStatus == com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager.VerificationStatus.VERIFYING
                            ) Color(0xFFF59E0B) else Color(0xFFEF4444)
                            SettingsCategoryRow(
                                title = "Native Lossless",
                                statusText = monoStatusText,
                                statusColor = monoStatusColor,
                                onClick = { activeSubPage = SettingsSubPage.NATIVE_LOSSLESS }
                            )
                        }
                        HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))
                        SettingsCategoryRow(
                            title = "Downloads",
                            onClick = { activeSubPage = SettingsSubPage.DOWNLOADS }
                        )
                        HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))
                        SettingsCategoryRow(
                            title = "Appearance",
                            onClick = { activeSubPage = SettingsSubPage.APPEARANCE }
                        )
                        HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))
                        val discordConnState by spotifyViewModel.discordRpcManager.connectionState.collectAsStateWithLifecycle()
                        val discordAccount by spotifyViewModel.discordRpcManager.account.collectAsStateWithLifecycle()
                        val socialStatusText = when (discordConnState) {
                            is com.varun.obsidian.core.social.discord.DiscordConnectionState.Error -> "Action needed"
                            else -> null
                        }
                        val socialStatusColor = Color(0xFFEF4444)
                        SettingsCategoryRow(
                            title = "Social",
                            statusText = socialStatusText,
                            statusColor = socialStatusColor,
                            onClick = { activeSubPage = SettingsSubPage.SOCIAL }
                        )
                    }
                }
                } // end root-only top/categories

                // ── 1. PLAYBACK SECTION ──
                if (activeSubPage == SettingsSubPage.PLAYBACK) {
                item(key = "section_playback") {
                    Column(modifier = Modifier.elasticListOverscrollItem(settingsOverscroll, "section_playback")) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(ObsidianChrome.background)
                        ) {
                            val automixEnabled by spotifyViewModel.userPreferencesManager.automixEnabledFlow.collectAsStateWithLifecycle()
                            val automixPerformance by spotifyViewModel.userPreferencesManager.automixPerformanceModeFlow.collectAsStateWithLifecycle()
                            val automixAnalysisEnabled by spotifyViewModel.userPreferencesManager.automixAnalysisEnabledFlow.collectAsStateWithLifecycle()
                            val automixTransitionTimePref by spotifyViewModel.userPreferencesManager.automixTransitionTimeFlow.collectAsStateWithLifecycle()
                            var automixTransitionTime by remember(automixTransitionTimePref) { mutableStateOf(automixTransitionTimePref.toFloat()) }
                            val skipSilenceEnabled by spotifyViewModel.userPreferencesManager.skipSilenceEnabledFlow.collectAsStateWithLifecycle()
                            val spatialAudioEnabled by spotifyViewModel.userPreferencesManager.spatialAudioEnabledFlow.collectAsStateWithLifecycle()
                            val spatial8dReverb by spotifyViewModel.userPreferencesManager.spatial8dReverbConfigFlow.collectAsStateWithLifecycle()
                            val bitPerfectMode by spotifyViewModel.userPreferencesManager.bitPerfectModeFlow.collectAsStateWithLifecycle()
                            val outputPcmMode by spotifyViewModel.userPreferencesManager.outputPcmModeFlow.collectAsStateWithLifecycle()

                            // ── 1. AUTOMIX [BETA] ──
                            SettingsRow(
                                icon = Icons.Rounded.AutoAwesome,
                                title = "AutoMix [Beta]",
                                onClick = {
                                    spotifyViewModel.userPreferencesManager.automixEnabled = !automixEnabled
                                },
                                trailingContent = {
                                    ObsidianSwitch(
                                        checked = automixEnabled,
                                        onCheckedChange = { isChecked ->
                                            spotifyViewModel.userPreferencesManager.automixEnabled = isChecked
                                        },
                                        activeColor = ObsidianChrome.ink
                                    )
                                }
                            )

                            AnimatedVisibility(
                                visible = automixEnabled,
                                enter = expandVertically() + fadeIn(),
                                exit = shrinkVertically() + fadeOut()
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp)
                                        .padding(bottom = 18.dp)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Dynamic Analysis",
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 15.sp
                                            ),
                                            color = ObsidianChrome.ink,
                                            modifier = Modifier.weight(1f)
                                        )

                                        ObsidianSwitch(
                                            checked = automixAnalysisEnabled,
                                            onCheckedChange = { isChecked ->
                                                spotifyViewModel.userPreferencesManager.automixAnalysisEnabled = isChecked
                                            },
                                            activeColor = ObsidianChrome.ink
                                        )
                                    }

                                    AnimatedVisibility(
                                        visible = !automixAnalysisEnabled,
                                        enter = expandVertically() + fadeIn(),
                                        exit = shrinkVertically() + fadeOut()
                                    ) {
                                        Column(modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
                                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f))
                                            Spacer(modifier = Modifier.height(10.dp))
                                            Text(
                                                text = "Fallback Transition Time",
                                                style = MaterialTheme.typography.titleMedium.copy(
                                                    fontWeight = FontWeight.SemiBold,
                                                    fontSize = 15.sp
                                                ),
                                                color = ObsidianChrome.ink
                                            )
                                            Spacer(modifier = Modifier.height(8.dp))
                                            ObsidianDurationSlider(
                                                value = automixTransitionTime,
                                                onValueChange = { automixTransitionTime = it },
                                                onValueChangeFinished = {
                                                    spotifyViewModel.userPreferencesManager.automixTransitionTime = automixTransitionTime.toInt()
                                                },
                                                valueRange = 5f..30f,
                                                activeColor = ObsidianChrome.ink,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    }
                                }
                            }

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // ── 2. AUTOMIX PERFORMANCE ──
                            SettingsRow(
                                icon = Icons.Rounded.Tune,
                                title = "AutoMix Performance",
                                onClick = {
                                    showAutomixPerformanceDialog = true
                                },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = automixPerformance.label,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54))
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            )

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // ── 3. SKIP SILENCE ──
                            SettingsRow(
                                icon = Icons.AutoMirrored.Rounded.VolumeOff,
                                title = "Skip Silence",
                                onClick = {
                                    spotifyViewModel.userPreferencesManager.skipSilenceEnabled = !skipSilenceEnabled
                                },
                                trailingContent = {
                                    ObsidianSwitch(
                                        checked = skipSilenceEnabled,
                                        onCheckedChange = { isChecked ->
                                            spotifyViewModel.userPreferencesManager.skipSilenceEnabled = isChecked
                                        },
                                        activeColor = ObsidianChrome.ink
                                    )
                                }
                            )

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // ── 5. SPATIAL AUDIO ──
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (!bitPerfectMode) {
                                            Modifier
                                                .pressableScale(0.985f, hapticsEnabled = false)
                                                .tapHapticClickable {
                                                    spotifyViewModel.userPreferencesManager.spatialAudioEnabled = !spatialAudioEnabled
                                                }
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .padding(horizontal = 16.dp, vertical = 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .then(if (bitPerfectMode) Modifier.alpha(0.38f) else Modifier)
                                        .clip(CircleShape)
                                        .background(ObsidianChrome.neutral(Color(0xFF262833), Color(0xFFEDE8DF))),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.SurroundSound,
                                        contentDescription = null,
                                        tint = ObsidianChrome.ink,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }

                                Spacer(modifier = Modifier.width(14.dp))

                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "Spatial Audio",
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 15.sp
                                        ),
                                        color = ObsidianChrome.ink,
                                        modifier = if (bitPerfectMode) Modifier.alpha(0.38f) else Modifier
                                    )
                                    if (bitPerfectMode) {
                                        Box(
                                            modifier = Modifier
                                                .size(22.dp)
                                                .clip(CircleShape)
                                                .clickable(
                                                    interactionSource = remember { MutableInteractionSource() },
                                                    indication = null,
                                                    onClick = { showSpatialBitPerfectInfoDialog = true }
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Info,
                                                contentDescription = "Why Spatial Audio is unavailable",
                                                tint = ObsidianChrome.ink,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.width(10.dp))

                                ObsidianSwitch(
                                    checked = spatialAudioEnabled,
                                    enabled = !bitPerfectMode,
                                    onCheckedChange = { isChecked ->
                                        if (!bitPerfectMode) {
                                            spotifyViewModel.userPreferencesManager.spatialAudioEnabled = isChecked
                                        }
                                    },
                                    activeColor = ObsidianChrome.ink,
                                    modifier = if (bitPerfectMode) Modifier.alpha(0.38f) else Modifier
                                )
                            }

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // ── 5B. 8D & REVERB (opens dedicated page) ──
                            val spatial8dStatus = when {
                                spatial8dReverb.enabled8d && spatial8dReverb.reverbEnabled -> "8D · Reverb"
                                spatial8dReverb.enabled8d -> "8D On"
                                spatial8dReverb.reverbEnabled -> spatial8dReverb.reverbPreset.label
                                else -> "Off"
                            }
                            SettingsRow(
                                icon = Icons.Rounded.Headphones,
                                title = "8D & Reverb",
                                onClick = { activeSubPage = SettingsSubPage.SPATIAL_8D_REVERB },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = spatial8dStatus,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54))
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = ObsidianChrome.neutral(Color(0xFF6B7280), Color(0xFF7D786F)),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            )

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // ── 6. OUTPUT PRECISION ──
                            SettingsRow(
                                icon = Icons.Rounded.Speed,
                                title = "Output Precision",
                                onClick = { showOutputPrecisionDialog = true },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = outputPcmMode.label,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54))
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            )

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // ── 7. AUDIO PIPELINE ──
                            SettingsRow(
                                icon = Icons.Rounded.GraphicEq,
                                title = "Audio Pipeline",
                                onClick = { showAudioPipelineDialog = true },
                                trailingContent = {
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            )

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // ── 8. EQUALIZER (JADOO DSP) ──
                            SettingsRow(
                                icon = Icons.Rounded.Tune,
                                title = "Equalizer",
                                onClick = onNavigateToEqualizer,
                                trailingContent = {
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            )
                        }
                    }
                }
                }

                // ── 1b. 8D & REVERB DEDICATED PAGE ──
                if (activeSubPage == SettingsSubPage.SPATIAL_8D_REVERB) {
                item(key = "section_spatial_8d_reverb") {
                    Column(modifier = Modifier.elasticListOverscrollItem(settingsOverscroll, "section_spatial_8d_reverb")) {
                        Spatial8dReverbPageContent(prefs = spotifyViewModel.userPreferencesManager)
                    }
                }
                }

                // ── 2. AUDIO QUALITY SECTION ──
                if (activeSubPage == SettingsSubPage.AUDIO_QUALITY) {
                item(key = "section_audio_quality") {
                    Column(modifier = Modifier.elasticListOverscrollItem(settingsOverscroll, "section_audio_quality")) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(ObsidianChrome.background)
                        ) {
                            // Row 1: Sources
                            SettingsRow(
                                icon = Icons.Rounded.Extension,
                                title = "Sources",
                                onClick = onNavigateToSources,
                                trailingContent = {
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            )

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // Row 2: On Wi-Fi
                            SettingsRow(
                                icon = Icons.Rounded.Wifi,
                                title = "On Wi-Fi",
                                onClick = { pickingQualityTarget = QualityTarget.WIFI },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (metered == false) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(ObsidianChrome.neutral(Color(0xFF262833), Color(0xFFEDE8DF)))
                                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                                            ) {
                                                Text(
                                                    text = "In use",
                                                    color = Color(0xFFD1D5DB),
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }
                                            Spacer(Modifier.width(8.dp))
                                        }
                                        Text(
                                            text = wifiQuality.label,
                                            color = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                            fontSize = 14.sp
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            )

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // Row 3: On mobile data
                            SettingsRow(
                                icon = Icons.Rounded.SignalCellularAlt,
                                title = "On mobile data",
                                onClick = { pickingQualityTarget = QualityTarget.CELLULAR },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (metered == true) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(ObsidianChrome.neutral(Color(0xFF262833), Color(0xFFEDE8DF)))
                                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                                            ) {
                                                Text(
                                                    text = "In use",
                                                    color = Color(0xFFD1D5DB),
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }
                                            Spacer(Modifier.width(8.dp))
                                        }
                                        Text(
                                            text = cellularQuality.label,
                                            color = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                            fontSize = 14.sp
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            )

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // Row 4: Dolby Atmos
                            SettingsRow(
                                icon = Icons.Rounded.SurroundSound,
                                title = "Dolby Atmos",
                                enabled = true,
                                onClick = {
                                    spotifyViewModel.userPreferencesManager.dolbyAtmos = !dolbyAtmos
                                    spotifyViewModel.playbackController.reloadCurrentQuality()
                                },
                                trailingContent = {
                                    ObsidianSwitch(
                                        checked = dolbyAtmos,
                                        onCheckedChange = { checked ->
                                            spotifyViewModel.userPreferencesManager.dolbyAtmos = checked
                                            spotifyViewModel.playbackController.reloadCurrentQuality()
                                        },
                                        enabled = true,
                                        activeColor = ObsidianChrome.ink
                                    )
                                }
                            )

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // Row 5: Bit-Perfect
                            SettingsRow(
                                icon = Icons.Rounded.GraphicEq,
                                title = "Bit-Perfect",
                                enabled = true,
                                onClick = {
                                    spotifyViewModel.userPreferencesManager.bitPerfectMode = !bitPerfectMode
                                },
                                trailingContent = {
                                    ObsidianSwitch(
                                        checked = bitPerfectMode,
                                        onCheckedChange = { checked ->
                                            spotifyViewModel.userPreferencesManager.bitPerfectMode = checked
                                        },
                                        enabled = true,
                                        activeColor = ObsidianChrome.ink
                                    )
                                }
                            )
                        }
                    }
                }
                }

                // ── 2b. NATIVE LOSSLESS FOCUS CARD (shown when Native Lossless active on Wi-Fi, Data, or Download) ──
                if (activeSubPage == SettingsSubPage.NATIVE_LOSSLESS) {
                item(key = "section_monochrome_focus") {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showMonochromeCard,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        Column(modifier = Modifier.elasticListOverscrollItem(settingsOverscroll, "section_monochrome_focus")) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(ObsidianChrome.background)
                            ) {
                                SettingsRow(
                                    icon = Icons.Rounded.HighQuality,
                                    title = "Focus Quality",
                                    onClick = { showMonochromeFocusDialog = true },
                                    trailingContent = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = monochromeFocusQuality.codecSummary,
                                                color = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                                fontSize = 13.sp
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Icon(
                                                imageVector = Icons.Rounded.ChevronRight,
                                                contentDescription = null,
                                                tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                )

                                HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                                val sessionOk = hasValidMonochromeSession && !monochromeSessionAlert
                                val sessionLabel = when {
                                    sessionOk -> "Verified"
                                    monochromeVerificationStatus == com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager.VerificationStatus.VERIFYING -> "Verifying..."
                                    monochromeVerificationStatus == com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager.VerificationStatus.INTERACTIVE_REQUIRED -> "Tap to verify"
                                    else -> "Unverified"
                                }
                                val sessionColor = when {
                                    sessionOk -> Color(0xFF34D399)
                                    monochromeVerificationStatus == com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager.VerificationStatus.VERIFYING -> Color(0xFFF59E0B)
                                    else -> Color(0xFFEF4444)
                                }
                                SettingsRow(
                                    icon = Icons.Rounded.VerifiedUser,
                                    title = "Native Lossless Session",
                                    onClick = {
                                        com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager.openInteractivePrompt()
                                    },
                                    trailingContent = {
                                        Text(
                                            text = sessionLabel,
                                            color = sessionColor,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
                }

                // ── 3. DOWNLOADS SECTION ──
                if (activeSubPage == SettingsSubPage.DOWNLOADS) {
                item(key = "section_downloads") {
                    Column(modifier = Modifier.elasticListOverscrollItem(settingsOverscroll, "section_downloads")) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(ObsidianChrome.background)
                        ) {
                            SettingsRow(
                                icon = Icons.Rounded.Download,
                                title = "Download Quality",
                                onClick = { showDownloadQualityDialog = true },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = downloadQuality.label,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = ObsidianChrome.ink.copy(alpha = 0.7f)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            )

                            HorizontalDivider(
                                color = ObsidianChrome.ink.copy(alpha = 0.08f),
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )

                            SettingsRow(
                                icon = Icons.Rounded.Wifi,
                                title = "Download over Wi-Fi only",
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (downloadWifiOnly && metered == true) {
                                            Text(
                                                text = "Blocking",
                                                color = Color(0xFFEF4444),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(Color(0xFFEF4444).copy(alpha = 0.15f))
                                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                        }
                                        ObsidianSwitch(
                                            checked = downloadWifiOnly,
                                            onCheckedChange = {
                                                spotifyViewModel.userPreferencesManager.downloadWifiOnly = it
                                            },
                                            activeColor = ObsidianChrome.ink
                                        )
                                    }
                                }
                            )

                            HorizontalDivider(
                                color = ObsidianChrome.ink.copy(alpha = 0.08f),
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )

                            SettingsRow(
                                icon = Icons.Rounded.Folder,
                                title = "Download Location",
                                onClick = {
                                    folderPickerLauncher.launch(null)
                                },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = if (downloadDirectoryUri != null) "Custom" else "Default",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = ObsidianChrome.ink.copy(alpha = 0.7f)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
                }

                // ── 4. APPEARANCE SECTION ──
                if (activeSubPage == SettingsSubPage.APPEARANCE) {
                item(key = "section_appearance") {
                    Column(modifier = Modifier.elasticListOverscrollItem(settingsOverscroll, "section_appearance")) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(ObsidianChrome.background)
                        ) {
                            val showCanvas by spotifyViewModel.userPreferencesManager.showCanvasFlow.collectAsStateWithLifecycle()
                            val currentStyle by spotifyViewModel.userPreferencesManager.lyricsStyleFlow.collectAsStateWithLifecycle()
                            val currentProgressStyle by spotifyViewModel.userPreferencesManager.progressBarStyleFlow.collectAsStateWithLifecycle()
                            val liveBgEnabled by spotifyViewModel.userPreferencesManager.liveBackgroundEnabledFlow.collectAsStateWithLifecycle()
                            val immersiveModeEnabled by spotifyViewModel.userPreferencesManager.immersiveModeEnabledFlow.collectAsStateWithLifecycle()
                            val vinylModeEnabled by spotifyViewModel.userPreferencesManager.vinylModeEnabledFlow.collectAsStateWithLifecycle()
                            val trackTransitionStyle by spotifyViewModel.userPreferencesManager.trackTransitionStyleFlow.collectAsStateWithLifecycle()
                            val showCanvasInLyrics by spotifyViewModel.userPreferencesManager.showCanvasInLyricsFlow.collectAsStateWithLifecycle()
                            val spotifySpdcToken by spotifyViewModel.userPreferencesManager.spotifySpdcTokenFlow.collectAsStateWithLifecycle()
                            val spotifyExpired by com.varun.obsidian.core.data.canvas.SpotifyToken.needsSignIn.collectAsStateWithLifecycle()
                            val prioritizeSpotifyCanvas by spotifyViewModel.userPreferencesManager.prioritizeSpotifyCanvasFlow.collectAsStateWithLifecycle()

                            SettingsRow(
                                icon = Icons.Rounded.LightMode,
                                title = "Theme",
                                subtitle = themeMode.label,
                                onClick = { showThemePicker = true },
                                trailingContent = {
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.obsidian.textSecondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            )
                            HorizontalDivider(
                                color = ObsidianChrome.ink.copy(alpha = 0.08f),
                                modifier = Modifier.padding(start = 72.dp, end = 20.dp)
                            )

                            val classicDock by spotifyViewModel.userPreferencesManager.classicMiniPlayerDockFlow.collectAsStateWithLifecycle()
                            SettingsRow(
                                icon = Icons.Rounded.MusicNote,
                                title = "Classic mini-player",
                                subtitle = "Use the circle and pill beside the tabs instead of the stacked player",
                                trailingContent = {
                                    ObsidianSwitch(
                                        checked = classicDock,
                                        onCheckedChange = { spotifyViewModel.userPreferencesManager.classicMiniPlayerDock = it },
                                        activeColor = ObsidianChrome.ink
                                    )
                                }
                            )
                            HorizontalDivider(
                                color = ObsidianChrome.ink.copy(alpha = 0.08f),
                                modifier = Modifier.padding(start = 72.dp, end = 20.dp)
                            )

                            // 1. Animated Cover Art / Spotify Canvas
                            SettingsRow(
                                icon = Icons.Rounded.Animation,
                                title = "Animated cover art",
                                trailingContent = {
                                    ObsidianSwitch(
                                        checked = showCanvas,
                                        onCheckedChange = { isChecked ->
                                            spotifyViewModel.userPreferencesManager.showCanvas = isChecked
                                        },
                                        activeColor = ObsidianChrome.ink
                                    )
                                }
                            )

                            AnimatedVisibility(
                                visible = showCanvas,
                                enter = expandVertically() + fadeIn(),
                                exit = shrinkVertically() + fadeOut()
                            ) {
                                Column {
                                    HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(start = 72.dp, end = 20.dp))
                                    // Stream over cellular
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Spacer(modifier = Modifier.width(52.dp))
                                        Text(
                                            text = "Stream over cellular",
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 15.sp
                                            ),
                                            color = ObsidianChrome.ink,
                                            modifier = Modifier.weight(1f)
                                        )
                                        ObsidianSwitch(
                                            checked = canvasOverCellular,
                                            onCheckedChange = { isChecked ->
                                                spotifyViewModel.userPreferencesManager.canvasOverCellular = isChecked
                                            },
                                            activeColor = ObsidianChrome.ink
                                        )
                                    }

                                    HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(start = 72.dp, end = 20.dp))
                                    // Canvas in Lyrics
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Spacer(modifier = Modifier.width(52.dp))
                                        Text(
                                            text = "Canvas in Lyrics",
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 15.sp
                                            ),
                                            color = ObsidianChrome.ink,
                                            modifier = Modifier.weight(1f)
                                        )
                                        ObsidianSwitch(
                                            checked = showCanvasInLyrics,
                                            onCheckedChange = { isChecked ->
                                                spotifyViewModel.userPreferencesManager.showCanvasInLyrics = isChecked
                                            },
                                            activeColor = ObsidianChrome.ink
                                        )
                                    }

                                    HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(start = 72.dp, end = 20.dp))
                                    // Set up Spotify Canvas
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { showSpotifyAuthDialog = true }
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Spacer(modifier = Modifier.width(52.dp))
                                        Text(
                                            text = "Set up Spotify Canvas",
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 15.sp
                                            ),
                                            color = ObsidianChrome.ink,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = "Configure Spotify Canvas",
                                            tint = ObsidianChrome.ink.copy(alpha = 0.4f)
                                        )
                                    }

                                    AnimatedVisibility(
                                        visible = spotifySpdcToken.isNotBlank(),
                                        enter = expandVertically() + fadeIn(),
                                        exit = shrinkVertically() + fadeOut()
                                    ) {
                                        Column {
                                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(start = 72.dp, end = 20.dp))
                                            // Prioritize Spotify Canvas
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Spacer(modifier = Modifier.width(52.dp))
                                                Text(
                                                    text = "Prioritize Video Canvas",
                                                    style = MaterialTheme.typography.titleMedium.copy(
                                                        fontWeight = FontWeight.SemiBold,
                                                        fontSize = 15.sp
                                                    ),
                                                    color = ObsidianChrome.ink,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                ObsidianSwitch(
                                                    checked = prioritizeSpotifyCanvas,
                                                    onCheckedChange = { isChecked ->
                                                        spotifyViewModel.userPreferencesManager.prioritizeSpotifyCanvas = isChecked
                                                    },
                                                    activeColor = ObsidianChrome.ink
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // Reduced effects for low-RAM / older devices
                            SettingsRow(
                                icon = Icons.Rounded.Speed,
                                title = "Reduced effects",
                                subtitle = if (reducedEffects) "Blur, glass haze and 3D transitions are off" else "Blur, glass haze and 3D transitions are on",
                                trailingContent = {
                                    ObsidianSwitch(
                                        checked = reducedEffects,
                                        onCheckedChange = { isChecked ->
                                            spotifyViewModel.userPreferencesManager.reducedEffects = isChecked
                                        },
                                        activeColor = ObsidianChrome.ink
                                    )
                                }
                            )

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // 2. Synced Lyrics
                            SettingsRow(
                                icon = Icons.AutoMirrored.Rounded.Notes,
                                title = "Synced lyrics",
                                trailingContent = {
                                    ObsidianSwitch(
                                        checked = syncedLyrics,
                                        onCheckedChange = { isChecked ->
                                            spotifyViewModel.userPreferencesManager.syncedLyrics = isChecked
                                        },
                                        activeColor = ObsidianChrome.ink
                                    )
                                }
                            )

                            AnimatedVisibility(
                                visible = syncedLyrics,
                                enter = expandVertically() + fadeIn(),
                                exit = shrinkVertically() + fadeOut()
                            ) {
                                Column {
                                    HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(start = 72.dp, end = 20.dp))
                                    // Blur unfocused lyrics
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Spacer(modifier = Modifier.width(52.dp))
                                        Text(
                                            text = "Blur unfocused lyrics",
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 15.sp
                                            ),
                                            color = ObsidianChrome.ink,
                                            modifier = Modifier.weight(1f)
                                        )
                                        ObsidianSwitch(
                                            checked = lyricsBlur,
                                            onCheckedChange = { isChecked ->
                                                spotifyViewModel.userPreferencesManager.lyricsBlur = isChecked
                                            },
                                            activeColor = ObsidianChrome.ink
                                        )
                                    }

                                    HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(start = 72.dp, end = 20.dp))
                                    // Lyrics sources
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { showLyricsSourcesDialog = true }
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Spacer(modifier = Modifier.width(52.dp))
                                        Text(
                                            text = "Lyrics sources",
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 15.sp
                                            ),
                                            color = ObsidianChrome.ink,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = "Configure Lyrics Sources",
                                            tint = ObsidianChrome.ink.copy(alpha = 0.4f)
                                        )
                                    }

                                    HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(start = 72.dp, end = 20.dp))
                                    // Translation language
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { showTranslationDialog = true }
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Spacer(modifier = Modifier.width(52.dp))
                                        Text(
                                            text = "Translation language",
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 15.sp
                                            ),
                                            color = ObsidianChrome.ink,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = "Configure Translation Language",
                                            tint = ObsidianChrome.ink.copy(alpha = 0.4f)
                                        )
                                    }
                                }
                            }

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // Lyrics Style
                            SettingsRow(
                                icon = Icons.Rounded.AutoAwesome,
                                title = "Lyrics Style",
                                onClick = { showLyricsStyleDialog = true },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = currentStyle,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54))
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            )

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // Linear Progress Bar
                            SettingsRow(
                                icon = Icons.Rounded.LinearScale,
                                title = "Linear Progress Bar",
                                trailingContent = {
                                    ObsidianSwitch(
                                        checked = currentProgressStyle == "Linear",
                                        onCheckedChange = { isChecked ->
                                            val newStyle = if (isChecked) "Linear" else "Wave"
                                            spotifyViewModel.userPreferencesManager.progressBarStyle = newStyle
                                        },
                                        activeColor = ObsidianChrome.ink
                                    )
                                }
                            )

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // Live Background
                            SettingsRow(
                                icon = Icons.Rounded.BlurOn,
                                title = "Live Background",
                                trailingContent = {
                                    ObsidianSwitch(
                                        checked = liveBgEnabled,
                                        onCheckedChange = { isChecked ->
                                            spotifyViewModel.userPreferencesManager.liveBackgroundEnabled = isChecked
                                        },
                                        activeColor = ObsidianChrome.ink
                                    )
                                }
                            )

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // Immersive Player Mode
                            SettingsRow(
                                icon = Icons.Rounded.Fullscreen,
                                title = "Immersive Player Mode",
                                trailingContent = {
                                    ObsidianSwitch(
                                        checked = immersiveModeEnabled,
                                        onCheckedChange = { isChecked ->
                                            spotifyViewModel.userPreferencesManager.immersiveModeEnabled = isChecked
                                        },
                                        activeColor = ObsidianChrome.ink
                                    )
                                }
                            )

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // Vinyl Player Mode
                            SettingsRow(
                                icon = Icons.Rounded.Album,
                                title = "Vinyl Player Mode",
                                trailingContent = {
                                    ObsidianSwitch(
                                        checked = vinylModeEnabled,
                                        onCheckedChange = { isChecked ->
                                            spotifyViewModel.userPreferencesManager.vinylModeEnabled = isChecked
                                        },
                                        activeColor = ObsidianChrome.ink
                                    )
                                }
                            )

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // Music Change Transition
                            SettingsRow(
                                icon = Icons.Rounded.SwapHoriz,
                                title = "Music Change Transition",
                                onClick = { showTrackTransitionDialog = true },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = trackTransitionStyle.shortLabel,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54))
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
                }

                // ── 6. SOCIAL SECTION ──
                if (activeSubPage == SettingsSubPage.SOCIAL) {
                item(key = "section_social") {
                    Column(modifier = Modifier.elasticListOverscrollItem(settingsOverscroll, "section_social")) {
                        SocialSettingsContent(
                            discordRpcManager = spotifyViewModel.discordRpcManager,
                            listenTogetherManager = spotifyViewModel.listenTogetherManager,
                            onShowMessage = { msg ->
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar(msg)
                                }
                            },
                        )
                    }
                }
                }

                if (activeSubPage == null) {
                // ── 5. YOUR DATA SECTION ──
                item(key = "section_your_data") {
                    Column(modifier = Modifier.elasticListOverscrollItem(settingsOverscroll, "section_your_data")) {
                        Text(
                            text = "YOUR DATA",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = SectionHeadingFontFamily,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            ),
                            color = ObsidianChrome.muted,
                            modifier = Modifier.padding(start = 32.dp, end = 20.dp, bottom = 8.dp)
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(ObsidianChrome.background)
                        ) {
                            SettingsRow(
                                icon = Icons.Rounded.FileDownload,
                                title = "Export Data (JSON)",
                                subtitle = "Backup listening history and feed to a JSON file",
                                onClick = { exportLauncher.launch("obsidian_data_backup.json") },
                                trailingContent = {
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            )

                            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            SettingsRow(
                                icon = Icons.Rounded.FileUpload,
                                title = "Import Data (JSON)",
                                subtitle = "Restore history and feed from a JSON backup file",
                                onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                                trailingContent = {
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            )
                        }
                    }
                }

                // ── MORE SECTION ──
                item(key = "section_more") {
                    Column(modifier = Modifier.elasticListOverscrollItem(settingsOverscroll, "section_more")) {
                        Text(
                            text = "MORE",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = SectionHeadingFontFamily,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            ),
                            color = ObsidianChrome.muted,
                            modifier = Modifier.padding(start = 32.dp, end = 20.dp, bottom = 8.dp)
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(ObsidianChrome.background)
                        ) {
                            SettingsRow(
                                icon = Icons.Rounded.SystemUpdate,
                                title = "Check Update",
                                subtitle = if (updateState is com.varun.obsidian.core.updater.UpdateState.UpdateAvailable) {
                                    "Update available (${(updateState as com.varun.obsidian.core.updater.UpdateState.UpdateAvailable).info.versionName})"
                                } else {
                                    "Check for the latest features & updates"
                                },
                                onClick = { onNavigateToCheckUpdate() },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (updateState is com.varun.obsidian.core.updater.UpdateState.UpdateAvailable) {
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .clip(CircleShape)
                                                    .background(ObsidianChrome.ink)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                        }
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            )

                            HorizontalDivider(
                                color = Color(0xFF1E2028),
                                thickness = 0.75.dp,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )

                            SettingsRow(
                                icon = Icons.Rounded.Info,
                                title = "About Us",
                                subtitle = "V${com.varun.obsidian.BuildConfig.VERSION_NAME.trimStart('v', 'V')} • App details, licenses, and contributors",
                                onClick = { onNavigateToAbout() },
                                trailingContent = {
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            )
                        }
                    }
                }
                } // end root-only bottom sections
                    }
                }
            }
        }

        if (showThemePicker) {
            val selectionFeedback = rememberSelectionFeedback()
            com.varun.obsidian.core.components.ObsidianDialog(
                visible = true,
                onDismissRequest = { showThemePicker = false },
                useDialogWindow = true,
                hazeState = null,
                containerColor = MaterialTheme.obsidian.bgSurface,
                borderColor = MaterialTheme.obsidian.textPrimary.copy(alpha = 0.13f),
                title = "Theme",
                useLightThemePalette = true,
                showButtons = false
            ) {
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    AppThemeMode.entries.forEach { option ->
                        val selected = option == themeMode
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selected) MaterialTheme.obsidian.accentMuted else Color.Transparent)
                                .selectable(selected = selected, role = Role.RadioButton) {
                                    if (!selected) {
                                        selectionFeedback()
                                        spotifyViewModel.userPreferencesManager.themeMode = option
                                    }
                                    showThemePicker = false
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = option.label,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.obsidian.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            if (selected) Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.obsidian.accentPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }

        // Native Lossless Quality Picker Dialog
        if (showMonochromeFocusDialog) {
            com.varun.obsidian.core.components.ObsidianDialog(
                visible = true,
                onDismissRequest = { showMonochromeFocusDialog = false },
                useDialogWindow = true,
                hazeState = null,
                containerColor = ObsidianChrome.neutral(Color.Black, LightModalStyle.surface),
                borderColor = ObsidianChrome.neutral(Color.White.copy(alpha = 0.10f), LightModalStyle.border),
                title = "Native Lossless Quality",
                showButtons = false,
                scrollableContent = true
            ) {
                com.varun.obsidian.core.sources.monochrome.MonochromeFocusQuality.entries.forEach { tier ->
                    val isSelected = tier == monochromeFocusQuality
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isSelected) ObsidianChrome.neutral(Color(0xFF222226), LightModalStyle.disabled) else Color.Transparent)
                            .clickable {
                                spotifyViewModel.userPreferencesManager.monochromeFocusQuality = tier
                                spotifyViewModel.playbackController.reloadCurrentQuality()
                                showMonochromeFocusDialog = false
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = tier.label,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
                            color = ObsidianChrome.ink,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = ObsidianChrome.ink,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }

        if (showSpotifyAuthDialog) {
            SpotifyCanvasAuthDialog(
                userPreferencesManager = spotifyViewModel.userPreferencesManager,
                onDismiss = { showSpotifyAuthDialog = false }
            )
        }

        if (showLyricsSourcesDialog) {
            LyricsSourcesDialog(
                userPreferencesManager = spotifyViewModel.userPreferencesManager,
                onDismiss = { showLyricsSourcesDialog = false }
            )
        }

        if (showTranslationDialog) {
            TranslationLanguageDialog(
                userPreferencesManager = spotifyViewModel.userPreferencesManager,
                onDismiss = { showTranslationDialog = false }
            )
        }

        if (showAudioPipelineDialog) {
            com.varun.obsidian.features.player.AudioPipelineDialog(
                userPreferencesManager = spotifyViewModel.userPreferencesManager,
                crossfadeCoordinator = spotifyViewModel.playbackController.crossfadeCoordinatorInstance,
                dspManager = dspManager,
                onDismiss = { showAudioPipelineDialog = false }
            )
        }

        if (showLyricsStyleDialog) {
            com.varun.obsidian.core.components.ObsidianDialog(
                visible = showLyricsStyleDialog,
                onDismissRequest = { showLyricsStyleDialog = false },
                useDialogWindow = true,
                hazeState = null,
                containerColor = ObsidianChrome.neutral(Color.Black, LightModalStyle.surface),
                borderColor = ObsidianChrome.neutral(Color.White.copy(alpha = 0.10f), LightModalStyle.border),
                title = "Lyrics Style",
                useLightThemePalette = true,
                showButtons = false,
                scrollableContent = true
            ) {
                val currentLyricsStyle by spotifyViewModel.userPreferencesManager.lyricsStyleFlow.collectAsStateWithLifecycle()
                val styles = listOf(
                    "Dynamic",
                    "Timeline",
                    "Kinetic",
                    "Classic",
                    "Obsidian Style"
                )
                styles.forEach { styleName ->
                    val isSelected = currentLyricsStyle == styleName
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isSelected) ObsidianChrome.neutral(Color(0xFF222226), LightModalStyle.disabled) else Color.Transparent)
                            .clickable {
                                spotifyViewModel.userPreferencesManager.lyricsStyle = styleName
                                showLyricsStyleDialog = false
                            }
                            .padding(vertical = 12.dp, horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = styleName,
                            color = ObsidianChrome.ink,
                            fontSize = 16.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "Selected",
                                tint = ObsidianChrome.ink,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                }
            }
        }

        if (showTrackTransitionDialog) {
            com.varun.obsidian.core.components.ObsidianDialog(
                visible = showTrackTransitionDialog,
                onDismissRequest = { showTrackTransitionDialog = false },
                useDialogWindow = true,
                hazeState = null,
                containerColor = ObsidianChrome.neutral(Color.Black, LightModalStyle.surface),
                borderColor = ObsidianChrome.neutral(Color.White.copy(alpha = 0.10f), LightModalStyle.border),
                title = "Music Change Transition",
                useLightThemePalette = true,
                showButtons = false,
                scrollableContent = true
            ) {
                val selectedTransition by spotifyViewModel.userPreferencesManager.trackTransitionStyleFlow.collectAsStateWithLifecycle()
                TrackTransitionStyle.entries.forEach { style ->
                    val isSelected = selectedTransition == style
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isSelected) ObsidianChrome.neutral(Color(0xFF222226), MaterialTheme.obsidian.accentMuted) else Color.Transparent)
                            .clickable {
                                spotifyViewModel.userPreferencesManager.trackTransitionStyle = style
                                showTrackTransitionDialog = false
                            }
                            .padding(vertical = 12.dp, horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = style.label,
                            color = ObsidianChrome.ink,
                            fontSize = 16.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "Selected",
                                tint = ObsidianChrome.ink,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                }
            }
        }

        // Download Quality Selection Dialog
        com.varun.obsidian.core.components.ObsidianDialog(
            visible = showDownloadQualityDialog,
            onDismissRequest = { showDownloadQualityDialog = false },
            useDialogWindow = true,
            hazeState = null,
            containerColor = ObsidianChrome.neutral(Color.Black, LightModalStyle.surface),
            borderColor = ObsidianChrome.neutral(Color.White.copy(alpha = 0.10f), LightModalStyle.border),
            title = "Download Quality",
            useLightThemePalette = true,
                showButtons = false,
            scrollableContent = true
        ) {
            // Obsidian order: Lossless first, then High, then Standard
            DownloadQuality.entries.reversed().forEach { quality ->
                val isSelected = downloadQuality == quality
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isSelected) ObsidianChrome.neutral(Color(0xFF222226), LightModalStyle.disabled) else Color.Transparent)
                        .clickable {
                            spotifyViewModel.userPreferencesManager.downloadQuality = quality
                            if (quality == DownloadQuality.MONOCHROME_LOSSLESS) verifyNativeLosslessIfNeeded()
                            showDownloadQualityDialog = false
                        }
                        .padding(vertical = 12.dp, horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = quality.label,
                        color = ObsidianChrome.ink,
                        fontSize = 16.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.weight(1f)
                    )
                    if (isSelected) {
                        Spacer(modifier = Modifier.width(12.dp))
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Selected",
                            tint = ObsidianChrome.ink,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }



        // AutoMix Performance Selection Dialog
        com.varun.obsidian.core.components.ObsidianDialog(
            visible = showAutomixPerformanceDialog,
            onDismissRequest = { showAutomixPerformanceDialog = false },
            title = "AutoMix Performance",
            showButtons = false,
            useDialogWindow = true,
            hazeState = null,
            containerColor = ObsidianChrome.neutral(Color.Black, LightModalStyle.surface),
            borderColor = ObsidianChrome.neutral(Color.White.copy(alpha = 0.10f), LightModalStyle.border),
            scrollableContent = true
        ) {
            val currentMode by spotifyViewModel.userPreferencesManager.automixPerformanceModeFlow.collectAsStateWithLifecycle()
            com.varun.obsidian.core.audio.AutomixPerformanceMode.entries.forEach { mode ->
                val isSelected = currentMode == mode
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isSelected) ObsidianChrome.neutral(Color(0xFF222226), LightModalStyle.disabled) else Color.Transparent)
                        .clickable {
                            spotifyViewModel.userPreferencesManager.automixPerformanceMode = mode
                            showAutomixPerformanceDialog = false
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = mode.label,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
                        color = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                        modifier = Modifier.weight(1f)
                    )
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = ObsidianChrome.neutral(Color.White, LightModalStyle.selected),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        // Output Precision Selection Dialog
        com.varun.obsidian.core.components.ObsidianDialog(
            visible = showOutputPrecisionDialog,
            onDismissRequest = { showOutputPrecisionDialog = false },
            title = "Output Precision",
            showButtons = false,
            useDialogWindow = true,
            hazeState = null,
            containerColor = ObsidianChrome.neutral(Color.Black, LightModalStyle.surface),
            borderColor = ObsidianChrome.neutral(Color.White.copy(alpha = 0.10f), LightModalStyle.border),
            scrollableContent = true
        ) {
            val currentMode by spotifyViewModel.userPreferencesManager.outputPcmModeFlow.collectAsStateWithLifecycle()
            com.varun.obsidian.core.audio.OutputPcmMode.entries.forEach { mode ->
                val isSelected = currentMode == mode
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isSelected) ObsidianChrome.neutral(Color(0xFF222226), LightModalStyle.disabled) else Color.Transparent)
                        .clickable {
                            spotifyViewModel.userPreferencesManager.outputPcmMode = mode
                            showOutputPrecisionDialog = false
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = mode.label,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
                        color = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                        modifier = Modifier.weight(1f)
                    )
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = ObsidianChrome.neutral(Color.White, LightModalStyle.selected),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
        
        val target = pickingQualityTarget
        if (target != null) {
            val currentSelected = if (target == QualityTarget.WIFI) wifiQuality else cellularQuality
            com.varun.obsidian.core.components.ObsidianDialog(
                visible = true,
                onDismissRequest = { pickingQualityTarget = null },
                useDialogWindow = true,
                hazeState = null,
                containerColor = ObsidianChrome.neutral(Color.Black, LightModalStyle.surface),
                borderColor = ObsidianChrome.neutral(Color.White.copy(alpha = 0.10f), LightModalStyle.border),
                title = "Audio Quality",
                showButtons = false,
                scrollableContent = true
            ) {
                com.varun.obsidian.core.settings.AudioQuality.entries.reversed().forEach { quality ->
                    val isSelected = quality == currentSelected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isSelected) ObsidianChrome.neutral(Color(0xFF222226), LightModalStyle.disabled) else Color.Transparent)
                            .clickable {
                                if (target == QualityTarget.WIFI) {
                                    spotifyViewModel.userPreferencesManager.audioQualityWifi = quality
                                } else {
                                    spotifyViewModel.userPreferencesManager.audioQualityCellular = quality
                                }
                                if (quality == com.varun.obsidian.core.settings.AudioQuality.MONOCHROME_LOSSLESS) {
                                    verifyNativeLosslessIfNeeded()
                                }
                                spotifyViewModel.playbackController.reloadCurrentQuality()
                                pickingQualityTarget = null
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = quality.label,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
                            color = ObsidianChrome.ink,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = ObsidianChrome.ink,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }

        // Spatial Audio Bit-Perfect Info Popup (clear liquid glass with top-right X)
        SpatialBitPerfectInfoDialog(
            visible = showSpatialBitPerfectInfoDialog,
            onDismissRequest = { showSpatialBitPerfectInfoDialog = false }
        )
        

        if (showLogoutDialog) {
            Dialog(
                onDismissRequest = { showLogoutDialog = false },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Box(
                    modifier = Modifier
                        .safeDrawingPadding()
                        .fillMaxWidth(0.85f)
                        .widthIn(max = 460.dp)
                        .clip(RoundedCornerShape(28.dp))
                        .background(ObsidianChrome.background)
                        .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.10f), RoundedCornerShape(28.dp))
                        .padding(24.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Logout,
                            contentDescription = null,
                            tint = Color(0xFFEF4444),
                            modifier = Modifier.size(28.dp)
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "Log Out?",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = ObsidianChrome.ink
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Button(
                                onClick = { showLogoutDialog = false },
                                modifier = Modifier.weight(1f).height(46.dp),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ObsidianChrome.neutral(Color(0xFF222226), LightModalStyle.disabled),
                                    contentColor = ObsidianChrome.ink
                                )
                            ) {
                                Text("Cancel", fontWeight = FontWeight.SemiBold)
                            }

                            Button(
                                onClick = {
                                    showLogoutDialog = false
                                    accountManager.signOut()
                                },
                                modifier = Modifier.weight(1f).height(46.dp),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFFEF4444),
                                    contentColor = ObsidianChrome.ink
                                )
                            ) {
                                Text("Sure", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

        if (showLoginDialog) {
            YouTubeLoginDialog(
                userAccountManager = accountManager,
                onDismissRequest = { showLoginDialog = false },
                onLoginSuccess = { showLoginDialog = false }
            )
        }

        com.varun.obsidian.core.components.ImportTargetPlaylistPickerDialog(
            pendingTrack = pendingTrackForPlaylist,
            playlists = userPlaylists,
            onDismiss = { spotifyViewModel.dismissPendingImportedTrack() },
            onSelectPlaylist = { playlist ->
                spotifyViewModel.confirmAddImportedTrack(playlist) { msg ->
                    coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
                }
            },
            onCreatePlaylist = { name ->
                spotifyViewModel.createPlaylistAndAddImportedTrack(name) { msg ->
                    coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
                }
            }
        )

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .landscapeSafeHorizontalPadding()
                .padding(bottom = 100.dp)
        )
    }
}

@Composable
fun IntegrationsCard(
    selectedTab: Int,
    onTabSelected: (Int) -> Unit,
    spotifyUrl: String,
    onSpotifyUrlChange: (String) -> Unit,
    spotifyImportState: UiState<Unit>,
    onSpotifyImport: () -> Unit,
    onSpotifyClear: () -> Unit,
    ytUrl: String,
    onYtUrlChange: (String) -> Unit,
    ytImportState: UiState<String>,
    onYtImport: () -> Unit,
    onYtClear: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val performHaptic = com.varun.obsidian.core.components.rememberObsidianHaptics()

    LaunchedEffect(spotifyImportState) {
        if (spotifyImportState is UiState.Success) {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }

    LaunchedEffect(ytImportState) {
        if (ytImportState is UiState.Success) {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(ObsidianChrome.neutral(Color(0xFF161820), ObsidianChrome.lightRaised).copy(alpha = 0.85f))
            .padding(20.dp)
    ) {
        // Header with Clean Title & Subtitle
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(ObsidianChrome.ink.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudDownload,
                        contentDescription = null,
                        tint = ObsidianChrome.ink,
                        modifier = Modifier.size(17.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = "Quick Import",
                        color = ObsidianChrome.ink,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Text(
                        text = "Sync playlists & songs instantly",
                        color = ObsidianChrome.ink.copy(alpha = 0.55f),
                        fontSize = 12.sp
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // iOS-Style Frosted Segmented Control with Full Touch & Drag/Slide Support
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(CircleShape)
                .background(ObsidianChrome.ink.copy(alpha = 0.08f))
                .padding(4.dp)
        ) {
            val totalWidth = maxWidth
            val tabWidth = totalWidth / 2
            val density = LocalDensity.current
            val tabWidthPx = with(density) { tabWidth.toPx() }
            val coroutineScope = rememberCoroutineScope()

            val offsetAnimatable = remember {
                Animatable(if (selectedTab == 0) 0f else tabWidthPx)
            }
            var isDragging by remember { mutableStateOf(false) }
            var hasInitializedOffset by remember { mutableStateOf(false) }

            // Sync with external selectedTab updates when not actively dragging
            LaunchedEffect(selectedTab, tabWidthPx) {
                if (tabWidthPx > 0f) {
                    val target = if (selectedTab == 0) 0f else tabWidthPx
                    if (!hasInitializedOffset) {
                        offsetAnimatable.snapTo(target)
                        hasInitializedOffset = true
                    } else if (!isDragging) {
                        offsetAnimatable.animateTo(
                            targetValue = target,
                            animationSpec = spring(
                                dampingRatio = 0.82f,
                                stiffness = Spring.StiffnessMediumLow
                            )
                        )
                    }
                }
            }

            // Current indicator position and drag progress
            val currentOffset = offsetAnimatable.value
            val progress = (currentOffset / tabWidthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)

            // Dynamic pill indicator color interpolating smoothly between Spotify Green and YouTube Red
            val indicatorColor = lerp(Color(0xFF1DB954), Color(0xFFFF0000), progress)

            // Dynamic foreground colors based on continuous progress
            val spotifyTextColor = lerp(ObsidianChrome.ink, ObsidianChrome.ink.copy(alpha = 0.6f), progress)
            val ytTextColor = lerp(ObsidianChrome.ink.copy(alpha = 0.6f), ObsidianChrome.ink, progress)

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(tabWidthPx, selectedTab) {
                        val velocityTracker = VelocityTracker()
                        val touchSlop = viewConfiguration.touchSlop
                        val maxOvershoot = 12f.dp.toPx()

                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            velocityTracker.resetTracking()
                            velocityTracker.addPosition(down.uptimeMillis, down.position)

                            val downX = down.position.x
                            val startIndicatorOffset = offsetAnimatable.value
                            var hasDragged = false

                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break

                                    if (!change.pressed) {
                                        // Pointer up!
                                        if (!hasDragged) {
                                            // Tap gesture
                                            val tapTab = if (change.position.x < tabWidthPx) 0 else 1
                                            if (tapTab != selectedTab) {
                                                performHaptic(com.varun.obsidian.core.components.HapticProfile.NAV_TAB)
                                                onTabSelected(tapTab)
                                            }
                                            coroutineScope.launch {
                                                offsetAnimatable.animateTo(
                                                    targetValue = if (tapTab == 0) 0f else tabWidthPx,
                                                    animationSpec = spring(
                                                        dampingRatio = 0.82f,
                                                        stiffness = Spring.StiffnessMediumLow
                                                    )
                                                )
                                            }
                                        } else {
                                            // Drag gesture ended
                                            isDragging = false
                                            val velocityX = velocityTracker.calculateVelocity().x
                                            val curOffset = offsetAnimatable.value
                                            val targetTab = when {
                                                velocityX > 600f -> 1
                                                velocityX < -600f -> 0
                                                else -> if (curOffset > tabWidthPx * 0.5f) 1 else 0
                                            }

                                            if (targetTab != selectedTab) {
                                                performHaptic(com.varun.obsidian.core.components.HapticProfile.NAV_TAB)
                                                onTabSelected(targetTab)
                                            }

                                            coroutineScope.launch {
                                                offsetAnimatable.animateTo(
                                                    targetValue = if (targetTab == 0) 0f else tabWidthPx,
                                                    animationSpec = spring(
                                                        dampingRatio = 0.82f,
                                                        stiffness = Spring.StiffnessMediumLow
                                                    ),
                                                    initialVelocity = velocityX
                                                )
                                            }
                                        }
                                        break
                                    } else {
                                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                                        val totalDeltaX = change.position.x - downX

                                        if (!hasDragged) {
                                            if (totalDeltaX.absoluteValue > touchSlop) {
                                                hasDragged = true
                                                isDragging = true
                                                change.consume()
                                            }
                                        } else {
                                            change.consume()
                                            val rawOffset = startIndicatorOffset + totalDeltaX
                                            val clampedOffset = when {
                                                rawOffset < 0f -> (rawOffset * 0.2f).coerceAtLeast(-maxOvershoot)
                                                rawOffset > tabWidthPx -> tabWidthPx + ((rawOffset - tabWidthPx) * 0.2f).coerceAtMost(maxOvershoot)
                                                else -> rawOffset
                                            }
                                            coroutineScope.launch {
                                                offsetAnimatable.snapTo(clampedOffset)
                                            }
                                        }
                                    }
                                }
                            } finally {
                                if (isDragging) {
                                    isDragging = false
                                    coroutineScope.launch {
                                        val target = if (offsetAnimatable.value > tabWidthPx * 0.5f) 1 else 0
                                        if (target != selectedTab) {
                                            performHaptic(com.varun.obsidian.core.components.HapticProfile.NAV_TAB)
                                            onTabSelected(target)
                                        }
                                        offsetAnimatable.animateTo(
                                            targetValue = if (target == 0) 0f else tabWidthPx,
                                            animationSpec = spring(
                                                dampingRatio = 0.82f,
                                                stiffness = Spring.StiffnessMediumLow
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }
            ) {
                // Floating indicator pill
                Box(
                    modifier = Modifier
                        .offset { IntOffset(offsetAnimatable.value.roundToInt(), 0) }
                        .width(tabWidth)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(indicatorColor)
                )

                // Foreground Text/Icons in a Row over the sliding indicator
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(2f)
                ) {
                    // Spotify Tab
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = spotifyTextColor,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Spotify",
                                color = spotifyTextColor,
                                fontSize = 13.sp,
                                fontWeight = if (progress < 0.5f) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }

                    // YouTube Tab
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = ytTextColor,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "YouTube",
                                color = ytTextColor,
                                fontSize = 13.sp,
                                fontWeight = if (progress >= 0.5f) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Animated Subtitle with Flip Transition
        AnimatedContent(
            targetState = selectedTab,
            transitionSpec = {
                (fadeIn(tween(200)) + slideInVertically { it / 3 }).togetherWith(fadeOut(tween(150)) + slideOutVertically { -it / 3 })
            },
            label = "tab_subtitle"
        ) { tab ->
            Text(
                text = if (tab == 0) {
                    "Import playlists or songs seamlessly from Spotify"
                } else {
                    "Import playlists or songs from YouTube & YouTube Music"
                },
                color = ObsidianChrome.ink.copy(alpha = 0.58f),
                fontSize = 13.sp
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Fluid Animated Content Carousel (Slide + Crossfade between Spotify and YouTube)
        AnimatedContent(
            targetState = selectedTab,
            transitionSpec = {
                if (targetState > initialState) {
                    (slideInHorizontally(spring(dampingRatio = 0.8f, stiffness = 450f)) { it / 2 } + fadeIn(tween(260)))
                        .togetherWith(slideOutHorizontally(spring(dampingRatio = 0.8f, stiffness = 450f)) { -it / 2 } + fadeOut(tween(180)))
                } else {
                    (slideInHorizontally(spring(dampingRatio = 0.8f, stiffness = 450f)) { -it / 2 } + fadeIn(tween(260)))
                        .togetherWith(slideOutHorizontally(spring(dampingRatio = 0.8f, stiffness = 450f)) { it / 2 } + fadeOut(tween(180)))
                }
            },
            label = "tab_content_carousel"
        ) { tab ->
            if (tab == 0) {
                AnimatedIntegrationInput(
                    url = spotifyUrl,
                    onUrlChange = onSpotifyUrlChange,
                    onClear = onSpotifyClear,
                    onImport = onSpotifyImport,
                    isLoading = spotifyImportState is UiState.Loading,
                    errorMessage = (spotifyImportState as? UiState.Error)?.message,
                    placeholder = "https://open.spotify.com/playlist/... or track/...",
                    serviceColor = Color(0xFF1DB954),
                    focusManager = focusManager,
                    keyboardController = keyboardController,
                    performHaptic = performHaptic
                )
            } else {
                AnimatedIntegrationInput(
                    url = ytUrl,
                    onUrlChange = onYtUrlChange,
                    onClear = onYtClear,
                    onImport = onYtImport,
                    isLoading = ytImportState is UiState.Loading,
                    errorMessage = (ytImportState as? UiState.Error)?.message,
                    placeholder = "https://music.youtube.com/... or youtube.com/watch?v=...",
                    serviceColor = Color(0xFFFF0000),
                    focusManager = focusManager,
                    keyboardController = keyboardController,
                    performHaptic = performHaptic
                )
            }
        }
    }
}


@Composable
private fun AnimatedIntegrationInput(
    url: String,
    onUrlChange: (String) -> Unit,
    onClear: () -> Unit,
    onImport: () -> Unit,
    isLoading: Boolean,
    errorMessage: String?,
    placeholder: String,
    serviceColor: Color,
    focusManager: androidx.compose.ui.focus.FocusManager,
    keyboardController: androidx.compose.ui.platform.SoftwareKeyboardController?,
    performHaptic: (com.varun.obsidian.core.components.HapticProfile) -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    val isValid = url.isNotBlank() && !isLoading

    // Handle Back Press to dismiss keyboard and clear focus
    BackHandler(enabled = isFocused) {
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    // Detect when keyboard (IME) is closed by user to automatically clear focus
    val density = LocalDensity.current
    val imeBottom = WindowInsets.ime.getBottom(density)
    val isKeyboardOpen = imeBottom > 0

    LaunchedEffect(isKeyboardOpen) {
        if (!isKeyboardOpen && isFocused) {
            focusManager.clearFocus()
        }
    }

    val isTypingActive = isFocused || (url.isNotEmpty() && !isLoading)

    val borderGlowAlpha by animateFloatAsState(
        targetValue = if (isFocused) 0.40f else 0.0f,
        animationSpec = tween(250),
        label = "input_border_glow"
    )

    val borderColor by animateColorAsState(
        targetValue = if (isFocused) serviceColor else Color(0xFF282B38),
        animationSpec = tween(250),
        label = "input_border_color"
    )

    // Animated Typing Line Expansion Progress (0 to 1)
    val typingLineWidth by animateFloatAsState(
        targetValue = if (isTypingActive && isKeyboardOpen) 1.0f else if (isFocused) 0.85f else 0.0f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 450f),
        label = "typing_line_width"
    )

    // Continuous Shimmer Wave Animation for the Typing Line
    val shimmerTransition = rememberInfiniteTransition(label = "typing_shimmer_transition")
    val shimmerOffset by shimmerTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1000f,
        animationSpec = infiniteRepeatable(
            animation = tween(1800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "typing_shimmer_offset"
    )

    // Arrow button spring pop scale
    val buttonScale by animateFloatAsState(
        targetValue = if (isValid) 1.05f else 0.94f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 500f),
        label = "arrow_btn_scale"
    )

    val buttonBgColor by animateColorAsState(
        targetValue = if (isValid) serviceColor else Color(0xFF20232E),
        animationSpec = tween(250),
        label = "arrow_btn_bg"
    )

    val buttonGlowAlpha by animateFloatAsState(
        targetValue = if (isValid) 0.50f else 0.0f,
        animationSpec = tween(250),
        label = "arrow_btn_glow"
    )

    // Subtle breathing nudge on the arrow when ready to import
    val infiniteTransition = rememberInfiniteTransition(label = "arrow_nudge_transition")
    val arrowNudgeX by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = if (isValid) 3.5f else 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "arrow_nudge"
    )

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            // Text Box with animated focus glow, circular shape and typing line
            Column(modifier = Modifier.weight(1f)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .then(
                            if (borderGlowAlpha > 0.01f) {
                                Modifier.shadow(
                                    elevation = 8.dp,
                                    shape = CircleShape,
                                    spotColor = serviceColor.copy(alpha = borderGlowAlpha),
                                    ambientColor = serviceColor.copy(alpha = borderGlowAlpha)
                                )
                            } else Modifier
                        )
                ) {
                    OutlinedTextField(
                        value = url,
                        onValueChange = onUrlChange,
                        placeholder = { Text(placeholder, color = ObsidianChrome.muted, fontSize = 13.sp) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Link,
                                contentDescription = null,
                                tint = if (isFocused || url.isNotEmpty()) serviceColor else ObsidianChrome.neutral(Color(0xFF6B7280), Color(0xFF5C5850)),
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = {
                            androidx.compose.animation.AnimatedVisibility(
                                visible = url.isNotEmpty() && !isLoading,
                                enter = scaleIn(spring(dampingRatio = 0.65f, stiffness = 500f)) + fadeIn(),
                                exit = scaleOut() + fadeOut()
                            ) {
                                IconButton(
                                    onClick = {
                                        performHaptic(com.varun.obsidian.core.components.HapticProfile.TAP)
                                        onClear()
                                    },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Clear link",
                                        tint = ObsidianChrome.muted,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            imeAction = ImeAction.Done,
                            keyboardType = KeyboardType.Uri
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (isValid) {
                                    performHaptic(com.varun.obsidian.core.components.HapticProfile.CONFIRM)
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                    onImport()
                                }
                            }
                        ),
                        singleLine = true,
                        enabled = !isLoading,
                        modifier = Modifier
                            .fillMaxSize()
                            .onFocusChanged { isFocused = it.isFocused },
                        shape = CircleShape,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = borderColor,
                            unfocusedBorderColor = borderColor,
                            focusedTextColor = ObsidianChrome.ink,
                            unfocusedTextColor = ObsidianChrome.ink,
                            focusedContainerColor = Color(0xFF141414),
                            unfocusedContainerColor = Color(0xFF141414)
                        )
                    )
                }

                // Glowing Shimmering Typing Line beneath text box
                if (typingLineWidth > 0.01f) {
                    Spacer(modifier = Modifier.height(5.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(typingLineWidth)
                                .height(3.dp)
                                .shadow(
                                    elevation = 6.dp,
                                    shape = RoundedCornerShape(2.dp),
                                    spotColor = serviceColor,
                                    ambientColor = serviceColor.copy(alpha = 0.5f)
                                )
                                .clip(RoundedCornerShape(2.dp))
                                .background(
                                    Brush.horizontalGradient(
                                        colors = listOf(
                                            serviceColor.copy(alpha = 0.2f),
                                            serviceColor,
                                            ObsidianChrome.ink,
                                            serviceColor,
                                            serviceColor.copy(alpha = 0.2f)
                                        ),
                                        startX = shimmerOffset - 400f,
                                        endX = shimmerOffset + 400f
                                    )
                                )
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            // Action Arrow Button with Spring Pop, Neon Backglow & Arrow Nudge
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .graphicsLayer {
                        scaleX = buttonScale
                        scaleY = buttonScale
                    }
                    .then(
                        if (buttonGlowAlpha > 0.01f) {
                            Modifier.shadow(
                                elevation = 10.dp,
                                shape = CircleShape,
                                spotColor = serviceColor.copy(alpha = buttonGlowAlpha),
                                ambientColor = serviceColor.copy(alpha = buttonGlowAlpha)
                            )
                        } else Modifier
                    )
                    .clip(CircleShape)
                    .background(buttonBgColor)
                    .pressableScale(0.88f, hapticsEnabled = false)
                    .clickable(enabled = isValid) {
                        performHaptic(com.varun.obsidian.core.components.HapticProfile.CONFIRM)
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        onImport()
                    },
                contentAlignment = Alignment.Center
            ) {
                AnimatedContent(
                    targetState = isLoading,
                    transitionSpec = {
                        (fadeIn(tween(200)) + scaleIn(spring(dampingRatio = 0.65f, stiffness = 500f)))
                            .togetherWith(fadeOut(tween(150)) + scaleOut())
                    },
                    label = "arrow_btn_content"
                ) { loading ->
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            color = ObsidianChrome.ink,
                            strokeWidth = 2.5.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = "Import",
                            tint = if (isValid) ObsidianChrome.ink else ObsidianChrome.neutral(Color(0xFF6B7280), Color(0xFF5C5850)),
                            modifier = Modifier
                                .size(22.dp)
                                .offset(x = if (isValid) arrowNudgeX.dp else 0.dp)
                        )
                    }
                }
            }
        }

        if (errorMessage != null) {
            Spacer(modifier = Modifier.height(8.dp))
            AnimatedVisibility(
                visible = true,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Text(
                    text = errorMessage,
                    color = Color(0xFFFF5252),
                    fontSize = 13.sp,
                    modifier = Modifier.padding(start = 12.dp)
                )
            }
        }
    }
}

/** One icon+text row inside the lossless warning card. */
@Composable
private fun QualityWarningLine(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color(0xFF9CA3AF),
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = text,
            fontSize = 13.sp,
            color = ObsidianChrome.ink.copy(alpha = 0.9f),
            lineHeight = 18.sp
        )
    }
}

/**
 * Universal setting row matching the pure black card style:
 * - Symbol: pure white icon
 * - Icon background: dark grey circle (0xFF262833)
 * - Trailing content: monochrome ObsidianSwitch or navigation chevron
 */
@Composable
private fun SpatialBitPerfectInfoDialog(
    visible: Boolean,
    onDismissRequest: () -> Unit,
) {
    var isDialogWindowPresent by remember { mutableStateOf(visible) }
    var isVisible by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) {
            isDialogWindowPresent = true
            androidx.compose.runtime.withFrameNanos { }
            isVisible = true
        } else {
            isVisible = false
            delay(260)
            isDialogWindowPresent = false
        }
    }

    if (!isDialogWindowPresent) return

    val view = androidx.compose.ui.platform.LocalView.current
    SideEffect {
        val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        if (window != null) {
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                window.setBackgroundBlurRadius(80)
            }
        }
    }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = androidx.compose.ui.window.DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = visible,
                    onClick = onDismissRequest
                ),
            contentAlignment = Alignment.Center
        ) {
            AnimatedVisibility(
                visible = isVisible,
                enter = fadeIn(tween(260, easing = FastOutSlowInEasing)) +
                    scaleIn(initialScale = 0.92f, animationSpec = spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMediumLow)),
                exit = fadeOut(tween(200, easing = FastOutLinearInEasing)) +
                    scaleOut(targetScale = 0.94f, animationSpec = tween(200, easing = FastOutLinearInEasing))
            ) {
                val cardShape = RoundedCornerShape(32.dp)
                val cardBg = ObsidianChrome.neutral(Color.Black, LightModalStyle.surface)
                val cardBorder = ObsidianChrome.neutral(Color.White.copy(alpha = 0.10f), LightModalStyle.border)
                val titleColor = ObsidianChrome.neutral(Color.White, LightModalStyle.title)
                val bodyColor = ObsidianChrome.neutral(Color.White.copy(alpha = 0.72f), LightModalStyle.supporting)
                val quietColor = ObsidianChrome.neutral(Color.White.copy(alpha = 0.50f), LightModalStyle.quiet)
                val iconBadgeBg = ObsidianChrome.neutral(Color(0xFF1A1A1F), Color(0xFFEDE8DF))
                val calloutBg = ObsidianChrome.neutral(Color(0xFF141418), LightModalStyle.disabled)
                val closePillBg = ObsidianChrome.neutral(Color.White.copy(alpha = 0.10f), Color.Black.copy(alpha = 0.06f))

                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.85f)
                        .widthIn(max = 460.dp)
                        .clip(cardShape)
                        .background(cardBg)
                        .border(1.dp, cardBorder, cardShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {}
                        )
                        .padding(horizontal = 24.dp, vertical = 24.dp)
                ) {
                    // Top-right close X button (no outline)
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(closePillBg)
                            .pressableScale(0.90f)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onDismissRequest
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close",
                            tint = titleColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(iconBadgeBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SurroundSound,
                                contentDescription = null,
                                tint = titleColor,
                                modifier = Modifier.size(24.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        Text(
                            text = "Spatial Audio Unavailable",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 19.sp
                            ),
                            color = titleColor,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 24.dp)
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        Text(
                            text = "Spatial Audio is paused while Bit-Perfect mode is enabled.",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 14.sp,
                                lineHeight = 20.sp
                            ),
                            color = bodyColor,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(calloutBg)
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                        ) {
                            Text(
                                text = "Bit-Perfect bypasses audio effects and spatial processing so playback stays bit-exact from source to output.",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp
                                ),
                                color = bodyColor,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Text(
                            text = "Turn off Bit-Perfect mode to use Spatial Audio.",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp
                            ),
                            color = quietColor,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null
) {
    val rowModifier = Modifier
        .fillMaxWidth()
        .then(if (!enabled) Modifier.alpha(0.38f) else Modifier)
        .then(if (enabled && onClick != null) Modifier.pressableScale(0.985f, hapticsEnabled = false).tapHapticClickable(onClick = onClick) else Modifier)
        .padding(horizontal = 16.dp, vertical = 16.dp)

    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(ObsidianChrome.neutral(Color(0xFF262833), Color(0xFFEDE8DF))),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ObsidianChrome.ink,
                modifier = Modifier.size(18.dp)
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp
                ),
                color = ObsidianChrome.ink
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54))
                )
            }
        }

        if (trailingContent != null) {
            Spacer(modifier = Modifier.width(10.dp))
            trailingContent()
        }
    }
}


@Composable
private fun SettingsCategoryRow(
    title: String,
    statusText: String? = null,
    statusColor: Color = Color(0xFFEF4444),
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Transparent)
            .pressableScale(0.985f, hapticsEnabled = false)
            .tapHapticClickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
            ),
            color = ObsidianChrome.ink,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!statusText.isNullOrBlank()) {
                Text(
                    text = statusText,
                    color = statusColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
internal fun MiniResetButton(
    contentDescription: String,
    onClick: () -> Unit,
) {
    val mutedInk = ObsidianChrome.neutral(Color(0xFF9BA3B4), Color(0xFF5F5B54))
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(ObsidianChrome.ink.copy(alpha = 0.08f))
            .clickable(role = Role.Button, onClickLabel = contentDescription, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.RestartAlt,
            contentDescription = contentDescription,
            tint = mutedInk,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = "Reset",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = mutedInk,
        )
    }
}

@Composable
private fun ReverbSettingSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    mutedInk: Color,
    onValueChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = ObsidianChrome.ink,
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                color = mutedInk,
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = ObsidianChrome.ink,
                activeTrackColor = ObsidianChrome.ink,
                inactiveTrackColor = ObsidianChrome.ink.copy(alpha = 0.16f),
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private enum class SettingsSubPage(val title: String) {
    PLAYBACK("Playback"),
    SPATIAL_8D_REVERB("8D & Reverb"),
    AUDIO_QUALITY("Audio Quality"),
    NATIVE_LOSSLESS("Native Lossless"),
    DOWNLOADS("Downloads"),
    APPEARANCE("Appearance"),
    SOCIAL("Social"),
}

private enum class QualityTarget {
    WIFI,
    CELLULAR
}
