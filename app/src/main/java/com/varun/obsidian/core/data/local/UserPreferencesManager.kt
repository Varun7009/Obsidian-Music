package com.varun.obsidian.core.data.local

import com.varun.obsidian.core.audio.AutomixPerformanceMode
import com.varun.obsidian.core.audio.MusicQuality
import com.varun.obsidian.core.audio.OutputPcmMode
import com.varun.obsidian.core.download.DownloadQuality
import com.varun.obsidian.core.music.lyrics.LyricsSource
import com.varun.obsidian.core.settings.AudioQuality
import com.varun.obsidian.core.sources.SourceRegistry
import com.varun.obsidian.core.utils.ObsidianLog
import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Controls how album artwork animates when changing tracks across Full Player & Mini Player.
 * Defaults to [SKETCH]; [SHATTER] plays the 3D cubic-Bézier triangle shatter transition;
 * [CLASSIC] restores the earlier smooth directional slide & fade transition.
 */
enum class TrackTransitionStyle(
    val label: String,
    val shortLabel: String,
    val description: String,
) {
    SHATTER(
        label = "3D Shatter Wave (New)",
        shortLabel = "Shatter",
        description = "3D triangle shatter wave synced to Next, Previous, Home & AutoMix",
    ),
    SKETCH(
        label = "Sketch Wave",
        shortLabel = "Sketch",
        description = "Curved graphite pencil & watercolor bloom transition",
    ),
    CLASSIC(
        label = "Classic Fade & Slide (Older)",
        shortLabel = "Classic",
        description = "Smooth directional slide & crossfade transition",
    );

    companion object {
        fun fromName(raw: String?): TrackTransitionStyle {
            val normalized = raw?.trim()?.uppercase() ?: return SKETCH
            return when (normalized) {
                "SHATTER", "SHATTER_WAVE", "3D_SHATTER" -> SHATTER
                "CLASSIC", "NORMAL", "OLD", "OLDER" -> CLASSIC
                "SKETCH", "NEW" -> SKETCH
                else -> entries.firstOrNull { it.name == normalized } ?: SKETCH
            }
        }
    }
}

/**
 * Maps legacy/renamed music-quality identifiers from older app versions onto the
 * current canonical set. Pure function so it can be unit-tested without Android.
 */
object MusicQualityNormalizer {
    fun normalize(saved: String?): String {
        return when {
            saved == null -> AudioQuality.LOSSLESS.label
            saved.equals("Lossless", ignoreCase = true) ||
                saved.contains("FLAC", ignoreCase = true) ||
                saved.contains("Lossless", ignoreCase = true) ||
                saved.contains("DAC", ignoreCase = true) -> AudioQuality.LOSSLESS.label
            saved.equals("High", ignoreCase = true) ||
                saved.contains("160", ignoreCase = true) ||
                saved.contains("320", ignoreCase = true) -> AudioQuality.HIGH.label
            saved.equals("Medium", ignoreCase = true) ||
                saved.contains("96", ignoreCase = true) -> AudioQuality.MEDIUM.label
            saved.equals("Low", ignoreCase = true) ||
                saved.contains("48", ignoreCase = true) ||
                saved.contains("64", ignoreCase = true) -> AudioQuality.LOW.label
            saved.contains("Dolby", ignoreCase = true) -> AudioQuality.HIGH.label
            else -> AudioQuality.fromName(saved).label
        }
    }
}

object LyricsStyleNormalizer {
    const val DYNAMIC = "Dynamic"
    const val CLASSIC = "Classic"
    const val OBSIDIAN_STYLE = "Obsidian Style"
    const val KINETIC = "Kinetic"
    const val TIMELINE = "Timeline"

    fun normalize(saved: String?): String = when (saved?.trim()) {
        null, "" -> DYNAMIC
        DYNAMIC -> DYNAMIC
        CLASSIC, "Default" -> CLASSIC
        OBSIDIAN_STYLE -> OBSIDIAN_STYLE
        KINETIC, "Kinetic Type", "Kinetic Lyrics" -> KINETIC
        TIMELINE, "Timeline Track", "Timeline Lyrics" -> TIMELINE
        else -> DYNAMIC
    }
}

enum class AppThemeMode(val storageValue: String, val label: String) {
    LIGHT("light", "Light"),
    DARK("dark", "Dark"),
    FOLLOW_SYSTEM("system", "Follow system");

    fun usesDarkColors(systemDark: Boolean): Boolean = when (this) {
        LIGHT -> false
        DARK -> true
        FOLLOW_SYSTEM -> systemDark
    }

    companion object {
        internal fun fromStorage(raw: String?): AppThemeMode? = entries.firstOrNull { it.storageValue == raw }
    }
}

private const val APP_THEME_MODE_KEY = "appearance_theme_mode"
private const val LEGACY_LIGHT_MODE_KEY = "appearance_light_mode"

internal fun usableNetwork(internet: Boolean, captivePortal: Boolean) = internet && !captivePortal

@Singleton
class UserPreferencesManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val prefs: SharedPreferences = context.getSharedPreferences("obsidian_prefs", Context.MODE_PRIVATE)

    private val _themeModeFlow = MutableStateFlow(readThemeMode())
    val themeModeFlow: StateFlow<AppThemeMode> = _themeModeFlow.asStateFlow()

    var themeMode: AppThemeMode
        get() = _themeModeFlow.value
        set(value) {
            if (_themeModeFlow.value == value) return
            saveThemeMode(value)
            _themeModeFlow.value = value
        }

    private fun readThemeMode(): AppThemeMode {
        val stored = runCatching { prefs.getString(APP_THEME_MODE_KEY, null) }.getOrNull()
        AppThemeMode.fromStorage(stored)?.let { return it }
        if (!prefs.contains(LEGACY_LIGHT_MODE_KEY)) return AppThemeMode.DARK
        val legacyLight = runCatching { prefs.getBoolean(LEGACY_LIGHT_MODE_KEY, false) }.getOrDefault(false)
        return (if (legacyLight) AppThemeMode.LIGHT else AppThemeMode.DARK).also(::saveThemeMode)
    }

    private fun saveThemeMode(value: AppThemeMode) {
        prefs.edit()
            .putString(APP_THEME_MODE_KEY, value.storageValue)
            .remove(LEGACY_LIGHT_MODE_KEY)
            .apply()
    }

    private val _classicMiniPlayerDockFlow = MutableStateFlow(prefs.getBoolean("appearance_classic_mini_player_dock", false))
    val classicMiniPlayerDockFlow: StateFlow<Boolean> = _classicMiniPlayerDockFlow.asStateFlow()

    var classicMiniPlayerDock: Boolean
        get() = _classicMiniPlayerDockFlow.value
        set(value) {
            if (_classicMiniPlayerDockFlow.value == value) return
            prefs.edit().putBoolean("appearance_classic_mini_player_dock", value).apply()
            _classicMiniPlayerDockFlow.value = value
        }

    var preferredLanguages: List<String>
        get() {
            val saved = prefs.getStringSet("preferred_languages", null)
            if (saved != null && saved.isNotEmpty()) return saved.toList()
            
            // Fallback to device locale
            val defaultLang = Locale.getDefault().language
            return listOf(defaultLang, "en").distinct() // Always fallback to include English
        }
        set(value) {
            prefs.edit().putStringSet("preferred_languages", value.toSet()).apply()
        }

    private fun sanitizeRegion(raw: String?): String =
        com.varun.obsidian.core.music.MusicService.normalizeRegionCode(raw)

    private val initialRegion = sanitizeRegion(
        prefs.getString("region", null)
            ?: Locale.getDefault().country
    )
    private val _regionFlow = MutableStateFlow(initialRegion)
    val regionFlow: StateFlow<String> = _regionFlow.asStateFlow()

    var region: String
        get() = _regionFlow.value
        set(value) {
            val upper = sanitizeRegion(value)
            _regionFlow.value = upper
            prefs.edit().putString("region", upper).apply()
        }

    private val nextRegionLookup = java.util.concurrent.atomic.AtomicLong(0L)

    suspend fun detectAndSyncNetworkRegion(): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        // Startup, Search and Back can request the same route lookup concurrently.
        val now = android.os.SystemClock.elapsedRealtime()
        val next = nextRegionLookup.get()
        val lease = now + 5 * 60_000L
        if (now < next || !nextRegionLookup.compareAndSet(next, lease)) return@withContext region
        try {
            val client = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
                .callTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
                .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .build()

            var detectedCountry: String? = null
            try {
                val req1 = okhttp3.Request.Builder()
                    .url("https://api.country.is/")
                    .header("User-Agent", "Mozilla/5.0")
                    .build()
                client.newCall(req1).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: ""
                        val json = org.json.JSONObject(body)
                        val c = json.optString("country", "").trim().uppercase()
                        if (c.length == 2 && c.all { it in 'A'..'Z' }) {
                            detectedCountry = c
                        }
                    }
                }
            } catch (e1: Exception) {
                // Ignore fallback to secondary
            }

            if (detectedCountry == null) {
                // Secondary fallback: Cloudflare Trace (highly available worldwide, fast, loc=XX)
                try {
                    val req2 = okhttp3.Request.Builder()
                        .url("https://cloudflare.com/cdn-cgi/trace")
                        .header("User-Agent", "Mozilla/5.0")
                        .build()
                    client.newCall(req2).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val traceBody = resp.body?.string() ?: ""
                            for (line in traceBody.lineSequence()) {
                                if (line.startsWith("loc=")) {
                                    val c = line.substringAfter("loc=").trim().uppercase()
                                    if (c.length == 2 && c.all { it in 'A'..'Z' }) {
                                        detectedCountry = c
                                        break
                                    }
                                }
                            }
                        }
                    }
                } catch (e2: Exception) {
                    // Ignore fallback errors
                }
            }

            if (detectedCountry == null) {
                // Tertiary fallback: ipinfo.io
                try {
                    val req3 = okhttp3.Request.Builder()
                        .url("https://ipinfo.io/country")
                        .header("User-Agent", "curl/7.68.0")
                        .build()
                    client.newCall(req3).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val c = resp.body?.string()?.trim()?.uppercase() ?: ""
                            if (c.length == 2 && c.all { it in 'A'..'Z' }) {
                                detectedCountry = c
                            }
                        }
                    }
                } catch (e3: Exception) {
                    // Ignore fallback errors
                }
            }

            val finalCountry = detectedCountry
            if (!finalCountry.isNullOrBlank() && nextRegionLookup.get() == lease) {
                android.util.Log.d("UserPreferencesManager", "Detected network region: $finalCountry (previous: ${_regionFlow.value})")
                if (_regionFlow.value != finalCountry) {
                    region = finalCountry
                }
                return@withContext finalCountry
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            com.varun.obsidian.core.utils.ObsidianLog.w("Obsidian", "Operation failed", e)
        }
        nextRegionLookup.compareAndSet(lease, now + 30_000L)
        _regionFlow.value
    }
        
    private val rawLyricsStyle = prefs.getString("lyrics_style", null)
    private val initialLyricsStyle = LyricsStyleNormalizer.normalize(rawLyricsStyle)
    private val _lyricsStyleFlow = MutableStateFlow(initialLyricsStyle)
    val lyricsStyleFlow: StateFlow<String> = _lyricsStyleFlow.asStateFlow()

    var lyricsStyle: String
        get() = _lyricsStyleFlow.value
        set(value) {
            val normalized = LyricsStyleNormalizer.normalize(value)
            prefs.edit().putString("lyrics_style", normalized).commit()
            _lyricsStyleFlow.value = normalized
        }

    // ── Real-Time Network Detection & Audio Quality ──────────────────────────
    private val _meteredConnectionFlow = MutableStateFlow<Boolean?>(null)
    val meteredConnectionFlow: StateFlow<Boolean?> = _meteredConnectionFlow.asStateFlow()
    val meteredConnection: Boolean? get() = _meteredConnectionFlow.value

    private val connected = MutableStateFlow(false)
    val networkConnectedFlow = connected.asStateFlow()
    private val connectionWatched = java.util.concurrent.atomic.AtomicBoolean(false)

    private data class NetworkReading(val connected: Boolean, val metered: Boolean?)

    private fun NetworkCapabilities.connectionReading() = NetworkReading(
        connected = usableNetwork(
            hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
        ),
        metered = !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
    )

    private fun readDefaultConnection(manager: ConnectivityManager): NetworkReading? =
        runCatching {
            val network = manager.activeNetwork ?: return@runCatching NetworkReading(false, null)
            // Missing capabilities during a handover are unknown, not offline.
            manager.getNetworkCapabilities(network)?.connectionReading()
        }.getOrNull()

    internal fun currentDefaultNetworkConnected(): Boolean? =
        runCatching { context.getSystemService(ConnectivityManager::class.java) }.getOrNull()
            ?.let(::readDefaultConnection)?.connected

    internal fun watchConnection(context: Context) {
        if (connectionWatched.get()) return
        val manager = runCatching { context.getSystemService(ConnectivityManager::class.java) }.getOrNull() ?: return
        if (!connectionWatched.compareAndSet(false, true)) return
        val eventHandler = Handler(Looper.getMainLooper())
        var trackedNetwork: Network? = null
        var lastRouteNetwork: Network? = null

        fun publish(reading: NetworkReading?) {
            if (reading == null) return
            connected.value = reading.connected
            if (_meteredConnectionFlow.value != reading.metered) {
                _meteredConnectionFlow.value = reading.metered
                notifyEffectiveQualityChanged()
            }
        }
        fun invalidateRouteCaches() {
            nextRegionLookup.set(0L)
            if (!com.varun.obsidian.core.network.AndroidNetworkKey.dispatchRouteChanged()) {
                com.varun.obsidian.core.network.ObsidianDns.clearCache()
                com.varun.obsidian.core.network.NetworkModule.evictAllConnectionPools()
                com.varun.obsidian.core.sources.YouTubeInnertubeResolver.onNetworkChanged()
            }
        }

        // Bootstrap before registration. Once registered, consume the ordered callback payload.
        publish(readDefaultConnection(manager))
        try {
            manager.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        eventHandler.post {
                            val changedRoute = lastRouteNetwork != null && lastRouteNetwork != network
                            lastRouteNetwork = network
                            trackedNetwork = network
                            if (changedRoute) {
                                invalidateRouteCaches()
                            } else {
                                nextRegionLookup.set(0L)
                            }
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                                publish(readDefaultConnection(manager))
                            }
                        }
                    }

                    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                        val reading = capabilities.connectionReading()
                        eventHandler.post {
                            if (trackedNetwork == network) publish(reading)
                        }
                    }

                    override fun onLost(network: Network) {
                        eventHandler.post {
                            if (trackedNetwork != network) return@post
                            trackedNetwork = null
                            nextRegionLookup.set(0L)
                            // Wi-Fi/cellular handovers can have a short gap between callbacks.
                            eventHandler.postDelayed({
                                if (trackedNetwork == null) publish(readDefaultConnection(manager))
                            }, 250L)
                        }
                    }
                }
            )
        } catch (failure: RuntimeException) {
            // A system-wide callback quota can already be full. Dynamic broadcasts need no network slot.
            @Suppress("DEPRECATION")
            runCatching {
                androidx.core.content.ContextCompat.registerReceiver(
                    context.applicationContext,
                    object : android.content.BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: android.content.Intent) {
                            invalidateRouteCaches()
                            publish(readDefaultConnection(manager))
                        }
                    },
                    android.content.IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION),
                    androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
                )
            }.onFailure {
                connectionWatched.set(false)
                ObsidianLog.w("Network", "Could not subscribe to network changes", failure)
            }
        }
    }


    private val _audioQualityWifiFlow = MutableStateFlow(
        AudioQuality.fromName(prefs.getString("audio_quality_wifi", AudioQuality.LOSSLESS.name))
    )
    val audioQualityWifiFlow: StateFlow<AudioQuality> = _audioQualityWifiFlow.asStateFlow()

    var audioQualityWifi: AudioQuality
        get() = AudioQuality.fromName(prefs.getString("audio_quality_wifi", AudioQuality.LOSSLESS.name))
        set(value) {
            prefs.edit().putString("audio_quality_wifi", value.name).apply()
            _audioQualityWifiFlow.value = value
            notifyEffectiveQualityChanged()
            SourceRegistry.refreshConfigs()
        }

    private val _audioQualityCellularFlow = MutableStateFlow(
        AudioQuality.fromName(prefs.getString("audio_quality_cellular", AudioQuality.LOSSLESS.name))
    )
    val audioQualityCellularFlow: StateFlow<AudioQuality> = _audioQualityCellularFlow.asStateFlow()

    var audioQualityCellular: AudioQuality
        get() = AudioQuality.fromName(prefs.getString("audio_quality_cellular", AudioQuality.LOSSLESS.name))
        set(value) {
            prefs.edit().putString("audio_quality_cellular", value.name).apply()
            _audioQualityCellularFlow.value = value
            notifyEffectiveQualityChanged()
            SourceRegistry.refreshConfigs()
        }

    val effectiveAudioQuality: AudioQuality
        get() = if (meteredConnection == true) audioQualityCellular else audioQualityWifi

    private val _effectiveAudioQualityFlow = MutableStateFlow(
        if (meteredConnection == true) AudioQuality.fromName(prefs.getString("audio_quality_cellular", AudioQuality.LOSSLESS.name))
        else AudioQuality.fromName(prefs.getString("audio_quality_wifi", AudioQuality.LOSSLESS.name))
    )
    val effectiveAudioQualityFlow: StateFlow<AudioQuality> = _effectiveAudioQualityFlow.asStateFlow()

    private fun notifyEffectiveQualityChanged() {
        val current = effectiveAudioQuality
        _effectiveAudioQualityFlow.value = current
        _musicQualityFlow.value = current.label
        SourceRegistry.refreshConfigs()
    }

    // ── Dolby Atmos Setting ──────────────────────────────────────────────────
    private val _dolbyAtmosFlow = MutableStateFlow(prefs.getBoolean("dolby_atmos", true))
    val dolbyAtmosFlow: StateFlow<Boolean> = _dolbyAtmosFlow.asStateFlow()

    var dolbyAtmos: Boolean
        get() = prefs.getBoolean("dolby_atmos", true)
        set(value) {
            prefs.edit().putBoolean("dolby_atmos", value).apply()
            _dolbyAtmosFlow.value = value
        }

    // ── Sources & Remote Libraries Settings ──────────────────────────────────
    private val _jioSaavnEnabledFlow = MutableStateFlow(prefs.getBoolean("jiosaavn_enabled", false))
    val jioSaavnEnabledFlow: StateFlow<Boolean> = _jioSaavnEnabledFlow.asStateFlow()

    var jioSaavnEnabled: Boolean
        get() = prefs.getBoolean("jiosaavn_enabled", false)
        set(value) {
            prefs.edit().putBoolean("jiosaavn_enabled", value).apply()
            _jioSaavnEnabledFlow.value = value
            SourceRegistry.refreshConfigs()
        }

    var webdavUrl: String
        get() = prefs.getString("webdav_url", "") ?: ""
        set(value) = prefs.edit().putString("webdav_url", value).apply()

    var webdavUsername: String
        get() = prefs.getString("webdav_username", "") ?: ""
        set(value) = prefs.edit().putString("webdav_username", value).apply()

    var webdavPassword: String
        get() = prefs.getString("webdav_password", "") ?: ""
        set(value) = prefs.edit().putString("webdav_password", value).apply()

    var smbHost: String
        get() = prefs.getString("smb_host", "") ?: ""
        set(value) = prefs.edit().putString("smb_host", value).apply()

    var smbShare: String
        get() = prefs.getString("smb_share", "") ?: ""
        set(value) = prefs.edit().putString("smb_share", value).apply()

    var smbUsername: String
        get() = prefs.getString("smb_username", "") ?: ""
        set(value) = prefs.edit().putString("smb_username", value).apply()

    var smbPassword: String
        get() = prefs.getString("smb_password", "") ?: ""
        set(value) = prefs.edit().putString("smb_password", value).apply()

    var upgradeLengthSlackSeconds: Int
        get() = prefs.getInt("upgrade_length_slack_seconds", 5)
        set(value) = prefs.edit().putInt("upgrade_length_slack_seconds", value).apply()

    var addonSourcesJson: String
        get() = prefs.getString("addon_sources_json", "[]") ?: "[]"
        set(value) {
            prefs.edit().putString("addon_sources_json", value).apply()
        }

    private val _musicQualityFlow = MutableStateFlow(
        MusicQualityNormalizer.normalize(
            prefs.getString("music_quality", AudioQuality.fromName(prefs.getString("audio_quality_wifi", AudioQuality.LOSSLESS.name)).label)
        )
    )
    val musicQualityFlow: StateFlow<String> = _musicQualityFlow.asStateFlow()

    var musicQuality: String
        get() = effectiveAudioQuality.label
        set(value) {
            val q = AudioQuality.fromName(value)
            prefs.edit().putString("music_quality", q.label).apply()
            _musicQualityFlow.value = q.label
            _audioQualityWifiFlow.value = q
            _audioQualityCellularFlow.value = q
            prefs.edit().putString("audio_quality_wifi", q.name).putString("audio_quality_cellular", q.name).apply()
            _effectiveAudioQualityFlow.value = q
            SourceRegistry.refreshConfigs()
        }

    // ── Remote Lossless Focus & Session ───────────────────────────────────────
    private val _monochromeFocusQualityFlow = MutableStateFlow(
        com.varun.obsidian.core.sources.monochrome.MonochromeFocusQuality.fromName(
            prefs.getString("monochrome_focus_quality", null)
        )
    )
    val monochromeFocusQualityFlow: StateFlow<com.varun.obsidian.core.sources.monochrome.MonochromeFocusQuality> =
        _monochromeFocusQualityFlow.asStateFlow()

    var monochromeFocusQuality: com.varun.obsidian.core.sources.monochrome.MonochromeFocusQuality
        get() = com.varun.obsidian.core.sources.monochrome.MonochromeFocusQuality.fromName(
            prefs.getString("monochrome_focus_quality", null)
        )
        set(value) {
            prefs.edit().putString("monochrome_focus_quality", value.name).commit()
            _monochromeFocusQualityFlow.value = value
        }

    private val _monochromeSessionTokenFlow = MutableStateFlow(
        prefs.getString("monochrome_session_token", "") ?: ""
    )
    val monochromeSessionTokenFlow: StateFlow<String> = _monochromeSessionTokenFlow.asStateFlow()

    private val _monochromeSessionExpiresAtSecFlow = MutableStateFlow(
        prefs.getString("monochrome_session_expires_sec", null)?.toLongOrNull() ?: 0L
    )
    val monochromeSessionExpiresAtSecFlow: StateFlow<Long> = _monochromeSessionExpiresAtSecFlow.asStateFlow()

    val monochromeSessionToken: String
        get() = prefs.getString("monochrome_session_token", "") ?: ""

    val monochromeSessionExpiresAtSec: Long
        get() = prefs.getString("monochrome_session_expires_sec", null)?.toLongOrNull() ?: 0L

    fun hasValidMonochromeSession(nowEpochSec: Long = System.currentTimeMillis() / 1000L): Boolean =
        monochromeSessionToken.isNotBlank() &&
            (monochromeSessionExpiresAtSec == 0L || monochromeSessionExpiresAtSec - 60L > nowEpochSec)

    fun updateMonochromeSession(token: String, expiresAtSec: Long) {
        val clean = token.trim()
        prefs.edit()
            .putString("monochrome_session_token", clean)
            .putString("monochrome_session_expires_sec", expiresAtSec.toString())
            .commit()
        _monochromeSessionTokenFlow.value = clean
        _monochromeSessionExpiresAtSecFlow.value = expiresAtSec
        SourceRegistry.refreshConfigs()
    }

    fun clearMonochromeSession() {
        prefs.edit()
            .putString("monochrome_session_token", "")
            .putString("monochrome_session_expires_sec", "0")
            .commit()
        _monochromeSessionTokenFlow.value = ""
        _monochromeSessionExpiresAtSecFlow.value = 0L
        SourceRegistry.refreshConfigs()
    }

    val isMonochromeSelectedAnywhere: Boolean
        get() = audioQualityWifi == AudioQuality.MONOCHROME_LOSSLESS ||
            audioQualityCellular == AudioQuality.MONOCHROME_LOSSLESS ||
            downloadQuality == DownloadQuality.MONOCHROME_LOSSLESS

    // ── Downloads Settings ────────────────────────────────────────────────────
    private val _downloadQualityFlow = MutableStateFlow(
        DownloadQuality.fromName(prefs.getString("download_quality", DownloadQuality.LOSSLESS.name) ?: DownloadQuality.LOSSLESS.name)
    )
    val downloadQualityFlow: StateFlow<DownloadQuality> = _downloadQualityFlow.asStateFlow()

    var downloadQuality: DownloadQuality
        get() = _downloadQualityFlow.value
        set(value) {
            prefs.edit().putString("download_quality", value.name).apply()
            _downloadQualityFlow.value = value
            SourceRegistry.refreshConfigs()
        }

    private val _downloadWifiOnlyFlow = MutableStateFlow(
        prefs.getBoolean("download_wifi_only", true)
    )
    val downloadWifiOnlyFlow: StateFlow<Boolean> = _downloadWifiOnlyFlow.asStateFlow()

    var downloadWifiOnly: Boolean
        get() = _downloadWifiOnlyFlow.value
        set(value) {
            prefs.edit().putBoolean("download_wifi_only", value).apply()
            _downloadWifiOnlyFlow.value = value
        }

    private val _downloadDirectoryUriFlow = MutableStateFlow(
        prefs.getString("download_directory_uri", null)
    )
    val downloadDirectoryUriFlow: StateFlow<String?> = _downloadDirectoryUriFlow.asStateFlow()

    var downloadDirectoryUri: String?
        get() = _downloadDirectoryUriFlow.value
        set(value) {
            prefs.edit().putString("download_directory_uri", value).apply()
            _downloadDirectoryUriFlow.value = value
        }

    /**
     * Whether a download may start on the connection in hand.
     * Refuses to start a download while the connection charges for data if downloadWifiOnly is true.
     * Null meteredConnection (offline) is allowed through so it fails on the network rather than blaming Wi-Fi.
     */
    val downloadsAllowedNow: Boolean
        get() = !downloadWifiOnly || meteredConnection != true

    private val _showCanvasFlow = MutableStateFlow(prefs.getBoolean("show_canvas", false))
    val showCanvasFlow: StateFlow<Boolean> = _showCanvasFlow.asStateFlow()

    var showCanvas: Boolean
        get() = _showCanvasFlow.value
        set(value) {
            prefs.edit().putBoolean("show_canvas", value).apply()
            _showCanvasFlow.value = value
        }

    private val _spotifySpdcTokenFlow = MutableStateFlow(prefs.getString("spotify_spdc_token", "").orEmpty())
    val spotifySpdcTokenFlow: StateFlow<String> = _spotifySpdcTokenFlow.asStateFlow()

    var spotifySpdcToken: String
        get() = _spotifySpdcTokenFlow.value
        set(value) {
            val trimmed = value.trim()
            prefs.edit().putString("spotify_spdc_token", trimmed).apply()
            _spotifySpdcTokenFlow.value = trimmed
            com.varun.obsidian.core.data.canvas.SpotifyToken.invalidate()
        }

    private val _spotifyCanvasAutoHideFlow = MutableStateFlow(prefs.getBoolean("spotify_canvas_auto_hide", false))
    val spotifyCanvasAutoHideFlow: StateFlow<Boolean> = _spotifyCanvasAutoHideFlow.asStateFlow()

    var spotifyCanvasAutoHide: Boolean
        get() = _spotifyCanvasAutoHideFlow.value
        set(value) {
            prefs.edit().putBoolean("spotify_canvas_auto_hide", value).apply()
            _spotifyCanvasAutoHideFlow.value = value
        }

    private val _prioritizeSpotifyCanvasFlow = MutableStateFlow(prefs.getBoolean("prioritize_spotify_canvas", true))
    val prioritizeSpotifyCanvasFlow: StateFlow<Boolean> = _prioritizeSpotifyCanvasFlow.asStateFlow()

    var prioritizeSpotifyCanvas: Boolean
        get() = _prioritizeSpotifyCanvasFlow.value
        set(value) {
            prefs.edit().putBoolean("prioritize_spotify_canvas", value).apply()
            _prioritizeSpotifyCanvasFlow.value = value
        }

    private val _canvasOverCellularFlow = MutableStateFlow(prefs.getBoolean("canvas_over_cellular", false))
    val canvasOverCellularFlow: StateFlow<Boolean> = _canvasOverCellularFlow.asStateFlow()

    var canvasOverCellular: Boolean
        get() = _canvasOverCellularFlow.value
        set(value) {
            prefs.edit().putBoolean("canvas_over_cellular", value).apply()
            _canvasOverCellularFlow.value = value
        }

    private val _syncedLyricsFlow = MutableStateFlow(prefs.getBoolean("synced_lyrics", true))
    val syncedLyricsFlow: StateFlow<Boolean> = _syncedLyricsFlow.asStateFlow()

    var syncedLyrics: Boolean
        get() = _syncedLyricsFlow.value
        set(value) {
            prefs.edit().putBoolean("synced_lyrics", value).apply()
            _syncedLyricsFlow.value = value
        }

    private val _lyricsBlurFlow = MutableStateFlow(prefs.getBoolean("lyrics_blur", true))
    val lyricsBlurFlow: StateFlow<Boolean> = _lyricsBlurFlow.asStateFlow()

    var lyricsBlur: Boolean
        get() = _lyricsBlurFlow.value
        set(value) {
            prefs.edit().putBoolean("lyrics_blur", value).apply()
            _lyricsBlurFlow.value = value
        }

    private val _reducedEffectsFlow = MutableStateFlow(com.varun.obsidian.core.utils.PerformanceMode.isReducedEffects())
    val reducedEffectsFlow: StateFlow<Boolean> = _reducedEffectsFlow.asStateFlow()

    var reducedEffects: Boolean
        get() = _reducedEffectsFlow.value
        set(value) {
            com.varun.obsidian.core.utils.PerformanceMode.setMode(
                context,
                if (value) com.varun.obsidian.core.utils.PerformanceMode.MODE_REDUCED
                else com.varun.obsidian.core.utils.PerformanceMode.MODE_FULL
            )
            _reducedEffectsFlow.value = value
        }

    private val _prioritizeSyllableSyncFlow = MutableStateFlow(prefs.getBoolean("prioritize_syllable_sync", true))
    val prioritizeSyllableSyncFlow: StateFlow<Boolean> = _prioritizeSyllableSyncFlow.asStateFlow()

    var prioritizeSyllableSync: Boolean
        get() = _prioritizeSyllableSyncFlow.value
        set(value) {
            prefs.edit().putBoolean("prioritize_syllable_sync", value).apply()
            _prioritizeSyllableSyncFlow.value = value
        }

    private val _lyricsSourcesFlow = MutableStateFlow(
        prefs.getStringSet("lyrics_sources", null)
            ?: LyricsSource.offered.map { it.name }.toSet()
    )
    val lyricsSourcesFlow: StateFlow<Set<String>> = _lyricsSourcesFlow.asStateFlow()

    var lyricsSources: Set<String>
        get() = _lyricsSourcesFlow.value
        set(value) {
            prefs.edit().putStringSet("lyrics_sources", value).apply()
            _lyricsSourcesFlow.value = value
        }

    private val _lyricsSourceOrderFlow = MutableStateFlow(
        prefs.getString("lyrics_source_order", null)
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.takeIf { it.isNotEmpty() }
            ?: LyricsSource.offered.map { it.name }
    )
    val lyricsSourceOrderFlow: StateFlow<List<String>> = _lyricsSourceOrderFlow.asStateFlow()

    var lyricsSourceOrder: List<String>
        get() = _lyricsSourceOrderFlow.value
        set(value) {
            prefs.edit().putString("lyrics_source_order", value.joinToString(",")).apply()
            _lyricsSourceOrderFlow.value = value
        }

    private val _translationLanguageFlow = MutableStateFlow(prefs.getString("translation_language", "").orEmpty())
    val translationLanguageFlow: StateFlow<String> = _translationLanguageFlow.asStateFlow()

    var translationLanguage: String
        get() = _translationLanguageFlow.value
        set(value) {
            val trimmed = value.trim()
            prefs.edit().putString("translation_language", trimmed).apply()
            _translationLanguageFlow.value = trimmed
        }

    /** One-time storage/data warning for the 16-bit lossless tier has been acknowledged. */
    var losslessWarningAck16: Boolean
        get() = prefs.getBoolean("lossless_warning_ack_16", false)
        set(value) {
            prefs.edit().putBoolean("lossless_warning_ack_16", value).apply()
        }

    /** One-time storage/data warning for the 24-bit lossless tier has been acknowledged. */
    var losslessWarningAck24: Boolean
        get() = prefs.getBoolean("lossless_warning_ack_24", false)
        set(value) {
            prefs.edit().putBoolean("lossless_warning_ack_24", value).apply()
        }

    private val _showCanvasInLyricsFlow = MutableStateFlow(prefs.getBoolean("show_canvas_in_lyrics", true))
    val showCanvasInLyricsFlow: StateFlow<Boolean> = _showCanvasInLyricsFlow.asStateFlow()

    var showCanvasInLyrics: Boolean
        get() = _showCanvasInLyricsFlow.value
        set(value) {
            prefs.edit().putBoolean("show_canvas_in_lyrics", value).apply()
            _showCanvasInLyricsFlow.value = value
        }

    private val _progressBarStyleFlow = MutableStateFlow(
        (prefs.getString("progress_bar_style", "Linear") ?: "Linear").let {
            if (it == "Wave") "Wave" else "Linear"
        }
    )
    val progressBarStyleFlow: StateFlow<String> = _progressBarStyleFlow.asStateFlow()

    var progressBarStyle: String
        get() = _progressBarStyleFlow.value
        set(value) {
            prefs.edit().putString("progress_bar_style", value).apply()
            _progressBarStyleFlow.value = value
        }

    private val _liveBackgroundEnabledFlow = MutableStateFlow(prefs.getBoolean("live_background_enabled", true))
    val liveBackgroundEnabledFlow: StateFlow<Boolean> = _liveBackgroundEnabledFlow.asStateFlow()

    var liveBackgroundEnabled: Boolean
        get() = _liveBackgroundEnabledFlow.value
        set(value) {
            prefs.edit().putBoolean("live_background_enabled", value).apply()
            _liveBackgroundEnabledFlow.value = value
        }

    // ── Shuffle Settings ──
    private val _shuffleEnabledFlow = MutableStateFlow(prefs.getBoolean("playback_shuffle_enabled", false))
    val shuffleEnabledFlow: StateFlow<Boolean> = _shuffleEnabledFlow.asStateFlow()

    var shuffleEnabled: Boolean
        get() = prefs.getBoolean("playback_shuffle_enabled", false)
        set(value) {
            prefs.edit().putBoolean("playback_shuffle_enabled", value).apply()
            _shuffleEnabledFlow.value = value
        }

    private val _crossfadeEnabledFlow = MutableStateFlow(false)
    val crossfadeEnabledFlow: StateFlow<Boolean> = _crossfadeEnabledFlow.asStateFlow()

    var crossfadeEnabled: Boolean
        get() = false
        set(_) {
            prefs.edit().putBoolean("crossfade_enabled", false).apply()
            _crossfadeEnabledFlow.value = false
        }

    private val _crossfadeDurationFlow = MutableStateFlow(prefs.getInt("crossfade_duration", 5))
    val crossfadeDurationFlow: StateFlow<Int> = _crossfadeDurationFlow.asStateFlow()

    var crossfadeDuration: Int
        get() = prefs.getInt("crossfade_duration", 5)
        set(value) {
            prefs.edit().putInt("crossfade_duration", value).apply()
            _crossfadeDurationFlow.value = value
        }

    private val _crossfadeTransitionsEnabledFlow = MutableStateFlow(prefs.getBoolean("crossfade_transitions_enabled", true))
    val crossfadeTransitionsEnabledFlow: StateFlow<Boolean> = _crossfadeTransitionsEnabledFlow.asStateFlow()

    var crossfadeTransitionsEnabled: Boolean
        get() = prefs.getBoolean("crossfade_transitions_enabled", true)
        set(value) {
            prefs.edit().putBoolean("crossfade_transitions_enabled", value).apply()
            _crossfadeTransitionsEnabledFlow.value = value
        }

    // ── AutoMix Settings (Dynamic Analysis OFF acts as Crossfade) ──
    private val _automixEnabledFlow = MutableStateFlow(
        prefs.getBoolean("automix_enabled", false)
    )
    val automixEnabledFlow: StateFlow<Boolean> = _automixEnabledFlow.asStateFlow()

    var automixEnabled: Boolean
        get() = prefs.getBoolean("automix_enabled", false)
        set(value) {
            prefs.edit().putBoolean("automix_enabled", value).apply()
            _automixEnabledFlow.value = value
        }

    private val _automixPerformanceModeFlow = MutableStateFlow(
        AutomixPerformanceMode.fromName(prefs.getString("automix_performance_mode", AutomixPerformanceMode.BALANCED.name))
    )
    val automixPerformanceModeFlow: StateFlow<AutomixPerformanceMode> = _automixPerformanceModeFlow.asStateFlow()

    var automixPerformanceMode: AutomixPerformanceMode
        get() = AutomixPerformanceMode.fromName(prefs.getString("automix_performance_mode", AutomixPerformanceMode.BALANCED.name))
        set(value) {
            prefs.edit().putString("automix_performance_mode", value.name).apply()
            _automixPerformanceModeFlow.value = value
        }

    private val _automixAnalysisEnabledFlow = MutableStateFlow(prefs.getBoolean("automix_analysis_enabled", true))
    val automixAnalysisEnabledFlow: StateFlow<Boolean> = _automixAnalysisEnabledFlow.asStateFlow()

    var automixAnalysisEnabled: Boolean
        get() = prefs.getBoolean("automix_analysis_enabled", true)
        set(value) {
            prefs.edit().putBoolean("automix_analysis_enabled", value).apply()
            _automixAnalysisEnabledFlow.value = value
        }

    private val _automixTransitionTimeFlow = MutableStateFlow(prefs.getInt("automix_transition_time", 8))
    val automixTransitionTimeFlow: StateFlow<Int> = _automixTransitionTimeFlow.asStateFlow()

    var automixTransitionTime: Int
        get() = prefs.getInt("automix_transition_time", 8)
        set(value) {
            prefs.edit().putInt("automix_transition_time", value).apply()
            _automixTransitionTimeFlow.value = value
        }

    // ── Skip Silence Setting ──
    private val _skipSilenceEnabledFlow = MutableStateFlow(prefs.getBoolean("skip_silence_enabled", false))
    val skipSilenceEnabledFlow: StateFlow<Boolean> = _skipSilenceEnabledFlow.asStateFlow()

    var skipSilenceEnabled: Boolean
        get() = prefs.getBoolean("skip_silence_enabled", false)
        set(value) {
            prefs.edit().putBoolean("skip_silence_enabled", value).apply()
            _skipSilenceEnabledFlow.value = value
        }

    // ── Spatial Audio Setting ──
    private val _spatialAudioEnabledFlow = MutableStateFlow(prefs.getBoolean("spatial_audio_enabled", false))
    val spatialAudioEnabledFlow: StateFlow<Boolean> = _spatialAudioEnabledFlow.asStateFlow()

    var spatialAudioEnabled: Boolean
        get() = prefs.getBoolean("spatial_audio_enabled", false)
        set(value) {
            prefs.edit().putBoolean("spatial_audio_enabled", value).apply()
            _spatialAudioEnabledFlow.value = value
        }

    // ── 8D Audio + Customizable Reverb Settings ──
    private val _audio8dEnabledFlow = MutableStateFlow(prefs.getBoolean("audio_8d_enabled", false))
    val audio8dEnabledFlow: StateFlow<Boolean> = _audio8dEnabledFlow.asStateFlow()

    var audio8dEnabled: Boolean
        get() = _audio8dEnabledFlow.value
        set(value) {
            prefs.edit().putBoolean("audio_8d_enabled", value).apply()
            _audio8dEnabledFlow.value = value
            refreshSpatial8dReverbSnapshot()
        }

    private val _audio8dSpeedHzFlow = MutableStateFlow(
        prefs.getFloat("audio_8d_speed_hz", com.varun.obsidian.core.audio.Spatial8dReverbConfig.DEFAULT_8D_SPEED_HZ)
            .coerceIn(
                com.varun.obsidian.core.audio.Spatial8dReverbConfig.MIN_8D_SPEED_HZ,
                com.varun.obsidian.core.audio.Spatial8dReverbConfig.MAX_8D_SPEED_HZ,
            )
    )
    val audio8dSpeedHzFlow: StateFlow<Float> = _audio8dSpeedHzFlow.asStateFlow()

    var audio8dSpeedHz: Float
        get() = _audio8dSpeedHzFlow.value
        set(value) {
            val clamped = value.coerceIn(
                com.varun.obsidian.core.audio.Spatial8dReverbConfig.MIN_8D_SPEED_HZ,
                com.varun.obsidian.core.audio.Spatial8dReverbConfig.MAX_8D_SPEED_HZ,
            )
            prefs.edit().putFloat("audio_8d_speed_hz", clamped).apply()
            _audio8dSpeedHzFlow.value = clamped
            refreshSpatial8dReverbSnapshot()
        }

    private val _reverbEnabledFlow = MutableStateFlow(prefs.getBoolean("audio_reverb_enabled", false))
    val reverbEnabledFlow: StateFlow<Boolean> = _reverbEnabledFlow.asStateFlow()

    var reverbEnabled: Boolean
        get() = _reverbEnabledFlow.value
        set(value) {
            prefs.edit().putBoolean("audio_reverb_enabled", value).apply()
            _reverbEnabledFlow.value = value
            refreshSpatial8dReverbSnapshot()
        }

    private val _reverbPresetFlow = MutableStateFlow(
        com.varun.obsidian.core.audio.ReverbPreset.fromName(prefs.getString("audio_reverb_preset", null))
    )
    val reverbPresetFlow: StateFlow<com.varun.obsidian.core.audio.ReverbPreset> = _reverbPresetFlow.asStateFlow()

    var reverbPreset: com.varun.obsidian.core.audio.ReverbPreset
        get() = _reverbPresetFlow.value
        set(value) {
            prefs.edit().putString("audio_reverb_preset", value.name).apply()
            _reverbPresetFlow.value = value
            if (value != com.varun.obsidian.core.audio.ReverbPreset.CUSTOM) {
                prefs.edit()
                    .putFloat("audio_reverb_room", value.roomSize)
                    .putFloat("audio_reverb_damping", value.damping)
                    .putFloat("audio_reverb_mix", value.mix)
                    .apply()
                _reverbRoomSizeFlow.value = value.roomSize
                _reverbDampingFlow.value = value.damping
                _reverbMixFlow.value = value.mix
            }
            refreshSpatial8dReverbSnapshot()
        }

    private val _reverbRoomSizeFlow = MutableStateFlow(
        prefs.getFloat("audio_reverb_room", com.varun.obsidian.core.audio.ReverbPreset.ROOM.roomSize).coerceIn(0.10f, 0.98f)
    )
    val reverbRoomSizeFlow: StateFlow<Float> = _reverbRoomSizeFlow.asStateFlow()

    var reverbRoomSize: Float
        get() = _reverbRoomSizeFlow.value
        set(value) {
            val clamped = value.coerceIn(0.10f, 0.98f)
            prefs.edit()
                .putFloat("audio_reverb_room", clamped)
                .putString("audio_reverb_preset", com.varun.obsidian.core.audio.ReverbPreset.CUSTOM.name)
                .apply()
            _reverbRoomSizeFlow.value = clamped
            _reverbPresetFlow.value = com.varun.obsidian.core.audio.ReverbPreset.CUSTOM
            refreshSpatial8dReverbSnapshot()
        }

    private val _reverbDampingFlow = MutableStateFlow(
        prefs.getFloat("audio_reverb_damping", com.varun.obsidian.core.audio.ReverbPreset.ROOM.damping).coerceIn(0.05f, 0.95f)
    )
    val reverbDampingFlow: StateFlow<Float> = _reverbDampingFlow.asStateFlow()

    var reverbDamping: Float
        get() = _reverbDampingFlow.value
        set(value) {
            val clamped = value.coerceIn(0.05f, 0.95f)
            prefs.edit()
                .putFloat("audio_reverb_damping", clamped)
                .putString("audio_reverb_preset", com.varun.obsidian.core.audio.ReverbPreset.CUSTOM.name)
                .apply()
            _reverbDampingFlow.value = clamped
            _reverbPresetFlow.value = com.varun.obsidian.core.audio.ReverbPreset.CUSTOM
            refreshSpatial8dReverbSnapshot()
        }

    private val _reverbMixFlow = MutableStateFlow(
        prefs.getFloat("audio_reverb_mix", com.varun.obsidian.core.audio.ReverbPreset.ROOM.mix).coerceIn(0.0f, 0.75f)
    )
    val reverbMixFlow: StateFlow<Float> = _reverbMixFlow.asStateFlow()

    var reverbMix: Float
        get() = _reverbMixFlow.value
        set(value) {
            val clamped = value.coerceIn(0.0f, 0.75f)
            prefs.edit()
                .putFloat("audio_reverb_mix", clamped)
                .putString("audio_reverb_preset", com.varun.obsidian.core.audio.ReverbPreset.CUSTOM.name)
                .apply()
            _reverbMixFlow.value = clamped
            _reverbPresetFlow.value = com.varun.obsidian.core.audio.ReverbPreset.CUSTOM
            refreshSpatial8dReverbSnapshot()
        }

    private fun buildSpatial8dReverbSnapshot() = com.varun.obsidian.core.audio.Spatial8dReverbConfig(
        enabled8d = _audio8dEnabledFlow.value,
        speedHz = _audio8dSpeedHzFlow.value,
        reverbEnabled = _reverbEnabledFlow.value,
        reverbPreset = _reverbPresetFlow.value,
        reverbRoomSize = _reverbRoomSizeFlow.value,
        reverbDamping = _reverbDampingFlow.value,
        reverbMix = _reverbMixFlow.value,
    )

    private val _spatial8dReverbConfigFlow = MutableStateFlow(buildSpatial8dReverbSnapshot())
    val spatial8dReverbConfigFlow: StateFlow<com.varun.obsidian.core.audio.Spatial8dReverbConfig> =
        _spatial8dReverbConfigFlow.asStateFlow()

    private fun refreshSpatial8dReverbSnapshot() {
        _spatial8dReverbConfigFlow.value = buildSpatial8dReverbSnapshot()
    }

    /** Restores 8D Audio tuning parameters to defaults while keeping the toggle state unchanged. */
    fun resetAudio8d() {
        val defaultSpeed = com.varun.obsidian.core.audio.Spatial8dReverbConfig.DEFAULT_8D_SPEED_HZ
        prefs.edit().putFloat("audio_8d_speed_hz", defaultSpeed).apply()
        _audio8dSpeedHzFlow.value = defaultSpeed
        refreshSpatial8dReverbSnapshot()
    }

    /** Restores Reverb preset and sliders to Room defaults while keeping the toggle state unchanged. */
    fun resetReverb() {
        val defaultPreset = com.varun.obsidian.core.audio.ReverbPreset.ROOM
        prefs.edit()
            .putString("audio_reverb_preset", defaultPreset.name)
            .putFloat("audio_reverb_room", defaultPreset.roomSize)
            .putFloat("audio_reverb_damping", defaultPreset.damping)
            .putFloat("audio_reverb_mix", defaultPreset.mix)
            .apply()
        _reverbPresetFlow.value = defaultPreset
        _reverbRoomSizeFlow.value = defaultPreset.roomSize
        _reverbDampingFlow.value = defaultPreset.damping
        _reverbMixFlow.value = defaultPreset.mix
        refreshSpatial8dReverbSnapshot()
    }

    // ── Spatial Speaker Placement & Phone Output Preference ──
    private val _phoneSpeakerWithBluetoothFlow = MutableStateFlow(
        prefs.getBoolean("spatial_phone_speaker_with_bt", false)
    )
    val phoneSpeakerWithBluetoothFlow: StateFlow<Boolean> = _phoneSpeakerWithBluetoothFlow.asStateFlow()

    var phoneSpeakerWithBluetooth: Boolean
        get() = _phoneSpeakerWithBluetoothFlow.value
        set(value) {
            prefs.edit().putBoolean("spatial_phone_speaker_with_bt", value).apply()
            _phoneSpeakerWithBluetoothFlow.value = value
        }

    private fun loadSpeakerPlacements(): Map<String, com.varun.obsidian.core.audio.SpeakerPlacement> {
        val raw = prefs.getString("spatial_speaker_placements_json", null) ?: return emptyMap()
        return runCatching {
            val obj = org.json.JSONObject(raw)
            buildMap {
                obj.keys().forEach { key ->
                    val placement = com.varun.obsidian.core.audio.SpeakerPlacement.fromName(obj.optString(key))
                    if (placement != com.varun.obsidian.core.audio.SpeakerPlacement.DEFAULT_8D_REVERB) {
                        put(key, placement)
                    }
                }
            }
        }.getOrDefault(emptyMap())
    }

    private val _speakerPlacementsFlow = MutableStateFlow(loadSpeakerPlacements())
    val speakerPlacementsFlow: StateFlow<Map<String, com.varun.obsidian.core.audio.SpeakerPlacement>> =
        _speakerPlacementsFlow.asStateFlow()

    fun speakerPlacementFor(deviceKey: String): com.varun.obsidian.core.audio.SpeakerPlacement {
        val normalized = deviceKey.trim().lowercase()
        return _speakerPlacementsFlow.value[normalized]
            ?: com.varun.obsidian.core.audio.SpeakerPlacement.DEFAULT_8D_REVERB
    }

    fun setSpeakerPlacement(deviceKey: String, placement: com.varun.obsidian.core.audio.SpeakerPlacement) {
        val normalized = deviceKey.trim().lowercase()
        if (normalized.isEmpty()) return
        val updated = _speakerPlacementsFlow.value.toMutableMap()
        if (placement == com.varun.obsidian.core.audio.SpeakerPlacement.DEFAULT_8D_REVERB) {
            updated.remove(normalized)
        } else {
            updated[normalized] = placement
        }
        val json = org.json.JSONObject().apply {
            updated.forEach { (k, v) -> put(k, v.name) }
        }
        prefs.edit().putString("spatial_speaker_placements_json", json.toString()).apply()
        _speakerPlacementsFlow.value = updated.toMap()
    }

    fun resetAllSpeakerPlacements() {
        prefs.edit().remove("spatial_speaker_placements_json").apply()
        _speakerPlacementsFlow.value = emptyMap()
    }

    // ── Output Precision Setting ──
    private val _outputPcmModeFlow = MutableStateFlow(
        OutputPcmMode.fromName(prefs.getString("output_pcm_mode", OutputPcmMode.PCM_16.name))
    )
    val outputPcmModeFlow: StateFlow<OutputPcmMode> = _outputPcmModeFlow.asStateFlow()

    var outputPcmMode: OutputPcmMode
        get() = OutputPcmMode.fromName(prefs.getString("output_pcm_mode", OutputPcmMode.PCM_16.name))
        set(value) {
            prefs.edit().putString("output_pcm_mode", value.name).apply()
            _outputPcmModeFlow.value = value
        }

    // ── Bit-Perfect Lossless Setting ──
    private val _bitPerfectModeFlow = MutableStateFlow(prefs.getBoolean("bit_perfect_mode", true))
    val bitPerfectModeFlow: StateFlow<Boolean> = _bitPerfectModeFlow.asStateFlow()

    var bitPerfectMode: Boolean
        get() = prefs.getBoolean("bit_perfect_mode", true)
        set(value) {
            prefs.edit().putBoolean("bit_perfect_mode", value).apply()
            _bitPerfectModeFlow.value = value
        }

    private val _immersiveModeEnabledFlow = MutableStateFlow(prefs.getBoolean("immersive_mode_enabled", true))
    val immersiveModeEnabledFlow: StateFlow<Boolean> = _immersiveModeEnabledFlow.asStateFlow()

    var immersiveModeEnabled: Boolean
        get() = _immersiveModeEnabledFlow.value
        set(value) {
            prefs.edit().putBoolean("immersive_mode_enabled", value).apply()
            _immersiveModeEnabledFlow.value = value
        }

    /** Shows the Now Playing artwork as a spinning vinyl record with a tonearm. Off by default. */
    private val _vinylModeEnabledFlow = MutableStateFlow(prefs.getBoolean("vinyl_mode_enabled", false))
    val vinylModeEnabledFlow: StateFlow<Boolean> = _vinylModeEnabledFlow.asStateFlow()

    var vinylModeEnabled: Boolean
        get() = _vinylModeEnabledFlow.value
        set(value) {
            prefs.edit().putBoolean("vinyl_mode_enabled", value).apply()
            _vinylModeEnabledFlow.value = value
        }

    private val _trackTransitionStyleFlow = MutableStateFlow(
        TrackTransitionStyle.fromName(prefs.getString("track_change_transition", null))
    )
    val trackTransitionStyleFlow: StateFlow<TrackTransitionStyle> = _trackTransitionStyleFlow.asStateFlow()

    var trackTransitionStyle: TrackTransitionStyle
        get() = TrackTransitionStyle.fromName(prefs.getString("track_change_transition", null))
        set(value) {
            prefs.edit().putString("track_change_transition", value.name).commit()
            _trackTransitionStyleFlow.value = value
        }

    // ── Per-Playlist Sort Order Persistence ──────────────────────────────────
    // Key pattern: "playlist_sort_<playlistId>" stores the SongSort.name string.
    // Special constants for non-playlist sections that also have sort:
    //   downloads   → playlistId = -100L
    //   liked_songs → playlistId = -101L  (never shown sort UI; kept for safety)
    fun getPlaylistSortOrder(playlistId: Long): String =
        prefs.getString("playlist_sort_$playlistId", null) ?: "DEFAULT"

    fun setPlaylistSortOrder(playlistId: Long, sortName: String) {
        prefs.edit().putString("playlist_sort_$playlistId", sortName).apply()
    }

    /**
     * Shows the one-time playback smoothness notice on fresh installs and for users updating
     * from an older version before this notice was introduced.
     */
    fun shouldShowPlaybackSmoothnessTip(): Boolean =
        shouldShowPlaybackSmoothnessTip(prefs.getInt(KEY_PLAYBACK_SMOOTHNESS_TIP_SEEN_VERSION, 0))

    fun markPlaybackSmoothnessTipSeen() {
        prefs.edit().putInt(KEY_PLAYBACK_SMOOTHNESS_TIP_SEEN_VERSION, PLAYBACK_SMOOTHNESS_TIP_VERSION).apply()
    }

    companion object {
        internal const val KEY_PLAYBACK_SMOOTHNESS_TIP_SEEN_VERSION = "playback_smoothness_tip_seen_version"
        internal const val PLAYBACK_SMOOTHNESS_TIP_VERSION = 1

        internal fun shouldShowPlaybackSmoothnessTip(
            seenVersion: Int,
            currentTipVersion: Int = PLAYBACK_SMOOTHNESS_TIP_VERSION,
        ): Boolean = seenVersion < currentTipVersion
    }

    init {
        // Migrate any legacy/temporary crossfade_enabled flag cleanly into AutoMix (Dynamic Analysis OFF acts as Crossfade)
        val rawCrossfade = prefs.getBoolean("crossfade_enabled", false)
        val rawAutomix = prefs.getBoolean("automix_enabled", false)
        if (rawCrossfade) {
            prefs.edit().putBoolean("crossfade_enabled", false).apply()
            if (!rawAutomix) {
                prefs.edit().putBoolean("automix_enabled", true).apply()
                _automixEnabledFlow.value = true
            }
        }
        // Migrate legacy Dolby Atmos quality selection into dedicated dolby_atmos setting
        val legacyQuality = prefs.getString("music_quality", null)
        if (legacyQuality != null && legacyQuality.contains("Dolby", ignoreCase = true)) {
            prefs.edit().putBoolean("dolby_atmos", true).apply()
            _dolbyAtmosFlow.value = true
        }
        watchConnection(context)
        SourceRegistry.init(this)
    }
}
