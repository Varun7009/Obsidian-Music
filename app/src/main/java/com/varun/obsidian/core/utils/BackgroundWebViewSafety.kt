package com.varun.obsidian.core.utils

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebView
import com.varun.obsidian.BuildConfig
import java.util.concurrent.Executors

/**
 * Protects older / low-RAM Android devices (especially Android 10 RenderThread SIGSEGV
 * crashes inside libwebviewchromium.so) when spinning up invisible background WebViews,
 * without triggering false-positive disables on newer Android versions.
 *
 * - Always applies [View.LAYER_TYPE_SOFTWARE] to hidden WebViews so they avoid UI GPU surfaces.
 * - Applies [WebView.RENDERER_PRIORITY_WAIVED] only on API 30 and below or when
 *   [PerformanceMode.isReducedEffects] is true.
 * - On API 30+, checks [ActivityManager.getHistoricalProcessExitReasons] and only disables
 *   hidden background WebViews if the previous exit was [ApplicationExitInfo.REASON_CRASH_NATIVE].
 * - On API 29 and below, requires [LEGACY_CANARY_THRESHOLD] consecutive canary hits before disabling.
 */
object BackgroundWebViewSafety {
    private const val TAG = "BgWebViewSafety"
    private const val PREFS_NAME = "obsidian_bg_webview_safety"
    private const val KEY_PENDING_CREATE = "pending_create"
    private const val KEY_CANARY_STREAK = "canary_streak"
    private const val KEY_DISABLED_VERSION = "disabled_version_code"
    internal const val SURVIVAL_WINDOW_MS = 3_500L
    internal const val LEGACY_CANARY_THRESHOLD = 2

    @Volatile private var initialized = false
    @Volatile private var disabledForSession = false
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val canaryExecutor by lazy { Executors.newSingleThreadExecutor() }
    private var pendingClearRunnable: Runnable? = null

    internal data class StartupDecision(
        val shouldDisable: Boolean,
        val nextStreak: Int,
        val persistDisabled: Boolean,
    )

    /**
     * Pure startup decision helper:
     * - Same app version already marked disabled stays disabled.
     * - On API 30+, a pending canary only disables if the latest exit was native crash.
     * - On API 29 and below, requires 2 consecutive pending canaries before disabling.
     */
    internal fun evaluateStartupState(
        wasPendingFromPreviousLaunch: Boolean,
        previousStreak: Int,
        storedDisabledVersion: Int,
        currentVersionCode: Int,
        sdkInt: Int,
        wasPreviousExitNativeCrash: Boolean,
    ): StartupDecision {
        if (storedDisabledVersion == currentVersionCode) {
            return StartupDecision(shouldDisable = true, nextStreak = previousStreak, persistDisabled = false)
        }
        if (!wasPendingFromPreviousLaunch) {
            return StartupDecision(shouldDisable = false, nextStreak = 0, persistDisabled = false)
        }
        if (sdkInt >= Build.VERSION_CODES.R) {
            return if (wasPreviousExitNativeCrash) {
                StartupDecision(shouldDisable = true, nextStreak = 0, persistDisabled = true)
            } else {
                StartupDecision(shouldDisable = false, nextStreak = 0, persistDisabled = false)
            }
        }
        val nextStreak = previousStreak + 1
        val shouldDisable = nextStreak >= LEGACY_CANARY_THRESHOLD
        return StartupDecision(
            shouldDisable = shouldDisable,
            nextStreak = if (shouldDisable) 0 else nextStreak,
            persistDisabled = shouldDisable,
        )
    }

    internal fun shouldWaiveRendererPriority(
        sdkInt: Int,
        reducedEffects: Boolean,
    ): Boolean = sdkInt <= Build.VERSION_CODES.R || reducedEffects

    fun init(context: Context) {
        if (initialized) return
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val wasPending = prefs.getBoolean(KEY_PENDING_CREATE, false)
        val prevStreak = prefs.getInt(KEY_CANARY_STREAK, 0)
        val disabledVer = prefs.getInt(KEY_DISABLED_VERSION, -1)
        val currentVer = BuildConfig.VERSION_CODE
        val wasNativeCrash = if (wasPending && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            readWasPreviousExitNativeCrash(appCtx)
        } else {
            false
        }

        val decision = evaluateStartupState(
            wasPendingFromPreviousLaunch = wasPending,
            previousStreak = prevStreak,
            storedDisabledVersion = disabledVer,
            currentVersionCode = currentVer,
            sdkInt = Build.VERSION.SDK_INT,
            wasPreviousExitNativeCrash = wasNativeCrash,
        )

        val editor = prefs.edit()
        var dirty = false
        if (wasPending) {
            editor.putBoolean(KEY_PENDING_CREATE, false)
            dirty = true
        }
        if (decision.nextStreak != prevStreak) {
            editor.putInt(KEY_CANARY_STREAK, decision.nextStreak)
            dirty = true
        }
        if (decision.persistDisabled) {
            editor.putInt(KEY_DISABLED_VERSION, currentVer)
            dirty = true
            ObsidianLog.w(TAG, "Disabled hidden background WebViews for v$currentVer after native crash detection")
        } else if (wasPending) {
            ObsidianLog.i(
                TAG,
                "Cleared hidden WebView canary without disabling (api=${Build.VERSION.SDK_INT}, streak=${decision.nextStreak}, nativeCrash=$wasNativeCrash)"
            )
        }
        if (dirty) editor.apply()

        disabledForSession = decision.shouldDisable
        initialized = true
    }

    private fun readWasPreviousExitNativeCrash(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return@runCatching false
            val latest = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
                .firstOrNull()
                ?: return@runCatching false
            latest.reason == ApplicationExitInfo.REASON_CRASH_NATIVE
        }.getOrDefault(false)
    }

    fun canCreateHiddenWebView(context: Context): Boolean {
        if (!initialized) init(context)
        return !disabledForSession
    }

    /**
     * Marks a hidden WebView creation canary.
     * Uses asynchronous `.apply()` on API 30+ (never blocking main thread with `.commit()`),
     * and dispatches `.commit()` to a background executor on API 29 and below.
     */
    fun markCreationStarted(context: Context) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            prefs.edit().putBoolean(KEY_PENDING_CREATE, true).apply()
        } else {
            canaryExecutor.execute {
                runCatching { prefs.edit().putBoolean(KEY_PENDING_CREATE, true).commit() }
            }
        }
        mainHandler.post {
            pendingClearRunnable?.let(mainHandler::removeCallbacks)
            val clearTask = Runnable {
                prefs.edit()
                    .putBoolean(KEY_PENDING_CREATE, false)
                    .putInt(KEY_CANARY_STREAK, 0)
                    .apply()
            }
            pendingClearRunnable = clearTask
            mainHandler.postDelayed(clearTask, SURVIVAL_WINDOW_MS)
        }
    }

    /** Configures an invisible background WebView to never allocate UI GPU layers. */
    fun configureHiddenWebView(webView: WebView) {
        runCatching {
            webView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            webView.setBackgroundColor(Color.TRANSPARENT)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                shouldWaiveRendererPriority(Build.VERSION.SDK_INT, PerformanceMode.isReducedEffects())
            ) {
                webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_WAIVED, false)
            }
        }
    }
}
