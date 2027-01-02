package com.varun.obsidian.core.audio

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Output device routing and kind classification.
 */
object AudioRouting {

    /** Output kinds worth distinguishing for safety and route capabilities. */
    enum class Kind { PHONE, WIRED, USB, BLUETOOTH, HDMI, OTHER }

    data class Device(
        val id: Int,
        val type: Int,
        val name: String,
        val kind: Kind,
        val isActive: Boolean = false,
    )

    const val MAX_BLUETOOTH_DEVICES = 10

    enum class MultiAudioKind {
        SAMSUNG_DUAL_AUDIO,
        GENERIC_MULTI,
        UNSUPPORTED,
    }

    /**
     * Detects whether this device supports playing music to multiple Bluetooth
     * audio devices at once (without relying on Auracast / LE Audio broadcast).
     */
    fun multiAudioKind(
        @Suppress("UNUSED_PARAMETER") context: Context,
        audioManager: AudioManager,
    ): MultiAudioKind {
        val isSamsung = Build.MANUFACTURER.contains("samsung", ignoreCase = true) ||
            Build.BRAND.contains("samsung", ignoreCase = true)
        val activeBt = listBluetoothOutputs(audioManager)
        return when {
            isSamsung -> MultiAudioKind.SAMSUNG_DUAL_AUDIO
            activeBt.size >= 2 -> MultiAudioKind.GENERIC_MULTI
            else -> MultiAudioKind.UNSUPPORTED
        }
    }

    fun supportsMultiBluetoothAudio(context: Context, audioManager: AudioManager): Boolean =
        multiAudioKind(context, audioManager) != MultiAudioKind.UNSUPPORTED

    data class BluetoothOutputDevice(
        val id: Int,
        val name: String,
        val key: String,
        val typeLabel: String,
        val isLeAudio: Boolean,
    )

    data class PairedBluetoothDevice(
        val address: String,
        val name: String,
        val key: String,
        val typeLabel: String,
        val isConnected: Boolean,
        val isLeAudio: Boolean,
    )

    fun hasBluetoothConnectPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun supportsLeAudioOutput(audioManager: AudioManager): Boolean {
        val outputs = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }
            .getOrDefault(emptyArray())
        return outputs.any {
            it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLE_BROADCAST
        }
    }

    /**
     * Conservative hardware capability estimate capped at [MAX_BLUETOOTH_DEVICES] (10).
     * Actual simultaneous audio routing is always governed by the device's OS & Bluetooth stack.
     */
    fun deviceSlotLimit(audioManager: AudioManager, connectedCount: Int): Int {
        val base = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && supportsLeAudioOutput(audioManager) -> MAX_BLUETOOTH_DEVICES
            connectedCount > 2 -> connectedCount.coerceAtMost(MAX_BLUETOOTH_DEVICES)
            else -> MAX_BLUETOOTH_DEVICES
        }
        return base.coerceIn(1, MAX_BLUETOOTH_DEVICES)
    }

    @SuppressLint("MissingPermission")
    fun listPairedBluetoothAudioDevices(
        context: Context,
        audioManager: AudioManager,
        a2dpConnectedAddresses: Set<String> = emptySet(),
    ): List<PairedBluetoothDevice> {
        val activeOutputs = listBluetoothOutputs(audioManager)
        val activeByKey = activeOutputs.associateBy { it.key }
        val result = LinkedHashMap<String, PairedBluetoothDevice>()

        if (hasBluetoothConnectPermission(context)) {
            val btManager = context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = runCatching { btManager?.adapter }.getOrNull()
            val bonded = runCatching { adapter?.bondedDevices.orEmpty() }.getOrDefault(emptySet())
            for (device in bonded) {
                val addr = runCatching { device.address }.getOrNull().orEmpty()
                val rawName = runCatching { device.name }.getOrNull()?.trim().orEmpty()
                val btClass = runCatching { device.bluetoothClass }.getOrNull()
                val major = btClass?.majorDeviceClass
                val deviceClass = btClass?.deviceClass ?: 0
                val isAudio = major == BluetoothClass.Device.Major.AUDIO_VIDEO ||
                    deviceClass == BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER ||
                    deviceClass == BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES ||
                    deviceClass == BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET ||
                    deviceClass == BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO ||
                    deviceClass == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO ||
                    deviceClass == BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO ||
                    addr in a2dpConnectedAddresses ||
                    rawName.lowercase() in activeByKey
                if (!isAudio) continue

                val displayName = rawName.ifBlank { "Bluetooth Device" }
                val key = displayName.lowercase()
                val activeMatch = activeByKey[key]
                val isConnected = activeMatch != null || addr in a2dpConnectedAddresses
                val label = activeMatch?.typeLabel ?: when (deviceClass) {
                    BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
                    BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO,
                    BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO -> "Bluetooth Speaker"
                    BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES,
                    BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET -> "Headphones"
                    BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO -> "Car Audio"
                    else -> "Bluetooth Audio"
                }
                result[key] = PairedBluetoothDevice(
                    address = addr,
                    name = displayName,
                    key = key,
                    typeLabel = label,
                    isConnected = isConnected,
                    isLeAudio = activeMatch?.isLeAudio == true,
                )
            }
        }

        // Always include any active AudioManager Bluetooth output even without BLUETOOTH_CONNECT.
        for (out in activeOutputs) {
            if (!result.containsKey(out.key)) {
                result[out.key] = PairedBluetoothDevice(
                    address = "",
                    name = out.name,
                    key = out.key,
                    typeLabel = out.typeLabel,
                    isConnected = true,
                    isLeAudio = out.isLeAudio,
                )
            }
        }
        return result.values.sortedWith(
            compareByDescending<PairedBluetoothDevice> { it.isConnected }
                .thenBy { it.name.lowercase() }
        )
    }

    fun listBluetoothOutputs(audioManager: AudioManager): List<BluetoothOutputDevice> {
        val seenKeys = LinkedHashMap<String, BluetoothOutputDevice>()
        val outputs = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }
            .getOrDefault(emptyArray())
        for (info in outputs) {
            if (kindOf(info.type) != Kind.BLUETOOTH) continue
            val rawName = info.productName?.toString()?.trim().orEmpty()
            val displayName = rawName.ifBlank { typeLabelOf(info.type) }
            val key = displayName.lowercase()
            val isLe = info.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                info.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                info.type == AudioDeviceInfo.TYPE_BLE_BROADCAST
            // Prefer A2DP/LE speaker entries cleanly and avoid duplicating the same physical device.
            val existing = seenKeys[key]
            if (existing == null || (info.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && !existing.isLeAudio)) {
                seenKeys[key] = BluetoothOutputDevice(
                    id = info.id,
                    name = displayName,
                    key = key,
                    typeLabel = typeLabelOf(info.type),
                    isLeAudio = isLe,
                )
            }
        }
        return seenKeys.values.toList()
    }

    fun hasPhoneSpeaker(audioManager: AudioManager): Boolean {
        val outputs = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }
            .getOrDefault(emptyArray())
        return outputs.any { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    }

    fun resolveActivePlacement(
        btDevices: List<BluetoothOutputDevice>,
        placements: Map<String, SpeakerPlacement>,
    ): SpeakerPlacement {
        if (btDevices.isEmpty()) return SpeakerPlacement.DEFAULT_8D_REVERB
        if (btDevices.size == 1) {
            return placements[btDevices.first().key] ?: SpeakerPlacement.DEFAULT_8D_REVERB
        }
        val mapped = btDevices.map { placements[it.key] ?: SpeakerPlacement.DEFAULT_8D_REVERB }
        val nonDefault = mapped.filter { it.isDirectional }
        return when {
            nonDefault.isEmpty() -> SpeakerPlacement.DEFAULT_8D_REVERB
            nonDefault.distinct().size == 1 && nonDefault.size == btDevices.size -> nonDefault.first()
            nonDefault.size == 1 -> nonDefault.first()
            else -> SpeakerPlacement.DEFAULT_8D_REVERB
        }
    }

    private fun typeLabelOf(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth Audio"
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> "LE Audio Speaker"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "LE Audio Headset"
        AudioDeviceInfo.TYPE_BLE_BROADCAST -> "Auracast Broadcast"
        AudioDeviceInfo.TYPE_HEARING_AID -> "Bluetooth Hearing Aid"
        else -> "Bluetooth Device"
    }

    private val _selectedId = MutableStateFlow<Int?>(null)
    val selectedId: StateFlow<Int?> = _selectedId.asStateFlow()

    fun select(id: Int?) {
        _selectedId.value = id
    }

    fun forget() {
        _selectedId.value = null
    }

    /**
     * Active device reaching output using steady-state selection.
     */
    fun activeOf(infos: Array<AudioDeviceInfo>, chosenId: Int?): AudioDeviceInfo? {
        chosenId?.let { id -> infos.firstOrNull { it.id == id } }?.let { return it }
        return systemDefault(infos)
    }

    private fun systemDefault(infos: Array<AudioDeviceInfo>): AudioDeviceInfo? =
        infos.firstOrNull { kindOf(it.type) == Kind.BLUETOOTH }
            ?: infos.firstOrNull { kindOf(it.type) == Kind.WIRED }
            ?: infos.firstOrNull { kindOf(it.type) == Kind.USB }
            ?: infos.firstOrNull { kindOf(it.type) == Kind.HDMI }
            ?: infos.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

    /**
     * Maps framework AudioDeviceInfo type to high-level Kind.
     */
    fun kindOf(type: Int): Kind? = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> Kind.PHONE
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_AUX_LINE,
        -> Kind.WIRED
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_ACCESSORY,
        -> Kind.USB
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST,
        AudioDeviceInfo.TYPE_HEARING_AID,
        -> Kind.BLUETOOTH
        AudioDeviceInfo.TYPE_HDMI,
        AudioDeviceInfo.TYPE_HDMI_ARC,
        -> Kind.HDMI
        else -> null
    }
}
