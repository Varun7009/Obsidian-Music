package com.varun.obsidian.features.sources

import com.varun.obsidian.core.components.LightModalStyle
import com.varun.obsidian.core.components.lightModalTextFieldColors
import com.varun.obsidian.theme.obsidian
import com.varun.obsidian.theme.ObsidianChrome

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.varun.obsidian.core.components.ObsidianSwitch
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding
import com.varun.obsidian.core.sources.SourceCapabilities
import com.varun.obsidian.core.sources.SourceConfig
import com.varun.obsidian.core.sources.SourceHealth
import com.varun.obsidian.core.sources.SourceKind
import com.varun.obsidian.core.sources.SourceRegistry
import com.varun.obsidian.features.profile.SpotifyIntegrationViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.math.roundToInt

@Composable
fun SourcesScreen(
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SpotifyIntegrationViewModel = hiltViewModel(),
    userPreferencesManager: UserPreferencesManager = viewModel.userPreferencesManager
) {
    val configs by SourceRegistry.configs.collectAsStateWithLifecycle()
    val healthTick by SourceRegistry.healthTick.collectAsStateWithLifecycle()
    val jioSaavnEnabled by userPreferencesManager.jioSaavnEnabledFlow.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()

    var showJioSaavnConfirm by remember { mutableStateOf(false) }
    var editingSourceConfig by remember { mutableStateOf<SourceConfig?>(null) }
    var isAddingNewSource by remember { mutableStateOf(false) }
    var refreshNonce by remember { mutableIntStateOf(0) }

    // Live health & verified capabilities per source
    val healthMap = remember { mutableStateMapOf<String, SourceHealth>() }
    val capabilitiesMap = remember { mutableStateMapOf<String, SourceCapabilities>() }
    val isProbingMap = remember { mutableStateMapOf<String, Boolean>() }

    val userAddons = remember(configs) { configs.filter { it.kind == SourceKind.ADDON } }
    val isAnyProbing = userAddons.any { it.enabled && isProbingMap[it.id] == true }

    // Re-probe enabled addons whenever the user returns to this screen from playback or another tab
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var pausedSinceResume = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> pausedSinceResume = true
                Lifecycle.Event.ON_RESUME -> {
                    if (pausedSinceResume) {
                        pausedSinceResume = false
                        refreshNonce++
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Probe server-backed sources on screen appearance, toggle/edit, or manual refresh
    val probeKey = userAddons.joinToString { "${it.id}@${it.baseUrl}@${it.enabled}" }
    LaunchedEffect(probeKey, refreshNonce) {
        userAddons.forEach { config ->
            if (!config.enabled) {
                isProbingMap[config.id] = false
                return@forEach
            }
            if (config.baseUrl.isNotBlank()) {
                launch {
                    isProbingMap[config.id] = true
                    val (health, caps) = withContext(Dispatchers.IO) {
                        runCatching {
                            SourceRegistry.probeCandidateWithCapabilities(config, deepVerifyStream = false)
                        }.getOrElse {
                            val errHealth = SourceRegistry.diagnoseConnectionError(it)
                            errHealth to SourceRegistry.capabilitiesFor(config, errHealth)
                        }
                    }
                    healthMap[config.id] = health
                    capabilitiesMap[config.id] = caps
                    isProbingMap[config.id] = false
                }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.obsidian.bgCanvas)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .landscapeSafeHorizontalPadding()
        ) {
            // Top Navigation Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onNavigateBack,
                    modifier = Modifier.padding(end = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = ObsidianChrome.ink
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                Text(
                    text = "Sources",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp
                    ),
                    color = ObsidianChrome.ink,
                    modifier = Modifier.weight(1f)
                )

                if (userAddons.isNotEmpty()) {
                    IconButton(
                        onClick = { if (!isAnyProbing) refreshNonce++ },
                        enabled = !isAnyProbing,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1E2029))
                    ) {
                        if (isAnyProbing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Recheck addons",
                                tint = ObsidianChrome.ink,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            // Scrollable Content
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(bottom = 36.dp)
            ) {
                // ── 1. SOURCE ORDER SECTION ──
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 28.dp, end = 20.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "SOURCE ORDER",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp
                        ),
                        color = Color(0xFF6B7280)
                    )
                    Text(
                        text = "Tried in priority order",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF4B5563)
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(ObsidianChrome.background)
                ) {
                    // User Addon Rows
                    userAddons.forEachIndexed { index, addon ->
                        val position = index + 1
                        val isProbing = isProbingMap[addon.id] == true
                        val runtimeHealth = remember(addon.id, addon.baseUrl, addon.enabled, healthTick) {
                            SourceRegistry.currentRuntimeHealth(addon)
                        }
                        val health = runtimeHealth ?: healthMap[addon.id]

                        val statusSubtitle = when {
                            !addon.enabled -> "Disabled · Lossless"
                            isProbing && runtimeHealth == null -> "Checking connection..."
                            health is SourceHealth.Ok -> {
                                val detail = health.detail?.takeIf { it.isNotBlank() } ?: "Verified"
                                "Connected · $detail"
                            }
                            health is SourceHealth.Rejected -> "Not working · ${health.reason}"
                            health is SourceHealth.Unreachable -> "Not working · ${health.reason}"
                            else -> "Checking status..."
                        }

                        val statusColor = when {
                            !addon.enabled -> Color(0xFF6B7280)
                            isProbing && runtimeHealth == null -> Color(0xFF8E95A5)
                            health is SourceHealth.Ok -> Color(0xFF10B981)
                            health is SourceHealth.Rejected -> Color(0xFFEF4444)
                            health is SourceHealth.Unreachable -> Color(0xFFF59E0B)
                            else -> Color(0xFF8E95A5)
                        }

                        val caps = remember(addon, health, healthTick, capabilitiesMap[addon.id]) {
                            val live = capabilitiesMap[addon.id]
                            if (health is SourceHealth.Ok && live != null) {
                                live
                            } else {
                                SourceRegistry.capabilitiesFor(addon, health)
                            }
                        }
                        val visibleCaps = caps.takeIf { addon.enabled && (health == null || health is SourceHealth.Ok) }

                        SourceItemRow(
                            positionNumber = position,
                            icon = Icons.Rounded.Extension,
                            title = addon.displayName,
                            subtitle = statusSubtitle,
                            subtitleColor = statusColor,
                            capabilities = visibleCaps,
                            onClick = { editingSourceConfig = addon },
                            reorderControls = if (userAddons.size > 1) {
                                {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(
                                            onClick = {
                                                if (index > 0) {
                                                    val reordered = userAddons.toMutableList()
                                                    val temp = reordered.removeAt(index)
                                                    reordered.add(index - 1, temp)
                                                    SourceRegistry.reorderAddons(reordered.map { it.id })
                                                }
                                            },
                                            enabled = index > 0,
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.KeyboardArrowUp,
                                                contentDescription = "Move Up",
                                                tint = if (index > 0) ObsidianChrome.ink.copy(alpha = 0.7f) else ObsidianChrome.ink.copy(alpha = 0.15f),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                if (index < userAddons.lastIndex) {
                                                    val reordered = userAddons.toMutableList()
                                                    val temp = reordered.removeAt(index)
                                                    reordered.add(index + 1, temp)
                                                    SourceRegistry.reorderAddons(reordered.map { it.id })
                                                }
                                            },
                                            enabled = index < userAddons.lastIndex,
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                                contentDescription = "Move Down",
                                                tint = if (index < userAddons.lastIndex) ObsidianChrome.ink.copy(alpha = 0.7f) else ObsidianChrome.ink.copy(alpha = 0.15f),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            } else null,
                            switchContent = {
                                ObsidianSwitch(
                                    checked = addon.enabled,
                                    onCheckedChange = { isChecked ->
                                        SourceRegistry.toggleSource(addon.id, isChecked)
                                        if (!isChecked) {
                                            val currentMediaId = viewModel.playbackController.playbackState.value.currentMediaItem?.mediaId
                                            val activeSource = currentMediaId?.let { com.varun.obsidian.core.sources.NerdStats.current.value?.sourceName }
                                            if (addon.label.isNotBlank() && activeSource?.contains(addon.label, ignoreCase = true) == true) {
                                                viewModel.playbackController.reloadCurrentQuality()
                                            }
                                        } else {
                                            viewModel.playbackController.invalidateStreamCaches()
                                        }
                                    },
                                    activeColor = ObsidianChrome.ink
                                )
                            }
                        )
                        HorizontalDivider(
                            color = ObsidianChrome.ink.copy(alpha = 0.06f),
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }

                    // JioSaavn Row
                    val jioSaavnPosition = userAddons.size + 1
                    val jioSaavnConfig = configs.firstOrNull { it.kind == SourceKind.JIOSAAVN }
                        ?: SourceConfig(id = "jiosaavn", kind = SourceKind.JIOSAAVN, label = "JioSaavn", enabled = jioSaavnEnabled)
                    val jioSaavnCaps = if (jioSaavnEnabled) SourceRegistry.capabilitiesFor(jioSaavnConfig) else null
                    SourceItemRow(
                        positionNumber = jioSaavnPosition,
                        icon = Icons.Rounded.GraphicEq,
                        title = "JioSaavn",
                        subtitle = if (jioSaavnEnabled) "Optional 320kbps AAC/MP4. Catalogue matching risk." else "Disabled · 320kbps AAC",
                        subtitleColor = if (jioSaavnEnabled) Color(0xFF8E95A5) else Color(0xFF6B7280),
                        capabilities = jioSaavnCaps,
                        switchContent = {
                            ObsidianSwitch(
                                checked = jioSaavnEnabled,
                                onCheckedChange = { isChecked ->
                                    if (isChecked) {
                                        showJioSaavnConfirm = true
                                    } else {
                                        SourceRegistry.toggleSource("jiosaavn", false)
                                        val currentMediaId = viewModel.playbackController.playbackState.value.currentMediaItem?.mediaId
                                        val activeSource = currentMediaId?.let { com.varun.obsidian.core.sources.NerdStats.current.value?.sourceName }
                                        if (activeSource?.contains("JioSaavn", ignoreCase = true) == true) {
                                            viewModel.playbackController.reloadCurrentQuality()
                                        }
                                    }
                                },
                                activeColor = ObsidianChrome.ink
                            )
                        }
                    )

                    HorizontalDivider(
                        color = ObsidianChrome.ink.copy(alpha = 0.06f),
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )

                    // YouTube Music Row (Default fallback)
                    val youtubePosition = userAddons.size + 2
                    val youtubeConfig = configs.firstOrNull { it.kind == SourceKind.YOUTUBE }
                        ?: SourceConfig(id = "youtube", kind = SourceKind.YOUTUBE, label = "YouTube Music", enabled = true)
                    SourceItemRow(
                        positionNumber = youtubePosition,
                        icon = Icons.Rounded.PlayCircle,
                        title = "YouTube Music",
                        subtitle = "The full catalogue, at Opus up to about 171 kbps.",
                        capabilities = SourceRegistry.capabilitiesFor(youtubeConfig),
                        badge = "Default"
                    )

                    HorizontalDivider(
                        color = ObsidianChrome.ink.copy(alpha = 0.06f),
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )

                    // Add Addon Source Row
                    SourceItemRow(
                        icon = Icons.Rounded.Add,
                        iconTint = MaterialTheme.colorScheme.primary,
                        title = "Add Addon Source",
                        titleColor = MaterialTheme.colorScheme.primary,
                        subtitle = "Connect and verify a custom music provider URL",
                        onClick = { isAddingNewSource = true },
                        trailingIcon = Icons.AutoMirrored.Rounded.KeyboardArrowRight
                    )
                }
            }
        }

        // ── DIALOGS ──

        // 1. JioSaavn Confirmation Dialog
        if (showJioSaavnConfirm) {
            DarkSourcesDialog(
                title = "Enable JioSaavn?",
                onDismiss = { showJioSaavnConfirm = false }
            ) {
                Text(
                    text = "JioSaavn streams provide up to 320kbps audio. Matching is catalogue-based, so occasionally a remix, instrumental, or alternate version could be selected.\n\nAre you sure you want to enable JioSaavn as a source?",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ObsidianChrome.neutral(Color(0xFF9CA3AF), LightModalStyle.supporting),
                    lineHeight = 20.sp
                )

                Spacer(modifier = Modifier.height(20.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = { showJioSaavnConfirm = false }
                    ) {
                        Text(text = "Cancel", color = ObsidianChrome.neutral(Color(0xFF9CA3AF), LightModalStyle.supporting))
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Button(
                        onClick = {
                            SourceRegistry.toggleSource("jiosaavn", true)
                            viewModel.playbackController.invalidateStreamCaches()
                            showJioSaavnConfirm = false
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(text = "Enable", color = ObsidianChrome.neutral(Color.Black, LightModalStyle.onSelected), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 2. Add / Edit Addon Dialog with Complete Verification and Testing
        if (isAddingNewSource || editingSourceConfig != null) {
            val editingHealth = editingSourceConfig?.let {
                SourceRegistry.currentRuntimeHealth(it) ?: healthMap[it.id]
            }
            AddonEditorDialog(
                config = editingSourceConfig,
                initialHealth = editingHealth,
                onDismiss = {
                    isAddingNewSource = false
                    editingSourceConfig = null
                },
                onSaved = { savedConfig, verifiedHealth, verifiedCaps ->
                    healthMap[savedConfig.id] = verifiedHealth
                    if (verifiedCaps != null) capabilitiesMap[savedConfig.id] = verifiedCaps
                    isProbingMap[savedConfig.id] = false
                    viewModel.playbackController.reloadCurrentQuality()
                    isAddingNewSource = false
                    editingSourceConfig = null
                },
                onDeleted = { deletedId ->
                    healthMap.remove(deletedId)
                    capabilitiesMap.remove(deletedId)
                    isProbingMap.remove(deletedId)
                    viewModel.playbackController.reloadCurrentQuality()
                    isAddingNewSource = false
                    editingSourceConfig = null
                }
            )
        }


    }
}

@Composable
private fun SourceItemRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    positionNumber: Int? = null,
    iconTint: Color = ObsidianChrome.ink,
    titleColor: Color = ObsidianChrome.ink,
    subtitleColor: Color = Color(0xFF8E95A5),
    capabilities: SourceCapabilities? = null,
    badge: String? = null,
    trailingIcon: ImageVector? = null,
    reorderControls: (@Composable () -> Unit)? = null,
    switchContent: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    val rowModifier = Modifier
        .fillMaxWidth()
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(horizontal = 16.dp, vertical = 14.dp)

    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (positionNumber != null) {
            Text(
                text = "#$positionNumber",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                ),
                color = Color(0xFF6B7280),
                modifier = Modifier.width(24.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
        }

        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(ObsidianChrome.neutral(Color(0xFF262833), Color(0xFFEBE6DD))),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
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
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                color = subtitleColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (capabilities != null) {
                Spacer(modifier = Modifier.height(6.dp))
                SourceCapabilityTextList(capabilities = capabilities)
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        if (reorderControls != null) {
            reorderControls()
            Spacer(modifier = Modifier.width(4.dp))
        }

        if (badge != null) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(ObsidianChrome.neutral(Color(0xFF262833), Color(0xFFEBE6DD)))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = badge,
                    color = Color(0xFFD1D5DB),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        if (switchContent != null) {
            switchContent()
        }

        if (trailingIcon != null) {
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                tint = Color(0xFF8E95A5),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun DarkSourcesDialog(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .safeDrawingPadding()
                .imePadding()
                .fillMaxWidth(0.92f)
                .widthIn(max = 540.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(ObsidianChrome.neutral(Color(0xFF14161F), LightModalStyle.surface))
                .border(1.dp, ObsidianChrome.neutral(Color.White.copy(alpha = 0.08f), LightModalStyle.border), RoundedCornerShape(24.dp))
                .padding(24.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    ),
                    color = ObsidianChrome.ink
                )

                Spacer(modifier = Modifier.height(16.dp))

                content()
            }
        }
    }
}

/**
 * Add / Edit Addon Dialog with Deep Verification, Candidate Health Probing, and Explicit Confirmation.
 */
@Composable
private fun AddonEditorDialog(
    config: SourceConfig?,
    initialHealth: SourceHealth? = null,
    onDismiss: () -> Unit,
    onSaved: (SourceConfig, SourceHealth, SourceCapabilities?) -> Unit,
    onDeleted: (String) -> Unit,
) {
    val isNew = config == null
    var url by remember { mutableStateOf(config?.baseUrl.orEmpty()) }
    var label by remember { mutableStateOf(config?.label.orEmpty()) }

    var isVerifying by remember { mutableStateOf(false) }
    var statusMessage by remember {
        mutableStateOf(
            when (initialHealth) {
                is SourceHealth.Ok -> listOfNotNull("Connected", initialHealth.detail ?: "Verified").joinToString(" · ")
                is SourceHealth.Rejected -> "Not working · ${initialHealth.reason}"
                is SourceHealth.Unreachable -> "Not working · ${initialHealth.reason}"
                null -> null
            }
        )
    }
    var statusIsGood by remember { mutableStateOf(initialHealth?.isOk == true) }
    var statusIsWarning by remember { mutableStateOf(initialHealth is SourceHealth.Unreachable) }
    var pendingUnreachableConfig by remember { mutableStateOf<Pair<SourceConfig, SourceHealth.Unreachable>?>(null) }
    var verifiedCaps by remember {
        mutableStateOf(config?.let { SourceRegistry.capabilitiesFor(it, initialHealth) })
    }
    var showDeleteConfirmation by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    /**
     * Executes the full Obsidian-style verification pipeline:
     * 1. URL validation
     * 2. Identification (manifest / search endpoints)
     * 3. Duplicate check against canonical URLs
     * 4. Candidate health & search probe
     * 5. If [thenSave] is true and healthy: commits source immediately.
     *    If [thenSave] is true and unreachable: prompts explicit confirmation.
     */
    fun runVerification(thenSave: Boolean) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) {
            statusIsGood = false
            statusMessage = "Please enter an addon server address"
            return
        }

        isVerifying = true
        statusMessage = null
        statusIsWarning = false
        pendingUnreachableConfig = null
        verifiedCaps = null

        scope.launch {
            val identified = withContext(Dispatchers.IO) {
                SourceRegistry.identify(cleanUrl, config.takeUnless { isNew })
            }
            val found = identified.getOrNull()
            if (found == null) {
                val err = identified.exceptionOrNull()
                val diagnosed = err?.let { SourceRegistry.diagnoseConnectionError(it) }
                statusIsGood = false
                statusIsWarning = diagnosed is SourceHealth.Unreachable
                statusMessage = when (diagnosed) {
                    is SourceHealth.Rejected -> "Rejected · ${diagnosed.reason}"
                    is SourceHealth.Unreachable -> "Slow or unreachable · ${diagnosed.reason}"
                    else -> "Rejected · Unrecognized addon format"
                }
                if (diagnosed is SourceHealth.Unreachable) {
                    val parsedForSave = cleanUrl.toHttpUrlOrNull()
                    if (parsedForSave != null && com.varun.obsidian.core.sources.addon.AddonClient.isAllowedUrlScheme(parsedForSave)) {
                        val fallbackCfg = (config ?: SourceConfig(kind = SourceKind.ADDON)).copy(
                            baseUrl = com.varun.obsidian.core.sources.addon.AddonClient.normalizeStoredUrl(cleanUrl),
                            label = label.trim(),
                            enabled = true,
                        )
                        if (SourceRegistry.duplicateOf(fallbackCfg.baseUrl, exceptId = config?.id.takeUnless { isNew }) == null) {
                            pendingUnreachableConfig = fallbackCfg to diagnosed
                        }
                    }
                }
                isVerifying = false
                return@launch
            }

            // Check duplicate
            val duplicate = SourceRegistry.duplicateOf(found.baseUrl, exceptId = config?.id.takeUnless { isNew })
            if (duplicate != null) {
                statusIsGood = false
                statusIsWarning = false
                statusMessage = "Already added as \"${duplicate.displayName}\""
                isVerifying = false
                return@launch
            }

            // Auto-fill label if empty
            if (label.isBlank() && found.displayName.isNotBlank()) {
                label = found.displayName
            }

            // Deep verification: HTTPS + manifest + uncached search + real lossless stream header
            val (health, caps) = withContext(Dispatchers.IO) {
                runCatching {
                    SourceRegistry.probeCandidateWithCapabilities(found, deepVerifyStream = true)
                }.getOrElse {
                    val errHealth = SourceRegistry.diagnoseConnectionError(it)
                    errHealth to SourceRegistry.capabilitiesFor(found, errHealth)
                }
            }

            val finalConfig = found.copy(
                label = label.trim().ifBlank { found.displayName },
                allowDownloads = caps.downloads,
                checkValidLossless = found.checkValidLossless || caps.lossless,
                supportsLossless = caps.lossless,
                supportsHiRes = caps.hiRes,
                supportsDolbyAtmos = caps.dolbyAtmos,
            )

            statusIsGood = health.isOk
            statusIsWarning = health is SourceHealth.Unreachable
            verifiedCaps = caps.takeIf { health.isOk }
            pendingUnreachableConfig = (health as? SourceHealth.Unreachable)?.let { finalConfig to it }
            statusMessage = when (health) {
                is SourceHealth.Ok -> listOfNotNull("Connected", health.detail ?: "Verified Lossless").joinToString(" · ")
                is SourceHealth.Rejected -> if (thenSave) "Cannot add · ${health.reason}" else "Rejected · ${health.reason}"
                is SourceHealth.Unreachable -> "Slow or temporarily unreachable · ${health.reason}. You can retry or save anyway."
            }
            isVerifying = false

            if (thenSave && health is SourceHealth.Ok) {
                if (isNew) SourceRegistry.add(finalConfig) else SourceRegistry.update(finalConfig)
                onSaved(finalConfig, health, caps)
            }
        }
    }

    if (showDeleteConfirmation && config != null) {
        DarkSourcesDialog(
            title = "Delete Source?",
            onDismiss = { showDeleteConfirmation = false }
        ) {
            Text(
                text = "Are you sure you want to delete \"${config.displayName}\"? It will be removed from your music sources.",
                style = MaterialTheme.typography.bodyMedium,
                color = ObsidianChrome.neutral(Color(0xFF9CA3AF), LightModalStyle.supporting)
            )

            Spacer(modifier = Modifier.height(20.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = { showDeleteConfirmation = false }) {
                    Text("Cancel", color = ObsidianChrome.neutral(Color(0xFF9CA3AF), LightModalStyle.supporting))
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        SourceRegistry.removeAddon(config.id)
                        showDeleteConfirmation = false
                        onDeleted(config.id)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianChrome.neutral(Color(0xFFEF4444), LightModalStyle.destructive)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Delete", color = ObsidianChrome.neutral(ObsidianChrome.ink, LightModalStyle.onSelected), fontWeight = FontWeight.Bold)
                }
            }
        }
        return
    }

    DarkSourcesDialog(
        title = if (isNew) "Add Addon Source" else "Edit Source",
        onDismiss = onDismiss
    ) {
        OutlinedTextField(
            value = url,
            onValueChange = {
                url = it
                statusMessage = null
                statusIsWarning = false
                pendingUnreachableConfig = null
            },
            label = { Text("Addon Server URL", color = ObsidianChrome.neutral(Color(0xFF8E95A5), LightModalStyle.supporting)) },
            placeholder = { Text("https://my-addon.example.com", color = ObsidianChrome.neutral(Color(0xFF4B5563), LightModalStyle.quiet)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = if (ObsidianChrome.lightMode) lightModalTextFieldColors() else OutlinedTextFieldDefaults.colors(
                focusedTextColor = ObsidianChrome.ink,
                unfocusedTextColor = ObsidianChrome.ink,
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = ObsidianChrome.ink.copy(alpha = 0.15f),
                focusedContainerColor = Color(0xFF141414),
                unfocusedContainerColor = Color(0xFF141414)
            ),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next)
        )

        Spacer(modifier = Modifier.height(12.dp))

        OutlinedTextField(
            value = label,
            onValueChange = { label = it },
            label = { Text("Display Label (Optional)", color = ObsidianChrome.neutral(Color(0xFF8E95A5), LightModalStyle.supporting)) },
            placeholder = { Text("e.g. FLAC Hi-Res Provider", color = ObsidianChrome.neutral(Color(0xFF4B5563), LightModalStyle.quiet)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = if (ObsidianChrome.lightMode) lightModalTextFieldColors() else OutlinedTextFieldDefaults.colors(
                focusedTextColor = ObsidianChrome.ink,
                unfocusedTextColor = ObsidianChrome.ink,
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = ObsidianChrome.ink.copy(alpha = 0.15f),
                focusedContainerColor = Color(0xFF141414),
                unfocusedContainerColor = Color(0xFF141414)
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() })
        )

        // Status or Progress Banner
        if (isVerifying) {
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(ObsidianChrome.neutral(Color(0xFF1E2029), LightModalStyle.disabled))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Verifying HTTPS, manifest, search & lossless stream...",
                    color = ObsidianChrome.ink,
                    fontSize = 12.5.sp
                )
            }
        } else if (statusMessage != null) {
            val statusTint = when {
                statusIsGood -> Color(0xFF10B981)
                statusIsWarning -> Color(0xFFF59E0B)
                else -> Color(0xFFEF4444)
            }
            Spacer(modifier = Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(statusTint.copy(alpha = 0.12f))
                    .border(
                        1.dp,
                        statusTint.copy(alpha = 0.3f),
                        RoundedCornerShape(8.dp)
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    text = statusMessage!!,
                    color = statusTint,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            val unreachableCandidate = pendingUnreachableConfig
            if (unreachableCandidate != null) {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        val (cfgToSave, warnHealth) = unreachableCandidate
                        val namedCfg = cfgToSave.copy(label = label.trim().ifBlank { cfgToSave.displayName })
                        if (isNew) SourceRegistry.add(namedCfg) else SourceRegistry.update(namedCfg)
                        onSaved(namedCfg, warnHealth, SourceRegistry.capabilitiesFor(namedCfg, warnHealth))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.55f))
                ) {
                    Text(
                        text = if (isNew) "Add Anyway (Slow / Unreachable)" else "Save Anyway (Slow / Unreachable)",
                        color = Color(0xFFF59E0B),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val dialogCaps = verifiedCaps
            if (statusIsGood && dialogCaps != null) {
                Spacer(modifier = Modifier.height(8.dp))
                SourceCapabilityTextList(capabilities = dialogCaps)
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        // Action Buttons
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Test Connection button
            OutlinedButton(
                onClick = { runVerification(thenSave = false) },
                enabled = !isVerifying && url.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
            ) {
                Text(
                    text = if (isVerifying) "Testing Connection..." else "Test Connection",
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
            }

            // Bottom action row: Delete (if editing), Cancel, Save
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!isNew) {
                    IconButton(
                        onClick = { showDeleteConfirmation = true },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Delete",
                            tint = ObsidianChrome.neutral(Color(0xFFEF4444), LightModalStyle.destructive),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(1.dp))
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel", color = ObsidianChrome.neutral(Color(0xFF9CA3AF), LightModalStyle.supporting))
                    }

                    Button(
                        onClick = { runVerification(thenSave = true) },
                        enabled = !isVerifying && url.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                        modifier = Modifier.defaultMinSize(minWidth = 84.dp)
                    ) {
                        Text(
                            text = if (isNew) "Add" else "Save",
                            color = ObsidianChrome.neutral(Color.Black, LightModalStyle.onSelected),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceCapabilityTextList(
    capabilities: SourceCapabilities,
    modifier: Modifier = Modifier,
) {
    val qualityLabel = when {
        capabilities.dolbyAtmos -> "Dolby Atmos"
        capabilities.hiRes -> "Hi-Res Lossless"
        capabilities.lossless -> "Lossless"
        else -> null
    }
    val downloadLabel = if (capabilities.downloads) "Download Allowed" else "No Download"

    Column(
        modifier = modifier.alpha(if (capabilities.verified) 1f else 0.55f),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (qualityLabel != null) {
            Text(
                text = qualityLabel,
                color = ObsidianChrome.ink,
                fontSize = 12.sp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                softWrap = false,
            )
        }
        Text(
            text = downloadLabel,
            color = ObsidianChrome.ink,
            fontSize = 12.sp,
            fontWeight = FontWeight.Normal,
            maxLines = 1,
            softWrap = false,
        )
    }
}

