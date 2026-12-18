package com.varun.obsidian.core.utils

import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import com.varun.obsidian.core.sources.NerdStats
import com.varun.obsidian.core.audio.dsp.DbfbMode
import com.varun.obsidian.core.audio.dsp.DspEngine
import com.varun.obsidian.core.audio.dsp.EqBands
import com.varun.obsidian.core.audio.dsp.HdrMode
import com.varun.obsidian.core.audio.dsp.SurroundMode
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

data class AppDiagnosticEvent(
    val timestamp: Long,
    val level: String,
    val tag: String,
    val message: String,
    val error: String?
)

sealed class CooldownResult {
    object Allowed : CooldownResult()
    data class Active(
        val remainingMillis: Long,
        val formattedRemaining: String,
        val formattedAvailableAt: String
    ) : CooldownResult()
}

object AppDiagnosticManager {
    private const val TAG = "AppDiagnosticManager"
    private const val PREFS_NAME = "obsidian_diagnostic_prefs"
    private const val KEY_LAST_SHARE_ELAPSED = "last_share_elapsed_realtime"
    private const val KEY_LAST_SHARE_BOOT_COUNT = "last_share_boot_count"
    private const val KEY_LAST_SHARE_WALL_TIME = "last_share_wall_time"
    private const val KEY_LAST_KNOWN_WALL_TIME = "last_known_wall_time"

    const val COOLDOWN_MILLIS = 24 * 60 * 60 * 1000L // 24 Hours in milliseconds
    private const val MAX_EVENT_BUFFER_SIZE = 400
    internal const val NETWORK_EVENT_COOLDOWN_MS = 15_000L
    internal const val DUPLICATE_EVENT_COOLDOWN_MS = 500L

    private val eventBuffer = ConcurrentLinkedQueue<AppDiagnosticEvent>()
    private val recentEventTimestamps = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun isNetworkOutageSignature(errorText: String, throwable: Throwable?): Boolean {
        if (throwable is java.net.UnknownHostException ||
            throwable is java.net.ConnectException ||
            throwable is java.net.NoRouteToHostException ||
            throwable is java.net.SocketTimeoutException
        ) {
            return true
        }
        return errorText.contains("UnknownHostException", ignoreCase = true) ||
            errorText.contains("Unable to resolve host", ignoreCase = true) ||
            errorText.contains("DNS temporarily unavailable", ignoreCase = true)
    }

    internal fun shouldThrottleDiagnosticEvent(
        signature: String,
        isNetworkError: Boolean,
        nowMs: Long
    ): Boolean {
        val cooldown = if (isNetworkError) NETWORK_EVENT_COOLDOWN_MS else DUPLICATE_EVENT_COOLDOWN_MS
        val prev = recentEventTimestamps[signature]
        if (prev != null && (nowMs - prev) < cooldown) {
            return true
        }
        if (recentEventTimestamps.size >= 128) recentEventTimestamps.clear()
        recentEventTimestamps[signature] = nowMs
        return false
    }

    /**
     * Records an in-app warning, error, or diagnostic event to the rolling buffer.
     */
    fun recordEvent(level: String, tag: String, message: String, throwable: Throwable? = null) {
        recordEventAt(level, tag, message, throwable, System.currentTimeMillis())
    }

    internal fun recordEventAt(
        level: String,
        tag: String,
        message: String,
        throwable: Throwable? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        // Normal coroutine cancellation flow is harmless lifecycle behavior; never record as warnings/errors.
        if (throwable is java.util.concurrent.CancellationException || throwable is kotlinx.coroutines.CancellationException) {
            return
        }
        if (throwable?.cause is java.util.concurrent.CancellationException || throwable?.cause is kotlinx.coroutines.CancellationException) {
            return
        }
        val errClass = throwable?.javaClass?.simpleName.orEmpty()
        if (errClass.contains("Cancellation", ignoreCase = true) ||
            message.contains("CancellationException", ignoreCase = true) ||
            message.contains("ForgottenCoroutineScopeException", ignoreCase = true) ||
            message.contains("JobCancellationException", ignoreCase = true)) {
            return
        }

        val cleanMessage = redactSensitiveMediaUris(message)
        val rawErrSummary = throwable?.let { "${it.javaClass.simpleName}: ${it.message}" }
        val errSummary = rawErrSummary?.let(::redactSensitiveMediaUris)
        val signature = "$level|$tag|$cleanMessage|${errSummary.orEmpty()}"
        if (shouldThrottleDiagnosticEvent(signature, isNetworkOutageSignature(errSummary.orEmpty(), throwable), nowMs)) {
            return
        }

        val event = AppDiagnosticEvent(
            timestamp = nowMs,
            level = level,
            tag = tag,
            message = cleanMessage,
            error = errSummary
        )
        eventBuffer.add(event)
        while (eventBuffer.size > MAX_EVENT_BUFFER_SIZE) {
            val firstInfo = eventBuffer.firstOrNull { it.level.equals("INFO", ignoreCase = true) }
            if (firstInfo != null) {
                eventBuffer.remove(firstInfo)
            } else {
                eventBuffer.poll()
            }
        }
    }

    internal fun clearEventsForTest() {
        eventBuffer.clear()
        recentEventTimestamps.clear()
    }

    fun getRecordedEvents(): List<AppDiagnosticEvent> = eventBuffer.toList()

    fun clearEvents() {
        eventBuffer.clear()
    }

    private fun getBootCount(context: Context): Int {
        return try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        } catch (e: Exception) {
            -1
        }
    }

    /**
     * Checks if log sharing is allowed or if the 24-hour cooldown is active.
     * Uses monotonic elapsedRealtime and Android BOOT_COUNT to prevent clock manipulation.
     */
    fun canShareLogs(context: Context): CooldownResult {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastShareElapsed = prefs.getLong(KEY_LAST_SHARE_ELAPSED, 0L)
        val lastShareBootCount = prefs.getInt(KEY_LAST_SHARE_BOOT_COUNT, -1)
        val lastShareWallTime = prefs.getLong(KEY_LAST_SHARE_WALL_TIME, 0L)
        val lastKnownWallTime = prefs.getLong(KEY_LAST_KNOWN_WALL_TIME, 0L)

        val currentWallTime = System.currentTimeMillis()
        val currentElapsed = SystemClock.elapsedRealtime()
        val currentBootCount = getBootCount(context)

        // Store last seen wall time for rollback detection
        prefs.edit().putLong(KEY_LAST_KNOWN_WALL_TIME, currentWallTime).apply()

        // Never shared before
        if (lastShareElapsed == 0L || lastShareWallTime == 0L) {
            return CooldownResult.Allowed
        }

        // Case 1: Same boot session -> Strictly rely on hardware monotonic clock (immune to clock changes)
        if (lastShareBootCount != -1 && currentBootCount != -1 && currentBootCount == lastShareBootCount) {
            val monotonicElapsed = currentElapsed - lastShareElapsed
            if (monotonicElapsed in 0 until COOLDOWN_MILLIS) {
                val remaining = COOLDOWN_MILLIS - monotonicElapsed
                val unlockWallTime = currentWallTime + remaining
                return CooldownResult.Active(
                    remainingMillis = remaining,
                    formattedRemaining = formatDuration(remaining),
                    formattedAvailableAt = formatDateTime(unlockWallTime)
                )
            } else if (monotonicElapsed >= COOLDOWN_MILLIS) {
                return CooldownResult.Allowed
            }
        }

        // Case 2: Across reboots -> Verify wall clock with anti-rollback protection
        val wallElapsed = currentWallTime - lastShareWallTime
        val clockRolledBack = currentWallTime < lastShareWallTime || (lastKnownWallTime > 0 && currentWallTime < lastKnownWallTime)

        if (clockRolledBack) {
            // Tampering detected, enforce remaining based on conservative estimate
            val remaining = COOLDOWN_MILLIS - currentElapsed.coerceAtMost(COOLDOWN_MILLIS)
            return CooldownResult.Active(
                remainingMillis = remaining,
                formattedRemaining = formatDuration(remaining),
                formattedAvailableAt = formatDateTime(currentWallTime + remaining)
            )
        }

        if (wallElapsed in 0 until COOLDOWN_MILLIS) {
            val remaining = COOLDOWN_MILLIS - wallElapsed
            return CooldownResult.Active(
                remainingMillis = remaining,
                formattedRemaining = formatDuration(remaining),
                formattedAvailableAt = formatDateTime(currentWallTime + remaining)
            )
        }

        return CooldownResult.Allowed
    }

    /**
     * Records that the user has successfully shared logs, resetting the 24-hour timer.
     */
    fun recordLogShared(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = getBootCount(context)

        prefs.edit()
            .putLong(KEY_LAST_SHARE_WALL_TIME, nowWall)
            .putLong(KEY_LAST_SHARE_ELAPSED, nowElapsed)
            .putInt(KEY_LAST_SHARE_BOOT_COUNT, bootCount)
            .putLong(KEY_LAST_KNOWN_WALL_TIME, nowWall)
            .apply()

        ObsidianCrashHandler.clearLastCrashReport(context)
        recordEvent("INFO", TAG, "Diagnostic report exported and 24-hour cooldown initiated.")
    }

    private fun formatDuration(millis: Long): String {
        val totalSec = millis / 1000
        val hours = totalSec / 3600
        val minutes = (totalSec % 3600) / 60
        return when {
            hours > 0 -> "${hours}h ${minutes}m"
            minutes > 0 -> "${minutes}m"
            else -> "less than a minute"
        }
    }

    private fun formatDateTime(millis: Long): String {
        val sdf = SimpleDateFormat("h:mm a (EEEE, d MMMM)", Locale.getDefault())
        return sdf.format(Date(millis))
    }

    /**
     * Compiles an exhaustive, modern Obsidian diagnostic report covering:
     * - System, hardware, battery, and network environment
     * - JVM memory, heap allocation, and internal storage
     * - Dual-player audio playback engine & FLAC lossless pipeline
     * - JadOO DSP Equalizer state (15 bands, analog bass, DBFB, HDR, surround)
     * - Feature modules (Canvas, Lyrics, Update banner, Downloads)
     * - Recent uncaught crash dumps with full stack trace & trigger lines
     * - Rolling glitch & event timeline
     * - Sanitized logcat excerpt
     */
    fun generateDiagnosticReport(context: Context): File {
        val sb = java.lang.StringBuilder()
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US)
        val now = System.currentTimeMillis()
        val reportId = UUID.randomUUID().toString()

        sb.appendLine("================================================================================")
        sb.appendLine("                 OBSIDIAN ADVANCED DIAGNOSTIC & CRASH REPORT                   ")
        sb.appendLine("================================================================================")
        sb.appendLine("Report ID: $reportId")
        sb.appendLine("Generated: ${sdf.format(Date(now))}")
        sb.appendLine("Device Boot Uptime: ${formatDuration(SystemClock.elapsedRealtime())}")
        sb.appendLine()

        // ── 1. DEVICE & OPERATING SYSTEM ──
        sb.appendLine("── [1. DEVICE & HARDWARE ENVIRONMENT] ──────────────────────────────────────────")
        sb.appendLine("Brand / Manufacturer : ${Build.BRAND} / ${Build.MANUFACTURER}")
        sb.appendLine("Device Model         : ${Build.MODEL} (${Build.DEVICE})")
        sb.appendLine("Product Board        : ${Build.PRODUCT} / ${Build.BOARD}")
        sb.appendLine("Hardware             : ${Build.HARDWARE}")
        sb.appendLine("Supported ABIs       : ${Build.SUPPORTED_ABIS.joinToString(", ")}")
        sb.appendLine("Android OS Version   : Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        sb.appendLine("Security Patch Level : ${Build.VERSION.SECURITY_PATCH}")
        sb.appendLine("Display Metrics      : ${context.resources.displayMetrics.widthPixels}x${context.resources.displayMetrics.heightPixels} (${context.resources.displayMetrics.densityDpi} dpi)")

        // Battery
        val batteryStatus = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val batteryLevel = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val batteryScale = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val isCharging = batteryStatus?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) == BatteryManager.BATTERY_STATUS_CHARGING
        val batteryPct = if (batteryLevel >= 0 && batteryScale > 0) (batteryLevel * 100 / batteryScale) else -1
        sb.appendLine("Battery Level        : ${if (batteryPct >= 0) "$batteryPct%" else "Unknown"} (Charging: $isCharging)")

        // Network
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeNetwork = cm?.activeNetwork
        val caps = cm?.getNetworkCapabilities(activeNetwork)
        val netType = when {
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "Wi-Fi"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "Cellular Data"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "Ethernet"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true -> "VPN"
            else -> "Disconnected / Offline"
        }
        sb.appendLine("Network Connection   : $netType")
        sb.appendLine()

        // ── 2. APPLICATION BUILD & STORAGE ──
        sb.appendLine("── [2. APPLICATION BUILD & STORAGE] ───────────────────────────────────────────")
        try {
            val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pInfo.longVersionCode else @Suppress("DEPRECATION") pInfo.versionCode.toLong()
            sb.appendLine("Package Name         : ${context.packageName}")
            sb.appendLine("App Version Name     : ${pInfo.versionName}")
            sb.appendLine("App Version Code     : $vCode")
            sb.appendLine("First Installed      : ${sdf.format(Date(pInfo.firstInstallTime))}")
            sb.appendLine("Last Updated         : ${sdf.format(Date(pInfo.lastUpdateTime))}")
            sb.appendLine("Media3 Version       : ${androidx.media3.common.MediaLibraryInfo.VERSION}")
            sb.appendLine("Coil / OkHttp        : 2.6.0 / 4.12.0")
            sb.appendLine("Reduced Effects Mode : ${com.varun.obsidian.core.utils.PerformanceMode.isReducedEffects()}")
            val nativeLibs = runCatching {
                File(context.applicationInfo.nativeLibraryDir.orEmpty()).listFiles()
                    ?.filter { it.name.endsWith(".so") }
                    ?.map { it.name }
                    ?.sorted()
                    .orEmpty()
            }.getOrDefault(emptyList())
            sb.appendLine("Native Libraries     : ${nativeLibs.joinToString(", ").ifEmpty { "none" }}")
        } catch (e: Exception) {
            sb.appendLine("App Version          : Unavailable (${e.message})")
        }

        // Memory & Heap
        val rt = Runtime.getRuntime()
        val totalMemMb = rt.totalMemory() / (1024 * 1024)
        val freeMemMb = rt.freeMemory() / (1024 * 1024)
        val maxMemMb = rt.maxMemory() / (1024 * 1024)
        val usedMemMb = totalMemMb - freeMemMb
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }

        val maxPct = if (maxMemMb > 0L) (usedMemMb * 100L / maxMemMb).toInt() else 0
        sb.appendLine("JVM Heap Allocated   : ${usedMemMb} MB / ${maxMemMb} MB ($maxPct% of max, Committed: ${totalMemMb} MB)")
        if (memInfo != null) {
            val availMb = memInfo.availMem / (1024 * 1024)
            val totalSysMb = memInfo.totalMem / (1024 * 1024)
            sb.appendLine("System RAM Available : ${availMb} MB / ${totalSysMb} MB (Low Memory: ${memInfo.lowMemory})")
        }

        // Internal Storage
        try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val availBytes = stat.availableBlocksLong * stat.blockSizeLong
            val totalBytes = stat.blockCountLong * stat.blockSizeLong
            sb.appendLine("Internal Storage     : ${availBytes / (1024 * 1024 * 1024)} GB free of ${totalBytes / (1024 * 1024 * 1024)} GB")
        } catch (e: Exception) {
            // Ignored
        }

        // Cache sizes (FlacCacheManager stores in filesDir/lossless_cache; include legacy dir if present)
        val flacCache = File(context.filesDir, "lossless_cache")
        val legacyFlacCache = File(context.cacheDir, "flac_cache")
        val flacBytes = listOf(flacCache, legacyFlacCache)
            .filter { it.exists() }
            .sumOf { dir -> dir.walk().filter { it.isFile }.sumOf { it.length() } }
        sb.appendLine("FLAC Cache Size      : ${formatCacheSizeMb(flacBytes)}")
        sb.appendLine()

        // ── 3. AUDIO PLAYBACK & LOSSLESS ENGINE STATE ──
        sb.appendLine("── [3. AUDIO ENGINE & LOSSLESS PIPELINE] ──────────────────────────────────────")
        formatAudioEngineSection(
            sb = sb,
            activeSnapshot = NerdStats.current.value,
            lastKnownSnapshot = NerdStats.lastKnownSnapshot(),
            playbackState = NerdStats.currentPlaybackState()
        )
        sb.appendLine()

        // ── 4. JADOO DSP EQUALIZER STATE ──
        sb.appendLine("── [4. JADOO DSP EQUALIZER STATE] ─────────────────────────────────────────────")
        val dspPrefs = context.getSharedPreferences("obsidian_dsp_prefs", Context.MODE_PRIVATE)
        val live = DspEngine.latestAttachedState
        val dspPreset = dspPrefs.getString("selected_preset", "Flat") ?: "Flat"
        val dspMaster = live?.masterEnabled ?: dspPrefs.getBoolean("master_enabled", false)
        val analogBassOn = live?.analogBassEnabled ?: dspPrefs.getBoolean("analog_bass_enabled", false)
        val analogDrive = live?.analogBassDrive ?: dspPrefs.getFloat("analog_bass_drive", 0.4f)
        val analogWarmth = live?.analogBassWarmth ?: dspPrefs.getFloat("analog_bass_warmth", 0.7f)
        val dbfb = live?.dbfbMode?.name ?: (dspPrefs.getString("dbfb_mode", DbfbMode.Off.name) ?: DbfbMode.Off.name)
        val hdrOn = live?.hdrDynamicsEnabled ?: dspPrefs.getBoolean("hdr_dynamics_enabled", false)
        val hdr = live?.hdrMode?.name ?: (dspPrefs.getString("hdr_mode", HdrMode.Restoration.name) ?: HdrMode.Restoration.name)
        val surround = live?.surroundMode?.name ?: (dspPrefs.getString("surround_mode", SurroundMode.Off.name) ?: SurroundMode.Off.name)
        val tubeOn = live?.tubeWarmthEnabled ?: dspPrefs.getBoolean("tube_warmth_enabled", false)
        val tubeIntensity = live?.tubeWarmthIntensity ?: dspPrefs.getFloat("tube_warmth_intensity", 0.5f)
        val mobileBassOn = live?.mobileBassEnabled ?: dspPrefs.getBoolean("mobile_bass_enabled", false)
        val mobileIntensity = live?.mobileBassIntensity ?: dspPrefs.getFloat("mobile_bass_intensity", 0.5f)
        val preGain = live?.preGainDb ?: dspPrefs.getFloat("pre_gain", 0f)
        val postGain = live?.postGainDb ?: dspPrefs.getFloat("post_gain", 0f)
        val hasEnabledModules = analogBassOn || hdrOn || dbfb != DbfbMode.Off.name ||
            tubeOn || mobileBassOn || surround != SurroundMode.Off.name
        val bypassSuffix = if (!dspMaster && hasEnabledModules) " (FX modules bypassed while Master OFF)" else ""

        sb.appendLine("Equalizer Master On  : $dspMaster$bypassSuffix")
        sb.appendLine("Selected Preset      : $dspPreset")
        sb.appendLine("Engine Live Session  : ${live?.let { "session=${it.sessionId} mbcBands=${it.mbcBands} hiRes=${it.hiResEnabled} makeup=${formatDspValue(it.headroomMakeupDb, 1)}dB" } ?: "Not attached (${DspEngine.lastDetachReason ?: "using saved prefs"})"}")
        sb.appendLine("Analog Bass Active   : $analogBassOn (Drive: ${formatDspValue(analogDrive, 2)}, Warmth: ${formatDspValue(analogWarmth, 2)})")
        sb.appendLine("Dynamic Bass (DBFB)  : $dbfb")
        sb.appendLine("HDR Dynamics Active  : $hdrOn (Mode: $hdr)")
        sb.appendLine("Surround+ Stage      : $surround")
        sb.appendLine("Tube Warmth Active   : $tubeOn (Intensity: ${formatDspValue(tubeIntensity, 2)})")
        sb.appendLine("Mobile Bass Active   : $mobileBassOn (Intensity: ${formatDspValue(mobileIntensity, 2)})")
        sb.appendLine("Pre-Gain / Post-Gain : ${formatDspValue(preGain, 2)} dB / ${formatDspValue(postGain, 2)} dB")
        sb.appendLine("Band Gains (15-Band) : ${formatBandGainsJson(dspPrefs.getString("band_gains", null), EqBands.count)}")
        sb.appendLine()

        // ── 5. FEATURE MODULES ──
        sb.appendLine("── [5. FEATURE MODULES STATE] ────────────────────────────────────────────────")
        val bannerDir = File(context.filesDir, "update_banner")
        val bannerFile = File(bannerDir, "current_banner.webp").takeIf { it.exists() && it.length() > 0L }
            ?: File(bannerDir, "current_banner.png")
        sb.appendLine("Cached Banner Present: ${bannerFile.exists()} (${if (bannerFile.exists()) "${bannerFile.length()} bytes (${bannerFile.extension})" else "None"})")
        sb.appendLine()

        // ── 6. UNCAUGHT CRASH DIAGNOSTIC ──
        sb.appendLine("── [6. LAST UNCAUGHT CRASH REPORT] ───────────────────────────────────────────")
        val lastCrash = ObsidianCrashHandler.getLastCrashReport(context)
        val lastExit = ObsidianCrashHandler.getLastAbnormalProcessExit(context)
        if (lastCrash != null) {
            sb.appendLine("Crash Detected At    : ${lastCrash.dateFormatted}")
            sb.appendLine("Thread Name          : ${lastCrash.threadName}")
            sb.appendLine("Exception Class      : ${lastCrash.exceptionClass}")
            sb.appendLine("Exception Message    : ${redactSensitiveMediaUris(lastCrash.message ?: "No message provided")}")
            sb.appendLine("Origin Trigger       : ${lastCrash.originMethod ?: "Unknown"} in ${lastCrash.originFile ?: "Unknown"}:${lastCrash.originLine ?: 0}")
            if (lastCrash.cause != null) {
                sb.appendLine("Underlying Cause     : ${redactSensitiveMediaUris(lastCrash.cause)}")
            }
            sb.appendLine()
            sb.appendLine("Stack Trace:")
            sb.appendLine(redactSensitiveMediaUris(lastCrash.stackTrace))
        }
        if (lastExit != null) {
            if (lastCrash != null) sb.appendLine()
            sb.appendLine("Recent Process Exit  : ${lastExit.reasonLabel}")
            sb.appendLine("Exit Timestamp       : ${lastExit.dateFormatted}")
            sb.appendLine("PID / Process / Code : ${lastExit.pid} (${lastExit.processName}) / status=${lastExit.status}")
            if (lastExit.pssKb > 0L || lastExit.rssKb > 0L) {
                sb.appendLine("Memory at Exit       : PSS=${lastExit.pssKb / 1024} MB, RSS=${lastExit.rssKb / 1024} MB")
            }
            lastExit.description?.let { sb.appendLine("Exit Description     : ${redactSensitiveMediaUris(it)}") }
            lastExit.traceExcerpt?.let { excerpt ->
                sb.appendLine("Exit Trace Excerpt   :")
                sb.appendLine(redactSensitiveMediaUris(excerpt))
            }
        }
        if (lastCrash == null && lastExit == null) {
            sb.appendLine("Status: No uncaught crashes recorded.")
        }
        sb.appendLine()

        // Collect Section 8 logcat ahead of Section 7 so fatal/error logcat entries are reflected in Section 7 too
        var logcatError: String? = null
        val filteredLogcat = try {
            val process = Runtime.getRuntime().exec("logcat -d -v time")
            val raw = process.inputStream.bufferedReader().readLines()
            prioritizeDiagnosticLogcatLines(raw, maxLines = 400)
        } catch (e: Exception) {
            logcatError = "Logcat extraction unavailable: ${e.message}"
            emptyList()
        }

        // ── 7. IN-APP WARNINGS & GLITCHES TIMELINE ──
        sb.appendLine("── [7. IN-APP EVENTS, WARNINGS & GLITCHES TIMELINE] ──────────────────────────")
        val timelineLines = buildTimelineEntries(
            events = eventBuffer.toList(),
            lastCrash = lastCrash,
            logcatLines = filteredLogcat
        )
        if (timelineLines.isNotEmpty()) {
            for (line in timelineLines) {
                sb.appendLine(line)
            }
        } else {
            sb.appendLine("No warnings, glitches, or errors logged in this session.")
        }
        sb.appendLine()

        // ── 8. SYSTEM LOGCAT EXCERPT ──
        sb.appendLine("── [8. RECENT APPLICATION LOGCAT] ───────────────────────────────────────────")
        if (logcatError != null) {
            sb.appendLine(logcatError)
        } else if (filteredLogcat.isNotEmpty()) {
            for (l in filteredLogcat) {
                sb.appendLine(l)
            }
        } else {
            sb.appendLine("No logcat output available for filtered tags.")
        }
        sb.appendLine()
        sb.appendLine("================================================================================")
        sb.appendLine("                       END OF OBSIDIAN DIAGNOSTIC REPORT                       ")
        sb.appendLine("================================================================================")

        val reportFile = File(context.cacheDir, "obsidian_diagnostic_report.txt")
        reportFile.writeText(sb.toString())
        return reportFile
    }

    /**
     * Generates a fresh diagnostic report and saves it directly into the device's Downloads folder.
     * Returns a user-readable destination label (e.g. "Downloads/Obsidian_Logs_20261217_112000.txt").
     */
    fun saveDiagnosticReportToDownloads(context: Context): String {
        val tempFile = generateDiagnosticReport(context)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val displayName = "Obsidian_Logs_$stamp.txt"
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Could not create file in Downloads")
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        tempFile.inputStream().use { input -> input.copyTo(out) }
                    } ?: throw IllegalStateException("Could not write file in Downloads")
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (t: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw t
                }
                return "Downloads/$displayName"
            }

            @Suppress("DEPRECATION")
            val publicDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val targetDir = if (publicDownloads != null && (publicDownloads.exists() || publicDownloads.mkdirs()) && publicDownloads.canWrite()) {
                publicDownloads
            } else {
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            }
            if (!targetDir.exists()) targetDir.mkdirs()
            val outFile = File(targetDir, displayName)
            tempFile.copyTo(outFile, overwrite = true)
            return if (targetDir == publicDownloads) {
                "Downloads/$displayName"
            } else {
                outFile.absolutePath
            }
        } finally {
            tempFile.delete()
        }
    }
}

internal fun formatCacheSizeMb(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes / (1024L * 1024L)
    if (mb > 0L) return "${mb} MB"
    val kb = (bytes / 1024L).coerceAtLeast(1L)
    return "${String.format(Locale.US, "%.2f", bytes / (1024.0 * 1024.0))} MB (${kb} KB)"
}

internal fun formatAudioEngineSection(
    sb: StringBuilder,
    activeSnapshot: NerdStats.Snapshot?,
    lastKnownSnapshot: NerdStats.Snapshot?,
    playbackState: String
) {
    sb.appendLine("Playback State       : $playbackState")
    val snap = activeSnapshot ?: lastKnownSnapshot
    if (snap != null) {
        val sourceLabel = if (activeSnapshot != null) {
            snap.sourceName ?: "Unknown"
        } else {
            "${snap.sourceName ?: "Unknown"} (Last track retained)"
        }
        val bitrateLabel = snap.bitrateKbps?.let { "${it} kbps" }
            ?: snap.pcmDataRateKbps?.let { "${it} kbps (PCM)" }
            ?: "Dynamic"
        val bitDepthLabel = snap.bitDepth?.let { "${it}-bit" }
            ?: if (snap.isLossless) "16-bit" else "Lossy"
        sb.appendLine("Current Stream Source: $sourceLabel")
        sb.appendLine("Audio Format / MIME  : ${snap.mimeType ?: "Unknown"}")
        sb.appendLine("Bitrate / Bit Depth  : $bitrateLabel / $bitDepthLabel")
        sb.appendLine("Sample Rate / Channel: ${snap.sampleRateHz?.let { "${it} Hz" } ?: "Unknown"} / ${snap.channels ?: 2} ch")
        sb.appendLine("Is Lossless Tier     : ${snap.isLossless}")
        sb.appendLine("Is Hi-Res Master     : ${snap.isHiRes}")
        sb.appendLine("Is Dolby Atmos       : ${snap.isDolbyAtmos}")
    } else {
        sb.appendLine("Current Stream Source: None")
        sb.appendLine("Audio Format / MIME  : None")
        sb.appendLine("Bitrate / Bit Depth  : N/A")
        sb.appendLine("Sample Rate / Channel: N/A")
        sb.appendLine("Is Lossless Tier     : false")
        sb.appendLine("Is Hi-Res Master     : false")
        sb.appendLine("Is Dolby Atmos       : false")
    }
}

private val SAF_URI_REGEX = Regex("""content://([^/\s"';]+)/[^\s"';]*(?:tree|document)[^\s"';]*""", RegexOption.IGNORE_CASE)
private val CONTENT_URI_REGEX = Regex("""content://([^/\s"';]+)/[^\s"';]+""", RegexOption.IGNORE_CASE)
private val LOCAL_PATH_REGEX = Regex("""(?:file://)?/(?:storage|sdcard|mnt)/[^\s"';]+""")
private val AUDIO_EXT_REGEX = Regex("""(\.[a-z0-9]{2,5})$""", RegexOption.IGNORE_CASE)

internal fun redactSensitiveMediaUris(text: String): String {
    var out = SAF_URI_REGEX.replace(text) { m ->
        val authority = m.groupValues[1]
        val ext = AUDIO_EXT_REGEX.find(m.value)?.groupValues?.get(1).orEmpty()
        "content://$authority/<REDACTED>$ext"
    }
    out = CONTENT_URI_REGEX.replace(out) { m ->
        if (m.value.contains("<REDACTED>")) return@replace m.value
        val authority = m.groupValues[1]
        val ext = AUDIO_EXT_REGEX.find(m.value)?.groupValues?.get(1).orEmpty()
        "content://$authority/<REDACTED>$ext"
    }
    out = LOCAL_PATH_REGEX.replace(out) { m ->
        val ext = AUDIO_EXT_REGEX.find(m.value)?.groupValues?.get(1).orEmpty()
        "<LOCAL_PATH_REDACTED>$ext"
    }
    return out
}

internal fun shouldIncludeDiagnosticLogcatLine(line: String): Boolean {
    if (line.contains("IDS_TAG") && !line.contains("FATAL") && !line.contains("E/IDS_TAG")) {
        return false
    }
    return line.contains("Obsidian") ||
        line.contains("DspEngine") ||
        line.contains("ExoPlayer") ||
        line.contains("AndroidRuntime") ||
        line.contains("FATAL") ||
        line.contains("AudioTrack") ||
        line.contains("ChunkedDataSource") ||
        line.contains("QualityUpgrade") ||
        line.contains("SourceResolver") ||
        line.contains("ArtistCanvas") ||
        line.contains("crash_dump") ||
        line.contains("crashpad") ||
        line.contains("Fatal signal") ||
        line.contains("SIGSEGV") ||
        line.contains("SIGABRT") ||
        line.contains(" E/") ||
        line.contains(" W/")
}

internal fun isHighPriorityFaultLine(line: String): Boolean =
    line.contains("FATAL") ||
        line.contains("Fatal signal") ||
        line.contains("crash_dump") ||
        line.contains("AndroidRuntime") ||
        line.contains(" E/") ||
        line.contains("EOFException") ||
        line.contains("NO_EXCEEDS_CAPABILITIES") ||
        line.contains("disabled due to previous underrun") ||
        (line.contains(" W/") && (
            line.contains("Obsidian") ||
                line.contains("DspEngine") ||
                line.contains("ExoPlayer") ||
                line.contains("AudioTrack") ||
                line.contains("ChunkedDataSource") ||
                line.contains("QualityUpgrade") ||
                line.contains("SourceResolver") ||
                line.contains("DownloadManager")
            ))

internal fun prioritizeDiagnosticLogcatLines(rawLines: List<String>, maxLines: Int = 400): List<String> {
    val included = rawLines.filter(::shouldIncludeDiagnosticLogcatLine)
    val selected = if (included.size <= maxLines) {
        included
    } else {
        val highPriorityBudget = (maxLines / 2).coerceAtLeast(1)
        val faults = included.filter(::isHighPriorityFaultLine).takeLast(highPriorityBudget)
        val faultSet = faults.toHashSet()
        val contextBudget = maxLines - faults.size
        val recentContext = included.filter { it !in faultSet }.takeLast(contextBudget)
        // Preserve chronological interleaving of selected fault and context lines
        val keepSet = (faults + recentContext).toHashSet()
        included.filter { it in keepSet }.takeLast(maxLines)
    }
    return selected.map(::redactSensitiveMediaUris)
}

internal fun buildTimelineEntries(
    events: List<AppDiagnosticEvent>,
    lastCrash: CrashReport?,
    logcatLines: List<String>,
): List<String> {
    val out = ArrayList<String>(events.size + 8)
    val eventSdf = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    for (ev in events) {
        val errStr = if (ev.error != null) " -> Error: ${ev.error}" else ""
        out.add(redactSensitiveMediaUris("[${eventSdf.format(Date(ev.timestamp))}] [${ev.level}] [${ev.tag}] ${ev.message}$errStr"))
    }
    if (lastCrash != null && out.none { it.contains(lastCrash.exceptionClass) }) {
        out.add(redactSensitiveMediaUris("[${lastCrash.dateFormatted}] [ERROR] [CrashHandler] ${lastCrash.exceptionClass}: ${lastCrash.message ?: "No message provided"}"))
    }
    val logFaults = logcatLines
        .filter { line ->
            (line.contains("FATAL") || line.contains(" E/") || line.contains("EOFException") || line.contains("disabled due to previous underrun")) &&
                !line.contains("AppDiagnosticManager")
        }
        .distinct()
        .takeLast(12)
    for (fault in logFaults) {
        val sanitized = redactSensitiveMediaUris(fault)
        if (out.none { sanitized.contains(it) }) {
            out.add("[LOGCAT] $sanitized")
        }
    }
    return out
}

internal fun formatDspValue(value: Float, decimals: Int = 2): String {
    val clean = if (kotlin.math.abs(value) < 0.005f) 0f else value
    val formatted = String.format(Locale.US, "%.${decimals}f", clean)
    return if (formatted == "-0.${"0".repeat(decimals)}" || formatted == "-0") {
        "0.${"0".repeat(decimals)}"
    } else formatted
}

internal fun formatBandGainsJson(rawBands: String?, bandCount: Int): String {
    val values = if (!rawBands.isNullOrBlank()) {
        try {
            val arr = org.json.JSONArray(rawBands)
            FloatArray(arr.length().coerceAtLeast(bandCount).coerceAtMost(bandCount)) { i ->
                arr.optDouble(i, 0.0).toFloat()
            }
        } catch (_: Exception) {
            FloatArray(bandCount) { 0f }
        }
    } else {
        FloatArray(bandCount) { 0f }
    }
    return values.joinToString(prefix = "[", postfix = "]", separator = ",") {
        formatDspValue(it, 1)
    }
}
