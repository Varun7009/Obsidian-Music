package com.varun.obsidian

import com.varun.obsidian.core.data.local.AppThemeMode
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.foundation.isSystemInDarkTheme
import android.content.res.Configuration
import com.varun.obsidian.theme.LocalMiniPlayerDetailTint
import com.varun.obsidian.theme.ObsidianChrome
import com.varun.obsidian.theme.ObsidianArtworkTheme

import com.varun.obsidian.core.ui.backdropSource
import com.varun.obsidian.core.utils.ObsidianLog
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import dev.chrisbanes.haze.HazeState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material.icons.rounded.LibraryMusic
import com.varun.obsidian.theme.ObsidianLayout
import com.varun.obsidian.theme.LocalBottomChromeClearance
import com.varun.obsidian.theme.LocalClassicMiniPlayerDock
import com.varun.obsidian.theme.obsidian
import com.varun.obsidian.features.player.DockScrollIntent
import com.varun.obsidian.features.player.dockEntryMode
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.geometry.Offset
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import androidx.compose.foundation.background
import com.varun.obsidian.core.components.DriveSketchTransitionSession
import com.varun.obsidian.core.components.ProgressiveArtworkCard
import com.varun.obsidian.core.components.SketchTransitionSession
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryBooks
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.Surface
import androidx.core.view.WindowCompat
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.varun.obsidian.core.ui.LocalHazeState
import com.varun.obsidian.core.ui.FrozenPlayerGlass
import com.varun.obsidian.core.ui.LocalFrozenPlayerGlass
import com.varun.obsidian.core.ui.frozenPlayerGlassSource
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.varun.obsidian.core.components.BottomNavItem
import com.varun.obsidian.core.components.BottomNavigationBar
import com.varun.obsidian.core.playback.PlaybackController
import com.varun.obsidian.core.updater.UpdateManager
import com.varun.obsidian.features.home.HomeScreen
import com.varun.obsidian.features.library.LibraryScreen
import com.varun.obsidian.features.category.CategoryScreen
import com.varun.obsidian.features.onboarding.SplashScreen
import com.varun.obsidian.features.player.PlayerScreen
import com.varun.obsidian.features.profile.ProfileScreen
import com.varun.obsidian.features.search.SearchScreen
import com.varun.obsidian.theme.ObsidianTheme
import com.varun.obsidian.ui.main.AppViewModel
import com.varun.obsidian.features.player.FluidMorphCurve
import com.varun.obsidian.features.player.MiniPlayerEntryMode
import com.varun.obsidian.features.player.UnifiedPlayerOverlay
import com.varun.obsidian.features.player.computeMorphBackdropDimAlpha
import com.varun.obsidian.features.player.phaseProgress
import com.varun.obsidian.features.player.rememberPlayerMorphController
import androidx.compose.ui.draw.drawBehind
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var playbackController: PlaybackController
    @Inject lateinit var updateManager: UpdateManager
    @Inject lateinit var userAccountManager: com.varun.obsidian.core.data.local.UserAccountManager
    @Inject lateinit var musicService: com.varun.obsidian.core.music.MusicService
    @Inject lateinit var userPreferencesManager: com.varun.obsidian.core.data.local.UserPreferencesManager
    @Inject lateinit var jadooDspManager: com.varun.obsidian.core.audio.dsp.JadooDspManager
    @Inject lateinit var discordRpcManager: com.varun.obsidian.core.social.discord.DiscordRpcManager
    @Inject lateinit var listenTogetherManager: com.varun.obsidian.core.social.listentogether.ListenTogetherManager

    private val appViewModel: AppViewModel by lazy {
        androidx.lifecycle.ViewModelProvider(this)[AppViewModel::class.java]
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _: Boolean ->
        requestIgnoreBatteryOptimizations()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.varun.obsidian.core.social.discord.DiscordHost.attach(this)
        discordRpcManager.onNetworkChanged()

        WindowCompat.setDecorFitsSystemWindows(window, false)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        window.navigationBarColor = android.graphics.Color.TRANSPARENT

        discordRpcManager.handleOAuthCallback(intent?.data)
        listenTogetherManager.handleIncomingLink(intent?.data)
        if (savedInstanceState == null) {
            val songVideoId = com.varun.obsidian.core.social.discord.DiscordRpcPayloadBuilder
                .extractSongVideoId(intent?.data?.toString())
            if (songVideoId != null) {
                playbackController.playTrackById(songVideoId)
                appViewModel.setPlayerMaximized(true)
                intent?.data = null
            }
        }

        if (intent?.getBooleanExtra("open_player", false) == true ||
            intent?.action == "android.intent.action.MUSIC_PLAYER" ||
            intent?.hasCategory(Intent.CATEGORY_APP_MUSIC) == true) {
            if (!playbackController.playbackState.value.nowPlaying.title.isNullOrBlank()) {
                appViewModel.setPlayerMaximized(true)
            }
        }

        val systemDarkAtStart = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        ObsidianChrome.lightMode = !userPreferencesManager.themeMode.usesDarkColors(systemDarkAtStart)
        setContent {
            val themeMode by userPreferencesManager.themeModeFlow.collectAsStateWithLifecycle()
            val darkTheme = themeMode.usesDarkColors(
                systemDark = if (themeMode == AppThemeMode.FOLLOW_SYSTEM) isSystemInDarkTheme() else false
            )
            // Compatibility color readers and Material share the same resolved value in this composition.
            val resolvedLight = !darkTheme
            Snapshot.withoutReadObservation {
                if (ObsidianChrome.lightMode != resolvedLight) ObsidianChrome.lightMode = resolvedLight
            }
            ObsidianTheme(darkTheme = darkTheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.obsidian.bgCanvas
                ) {
                    ObsidianApp(playbackController, appViewModel, userAccountManager, userPreferencesManager, updateManager, jadooDspManager)
                }
            }
        }

        // ── Deferred non-critical startup work ──
        // Everything below waits for the first frame so cold start stays responsive.
        // NOTE: lifecycleScope has NO Compose MonotonicFrameClock, so withFrameNanos here
        // throws IllegalStateException and crashed every cold start — Handler.post defers
        // until after the first frame is drawn instead.
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            lifecycleScope.launch {
                try {
                    updateManager.checkForUpdates(BuildConfig.VERSION_CODE)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    com.varun.obsidian.core.utils.ObsidianLog.w("MainActivity", "Update check failed: ${com.varun.obsidian.core.utils.ObsidianLog.describe(e)}")
                }

                // Request notification permission for Android 13+ (first launch only)
                val needsNotificationPermission = withContext(Dispatchers.IO) {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                }
                if (needsNotificationPermission) {
                    requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    requestIgnoreBatteryOptimizations()
                }
            }
        }
    }

    private fun requestIgnoreBatteryOptimizations() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        lifecycleScope.launch {
            val shouldPrompt = withContext(Dispatchers.IO) {
                val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
                powerManager != null && !powerManager.isIgnoringBatteryOptimizations(packageName)
            }
            if (shouldPrompt) {
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (e: Exception) {
                    com.varun.obsidian.core.utils.ObsidianLog.w("MainActivity", "Direct battery prompt failed, falling back to settings: ${com.varun.obsidian.core.utils.ObsidianLog.describe(e)}")
                    try {
                        val fallbackIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        startActivity(fallbackIntent)
                    } catch (e2: Exception) {
                        com.varun.obsidian.core.utils.ObsidianLog.w("MainActivity", "Battery settings unavailable: ${com.varun.obsidian.core.utils.ObsidianLog.describe(e2)}")
                    }
                }
            }
        }
    }

    private var lastBackgroundedAtElapsedMs: Long = 0L

    override fun onStart() {
        super.onStart()
        playbackController.playerUiVisible = true
        com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager.onAppForegrounded()
        val prevBg = lastBackgroundedAtElapsedMs
        val idleMs = if (prevBg > 0L) android.os.SystemClock.elapsedRealtime() - prevBg else 0L
        if (idleMs >= IDLE_REFRESH_THRESHOLD_MS && !playbackController.playbackState.value.isPlaying) {
            lifecycleScope.launch(Dispatchers.IO) {
                com.varun.obsidian.core.network.AndroidNetworkKey.dispatchRouteChanged()
            }
        }
    }

    override fun onStop() {
        lastBackgroundedAtElapsedMs = android.os.SystemClock.elapsedRealtime()
        playbackController.playerUiVisible = false
        super.onStop()
    }

    private companion object {
        private const val IDLE_REFRESH_THRESHOLD_MS = 2 * 60_000L
    }

    override fun onDestroy() {
        if (com.varun.obsidian.core.social.discord.DiscordHost.detach(this)) {
            discordRpcManager.onHostActivityDestroyed()
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (discordRpcManager.handleOAuthCallback(intent.data)) return
        if (listenTogetherManager.handleIncomingLink(intent.data)) return
        val songVideoId = com.varun.obsidian.core.social.discord.DiscordRpcPayloadBuilder
            .extractSongVideoId(intent.data?.toString())
        if (songVideoId != null) {
            playbackController.playTrackById(songVideoId)
            appViewModel.setPlayerMaximized(true)
            intent.data = null
            return
        }
        if (intent.getBooleanExtra("open_player", false) ||
            intent.action == "android.intent.action.MUSIC_PLAYER" ||
            intent.hasCategory(Intent.CATEGORY_APP_MUSIC)) {
            if (!playbackController.playbackState.value.nowPlaying.title.isNullOrBlank()) {
                appViewModel.setPlayerMaximized(true)
            }
        }
    }
}

fun NavController.safeNavigate(route: String, popUpRoute: String? = null) {
    try {
        navigate(route) {
            launchSingleTop = true
            popUpRoute?.let {
                popUpTo(it) { inclusive = true }
            }
        }
    } catch (e: Exception) {
        com.varun.obsidian.core.utils.ObsidianLog.w("Obsidian", "Operation failed", e)
    }
}

@OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
@Composable
fun ObsidianApp(
    playbackController: PlaybackController,
    appViewModel: AppViewModel,
    userAccountManager: com.varun.obsidian.core.data.local.UserAccountManager,
    userPreferencesManager: com.varun.obsidian.core.data.local.UserPreferencesManager,
    updateManager: UpdateManager,
    dspManager: com.varun.obsidian.core.audio.dsp.JadooDspManager
) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: "splash"
    
    var previousRoute by remember { mutableStateOf(currentRoute) }
    LaunchedEffect(currentRoute) {
        if (currentRoute != previousRoute) {
            previousRoute = currentRoute
        }
    }

    var isHistoryDrawerOpen by remember { mutableStateOf(false) }
    var isLoadingTrack by remember { mutableStateOf(false) }
    val morphController = rememberPlayerMorphController()
    val coroutineScope = androidx.compose.runtime.rememberCoroutineScope()

    val isPlayerMaximizedByVm by appViewModel.isPlayerMaximized.collectAsStateWithLifecycle()

    val isPlayerOpen by remember {
        androidx.compose.runtime.derivedStateOf { morphController.isVisible }
    }
    val isFullPlayerCoveredState = remember {
        androidx.compose.runtime.derivedStateOf { morphController.currentProgress > 0.90f }
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        val activity = context as? ComponentActivity
        if (activity?.intent?.getBooleanExtra("open_update", false) == true) {
            navController.safeNavigate("check_update")
            activity.intent?.removeExtra("open_update")
        }
    }

    val bottomNavItems = remember {
        listOf(
            BottomNavItem("Home", Icons.Rounded.Home, "home"),
            BottomNavItem("Search", Icons.Rounded.Search, "search"),
            BottomNavItem("Library", Icons.Rounded.LibraryMusic, "library"),
            BottomNavItem("Profile", Icons.Rounded.Person, "profile")
        )
    }
    val bottomNavRoutes = remember(bottomNavItems) { bottomNavItems.map { it.route }.toSet() }

    val isSelectionModeActive by appViewModel.isSelectionModeActive.collectAsStateWithLifecycle()
    val isSecondaryScreen = currentRoute?.startsWith("category/") == true ||
                            currentRoute == "liked_songs" ||
                            currentRoute == "history" ||
                            currentRoute?.startsWith("playlist/") == true ||
                            currentRoute?.startsWith("album/") == true ||
                            currentRoute?.startsWith("artist/") == true ||
                            currentRoute?.startsWith("remote_playlist/") == true

    // Universal Robust Immersive Controller for secondary screens (detail, artist, category, album)
    val mainView = androidx.compose.ui.platform.LocalView.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val latestIsPlayerOpen by androidx.compose.runtime.rememberUpdatedState(isPlayerOpen)
    val latestShouldHideStatusBar by androidx.compose.runtime.rememberUpdatedState(
        isSecondaryScreen && currentRoute != "history"
    )

    val immersiveWindow = androidx.compose.runtime.remember(mainView) {
        (mainView.context as? android.app.Activity)?.window ?: generateSequence(mainView.context) {
            (it as? android.content.ContextWrapper)?.baseContext
        }.firstNotNullOfOrNull { it as? android.app.Activity }?.window
    }
    val immersiveController = androidx.compose.runtime.remember(immersiveWindow, mainView) {
        val decorView = immersiveWindow?.decorView
        immersiveWindow?.let { androidx.core.view.WindowCompat.getInsetsController(it, decorView ?: mainView) }?.apply {
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    val isArtworkRoute = listOf("artist/", "album/", "playlist/", "remote_playlist/", "category/")
        .any { currentRoute.startsWith(it) }
    var artworkDockTint by remember { mutableStateOf<Pair<String, Color>?>(null) }
    val activeArtworkDockTint = artworkDockTint?.takeIf { it.first == navBackStackEntry?.id }?.second ?: Color.Unspecified
    val lightSystemBarIconsBackground by remember(currentRoute) {
        androidx.compose.runtime.derivedStateOf {
            ObsidianChrome.lightMode && !isArtworkRoute && currentRoute != "splash" && currentRoute != "onboarding" && morphController.currentProgress < 0.55f
        }
    }
    androidx.compose.runtime.SideEffect {
        immersiveController?.isAppearanceLightStatusBars = lightSystemBarIconsBackground
        immersiveController?.isAppearanceLightNavigationBars = lightSystemBarIconsBackground || (ObsidianChrome.lightMode && isArtworkRoute && morphController.currentProgress < 0.55f)
    }

    LaunchedEffect(isPlayerOpen, isSecondaryScreen, currentRoute) {
        if (!isPlayerOpen) {
            com.varun.obsidian.core.utils.StatusBarVisibilityCoordinator.apply(
                window = immersiveWindow,
                controller = immersiveController,
                hide = isSecondaryScreen && currentRoute != "history",
                force = false,
            )
        }
    }

    DisposableEffect(immersiveWindow, immersiveController, mainView, lifecycleOwner) {
        val decorView = immersiveWindow?.decorView
        fun reassertIfNeeded() {
            if (!latestIsPlayerOpen) {
                val shouldHide = latestShouldHideStatusBar
                com.varun.obsidian.core.utils.StatusBarVisibilityCoordinator.apply(
                    window = immersiveWindow,
                    controller = immersiveController,
                    hide = shouldHide,
                    force = shouldHide,
                )
            }
        }

        val focusListener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (hasFocus) reassertIfNeeded()
        }
        try {
            decorView?.viewTreeObserver?.addOnWindowFocusChangeListener(focusListener)
        } catch (_: Exception) {}

        val lifecycleObserver = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                reassertIfNeeded()
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)

        onDispose {
            try {
                val observer = decorView?.viewTreeObserver
                if (observer?.isAlive == true) {
                    observer.removeOnWindowFocusChangeListener(focusListener)
                }
            } catch (_: Exception) {}
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
        }
    }

    LaunchedEffect(isPlayerOpen, currentRoute) {
        val screen = when {
            isPlayerOpen -> com.varun.obsidian.core.network.AdaptiveLoadManager.ActiveScreen.PLAYER
            currentRoute == "home" -> com.varun.obsidian.core.network.AdaptiveLoadManager.ActiveScreen.HOME
            currentRoute == "search" -> com.varun.obsidian.core.network.AdaptiveLoadManager.ActiveScreen.SEARCH
            currentRoute.startsWith("category/") -> com.varun.obsidian.core.network.AdaptiveLoadManager.ActiveScreen.CATEGORY
            currentRoute == "library" || currentRoute.startsWith("playlist/") -> com.varun.obsidian.core.network.AdaptiveLoadManager.ActiveScreen.LIBRARY
            else -> com.varun.obsidian.core.network.AdaptiveLoadManager.ActiveScreen.OTHER
        }
        com.varun.obsidian.core.network.AdaptiveLoadManager.setActiveScreen(screen)
    }

    // Re-assert immersive status bar hiding after player minimize animation finishes
    LaunchedEffect(isPlayerOpen, isSecondaryScreen, currentRoute) {
        if (!isPlayerOpen && isSecondaryScreen && currentRoute != "history") {
            kotlinx.coroutines.delay(420)
            com.varun.obsidian.core.utils.StatusBarVisibilityCoordinator.apply(
                window = immersiveWindow,
                controller = immersiveController,
                hide = true,
            )
        }
    }
    val playbackState = playbackController.playbackState.collectAsStateWithLifecycle()
    val crossfadeStateForSketch by playbackController.crossfadeCoordinatorInstance.crossfadeState.collectAsStateWithLifecycle()
    val rawTrackTransitionStyle by userPreferencesManager.trackTransitionStyleFlow.collectAsStateWithLifecycle()
    val reducedEffects by userPreferencesManager.reducedEffectsFlow.collectAsStateWithLifecycle()
    val trackTransitionStyle = if (reducedEffects) com.varun.obsidian.core.data.local.TrackTransitionStyle.CLASSIC else rawTrackTransitionStyle
    val isSketchTransitionEnabled = trackTransitionStyle != com.varun.obsidian.core.data.local.TrackTransitionStyle.CLASSIC
    val hasTrack by remember { androidx.compose.runtime.derivedStateOf { playbackState.value.currentMediaItem != null } }
    val sharedSketchSession = remember { SketchTransitionSession() }
    if (hasTrack) {
        DriveSketchTransitionSession(
            session = sharedSketchSession,
            playbackState = playbackState.value,
            crossfadeLiveState = crossfadeStateForSketch,
            isSketchEnabled = isSketchTransitionEnabled,
            transitionStyle = trackTransitionStyle,
        )
    }
    LaunchedEffect(hasTrack) {
        if (!hasTrack) {
            sharedSketchSession.reset()
        }
    }
    val isAbout = currentRoute == "about" || currentRoute == "sources"
    val showBottomNav = ((currentRoute in bottomNavRoutes) || (isSecondaryScreen && hasTrack)) && !isAbout
    val tabsPresent = showBottomNav && currentRoute in bottomNavRoutes && !isSelectionModeActive
    val miniPresent = showBottomNav && hasTrack && !isSelectionModeActive
    val navigationBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val classicDock by userPreferencesManager.classicMiniPlayerDockFlow.collectAsStateWithLifecycle()
    var classicExpanded by remember(classicDock, hasTrack) { mutableStateOf(false) }
    var scrollCompact by remember(classicDock, hasTrack, currentRoute) { mutableStateOf(false) }
    val dockDensity = androidx.compose.ui.platform.LocalDensity.current
    val observeScroll = !classicDock && tabsPresent && miniPresent && !isHistoryDrawerOpen
    val dockScroll = remember(observeScroll, currentRoute, dockDensity) {
        val reducer = with(dockDensity) { DockScrollIntent(36.dp.toPx(), 24.dp.toPx()) }
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (observeScroll && source == NestedScrollSource.UserInput && !morphController.isVisible) {
                    reducer.update(consumed.x, consumed.y, available.y, scrollCompact)?.let { scrollCompact = it }
                }
                return Offset.Zero
            }
        }
    }
    val bottomChromeClearance by animateDpAsState(
        ObsidianLayout.chromeClearance(navigationBottom, tabsPresent, miniPresent, classicDock, scrollCompact),
        animationSpec = if (reducedEffects) androidx.compose.animation.core.snap() else spring(
            dampingRatio = 0.84f,
            stiffness = 260f,
        ),
        label = "dock_content_clearance"
    )
    var discoverOpen by remember { mutableStateOf(false) }
    var afterDiscoverFullTrack by remember {
        mutableStateOf<com.varun.obsidian.features.home.domain.model.HomeTrack?>(null)
    }
    val discoveryViewModel: com.varun.obsidian.features.discovery.DiscoveryViewModel =
        androidx.hilt.navigation.compose.hiltViewModel()
    LaunchedEffect(discoverOpen, afterDiscoverFullTrack) {
        val requested = afterDiscoverFullTrack
        if (!discoverOpen && requested != null) {
            playbackController.setDiscoveryAudioOwned(false)
            afterDiscoverFullTrack = null
            discoveryViewModel.play(requested) {
                android.widget.Toast.makeText(context, "Could not start this song", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    val discoverForeground by lifecycleOwner.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    LaunchedEffect(discoverOpen, discoverForeground) {
        if (discoverOpen) {
            playbackController.setDiscoveryAudioOwned(
                discoverForeground.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
            )
        }
    }
    DisposableEffect(playbackController) {
        onDispose { playbackController.setDiscoveryAudioOwned(false) }
    }
    val discoverAvailable = tabsPresent && !isHistoryDrawerOpen && !isPlayerOpen
    LaunchedEffect(discoverAvailable, currentRoute) {
        if (!discoverAvailable) {
            discoverOpen = false
            playbackController.setDiscoveryAudioOwned(false)
        }
    }
    fun currentDockEntry() = dockEntryMode(classicDock, tabsPresent, classicExpanded, scrollCompact)
    val hazeState = remember { HazeState() }
    val frozenPlayerGlass = remember(currentRoute, hasTrack) { FrozenPlayerGlass() }
    val canPreparePlayerGlass by remember(hasTrack, morphController) {
        androidx.compose.runtime.derivedStateOf { hasTrack && !morphController.isVisible }
    }

    LaunchedEffect(isPlayerMaximizedByVm, hasTrack) {
        if (isPlayerMaximizedByVm && hasTrack) {
            if (isHistoryDrawerOpen) isHistoryDrawerOpen = false
            appViewModel.setPlayerMaximized(false)
            morphController.expand(coroutineScope, currentDockEntry())
        } else if (!hasTrack && morphController.isVisible) {
            morphController.snapCollapsed(coroutineScope)
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.obsidian.bgCanvas
    ) { innerPadding ->
        // Edge-to-edge app: children manage their own insets, but Scaffold's padding is
        // still applied so gesture-nav areas are never drawn under.
        Box(modifier = Modifier.fillMaxSize().then(Modifier.padding(innerPadding))) {
            CompositionLocalProvider(
                LocalHazeState provides hazeState,
                LocalFrozenPlayerGlass provides frozenPlayerGlass,
                LocalBottomChromeClearance provides bottomChromeClearance,
                LocalClassicMiniPlayerDock provides classicDock,
                LocalMiniPlayerDetailTint provides activeArtworkDockTint,
                com.varun.obsidian.features.player.LocalFullPlayerCoveredState provides isFullPlayerCoveredState,
            ) {
                // 1. Main Navigation Layer (scales down 1.0 -> 0.94 and dims smoothly as player expands)
            NavHost(
                navController = navController,
                startDestination = "home",
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(dockScroll)
                    .semantics {
                        if (isFullPlayerCoveredState.value) hideFromAccessibility()
                    }
                    .graphicsLayer {
                        val p = morphController.currentProgress
                        if (p >= 0.85f) {
                            alpha = 0f
                        } else {
                            alpha = 1f
                            // Keep NavHost stationary while dock Haze blur is active [0..0.48]
                            // so Haze RenderEffect blur never flickers on drag/expand start.
                            val eased = FluidMorphCurve.transform(phaseProgress(p, 0.48f, 1.0f))
                            val s = 1f - 0.065f * eased
                            scaleX = s
                            scaleY = s
                            translationY = -6.dp.toPx() * eased
                        }
                    }
                    .backdropSource(state = hazeState)
                    .frozenPlayerGlassSource(frozenPlayerGlass, canPreparePlayerGlass) {
                        hasTrack && !morphController.isVisible
                    },
                enterTransition = { fadeIn(tween(300)) + scaleIn(initialScale = 0.95f, animationSpec = tween(300)) },
                exitTransition = { fadeOut(tween(300)) + scaleOut(targetScale = 0.95f, animationSpec = tween(300)) },
                popEnterTransition = { fadeIn(tween(300)) + scaleIn(initialScale = 0.95f, animationSpec = tween(300)) },
                popExitTransition = { fadeOut(tween(300)) + scaleOut(targetScale = 0.95f, animationSpec = tween(300)) }
            ) {
                composable(
                    route = "home"
                ) {
                    HomeScreen(
                        onDiscoverRefresh = discoveryViewModel::homeRefreshed,
                        hazeState = hazeState,
                        onTrackLoadingChanged = { loading -> isLoadingTrack = loading },
                        onArtistNavigate = { browseId -> navController.safeNavigate("artist/$browseId") },
                        onAlbumNavigate = { browseId -> navController.safeNavigate("album/$browseId") },
                        onPlaylistNavigate = { browseId -> navController.safeNavigate("remote_playlist/$browseId") },
                        onLikedSongsNavigate = { navController.safeNavigate("liked_songs") },
                        onDownloadedPlaylistNavigate = { playlistId -> navController.safeNavigate("playlist/$playlistId") },
                        onProfileClick = { navController.safeNavigate("profile") },
                    )
                }
                composable("search") {
                    SearchScreen(
                        appViewModel = appViewModel,
                        onTrackPlay = { loading -> isLoadingTrack = loading },
                        onCategoryNavigate = { title, browseId, params ->
                            val encTitle = android.net.Uri.encode(title)
                            val encBrowseId = android.net.Uri.encode(browseId)
                            val encParams = android.net.Uri.encode(params.orEmpty())
                            navController.safeNavigate("category/$encTitle?browseId=$encBrowseId&params=$encParams")
                        },
                        onArtistNavigate = { browseId -> navController.safeNavigate("artist/$browseId") },
                        onAlbumNavigate = { browseId -> navController.safeNavigate("album/$browseId") },
                        onPlaylistNavigate = { browseId -> navController.safeNavigate("remote_playlist/$browseId") }
                    )
                }
                composable(
                    route = "category/{categoryName}?browseId={browseId}&params={params}",
                    arguments = listOf(
                        androidx.navigation.navArgument("categoryName") { type = androidx.navigation.NavType.StringType },
                        androidx.navigation.navArgument("browseId") {
                            type = androidx.navigation.NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                        androidx.navigation.navArgument("params") {
                            type = androidx.navigation.NavType.StringType
                            nullable = true
                            defaultValue = null
                        }
                    )
                ) { backStackEntry ->
                    val categoryName = backStackEntry.arguments?.getString("categoryName")?.let { str ->
                        android.net.Uri.decode(str)
                    } ?: "Trending"
                    val browseId = backStackEntry.arguments?.getString("browseId")?.let { str ->
                        android.net.Uri.decode(str).takeIf { it.isNotBlank() }
                    }
                    val params = backStackEntry.arguments?.getString("params")?.let { str ->
                        android.net.Uri.decode(str).takeIf { it.isNotBlank() }
                    }
                    ObsidianArtworkTheme(onLightTint = { tint ->
                        if (navController.currentBackStackEntry?.id == backStackEntry.id) artworkDockTint = backStackEntry.id to tint
                    }) {
                        CategoryScreen(
                            categoryName = categoryName,
                            browseId = browseId,
                            params = params,
                            onBackClick = { navController.popBackStack() },
                            onTrackPlay = { loading -> isLoadingTrack = loading },
                            onArtistNavigate = { bId -> navController.safeNavigate("artist/$bId") },
                            onAlbumNavigate = { bId -> navController.safeNavigate("album/$bId") },
                            onPlaylistNavigate = { bId -> navController.safeNavigate("remote_playlist/$bId") }
                        )
                    }
                }
                composable("library") {
                    LibraryScreen(
                        onNavigateToLikedSongs = { navController.safeNavigate("liked_songs") },
                        onNavigateToArtist = { id -> navController.safeNavigate("artist/${android.net.Uri.encode(id)}") },
                        onNavigateToPlaylist = { playlistId -> navController.safeNavigate("playlist/$playlistId") },
                        onNavigateToHistory = { navController.safeNavigate("history") }
                    ) 
                }
                composable("history") {
                    com.varun.obsidian.features.history.HistoryScreen(
                        onNavigateBack = { navController.popBackStack() },
                        onNavigateToArtist = { artistName ->
                            navController.safeNavigate("artist/${android.net.Uri.encode(artistName)}")
                        },
                        onNavigateToAlbum = { albumId ->
                            navController.safeNavigate("album/${android.net.Uri.encode(albumId)}")
                        }
                    )
                }
                composable(
                    route = "liked_songs"
                ) {
                    com.varun.obsidian.features.library.LikedSongsScreen(
                        onNavigateBack = { navController.popBackStack() },
                        playbackController = playbackController,
                        isSelectionModeActive = isSelectionModeActive,
                        onSelectionModeChange = { active -> appViewModel.setSelectionModeActive(active) },
                        onAlbumNavigate = { albumId -> navController.navigate("album/$albumId") },
                        onPlaylistNavigate = { playlistId -> navController.navigate("remote_playlist/$playlistId") }
                    )
                }
                composable(
                    route = "playlist/{playlistId}",
                    arguments = listOf(androidx.navigation.navArgument("playlistId") { type = androidx.navigation.NavType.LongType })
                ) { backStackEntry ->
                    ObsidianArtworkTheme(onLightTint = { tint ->
                        if (navController.currentBackStackEntry?.id == backStackEntry.id) artworkDockTint = backStackEntry.id to tint
                    }) {
                        com.varun.obsidian.features.library.PlaylistScreen(
                            onNavigateBack = { navController.popBackStack() },
                            playbackController = playbackController,
                            isSelectionModeActive = isSelectionModeActive,
                            onSelectionModeChange = { active -> appViewModel.setSelectionModeActive(active) }
                        )
                    }
                }
                composable("profile") { 
                    ProfileScreen(
                        hazeState = hazeState,
                        dspManager = dspManager,
                        onNavigateToAbout = { navController.safeNavigate("about") },
                        onNavigateToSources = { navController.safeNavigate("sources") },
                        onNavigateToCheckUpdate = { navController.safeNavigate("check_update") },
                        onNavigateToEqualizer = { navController.safeNavigate("equalizer") },
                        userAccountManager = userAccountManager,
                        updateManager = updateManager
                    ) 
                }
                composable("equalizer") {
                    com.varun.obsidian.features.equalizer.EqualizerScreen(
                        onNavigateBack = { navController.popBackStack() },
                        dspManager = dspManager,
                        userPreferencesManager = userPreferencesManager
                    )
                }
                composable("check_update") {
                    com.varun.obsidian.features.profile.CheckUpdateScreen(
                        onNavigateBack = { navController.popBackStack() },
                        updateManager = updateManager
                    )
                }
                composable("sources") {
                    com.varun.obsidian.features.sources.SourcesScreen(
                        onNavigateBack = { navController.popBackStack() }
                    )
                }
                composable("about") {
                    com.varun.obsidian.features.profile.AboutScreen(
                        onNavigateBack = { navController.popBackStack() },
                        userAccountManager = userAccountManager
                    )
                }
                composable(
                    route = "remote_playlist/{browseId}"
                ) { backStackEntry ->
                    val browseId = backStackEntry.arguments?.getString("browseId") ?: ""
                    ObsidianArtworkTheme(onLightTint = { tint ->
                        if (navController.currentBackStackEntry?.id == backStackEntry.id) artworkDockTint = backStackEntry.id to tint
                    }) {
                        com.varun.obsidian.features.playlist.RemotePlaylistScreen(
                            browseId = browseId,
                            onNavigateBack = { navController.popBackStack() }
                        )
                    }
                }
                composable(
                    route = "artist/{browseId}"
                ) { backStackEntry ->
                    val browseId = backStackEntry.arguments?.getString("browseId") ?: ""
                    ObsidianArtworkTheme(onLightTint = { tint ->
                        if (navController.currentBackStackEntry?.id == backStackEntry.id) artworkDockTint = backStackEntry.id to tint
                    }) {
                        com.varun.obsidian.features.artist.ArtistScreen(
                            browseId = browseId,
                            onNavigateBack = { navController.popBackStack() },
                            onAlbumNavigate = { albumId -> navController.navigate("album/$albumId") }
                        )
                    }
                }
                composable(
                    route = "album/{browseId}"
                ) { backStackEntry ->
                    val browseId = backStackEntry.arguments?.getString("browseId") ?: ""
                    ObsidianArtworkTheme(onLightTint = { tint ->
                        if (navController.currentBackStackEntry?.id == backStackEntry.id) artworkDockTint = backStackEntry.id to tint
                    }) {
                        com.varun.obsidian.features.album.AlbumScreen(
                            browseId = browseId,
                            onNavigateBack = { navController.popBackStack() },
                            onArtistClick = { artistName ->
                                navController.navigate("artist/${android.net.Uri.encode(artistName)}")
                            }
                        )
                    }
                }
            }

            // 2 & 3. Native Docked BottomNavigationBar + Continuous 1:1 Morph Overlay
            androidx.compose.animation.SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.fillMaxSize()) {
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    val config = androidx.compose.ui.platform.LocalConfiguration.current
                    val screenHeightPx = with(density) { config.screenHeightDp.dp.toPx() }
                    val dragTravelPx = com.varun.obsidian.features.player.computeComfortableDragTravelPx(
                        screenHeightPx = screenHeightPx,
                        density = density.density,
                        isLandscape = config.screenWidthDp > config.screenHeightDp
                    )
                    var playerContainerBounds by remember(config.screenWidthDp, config.screenHeightDp, classicDock, currentRoute) { mutableStateOf<Rect?>(null) }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = showBottomNav && !isSelectionModeActive,
                        enter = androidx.compose.animation.slideInVertically(initialOffsetY = { it }, animationSpec = tween(400)),
                        exit = androidx.compose.animation.slideOutVertically(targetOffsetY = { it }, animationSpec = tween(400)),
                        modifier = Modifier.align(Alignment.BottomCenter)
                    ) {
                        BottomNavigationBar(
                            items = bottomNavItems,
                            currentRoute = currentRoute,
                            isHistoryDrawerOpen = isHistoryDrawerOpen,
                            playbackStateProvider = { playbackState.value },
                            currentPositionFlow = playbackController.currentPosition,
                            hasTrack = hasTrack,
                            isLoadingTrack = isLoadingTrack,
                            hazeState = hazeState,
                            classic = classicDock,
                            classicExpanded = classicExpanded,
                            onClassicExpandedChange = { classicExpanded = it },
                            compactOnScroll = scrollCompact,
                            reduceDockMotion = reducedEffects,

                            onPlayerContainerBoundsChanged = { playerContainerBounds = it },
                            isMorphOverlayActiveProvider = { morphController.isVisible },
                            expansionProgressProvider = { morphController.currentProgress },
                            sharedSketchSession = sharedSketchSession,
                            isSketchTransitionEnabled = isSketchTransitionEnabled,
                            trackTransitionStyle = trackTransitionStyle,
                            onPlayPause = { playbackController.togglePlayPause() },
                            onNext = { playbackController.skipToNext() },
                            onPrevious = { playbackController.skipToPrevious() },
                            onExpandPlayer = {
                                if (isHistoryDrawerOpen) isHistoryDrawerOpen = false
                                morphController.expand(coroutineScope, currentDockEntry())
                            },
                            onStartDragPlayer = { initialDelta, fromCircle ->
                                if (isHistoryDrawerOpen) isHistoryDrawerOpen = false
                                morphController.startDrag(if (fromCircle) MiniPlayerEntryMode.CIRCLE else currentDockEntry(), fromExpanded = false)
                                morphController.dragByDelta(initialDelta, dragTravelPx)
                            },
                            onDragPlayer = { totalDelta ->
                                morphController.dragByDelta(totalDelta, dragTravelPx)
                            },
                            onReleaseDragPlayer = { velocityY ->
                                morphController.releaseDrag(velocityY, coroutineScope, dragTravelPx)
                            },
                            onItemClick = { route ->
                                appViewModel.setRoute(route)
                                if (route == "search") {
                                    appViewModel.triggerSearchTabReset()
                                }
                                if (route != currentRoute) {
                                    if (route == "home") {
                                        navController.popBackStack("home", inclusive = false, saveState = true)
                                    } else {
                                        navController.navigate(route) {
                                            popUpTo("home") {
                                                saveState = true
                                            }
                                            launchSingleTop = true
                                            restoreState = (route != "search")
                                        }
                                    }
                                }
                            }
                        )
                    }

                    if (discoverAvailable) {
                        com.varun.obsidian.features.discovery.DiscoveryEdgeHandle(
                            modifier = Modifier.align(Alignment.BottomEnd)
                                .padding(bottom = (bottomChromeClearance - 16.dp).coerceAtLeast(0.dp)),
                            onOpen = {
                                playbackController.setDiscoveryAudioOwned(true)
                                discoverOpen = true
                            },
                        )
                    }
                    if (discoverOpen && discoverAvailable) {
                        com.varun.obsidian.features.discovery.DiscoveryReel(
                            discoveryViewModel, reducedEffects,
                            onArtistOpen = { artistId ->
                                playbackController.setDiscoveryAudioOwned(false)
                                discoverOpen = false
                                navController.safeNavigate("artist/${android.net.Uri.encode(artistId)}")
                            },
                            onPlayFull = { track ->
                                afterDiscoverFullTrack = track
                                discoverOpen = false
                            },
                        ) {
                            playbackController.setDiscoveryAudioOwned(false)
                            discoverOpen = false
                        }
                    }

                    val isPlayerVisibleForBack by remember {
                        androidx.compose.runtime.derivedStateOf { morphController.isVisible }
                    }
                    BackHandler(enabled = isPlayerVisibleForBack) {
                        morphController.collapse(coroutineScope)
                    }

                    // Continuous atmospheric depth scrim behind the rising Circle/Pill player orb
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = computeMorphBackdropDimAlpha(morphController.currentProgress)
                            }
                            .background(Color.Black)
                    )

                    UnifiedPlayerOverlay(
                        morphController = morphController,
                        hazeState = hazeState,
                        sharedTransitionScope = this@SharedTransitionLayout,
                        playbackState = playbackState.value,
                        currentPositionFlow = playbackController.currentPosition,
                        sleepTimerRemainingMsFlow = playbackController.sleepTimerRemainingMs,
                        hasTrack = hasTrack,
                        isLoadingTrack = isLoadingTrack,

                        isSecondaryScreen = !tabsPresent,
                        classicDock = classicDock,
                        classicExpanded = classicExpanded,
                        scrollCompact = scrollCompact,
                        measuredStartRectProvider = { playerContainerBounds },
                        sharedSketchSession = sharedSketchSession,
                        onPlayPause = { playbackController.togglePlayPause() },
                        onNext = { playbackController.skipToNext() },
                        onPrevious = { playbackController.skipToPrevious() },
                        onSeek = { pos -> playbackController.seekTo(pos) },
                        onShuffleClick = { playbackController.shuffleUpcoming() },
                        onRepeatClick = { playbackController.toggleRepeatMode() },
                        onSkipToQueueItem = { index -> playbackController.skipToQueueItem(index) },
                        onStartSleepTimer = { duration -> playbackController.startSleepTimer(duration) },
                        onStartSleepTimerEndOfTrack = { playbackController.startSleepTimerEndOfTrack() },
                        onCancelSleepTimer = { playbackController.cancelSleepTimer() },
                        onArtistClick = { artistName ->
                            morphController.snapCollapsed(coroutineScope)
                            navController.navigate("artist/${android.net.Uri.encode(artistName)}")
                        },
                        onAlbumClick = { rawAlbumId ->
                            val directAlbumId = rawAlbumId.takeIf { it.startsWith("MPRE") || it.startsWith("OLAK") }
                                ?: playbackState.value.currentMediaItem?.mediaMetadata?.extras?.getString("albumId")?.takeIf { it.startsWith("MPRE") || it.startsWith("OLAK") }
                            val albumTarget = directAlbumId ?: rawAlbumId.takeIf { it.isNotBlank() }

                            if (!albumTarget.isNullOrBlank()) {
                                morphController.snapCollapsed(coroutineScope)
                                navController.navigate("album/${android.net.Uri.encode(albumTarget)}")
                            }
                        },
                        onMoveQueueItem = { from, to -> playbackController.moveQueueItem(from, to) },
                        onRemoveQueueItem = { index -> playbackController.removeQueueItem(index) }
                    )

                    val showMonochromeVerifyPrompt by com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager
                        .interactivePromptVisible
                        .collectAsStateWithLifecycle()
                    if (showMonochromeVerifyPrompt) {
                        com.varun.obsidian.features.profile.MonochromeVerificationDialog(
                            onVerified = { playbackController.reloadCurrentQuality() },
                            onDismiss = {
                                com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager.dismissInteractivePrompt()
                            },
                        )
                    }
                }
            }
        }
    }
}
}










