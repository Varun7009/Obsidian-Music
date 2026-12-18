package com.varun.obsidian.features.profile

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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
    var showMonochromeFocusDialog by remember { mutableStateOf(false) }
    var showMonochromeChallengeDialog by remember { mutableStateOf(false) }
    var monochromeChallengeError by remember { mutableStateOf<String?>(null) }
    var monochromeChallengeBusy by remember { mutableStateOf(false) }
    val hasValidMonochromeSession = remember(monochromeSessionToken, monochromeSessionExpiresAtSec) {
        monochromeSessionToken.isNotBlank() &&
            (monochromeSessionExpiresAtSec == 0L || monochromeSessionExpiresAtSec - 60L > (System.currentTimeMillis() / 1000L))
    }
    fun verifyNativeLosslessIfNeeded() {
        if (!spotifyViewModel.userPreferencesManager.hasValidMonochromeSession() || monochromeSessionAlert) {
            monochromeChallengeError = null
            showMonochromeChallengeDialog = true
        }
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
        activeSubPage = null
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .backdropSource(state = localHazeState)
                .background(Color(0xFF000000))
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
                        onClick = { activeSubPage = null },
                        modifier = Modifier.padding(end = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White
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
                    color = Color.White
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
                        contentPadding = PaddingValues(bottom = 130.dp),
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
                                    .background(Color.Black)
                                    .border(
                                        1.dp,
                                        if (needsRelogin) Color(0xFFEF4444).copy(alpha = 0.55f) else Color.White.copy(alpha = 0.10f),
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
                                            .background(Color(0xFF2E313D)),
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
                                                colorFilter = ColorFilter.tint(Color.White),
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
                                            color = Color.White,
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
                                    .background(Color.Black)
                                    .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(20.dp))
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
                                            .background(Color(0xFF2E313D)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Image(
                                            painter = painterResource(id = R.drawable.ic_profile_placeholder_white),
                                            contentDescription = null,
                                            contentScale = ContentScale.Fit,
                                            colorFilter = ColorFilter.tint(Color.White),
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
                                            color = Color.White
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
                                            .background(Color.White.copy(alpha = 0.12f))
                                            .pressableScale(0.95f, hapticsEnabled = false)
                                            .tapHapticClickable { showLoginDialog = true }
                                            .padding(horizontal = 14.dp, vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "Sign In",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color.White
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
                                color = Color.White,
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
                                    .background(Color(0xFF22242B))
                                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(20.dp))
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
                                            .background(Color.White.copy(alpha = 0.1f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.SystemUpdate,
                                            contentDescription = "Update Available",
                                            tint = Color.White,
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
                                            color = Color.White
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
                                        tint = Color(0xFF8E95A5),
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
                        HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))
                        SettingsCategoryRow(
                            title = "Audio Quality",
                            onClick = { activeSubPage = SettingsSubPage.AUDIO_QUALITY }
                        )
                        if (showMonochromeCard) {
                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))
                            val monochromeVerified = hasValidMonochromeSession && !monochromeSessionAlert
                            SettingsCategoryRow(
                                title = "Native Lossless",
                                statusText = if (!monochromeVerified) "Unverified" else null,
                                statusColor = Color(0xFFEF4444),
                                onClick = { activeSubPage = SettingsSubPage.NATIVE_LOSSLESS }
                            )
                        }
                        HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))
                        SettingsCategoryRow(
                            title = "Downloads",
                            onClick = { activeSubPage = SettingsSubPage.DOWNLOADS }
                        )
                        HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))
                        SettingsCategoryRow(
                            title = "Appearance",
                            onClick = { activeSubPage = SettingsSubPage.APPEARANCE }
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
                                .background(Color.Black)
                        ) {
                            val automixEnabled by spotifyViewModel.userPreferencesManager.automixEnabledFlow.collectAsStateWithLifecycle()
                            val automixPerformance by spotifyViewModel.userPreferencesManager.automixPerformanceModeFlow.collectAsStateWithLifecycle()
                            val automixAnalysisEnabled by spotifyViewModel.userPreferencesManager.automixAnalysisEnabledFlow.collectAsStateWithLifecycle()
                            val automixTransitionTimePref by spotifyViewModel.userPreferencesManager.automixTransitionTimeFlow.collectAsStateWithLifecycle()
                            var automixTransitionTime by remember(automixTransitionTimePref) { mutableStateOf(automixTransitionTimePref.toFloat()) }
                            val skipSilenceEnabled by spotifyViewModel.userPreferencesManager.skipSilenceEnabledFlow.collectAsStateWithLifecycle()
                            val spatialAudioEnabled by spotifyViewModel.userPreferencesManager.spatialAudioEnabledFlow.collectAsStateWithLifecycle()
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
                                        activeColor = Color.White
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
                                            color = Color.White,
                                            modifier = Modifier.weight(1f)
                                        )

                                        ObsidianSwitch(
                                            checked = automixAnalysisEnabled,
                                            onCheckedChange = { isChecked ->
                                                spotifyViewModel.userPreferencesManager.automixAnalysisEnabled = isChecked
                                            },
                                            activeColor = Color.White
                                        )
                                    }

                                    AnimatedVisibility(
                                        visible = !automixAnalysisEnabled,
                                        enter = expandVertically() + fadeIn(),
                                        exit = shrinkVertically() + fadeOut()
                                    ) {
                                        Column(modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
                                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
                                            Spacer(modifier = Modifier.height(10.dp))
                                            Text(
                                                text = "Fallback Transition Time",
                                                style = MaterialTheme.typography.titleMedium.copy(
                                                    fontWeight = FontWeight.SemiBold,
                                                    fontSize = 15.sp
                                                ),
                                                color = Color.White
                                            )
                                            Spacer(modifier = Modifier.height(8.dp))
                                            ObsidianDurationSlider(
                                                value = automixTransitionTime,
                                                onValueChange = { automixTransitionTime = it },
                                                onValueChangeFinished = {
                                                    spotifyViewModel.userPreferencesManager.automixTransitionTime = automixTransitionTime.toInt()
                                                },
                                                valueRange = 5f..30f,
                                                activeColor = Color.White,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    }
                                }
                            }

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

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
                                            color = Color(0xFF8E95A5)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = Color(0xFF8E95A5),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            )

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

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
                                        activeColor = Color.White
                                    )
                                }
                            )

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // ── 5. SPATIAL AUDIO ──
                            SettingsRow(
                                icon = Icons.Rounded.SurroundSound,
                                title = "Spatial Audio",
                                onClick = {
                                    spotifyViewModel.userPreferencesManager.spatialAudioEnabled = !spatialAudioEnabled
                                },
                                trailingContent = {
                                    ObsidianSwitch(
                                        checked = spatialAudioEnabled,
                                        onCheckedChange = { isChecked ->
                                            spotifyViewModel.userPreferencesManager.spatialAudioEnabled = isChecked
                                        },
                                        activeColor = Color.White
                                    )
                                }
                            )

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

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
                                            color = Color(0xFF8E95A5)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = Color(0xFF8E95A5),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            )

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // ── 7. AUDIO PIPELINE ──
                            SettingsRow(
                                icon = Icons.Rounded.GraphicEq,
                                title = "Audio Pipeline",
                                onClick = { showAudioPipelineDialog = true },
                                trailingContent = {
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = Color(0xFF8E95A5),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            )

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            // ── 8. EQUALIZER (JADOO DSP) ──
                            SettingsRow(
                                icon = Icons.Rounded.Tune,
                                title = "Equalizer",
                                onClick = onNavigateToEqualizer,
                                trailingContent = {
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = Color(0xFF8E95A5),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            )
                        }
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
                                .background(Color.Black)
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
                                        tint = Color(0xFF8E95A5),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            )

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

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
                                                    .background(Color(0xFF262833))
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
                                            color = Color(0xFF8E95A5),
                                            fontSize = 14.sp
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = Color(0xFF8E95A5),
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            )

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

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
                                                    .background(Color(0xFF262833))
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
                                            color = Color(0xFF8E95A5),
                                            fontSize = 14.sp
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = Color(0xFF8E95A5),
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            )

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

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
                                        activeColor = Color.White
                                    )
                                }
                            )

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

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
                                        activeColor = Color.White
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
                                    .background(Color.Black)
                            ) {
                                SettingsRow(
                                    icon = Icons.Rounded.HighQuality,
                                    title = "Focus Quality",
                                    onClick = { showMonochromeFocusDialog = true },
                                    trailingContent = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = monochromeFocusQuality.codecSummary,
                                                color = Color(0xFF8E95A5),
                                                fontSize = 13.sp
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Icon(
                                                imageVector = Icons.Rounded.ChevronRight,
                                                contentDescription = null,
                                                tint = Color(0xFF8E95A5),
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                )

                                HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                                val sessionOk = hasValidMonochromeSession && !monochromeSessionAlert
                                SettingsRow(
                                    icon = Icons.Rounded.VerifiedUser,
                                    title = "Native Lossless Session",
                                    onClick = {
                                        monochromeChallengeError = null
                                        showMonochromeChallengeDialog = true
                                    },
                                    trailingContent = {
                                        Text(
                                            text = if (sessionOk) "Verified" else "Unverified",
                                            color = if (sessionOk) Color(0xFF34D399) else Color(0xFFEF4444),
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
                                .background(Color.Black)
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
                                            color = Color.White.copy(alpha = 0.7f)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = Color(0xFF8E95A5),
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            )

                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.08f),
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
                                            activeColor = Color.White
                                        )
                                    }
                                }
                            )

                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.08f),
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
                                            color = Color.White.copy(alpha = 0.7f)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = Color(0xFF8E95A5),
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
                                .background(Color.Black)
                        ) {
                            val showCanvas by spotifyViewModel.userPreferencesManager.showCanvasFlow.collectAsStateWithLifecycle()
                            val currentStyle by spotifyViewModel.userPreferencesManager.lyricsStyleFlow.collectAsStateWithLifecycle()
                            val currentProgressStyle by spotifyViewModel.userPreferencesManager.progressBarStyleFlow.collectAsStateWithLifecycle()
                            val liveBgEnabled by spotifyViewModel.userPreferencesManager.liveBackgroundEnabledFlow.collectAsStateWithLifecycle()
                            val immersiveModeEnabled by spotifyViewModel.userPreferencesManager.immersiveModeEnabledFlow.collectAsStateWithLifecycle()
                            val trackTransitionStyle by spotifyViewModel.userPreferencesManager.trackTransitionStyleFlow.collectAsStateWithLifecycle()
                            val showCanvasInLyrics by spotifyViewModel.userPreferencesManager.showCanvasInLyricsFlow.collectAsStateWithLifecycle()
                            val spotifySpdcToken by spotifyViewModel.userPreferencesManager.spotifySpdcTokenFlow.collectAsStateWithLifecycle()
                            val spotifyExpired by com.varun.obsidian.core.data.canvas.SpotifyToken.needsSignIn.collectAsStateWithLifecycle()
                            val prioritizeSpotifyCanvas by spotifyViewModel.userPreferencesManager.prioritizeSpotifyCanvasFlow.collectAsStateWithLifecycle()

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
                                        activeColor = Color.White
                                    )
                                }
                            )

                            AnimatedVisibility(
                                visible = showCanvas,
                                enter = expandVertically() + fadeIn(),
                                exit = shrinkVertically() + fadeOut()
                            ) {
                                Column {
                                    HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(start = 72.dp, end = 20.dp))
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
                                            color = Color.White,
                                            modifier = Modifier.weight(1f)
                                        )
                                        ObsidianSwitch(
                                            checked = canvasOverCellular,
                                            onCheckedChange = { isChecked ->
                                                spotifyViewModel.userPreferencesManager.canvasOverCellular = isChecked
                                            },
                                            activeColor = Color.White
                                        )
                                    }

                                    HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(start = 72.dp, end = 20.dp))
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
                                            color = Color.White,
                                            modifier = Modifier.weight(1f)
                                        )
                                        ObsidianSwitch(
                                            checked = showCanvasInLyrics,
                                            onCheckedChange = { isChecked ->
                                                spotifyViewModel.userPreferencesManager.showCanvasInLyrics = isChecked
                                            },
                                            activeColor = Color.White
                                        )
                                    }

                                    HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(start = 72.dp, end = 20.dp))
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
                                            color = Color.White,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = "Configure Spotify Canvas",
                                            tint = Color.White.copy(alpha = 0.4f)
                                        )
                                    }

                                    AnimatedVisibility(
                                        visible = spotifySpdcToken.isNotBlank(),
                                        enter = expandVertically() + fadeIn(),
                                        exit = shrinkVertically() + fadeOut()
                                    ) {
                                        Column {
                                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(start = 72.dp, end = 20.dp))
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
                                                    color = Color.White,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                ObsidianSwitch(
                                                    checked = prioritizeSpotifyCanvas,
                                                    onCheckedChange = { isChecked ->
                                                        spotifyViewModel.userPreferencesManager.prioritizeSpotifyCanvas = isChecked
                                                    },
                                                    activeColor = Color.White
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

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
                                        activeColor = Color.White
                                    )
                                }
                            )

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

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
                                        activeColor = Color.White
                                    )
                                }
                            )

                            AnimatedVisibility(
                                visible = syncedLyrics,
                                enter = expandVertically() + fadeIn(),
                                exit = shrinkVertically() + fadeOut()
                            ) {
                                Column {
                                    HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(start = 72.dp, end = 20.dp))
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
                                            color = Color.White,
                                            modifier = Modifier.weight(1f)
                                        )
                                        ObsidianSwitch(
                                            checked = lyricsBlur,
                                            onCheckedChange = { isChecked ->
                                                spotifyViewModel.userPreferencesManager.lyricsBlur = isChecked
                                            },
                                            activeColor = Color.White
                                        )
                                    }

                                    HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(start = 72.dp, end = 20.dp))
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
                                            color = Color.White,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = "Configure Lyrics Sources",
                                            tint = Color.White.copy(alpha = 0.4f)
                                        )
                                    }

                                    HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(start = 72.dp, end = 20.dp))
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
                                            color = Color.White,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = "Configure Translation Language",
                                            tint = Color.White.copy(alpha = 0.4f)
                                        )
                                    }
                                }
                            }

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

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
                                            color = Color(0xFF8E95A5)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = Color(0xFF8E95A5),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            )

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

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
                                        activeColor = Color.White
                                    )
                                }
                            )

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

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
                                        activeColor = Color.White
                                    )
                                }
                            )

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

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
                                        activeColor = Color.White
                                    )
                                }
                            )

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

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
                                            color = Color(0xFF8E95A5)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = Color(0xFF8E95A5),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            )
                        }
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
                            color = Color.Gray,
                            modifier = Modifier.padding(start = 32.dp, end = 20.dp, bottom = 8.dp)
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color.Black)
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
                                        tint = Color(0xFF8E95A5),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            )

                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(horizontal = 20.dp))

                            SettingsRow(
                                icon = Icons.Rounded.FileUpload,
                                title = "Import Data (JSON)",
                                subtitle = "Restore history and feed from a JSON backup file",
                                onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                                trailingContent = {
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = Color(0xFF8E95A5),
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
                            color = Color.Gray,
                            modifier = Modifier.padding(start = 32.dp, end = 20.dp, bottom = 8.dp)
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color.Black)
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
                                                    .background(Color.White)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                        }
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = Color(0xFF8E95A5),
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
                                        tint = Color(0xFF8E95A5),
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

        // Native Lossless Quality Picker Dialog
        if (showMonochromeFocusDialog) {
            com.varun.obsidian.core.components.ObsidianDialog(
                visible = true,
                onDismissRequest = { showMonochromeFocusDialog = false },
                useDialogWindow = true,
                hazeState = null,
                containerColor = Color.Black,
                borderColor = Color.White.copy(alpha = 0.10f),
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
                            .background(if (isSelected) Color(0xFF222226) else Color.Transparent)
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
                            color = Color.White,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }

        // Visible user verification WebView dialog for remote challenge
        if (showMonochromeChallengeDialog) {
            var challengeInteractive by remember { mutableStateOf(false) }
            var challengeRetryKey by remember { mutableStateOf(0) }
            LaunchedEffect(
                showMonochromeChallengeDialog,
                challengeRetryKey,
                challengeInteractive,
                monochromeChallengeBusy,
                monochromeChallengeError,
            ) {
                if (showMonochromeChallengeDialog &&
                    !challengeInteractive &&
                    !monochromeChallengeBusy &&
                    monochromeChallengeError == null
                ) {
                    kotlinx.coroutines.delay(15_000L)
                    if (!challengeInteractive && !monochromeChallengeBusy && monochromeChallengeError == null) {
                        com.varun.obsidian.core.utils.ObsidianLog.w("ProfileScreen", "Native Lossless verification timed out after 15s")
                        monochromeChallengeError = "Verification timed out. Check connection and retry."
                    }
                }
            }
            com.varun.obsidian.core.components.ObsidianDialog(
                visible = true,
                onDismissRequest = {
                    if (!monochromeChallengeBusy) showMonochromeChallengeDialog = false
                },
                useDialogWindow = true,
                hazeState = null,
                containerColor = Color.Black,
                borderColor = Color.White.copy(alpha = 0.10f),
                title = "Verify Native Lossless",
                showButtons = false
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    monochromeChallengeError?.let { err ->
                        Text(
                            text = err,
                            color = Color(0xFFEF4444),
                            fontSize = 12.sp,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                    }
                    val challengeHtml = remember {
                        """
                        <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"/>
                        <style>html,body{margin:0;padding:0;background:#000000;display:flex;align-items:center;justify-content:center;min-height:110px;}
                        iframe{border:0;width:100%;height:110px;background:transparent;}</style></head>
                        <body><iframe src="https://monochrome.st/challenge" title="Monochrome Check"></iframe>
                        <script>
                        window.addEventListener('message', function(e) {
                          if (e.origin !== 'https://monochrome.st' || e.source !== document.querySelector('iframe').contentWindow) return;
                          if (!e.data || e.data.type !== 'monochrome-challenge') return;
                          if (!window.ObsidianMonochromeBridge) return;
                          if (e.data.state === 'interactive') {
                            window.ObsidianMonochromeBridge.onInteractive();
                          } else if (e.data.state === 'done' && e.data.token) {
                            window.ObsidianMonochromeBridge.onToken(String(e.data.token));
                          } else if (e.data.state === 'error') {
                            window.ObsidianMonochromeBridge.onError('Verification failed, please try again.');
                          }
                        });
                        </script></body></html>
                        """.trimIndent()
                    }
                    val isVerifyingNow = monochromeChallengeBusy || (!challengeInteractive && monochromeChallengeError == null)
                    val keepChallengeSurface = monochromeChallengeError == null || challengeInteractive
                    if (keepChallengeSurface) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(130.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.Black),
                            contentAlignment = Alignment.Center
                        ) {
                            androidx.compose.runtime.key(challengeRetryKey) {
                                var webViewRef by remember { mutableStateOf<android.webkit.WebView?>(null) }
                                DisposableEffect(Unit) {
                                    onDispose {
                                        webViewRef?.let { wv ->
                                            wv.stopLoading()
                                            wv.removeJavascriptInterface("ObsidianMonochromeBridge")
                                            wv.destroy()
                                        }
                                        webViewRef = null
                                    }
                                }
                                androidx.compose.ui.viewinterop.AndroidView(
                                    modifier = Modifier.fillMaxSize(),
                                    factory = { ctx ->
                                        android.webkit.WebView(ctx).apply {
                                            settings.javaScriptEnabled = true
                                            settings.domStorageEnabled = true
                                            settings.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
                                            settings.javaScriptCanOpenWindowsAutomatically = false
                                            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                            android.webkit.CookieManager.getInstance().setAcceptCookie(true)
                                            android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                            setBackgroundColor(android.graphics.Color.BLACK)
                                            webViewClient = object : android.webkit.WebViewClient() {
                                                override fun onReceivedError(
                                                    view: android.webkit.WebView?,
                                                    request: android.webkit.WebResourceRequest?,
                                                    error: android.webkit.WebResourceError?,
                                                ) {
                                                    val reqUrl = request?.url?.toString().orEmpty()
                                                    if (reqUrl.contains("monochrome.st/challenge") || request?.isForMainFrame == true) {
                                                        val msg = "Unable to reach monochrome.st (${error?.description ?: "network error"})"
                                                        com.varun.obsidian.core.utils.ObsidianLog.w("ProfileScreen", "Native Lossless WebView error for $reqUrl: $msg")
                                                        coroutineScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                                                            monochromeChallengeError = msg
                                                        }
                                                    }
                                                }

                                                override fun onReceivedHttpError(
                                                    view: android.webkit.WebView?,
                                                    request: android.webkit.WebResourceRequest?,
                                                    errorResponse: android.webkit.WebResourceResponse?,
                                                ) {
                                                    val reqUrl = request?.url?.toString().orEmpty()
                                                    val code = errorResponse?.statusCode ?: 0
                                                    if (code >= 400 && (reqUrl.contains("monochrome.st/challenge") || request?.isForMainFrame == true)) {
                                                        val msg = "Verification service error (HTTP $code)"
                                                        com.varun.obsidian.core.utils.ObsidianLog.w("ProfileScreen", "Native Lossless HTTP error for $reqUrl: $msg")
                                                        coroutineScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                                                            monochromeChallengeError = msg
                                                        }
                                                    }
                                                }
                                            }
                                            val bridge = object {
                                                @android.webkit.JavascriptInterface
                                                fun onInteractive() {
                                                    coroutineScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                                                        challengeInteractive = true
                                                    }
                                                }

                                                @android.webkit.JavascriptInterface
                                                fun onToken(token: String) {
                                                    coroutineScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                                                        if (!showMonochromeChallengeDialog || monochromeChallengeBusy || token.isBlank()) return@launch
                                                        monochromeChallengeBusy = true
                                                        monochromeChallengeError = null
                                                        val result = com.varun.obsidian.core.sources.monochrome.MonochromeSource.exchangeChallengeToken(token)
                                                        monochromeChallengeBusy = false
                                                        result.onSuccess { (session, expires) ->
                                                            spotifyViewModel.userPreferencesManager.updateMonochromeSession(session, expires)
                                                            showMonochromeChallengeDialog = false
                                                            spotifyViewModel.playbackController.reloadCurrentQuality()
                                                        }.onFailure { ex ->
                                                            monochromeChallengeError = ex.message ?: "Failed to activate session"
                                                        }
                                                    }
                                                }

                                                @android.webkit.JavascriptInterface
                                                fun onError(msg: String) {
                                                    coroutineScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                                                        monochromeChallengeError = msg
                                                    }
                                                }
                                            }
                                            addJavascriptInterface(bridge, "ObsidianMonochromeBridge")
                                            // Challenge endpoint restricts window.parent.postMessage to expected webview origins
                                            loadDataWithBaseURL("https://tauri.localhost/", challengeHtml, "text/html", "UTF-8", null)
                                            webViewRef = this
                                        }
                                    }
                                )
                            }
                            if (isVerifyingNow) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center
                                    ) {
                                        CircularProgressIndicator(
                                            color = Color.White,
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Text(
                                            text = if (monochromeChallengeBusy) "Activating session..." else "Verifying...",
                                            color = Color.White,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        if (monochromeChallengeError != null && !monochromeChallengeBusy) {
                            Text(
                                text = "Retry",
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        monochromeChallengeError = null
                                        challengeInteractive = false
                                        challengeRetryKey++
                                    }
                                    .padding(horizontal = 14.dp, vertical = 8.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(
                            text = "Cancel",
                            color = Color(0xFF8E95A5),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(enabled = !monochromeChallengeBusy) {
                                    showMonochromeChallengeDialog = false
                                }
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        )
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
                onDismiss = { showAudioPipelineDialog = false }
            )
        }

        if (showLyricsStyleDialog) {
            com.varun.obsidian.core.components.ObsidianDialog(
                visible = showLyricsStyleDialog,
                onDismissRequest = { showLyricsStyleDialog = false },
                useDialogWindow = true,
                hazeState = null,
                containerColor = Color.Black,
                borderColor = Color.White.copy(alpha = 0.10f),
                title = "Lyrics Style",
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
                            .background(if (isSelected) Color(0xFF222226) else Color.Transparent)
                            .clickable {
                                spotifyViewModel.userPreferencesManager.lyricsStyle = styleName
                                showLyricsStyleDialog = false
                            }
                            .padding(vertical = 12.dp, horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = styleName,
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "Selected",
                                tint = Color.White,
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
                containerColor = Color.Black,
                borderColor = Color.White.copy(alpha = 0.10f),
                title = "Music Change Transition",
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
                            .background(if (isSelected) Color(0xFF222226) else Color.Transparent)
                            .clickable {
                                spotifyViewModel.userPreferencesManager.trackTransitionStyle = style
                                showTrackTransitionDialog = false
                            }
                            .padding(vertical = 12.dp, horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = style.label,
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "Selected",
                                tint = Color.White,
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
            containerColor = Color.Black,
            borderColor = Color.White.copy(alpha = 0.10f),
            title = "Download Quality",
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
                        .background(if (isSelected) Color(0xFF222226) else Color.Transparent)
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
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.weight(1f)
                    )
                    if (isSelected) {
                        Spacer(modifier = Modifier.width(12.dp))
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Selected",
                            tint = Color.White,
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
            containerColor = Color.Black,
            borderColor = Color.White.copy(alpha = 0.10f),
            scrollableContent = true
        ) {
            val currentMode by spotifyViewModel.userPreferencesManager.automixPerformanceModeFlow.collectAsStateWithLifecycle()
            com.varun.obsidian.core.audio.AutomixPerformanceMode.entries.forEach { mode ->
                val isSelected = currentMode == mode
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isSelected) Color(0xFF222226) else Color.Transparent)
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
                        color = Color.White,
                        modifier = Modifier.weight(1f)
                    )
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = Color.White,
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
            containerColor = Color.Black,
            borderColor = Color.White.copy(alpha = 0.10f),
            scrollableContent = true
        ) {
            val currentMode by spotifyViewModel.userPreferencesManager.outputPcmModeFlow.collectAsStateWithLifecycle()
            com.varun.obsidian.core.audio.OutputPcmMode.entries.forEach { mode ->
                val isSelected = currentMode == mode
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isSelected) Color(0xFF222226) else Color.Transparent)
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
                        color = Color.White,
                        modifier = Modifier.weight(1f)
                    )
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = Color.White,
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
                containerColor = Color.Black,
                borderColor = Color.White.copy(alpha = 0.10f),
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
                            .background(if (isSelected) Color(0xFF222226) else Color.Transparent)
                            .clickable {
                                if (target == QualityTarget.WIFI) {
                                    spotifyViewModel.userPreferencesManager.audioQualityWifi = quality
                                } else {
                                    spotifyViewModel.userPreferencesManager.audioQualityCellular = quality
                                }
                                if (quality == com.varun.obsidian.core.settings.AudioQuality.MONOCHROME_LOSSLESS) {
                                    verifyNativeLosslessIfNeeded()
                                }
                                if (!showMonochromeChallengeDialog) spotifyViewModel.playbackController.reloadCurrentQuality()
                                pickingQualityTarget = null
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = quality.label,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
                            color = Color.White,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
        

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
                        .background(Color.Black)
                        .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(28.dp))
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
                            color = Color.White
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
                                    containerColor = Color(0xFF222226),
                                    contentColor = Color.White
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
                                    contentColor = Color.White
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
    val haptic = LocalHapticFeedback.current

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
            .background(Color(0xFF161820).copy(alpha = 0.85f))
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
                        .background(Color.White.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudDownload,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(17.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = "Quick Import",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Text(
                        text = "Sync playlists & songs instantly",
                        color = Color.White.copy(alpha = 0.55f),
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
                .background(Color.White.copy(alpha = 0.08f))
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
            val spotifyTextColor = lerp(Color.White, Color.White.copy(alpha = 0.6f), progress)
            val ytTextColor = lerp(Color.White.copy(alpha = 0.6f), Color.White, progress)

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
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                color = Color.White.copy(alpha = 0.58f),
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
                    haptic = haptic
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
                    haptic = haptic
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
    haptic: androidx.compose.ui.hapticfeedback.HapticFeedback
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
                        placeholder = { Text(placeholder, color = Color.Gray, fontSize = 13.sp) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Link,
                                contentDescription = null,
                                tint = if (isFocused || url.isNotEmpty()) serviceColor else Color(0xFF6B7280),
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
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onClear()
                                    },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Clear link",
                                        tint = Color.Gray,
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
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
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
                                            Color.White,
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
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                            color = Color.White,
                            strokeWidth = 2.5.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.ArrowForward,
                            contentDescription = "Import",
                            tint = if (isValid) Color.White else Color(0xFF6B7280),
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
            color = Color.White.copy(alpha = 0.9f),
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
private fun SettingsRow(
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
                .background(Color(0xFF262833)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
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
                color = Color.White
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = Color(0xFF8E95A5)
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
            color = Color.White,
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
                tint = Color(0xFF8E95A5),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private enum class SettingsSubPage(val title: String) {
    PLAYBACK("Playback"),
    AUDIO_QUALITY("Audio Quality"),
    NATIVE_LOSSLESS("Native Lossless"),
    DOWNLOADS("Downloads"),
    APPEARANCE("Appearance"),
}

private enum class QualityTarget {
    WIFI,
    CELLULAR
}
