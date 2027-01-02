package com.varun.obsidian.features.profile

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.varun.obsidian.core.audio.AudioRouting
import com.varun.obsidian.core.audio.AudioRouting.MultiAudioKind
import com.varun.obsidian.core.audio.AudioRouting.PairedBluetoothDevice
import com.varun.obsidian.core.audio.ReverbPreset
import com.varun.obsidian.core.audio.Spatial8dReverbConfig
import com.varun.obsidian.core.audio.SpeakerPlacement
import com.varun.obsidian.core.components.ObsidianSwitch
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.theme.ObsidianChrome
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Dedicated Settings → Playback → 8D & Reverb page.
 *
 * - Always shows 8D Audio + Reverb controls.
 * - If device hardware/OS does NOT support multi-speaker Bluetooth, hides all
 *   multi-speaker cards and shows one clear message.
 * - If supported, shows clean This Phone, Bluetooth Speakers, Connected Devices,
 *   Available / Not Connected cards, and a bottom "Guide" pill popup tailored to the device.
 */
@SuppressLint("MissingPermission")
@Composable
fun Spatial8dReverbPageContent(
    prefs: UserPreferencesManager,
) {
    val context = LocalContext.current
    val spatial8dReverb by prefs.spatial8dReverbConfigFlow.collectAsStateWithLifecycle()
    val bitPerfectMode by prefs.bitPerfectModeFlow.collectAsStateWithLifecycle()
    val phoneWithBt by prefs.phoneSpeakerWithBluetoothFlow.collectAsStateWithLifecycle()
    val placements by prefs.speakerPlacementsFlow.collectAsStateWithLifecycle()

    val audioManager = remember(context) {
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    var hasBtPermission by remember {
        mutableStateOf(AudioRouting.hasBluetoothConnectPermission(context))
    }
    var a2dpConnectedAddresses by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pairedDevices by remember {
        mutableStateOf(AudioRouting.listPairedBluetoothAudioDevices(context, audioManager, a2dpConnectedAddresses))
    }
    var hasPhoneSpeaker by remember { mutableStateOf(AudioRouting.hasPhoneSpeaker(audioManager)) }
    var multiAudioKind by remember { mutableStateOf(AudioRouting.multiAudioKind(context, audioManager)) }
    var pendingDisconnectDevice by remember { mutableStateOf<PairedBluetoothDevice?>(null) }
    var showGuideDialog by remember { mutableStateOf(false) }

    val refreshDevices = remember(context, audioManager) {
        { addresses: Set<String> ->
            hasPhoneSpeaker = AudioRouting.hasPhoneSpeaker(audioManager)
            pairedDevices = AudioRouting.listPairedBluetoothAudioDevices(context, audioManager, addresses)
            multiAudioKind = AudioRouting.multiAudioKind(context, audioManager)
        }
    }

    val btPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasBtPermission = granted || AudioRouting.hasBluetoothConnectPermission(context)
        refreshDevices(a2dpConnectedAddresses)
    }

    DisposableEffect(audioManager, hasBtPermission) {
        val btManager = context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = runCatching { btManager?.adapter }.getOrNull()
        var a2dpProxy: BluetoothA2dp? = null

        val readA2dpAddresses = {
            if (hasBtPermission && a2dpProxy != null) {
                runCatching {
                    a2dpProxy?.connectedDevices.orEmpty().mapNotNull { runCatching { it.address }.getOrNull() }.toSet()
                }.getOrDefault(emptySet())
            } else {
                emptySet()
            }
        }

        val syncAll = {
            val addrs = readA2dpAddresses()
            a2dpConnectedAddresses = addrs
            refreshDevices(addrs)
        }

        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = syncAll()
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = syncAll()
        }
        audioManager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))

        val btReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) = syncAll()
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        runCatching {
            ContextCompat.registerReceiver(context, btReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }

        if (hasBtPermission && adapter != null) {
            runCatching {
                adapter.getProfileProxy(
                    context.applicationContext,
                    object : BluetoothProfile.ServiceListener {
                        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
                            if (profile == BluetoothProfile.A2DP && proxy is BluetoothA2dp) {
                                a2dpProxy = proxy
                                syncAll()
                            }
                        }

                        override fun onServiceDisconnected(profile: Int) {
                            if (profile == BluetoothProfile.A2DP) {
                                a2dpProxy = null
                                syncAll()
                            }
                        }
                    },
                    BluetoothProfile.A2DP,
                )
            }
        }

        syncAll()
        onDispose {
            runCatching { audioManager.unregisterAudioDeviceCallback(callback) }
            runCatching { context.unregisterReceiver(btReceiver) }
            val proxy = a2dpProxy
            if (proxy != null && adapter != null) {
                runCatching { adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy) }
            }
        }
    }

    val cardColor = ObsidianChrome.neutral(Color(0xFF14151B), Color(0xFFF6F2EB))
    val mutedInk = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54))
    val pillBg = ObsidianChrome.neutral(Color(0xFF232632), Color(0xFFE9E2D7))

    val supportsMulti = multiAudioKind != MultiAudioKind.UNSUPPORTED
    val connectedDevices = remember(pairedDevices) {
        pairedDevices.filter { it.isConnected }.take(AudioRouting.MAX_BLUETOOTH_DEVICES)
    }
    val disconnectedDevices = remember(pairedDevices) {
        pairedDevices.filter { !it.isConnected }
    }
    val hasBluetooth = connectedDevices.isNotEmpty()
    val savedOfflineEntries = remember(pairedDevices, placements) {
        val knownKeys = pairedDevices.mapTo(hashSetOf()) { it.key }
        placements.entries.filter { it.key !in knownKeys }
    }

    pendingDisconnectDevice?.let { device ->
        AlertDialog(
            onDismissRequest = { pendingDisconnectDevice = null },
            shape = RectangleShape,
            containerColor = Color.Black,
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = {
                Text(
                    text = "Disconnect ${device.name}?",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Text(
                    text = "Open Bluetooth settings to disconnect ${device.name}.",
                    color = Color.White,
                )
            },
            confirmButton = {
                Surface(
                    shape = CircleShape,
                    color = Color.White,
                    modifier = Modifier.clickable {
                        pendingDisconnectDevice = null
                        openSystemSettings(context, Settings.ACTION_BLUETOOTH_SETTINGS)
                    },
                ) {
                    Text(
                        text = "Disconnect",
                        color = Color.Black,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    )
                }
            },
            dismissButton = {
                Surface(
                    shape = CircleShape,
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f)),
                    modifier = Modifier.clickable { pendingDisconnectDevice = null },
                ) {
                    Text(
                        text = "Cancel",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    )
                }
            },
        )
    }

    if (showGuideDialog && supportsMulti) {
        val deviceModel = Build.MODEL?.takeIf { it.isNotBlank() }
        val guideTitle = when (multiAudioKind) {
            MultiAudioKind.SAMSUNG_DUAL_AUDIO -> "How to Enable Dual Audio"
            else -> "How to Connect Multiple Devices"
        }
        val guideSteps = when (multiAudioKind) {
            MultiAudioKind.SAMSUNG_DUAL_AUDIO -> listOf(
                "1. Open Bluetooth settings and pair both speakers or earbuds.",
                "2. Make sure both devices are turned on and connected.",
                "3. Swipe down from the top of your screen to open Quick Settings.",
                "4. Tap \"Media output\".",
                "5. Check both Bluetooth devices so music plays on both at the same time.",
                "6. Come back here to set each speaker's position and tune 8D & Reverb.",
            )
            else -> listOf(
                "1. Open Bluetooth settings and pair your speakers or earbuds.",
                "2. Connect both devices you want to play audio on.",
                "3. Open your phone's Sound or Media output menu from Quick Settings.",
                "4. Turn on multi-device audio output to play on both devices together.",
                "5. Come back here to set each speaker's position and tune 8D & Reverb.",
            )
        }
        val guideTip = when (multiAudioKind) {
            MultiAudioKind.SAMSUNG_DUAL_AUDIO ->
                "Tip: On ${deviceModel ?: "Samsung Galaxy"}, you can adjust each device's volume separately inside Media output."
            else ->
                "Tip: If one device stops playing, reconnect it in Bluetooth settings and select both in Media output."
        }
        AlertDialog(
            onDismissRequest = { showGuideDialog = false },
            shape = RectangleShape,
            containerColor = Color.Black,
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = {
                Text(
                    text = guideTitle,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    guideSteps.forEach { step ->
                        Text(
                            text = step,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White,
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = guideTip,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.85f),
                    )
                }
            },
            confirmButton = {
                Surface(
                    shape = CircleShape,
                    color = Color.White,
                    modifier = Modifier.clickable {
                        showGuideDialog = false
                        openSystemSettings(context, Settings.ACTION_BLUETOOTH_SETTINGS)
                    },
                ) {
                    Text(
                        text = "Open Bluetooth",
                        color = Color.Black,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    )
                }
            },
            dismissButton = {
                Surface(
                    shape = CircleShape,
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f)),
                    modifier = Modifier.clickable { showGuideDialog = false },
                ) {
                    Text(
                        text = "Close",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    )
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // ── 1. 8D Audio & Reverb Controls Card ──
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(cardColor),
        ) {
            SettingsRow(
                icon = Icons.Rounded.Headphones,
                title = "8D Audio",
                onClick = { prefs.audio8dEnabled = !spatial8dReverb.enabled8d },
                trailingContent = {
                    ObsidianSwitch(
                        checked = spatial8dReverb.enabled8d,
                        onCheckedChange = { prefs.audio8dEnabled = it },
                        activeColor = ObsidianChrome.ink,
                    )
                },
            )

            AnimatedVisibility(
                visible = spatial8dReverb.enabled8d,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                val orbitSec = Spatial8dReverbConfig.rotationSeconds(spatial8dReverb.speedHz)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Rotation Speed",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = ObsidianChrome.ink,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AnimatedVisibility(
                                visible = spatial8dReverb.is8dModified,
                                enter = fadeIn(),
                                exit = fadeOut(),
                            ) {
                                MiniResetButton(
                                    contentDescription = "Reset 8D Audio",
                                    onClick = { prefs.resetAudio8d() },
                                )
                            }
                            Text(
                                text = String.format(Locale.US, "%.1fs orbit", orbitSec),
                                style = MaterialTheme.typography.labelMedium,
                                color = mutedInk,
                            )
                        }
                    }
                    Slider(
                        value = spatial8dReverb.speedHz,
                        onValueChange = { prefs.audio8dSpeedHz = it },
                        valueRange = Spatial8dReverbConfig.MIN_8D_SPEED_HZ..Spatial8dReverbConfig.MAX_8D_SPEED_HZ,
                        colors = SliderDefaults.colors(
                            thumbColor = ObsidianChrome.ink,
                            activeTrackColor = ObsidianChrome.ink,
                            inactiveTrackColor = ObsidianChrome.ink.copy(alpha = 0.16f),
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (bitPerfectMode) {
                        Text(
                            text = "Bypasses bit-exact passthrough while active.",
                            style = MaterialTheme.typography.labelSmall,
                            color = mutedInk,
                        )
                    }
                }
            }

            HorizontalDivider(
                color = ObsidianChrome.ink.copy(alpha = 0.06f),
                modifier = Modifier.padding(horizontal = 20.dp),
            )

            SettingsRow(
                icon = Icons.Rounded.Waves,
                title = "Reverb",
                onClick = { prefs.reverbEnabled = !spatial8dReverb.reverbEnabled },
                trailingContent = {
                    ObsidianSwitch(
                        checked = spatial8dReverb.reverbEnabled,
                        onCheckedChange = { prefs.reverbEnabled = it },
                        activeColor = ObsidianChrome.ink,
                    )
                },
            )

            AnimatedVisibility(
                visible = spatial8dReverb.reverbEnabled,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Preset",
                            style = MaterialTheme.typography.labelMedium,
                            color = mutedInk,
                        )
                        AnimatedVisibility(
                            visible = spatial8dReverb.isReverbModified,
                            enter = fadeIn(),
                            exit = fadeOut(),
                        ) {
                            MiniResetButton(
                                contentDescription = "Reset Reverb",
                                onClick = { prefs.resetReverb() },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ReverbPreset.entries.forEach { preset ->
                            val selected = spatial8dReverb.reverbPreset == preset
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(
                                        if (selected) ObsidianChrome.ink
                                        else ObsidianChrome.ink.copy(alpha = 0.08f)
                                    )
                                    .clickable(role = Role.RadioButton) { prefs.reverbPreset = preset }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = preset.label,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = if (selected) ObsidianChrome.background else ObsidianChrome.ink,
                                )
                            }
                        }
                    }
                    SpatialSliderRow(
                        label = "Room Size",
                        valueText = "${(spatial8dReverb.reverbRoomSize * 100f).roundToInt()}%",
                        value = spatial8dReverb.reverbRoomSize,
                        valueRange = 0.10f..0.98f,
                        mutedInk = mutedInk,
                        onValueChange = { prefs.reverbRoomSize = it },
                    )
                    SpatialSliderRow(
                        label = "Damping",
                        valueText = "${(spatial8dReverb.reverbDamping * 100f).roundToInt()}%",
                        value = spatial8dReverb.reverbDamping,
                        valueRange = 0.05f..0.95f,
                        mutedInk = mutedInk,
                        onValueChange = { prefs.reverbDamping = it },
                    )
                    SpatialSliderRow(
                        label = "Wet Mix",
                        valueText = "${(spatial8dReverb.reverbMix * 100f).roundToInt()}%",
                        value = spatial8dReverb.reverbMix,
                        valueRange = 0.0f..0.75f,
                        mutedInk = mutedInk,
                        onValueChange = { prefs.reverbMix = it },
                    )
                    if (bitPerfectMode && !spatial8dReverb.enabled8d) {
                        Text(
                            text = "Bypasses bit-exact passthrough while active.",
                            style = MaterialTheme.typography.labelSmall,
                            color = mutedInk,
                        )
                    }
                }
            }
        }

        if (!supportsMulti) {
            // Device hardware/OS does not support multiple Bluetooth speakers.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(cardColor)
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = mutedInk,
                    modifier = Modifier.size(20.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Your device doesn't support multiple speakers",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = ObsidianChrome.ink,
                    )
                    Text(
                        text = "8D Audio & Reverb still work with your headphones or speaker. Use Listen Together to sync across multiple phones.",
                        style = MaterialTheme.typography.bodySmall,
                        color = mutedInk,
                    )
                }
            }
        } else {
            // ── 2. This Phone Card ──
            if (hasPhoneSpeaker) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(cardColor)
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(pillBg),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PhoneAndroid,
                                contentDescription = null,
                                tint = ObsidianChrome.ink,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "This Phone",
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = ObsidianChrome.ink,
                            )
                            Text(
                                text = when {
                                    !hasBluetooth -> "Built-in speaker active"
                                    phoneWithBt -> "Enabled alongside Bluetooth"
                                    else -> "Bluetooth only (phone muted)"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = mutedInk,
                            )
                        }
                        ObsidianSwitch(
                            checked = phoneWithBt,
                            onCheckedChange = { prefs.phoneSpeakerWithBluetooth = it },
                            activeColor = ObsidianChrome.ink,
                        )
                    }
                }
            }

            // ── 3. Bluetooth Speakers Card ──
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(cardColor)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Bluetooth Speakers",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = ObsidianChrome.ink,
                        )
                        Text(
                            text = when (connectedDevices.size) {
                                0 -> "No speakers connected"
                                1 -> "1 connected"
                                else -> "${connectedDevices.size} connected"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = mutedInk,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (placements.isNotEmpty()) {
                            Icon(
                                imageVector = Icons.Rounded.RestartAlt,
                                contentDescription = "Reset all speaker placements",
                                tint = mutedInk,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable { prefs.resetAllSpeakerPlacements() }
                                    .padding(8.dp)
                                    .size(18.dp),
                            )
                        }
                        Surface(
                            shape = CircleShape,
                            color = pillBg,
                            modifier = Modifier.clickable {
                                openSystemSettings(context, Settings.ACTION_BLUETOOTH_SETTINGS)
                            },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Bluetooth,
                                    contentDescription = null,
                                    tint = ObsidianChrome.ink,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = "Pair New",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = ObsidianChrome.ink,
                                )
                            }
                        }
                    }
                }

                if (!hasBtPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(ObsidianChrome.ink.copy(alpha = 0.06f))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Allow Nearby Devices to see paired speakers.",
                            style = MaterialTheme.typography.labelSmall,
                            color = mutedInk,
                            modifier = Modifier.weight(1f),
                        )
                        Surface(
                            shape = CircleShape,
                            color = ObsidianChrome.ink,
                            modifier = Modifier.clickable {
                                btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                            },
                        ) {
                            Text(
                                text = "Allow",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = ObsidianChrome.background,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }

            // ── 4. Connected Devices Card ──
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(cardColor)
                    .padding(vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Connected Devices",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = ObsidianChrome.ink,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
                if (connectedDevices.isEmpty()) {
                    Text(
                        text = "No Bluetooth audio devices connected.",
                        style = MaterialTheme.typography.bodySmall,
                        color = mutedInk,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                } else {
                    connectedDevices.forEachIndexed { index, device ->
                        val currentPlacement = placements[device.key] ?: SpeakerPlacement.DEFAULT_8D_REVERB
                        if (index > 0) {
                            HorizontalDivider(
                                color = ObsidianChrome.ink.copy(alpha = 0.06f),
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )
                        }
                        SpeakerPlacementRow(
                            name = device.name,
                            subtitle = "${device.typeLabel} · Connected",
                            isConnected = true,
                            isLeAudio = device.isLeAudio,
                            selectedPlacement = currentPlacement,
                            pillBg = pillBg,
                            mutedInk = mutedInk,
                            onSelectPlacement = { prefs.setSpeakerPlacement(device.key, it) },
                            onDisconnectClick = { pendingDisconnectDevice = device },
                        )
                    }
                }
            }

            // ── 5. Available / Not Connected Card ──
            if (disconnectedDevices.isNotEmpty() || savedOfflineEntries.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(cardColor)
                        .padding(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Available / Not Connected",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = ObsidianChrome.ink,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                    disconnectedDevices.forEachIndexed { index, device ->
                        if (index > 0) {
                            HorizontalDivider(
                                color = ObsidianChrome.ink.copy(alpha = 0.06f),
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )
                        }
                        DisconnectedDeviceRow(
                            name = device.name,
                            subtitle = "${device.typeLabel} · Not connected",
                            pillBg = pillBg,
                            mutedInk = mutedInk,
                            onConnectClick = {
                                Toast.makeText(
                                    context,
                                    "Select ${device.name} in Bluetooth settings to connect.",
                                    Toast.LENGTH_SHORT,
                                ).show()
                                openSystemSettings(context, Settings.ACTION_BLUETOOTH_SETTINGS)
                            },
                        )
                    }
                    if (savedOfflineEntries.isNotEmpty()) {
                        if (disconnectedDevices.isNotEmpty()) {
                            HorizontalDivider(
                                color = ObsidianChrome.ink.copy(alpha = 0.06f),
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )
                        }
                        savedOfflineEntries.forEach { (key, placement) ->
                            val displayName = key.replaceFirstChar {
                                if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
                            }
                            SpeakerPlacementRow(
                                name = displayName,
                                subtitle = "Saved · Not connected",
                                isConnected = false,
                                isLeAudio = false,
                                selectedPlacement = placement,
                                pillBg = pillBg,
                                mutedInk = mutedInk,
                                onSelectPlacement = { prefs.setSpeakerPlacement(key, it) },
                                onDisconnectClick = null,
                            )
                        }
                    }
                }
            }

            // ── 6. Bottom "Guide" pill button ──
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = CircleShape,
                    color = pillBg,
                    modifier = Modifier.clickable { showGuideDialog = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = null,
                            tint = ObsidianChrome.ink,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Guide",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = ObsidianChrome.ink,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DisconnectedDeviceRow(
    name: String,
    subtitle: String,
    pillBg: Color,
    mutedInk: Color,
    onConnectClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onConnectClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(ObsidianChrome.ink.copy(alpha = 0.05f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.BluetoothAudio,
                contentDescription = null,
                tint = mutedInk,
                modifier = Modifier.size(19.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = ObsidianChrome.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = mutedInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Surface(
            shape = CircleShape,
            color = pillBg,
            modifier = Modifier.clickable(onClick = onConnectClick),
        ) {
            Text(
                text = "Connect",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = ObsidianChrome.ink,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            )
        }
    }
}

@Composable
private fun SpeakerPlacementRow(
    name: String,
    subtitle: String,
    isConnected: Boolean,
    isLeAudio: Boolean,
    selectedPlacement: SpeakerPlacement,
    pillBg: Color,
    mutedInk: Color,
    onSelectPlacement: (SpeakerPlacement) -> Unit,
    onDisconnectClick: (() -> Unit)?,
) {
    var expanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(if (isConnected) pillBg else ObsidianChrome.ink.copy(alpha = 0.05f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isLeAudio) Icons.Rounded.Speaker else Icons.Rounded.BluetoothAudio,
                    contentDescription = null,
                    tint = if (isConnected) ObsidianChrome.ink else mutedInk,
                    modifier = Modifier.size(19.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (isConnected) ObsidianChrome.ink else mutedInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = mutedInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = pillBg,
                    modifier = Modifier.clickable { expanded = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (selectedPlacement == SpeakerPlacement.DEFAULT_8D_REVERB) {
                                "Default"
                            } else {
                                selectedPlacement.label
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = ObsidianChrome.ink,
                            maxLines = 1,
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "Choose speaker placement",
                            tint = ObsidianChrome.ink,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                DropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                ) {
                    SpeakerPlacement.entries.forEach { option ->
                        val isSelected = option == selectedPlacement
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(
                                        text = option.label,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                    Text(
                                        text = option.description,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = mutedInk,
                                    )
                                }
                            },
                            trailingIcon = if (isSelected) {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            } else null,
                            onClick = {
                                expanded = false
                                onSelectPlacement(option)
                            },
                        )
                    }
                }
            }
            if (onDisconnectClick != null) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(ObsidianChrome.ink.copy(alpha = 0.08f))
                        .clickable(onClick = onDisconnectClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Disconnect $name",
                        tint = ObsidianChrome.ink,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        if (selectedPlacement.isDirectional) {
            Text(
                text = "Position: ${selectedPlacement.label} — ${selectedPlacement.description}",
                style = MaterialTheme.typography.labelSmall,
                color = mutedInk,
                modifier = Modifier.padding(start = 48.dp),
            )
        }
    }
}

@Composable
private fun SpatialSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    mutedInk: Color,
    onValueChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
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

private fun openSystemSettings(context: Context, action: String) {
    runCatching {
        context.startActivity(
            Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
