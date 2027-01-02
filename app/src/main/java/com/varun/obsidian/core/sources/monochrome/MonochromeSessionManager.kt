package com.varun.obsidian.core.sources.monochrome

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.download.DownloadQuality
import com.varun.obsidian.core.settings.AudioQuality
import com.varun.obsidian.core.sources.SourceRegistry
import com.varun.obsidian.core.sources.SourceResolver
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates automatic background verification and pre-expiry renewal for Native Lossless.
 *
 * Loads the same `https://monochrome.st/challenge` iframe inside a single short-lived WebView
 * with no automated interaction or bypass:
 * - When the remote check completes non-interactively (`state === 'done'`), exchanges the token
 *   and stores the renewed session so playback continues and auto-upgrades seamlessly.
 * - When the remote check requests user verification (`state === 'interactive'`), immediately
 *   tears down the background WebView and surfaces [interactivePromptVisible] so the user can
 *   complete it directly in a visible UI dialog.
 */
object MonochromeSessionManager {

    private const val TAG = "MonochromeSession"
    private const val BRIDGE_NAME = "ObsidianMonochromeBridge"
    internal const val CHALLENGE_BASE_URL = "https://tauri.localhost/"
    internal const val VALIDITY_SAFETY_MARGIN_SEC = 60L
    internal const val REFRESH_BEFORE_EXPIRY_SEC = 120L
    internal const val CHALLENGE_TIMEOUT_MS = 18_000L
    internal const val INITIAL_BACKOFF_MS = 30_000L
    internal const val MAX_BACKOFF_MS = 30 * 60_000L
    internal const val MAX_SLEEP_SLICE_MS = 6 * 60 * 60_000L

    enum class VerificationStatus {
        IDLE,
        VERIFYING,
        VERIFIED,
        INTERACTIVE_REQUIRED,
        ERROR,
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val verifyMutex = Mutex()
    private val initialized = AtomicBoolean(false)

    @Volatile private var appContext: Context? = null
    @Volatile private var prefsManager: UserPreferencesManager? = null
    @Volatile private var webViewUnavailable: Boolean = false
    @Volatile private var consecutiveFailures: Int = 0
    @Volatile private var nextAllowedAttemptAtMs: Long = 0L
    @Volatile private var interactiveRequired: Boolean = false
    @Volatile private var interactivePromptDismissed: Boolean = false
    @Volatile private var activeVerifyJob: Job? = null
    @Volatile private var renewalJob: Job? = null
    @Volatile private var retryJob: Job? = null

    private val _status = MutableStateFlow(VerificationStatus.IDLE)
    val status: StateFlow<VerificationStatus> = _status.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _interactivePromptVisible = MutableStateFlow(false)
    val interactivePromptVisible: StateFlow<Boolean> = _interactivePromptVisible.asStateFlow()

    internal fun buildChallengeHtml(backgroundColorHex: String = "#000000"): String = """
        <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"/>
        <style>html,body{margin:0;padding:0;background:$backgroundColorHex;display:flex;align-items:center;justify-content:center;min-height:110px;}
        iframe{border:0;width:100%;height:110px;background:transparent;}</style></head>
        <body><iframe src="${MonochromeSource.CHALLENGE_URL}" title="Monochrome Check"></iframe>
        <script>
        window.addEventListener('message', function(e) {
          var frame = document.querySelector('iframe');
          if (!frame || e.origin !== 'https://monochrome.st' || e.source !== frame.contentWindow) return;
          if (!e.data || e.data.type !== 'monochrome-challenge') return;
          if (!window.$BRIDGE_NAME) return;
          if (e.data.state === 'interactive') {
            window.$BRIDGE_NAME.onInteractive();
          } else if (e.data.state === 'done' && e.data.token) {
            window.$BRIDGE_NAME.onToken(String(e.data.token));
          } else if (e.data.state === 'error') {
            window.$BRIDGE_NAME.onError('Verification failed, please try again.');
          }
        });
        </script></body></html>
    """.trimIndent()

    internal fun nextBackoffMs(failures: Int): Long {
        if (failures <= 0) return 0L
        val shift = (failures - 1).coerceIn(0, 10)
        val raw = INITIAL_BACKOFF_MS * (1L shl shift)
        return raw.coerceAtMost(MAX_BACKOFF_MS)
    }

    internal fun computeRenewalDelayMs(
        expiresAtSec: Long,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): Long? {
        if (expiresAtSec <= 0L) return null
        val triggerAtSec = expiresAtSec - REFRESH_BEFORE_EXPIRY_SEC
        val remainingSec = (triggerAtSec - nowEpochSec).coerceAtLeast(1L)
        return remainingSec * 1000L
    }

    internal fun shouldAutoVerify(
        selectedAnywhere: Boolean,
        hasValidSession: Boolean,
        sessionAlert: Boolean,
        interactiveRequired: Boolean,
        isOnline: Boolean,
        expiresAtSec: Long,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): Boolean {
        if (!selectedAnywhere || !isOnline || interactiveRequired) return false
        if (!hasValidSession || sessionAlert) return true
        return expiresAtSec > 0L && expiresAtSec - REFRESH_BEFORE_EXPIRY_SEC <= nowEpochSec
    }

    internal fun isChallengeResourceError(requestUrl: String?, isForMainFrame: Boolean): Boolean =
        isForMainFrame || (requestUrl?.contains("monochrome.st/challenge", ignoreCase = true) == true)

    fun init(context: Context, prefs: UserPreferencesManager, startupDelayMs: Long = 2_000L) {
        appContext = context.applicationContext
        prefsManager = prefs
        if (!initialized.compareAndSet(false, true)) return

        syncInitialStatus(prefs)
        startObservers(prefs)

        scope.launch {
            if (startupDelayMs > 0L) delay(startupDelayMs)
            notifySessionNeeded(reason = "startup")
        }
    }

    private fun syncInitialStatus(prefs: UserPreferencesManager) {
        if (prefs.hasValidMonochromeSession() && !MonochromeSource.sessionRequiredAlert.value) {
            _status.value = VerificationStatus.VERIFIED
        } else {
            _status.value = VerificationStatus.IDLE
        }
    }

    private fun startObservers(prefs: UserPreferencesManager) {
        scope.launch {
            var wasSelected = prefs.isMonochromeSelectedAnywhere
            combine(
                prefs.audioQualityWifiFlow,
                prefs.audioQualityCellularFlow,
                prefs.downloadQualityFlow,
            ) { wifi, cell, dl ->
                wifi == AudioQuality.MONOCHROME_LOSSLESS ||
                    cell == AudioQuality.MONOCHROME_LOSSLESS ||
                    dl == DownloadQuality.MONOCHROME_LOSSLESS
            }.distinctUntilChanged().collect { selected ->
                if (selected) {
                    val newlySelected = !wasSelected
                    wasSelected = true
                    scheduleRenewalFromPrefs(prefs)
                    notifySessionNeeded(
                        reason = if (newlySelected) "quality_enabled" else "quality_active",
                        bypassBackoff = newlySelected,
                        resetInteractive = newlySelected,
                    )
                } else {
                    wasSelected = false
                    cancelBackgroundTimers()
                    activeVerifyJob?.cancel()
                    activeVerifyJob = null
                    _interactivePromptVisible.value = false
                    interactiveRequired = false
                    interactivePromptDismissed = false
                    consecutiveFailures = 0
                    nextAllowedAttemptAtMs = 0L
                    _lastError.value = null
                    _status.value = VerificationStatus.IDLE
                }
            }
        }

        scope.launch {
            combine(
                prefs.monochromeSessionTokenFlow,
                prefs.monochromeSessionExpiresAtSecFlow,
            ) { token, expires -> token to expires }
                .distinctUntilChanged()
                .collect { (token, expires) ->
                    val nowSec = System.currentTimeMillis() / 1000L
                    val valid = token.isNotBlank() && (expires == 0L || expires - VALIDITY_SAFETY_MARGIN_SEC > nowSec)
                    if (valid && !MonochromeSource.sessionRequiredAlert.value) {
                        _status.value = VerificationStatus.VERIFIED
                        _lastError.value = null
                        interactiveRequired = false
                        interactivePromptDismissed = false
                        _interactivePromptVisible.value = false
                        consecutiveFailures = 0
                        nextAllowedAttemptAtMs = 0L
                        retryJob?.cancel()
                        retryJob = null
                        scheduleRenewalFromPrefs(prefs)
                    } else if (token.isBlank()) {
                        renewalJob?.cancel()
                        renewalJob = null
                        if (!interactiveRequired && _status.value == VerificationStatus.VERIFIED) {
                            _status.value = VerificationStatus.IDLE
                        }
                    } else {
                        scheduleRenewalFromPrefs(prefs)
                    }
                }
        }

        scope.launch {
            var wasOnline = isOnlineNow()
            prefs.networkConnectedFlow.collect { online ->
                if (online && !wasOnline) {
                    nextAllowedAttemptAtMs = 0L
                    if (prefs.isMonochromeSelectedAnywhere) {
                        notifySessionNeeded(reason = "network_restored", bypassBackoff = true)
                    }
                }
                wasOnline = online
            }
        }

        scope.launch {
            MonochromeSource.sessionRequiredAlert.collect { required ->
                if (required && prefs.isMonochromeSelectedAnywhere) {
                    notifySessionNeeded(reason = "session_alert")
                }
            }
        }
    }

    fun onAppForegrounded() {
        val prefs = prefsManager ?: return
        if (!prefs.isMonochromeSelectedAnywhere) return
        scheduleRenewalFromPrefs(prefs)
        notifySessionNeeded(reason = "foreground")
    }

    fun openInteractivePrompt() {
        cancelBackgroundTimers()
        activeVerifyJob?.cancel()
        activeVerifyJob = null
        interactivePromptDismissed = false
        _lastError.value = null
        _interactivePromptVisible.value = true
    }

    fun dismissInteractivePrompt() {
        interactivePromptDismissed = true
        _interactivePromptVisible.value = false
    }

    fun onManualSessionVerified(session: String, expiresAtSec: Long) {
        val prefs = prefsManager ?: return
        cancelBackgroundTimers()
        activeVerifyJob?.cancel()
        activeVerifyJob = null
        consecutiveFailures = 0
        nextAllowedAttemptAtMs = 0L
        interactiveRequired = false
        interactivePromptDismissed = false
        _interactivePromptVisible.value = false
        _lastError.value = null
        _status.value = VerificationStatus.VERIFIED
        MonochromeSource.clearSessionAlert()
        SourceResolver.clearHostCooldown("monochrome.st")
        prefs.updateMonochromeSession(session, expiresAtSec)
        scheduleRenewalFromPrefs(prefs)
    }

    fun notifySessionNeeded(
        reason: String,
        bypassBackoff: Boolean = false,
        resetInteractive: Boolean = false,
    ) {
        val prefs = prefsManager ?: return
        val ctx = appContext ?: return
        if (webViewUnavailable) return
        if (!prefs.isMonochromeSelectedAnywhere) return

        if (resetInteractive) {
            interactiveRequired = false
            interactivePromptDismissed = false
            consecutiveFailures = 0
            nextAllowedAttemptAtMs = 0L
        }

        val nowSec = System.currentTimeMillis() / 1000L
        val online = isOnlineNow()
        val hasValid = prefs.hasValidMonochromeSession(nowSec)
        val alert = MonochromeSource.sessionRequiredAlert.value
        val expiresAtSec = prefs.monochromeSessionExpiresAtSec

        if (!hasValid && _status.value == VerificationStatus.VERIFIED) {
            _status.value = VerificationStatus.IDLE
            SourceRegistry.refreshConfigs()
        }

        if (!shouldAutoVerify(
                selectedAnywhere = true,
                hasValidSession = hasValid,
                sessionAlert = alert,
                interactiveRequired = interactiveRequired,
                isOnline = online,
                expiresAtSec = expiresAtSec,
                nowEpochSec = nowSec,
            )
        ) {
            return
        }

        if (_interactivePromptVisible.value) return
        if (activeVerifyJob?.isActive == true) return

        val nowMs = System.currentTimeMillis()
        if (!bypassBackoff && nowMs < nextAllowedAttemptAtMs) {
            scheduleBackoffRetry(nextAllowedAttemptAtMs - nowMs, reason)
            return
        }

        activeVerifyJob = scope.launch {
            runBackgroundVerification(ctx, prefs, reason)
        }
    }

    private fun scheduleRenewalFromPrefs(prefs: UserPreferencesManager) {
        renewalJob?.cancel()
        renewalJob = null
        if (!prefs.isMonochromeSelectedAnywhere) return
        val token = prefs.monochromeSessionToken
        val expiresAtSec = prefs.monochromeSessionExpiresAtSec
        if (token.isBlank() || expiresAtSec <= 0L) return

        val initialDelayMs = computeRenewalDelayMs(expiresAtSec) ?: return
        renewalJob = scope.launch {
            var remainingMs = initialDelayMs
            while (remainingMs > 0L) {
                delay(remainingMs.coerceAtMost(MAX_SLEEP_SLICE_MS))
                val currentPrefs = prefsManager ?: return@launch
                if (!currentPrefs.isMonochromeSelectedAnywhere) return@launch
                if (currentPrefs.monochromeSessionToken != token) return@launch
                val currentExpires = currentPrefs.monochromeSessionExpiresAtSec
                if (currentExpires <= 0L) return@launch
                val triggerAtSec = currentExpires - REFRESH_BEFORE_EXPIRY_SEC
                val nowSec = System.currentTimeMillis() / 1000L
                if (nowSec >= triggerAtSec) {
                    ObsidianLog.i(TAG, "Native Lossless session approaching expiry; renewing in background")
                    notifySessionNeeded(reason = "scheduled_renewal", bypassBackoff = true)
                    return@launch
                }
                remainingMs = ((triggerAtSec - nowSec).coerceAtLeast(1L)) * 1000L
            }
        }
    }

    private fun scheduleBackoffRetry(delayMs: Long, reason: String) {
        if (retryJob?.isActive == true) return
        val safeDelay = delayMs.coerceIn(5_000L, MAX_BACKOFF_MS)
        retryJob = scope.launch {
            delay(safeDelay)
            retryJob = null
            notifySessionNeeded(reason = "retry:$reason")
        }
    }

    private fun cancelBackgroundTimers() {
        renewalJob?.cancel()
        renewalJob = null
        retryJob?.cancel()
        retryJob = null
    }

    private suspend fun runBackgroundVerification(
        context: Context,
        prefs: UserPreferencesManager,
        reason: String,
    ) {
        verifyMutex.withLock {
            if (_interactivePromptVisible.value || interactiveRequired) return
            if (!prefs.isMonochromeSelectedAnywhere || !isOnlineNow()) return

            val nowSec = System.currentTimeMillis() / 1000L
            val stillNeedsCheck = !prefs.hasValidMonochromeSession(nowSec) ||
                MonochromeSource.sessionRequiredAlert.value ||
                (prefs.monochromeSessionExpiresAtSec > 0L &&
                    prefs.monochromeSessionExpiresAtSec - REFRESH_BEFORE_EXPIRY_SEC <= nowSec)
            if (!stillNeedsCheck) return

            if (!hasUsableWebView()) {
                webViewUnavailable = true
                _lastError.value = "Android WebView is unavailable for session verification"
                _status.value = VerificationStatus.ERROR
                ObsidianLog.w(TAG, "Skipping background verification ($reason): WebView unavailable")
                return
            }

            _status.value = VerificationStatus.VERIFYING
            _lastError.value = null
            ObsidianLog.i(TAG, "Starting background Native Lossless verification ($reason)")

            val outcome = runHiddenChallenge(context)
            when (outcome) {
                is ChallengeOutcome.Token -> {
                    val result = MonochromeSource.exchangeChallengeToken(outcome.token)
                    result.onSuccess { (session, expires) ->
                        consecutiveFailures = 0
                        nextAllowedAttemptAtMs = 0L
                        interactiveRequired = false
                        interactivePromptDismissed = false
                        _interactivePromptVisible.value = false
                        _lastError.value = null
                        _status.value = VerificationStatus.VERIFIED
                        MonochromeSource.clearSessionAlert()
                        SourceResolver.clearHostCooldown("monochrome.st")
                        prefs.updateMonochromeSession(session, expires)
                        scheduleRenewalFromPrefs(prefs)
                        ObsidianLog.i(TAG, "Background Native Lossless verification succeeded ($reason, expires=$expires)")
                    }.onFailure { err ->
                        handleVerificationFailure(err.message ?: "Failed to activate session", reason)
                    }
                }
                ChallengeOutcome.Interactive -> {
                    interactiveRequired = true
                    _status.value = VerificationStatus.INTERACTIVE_REQUIRED
                    _lastError.value = "Tap to complete Native Lossless verification"
                    if (!interactivePromptDismissed) {
                        _interactivePromptVisible.value = true
                    }
                    ObsidianLog.i(TAG, "Native Lossless requires interactive user verification ($reason)")
                }
                is ChallengeOutcome.Error -> {
                    handleVerificationFailure(outcome.message, reason)
                }
                ChallengeOutcome.Unavailable -> {
                    webViewUnavailable = true
                    _status.value = VerificationStatus.ERROR
                    _lastError.value = "Android WebView is unavailable for session verification"
                }
            }
        }
    }

    private fun handleVerificationFailure(message: String, reason: String) {
        consecutiveFailures = (consecutiveFailures + 1).coerceAtMost(10)
        val backoffMs = nextBackoffMs(consecutiveFailures)
        nextAllowedAttemptAtMs = System.currentTimeMillis() + backoffMs
        _lastError.value = message
        val prefs = prefsManager
        _status.value = if (prefs != null && prefs.hasValidMonochromeSession() && !MonochromeSource.sessionRequiredAlert.value) {
            VerificationStatus.VERIFIED
        } else {
            VerificationStatus.ERROR
        }
        ObsidianLog.w(TAG, "Background Native Lossless verification failed ($reason, attempt=$consecutiveFailures, retryInMs=$backoffMs): $message")
        if (prefs?.isMonochromeSelectedAnywhere == true && isOnlineNow() && !interactiveRequired) {
            scheduleBackoffRetry(backoffMs, reason)
        }
    }

    private fun hasUsableWebView(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return runCatching { WebView.getCurrentWebViewPackage() != null }.getOrDefault(false)
        }
        return true
    }

    private fun isOnlineNow(): Boolean {
        val ctx = appContext ?: return false
        return runCatching {
            val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return@runCatching true
            val network = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        }.getOrDefault(true)
    }

    private sealed interface ChallengeOutcome {
        data class Token(val token: String) : ChallengeOutcome
        data object Interactive : ChallengeOutcome
        data class Error(val message: String) : ChallengeOutcome
        data object Unavailable : ChallengeOutcome
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private suspend fun runHiddenChallenge(context: Context): ChallengeOutcome {
        val result = CompletableDeferred<ChallengeOutcome>()
        var webViewRef: WebView? = null
        val disposed = AtomicBoolean(false)

        fun disposeWebView() {
            if (!disposed.compareAndSet(false, true)) return
            val cleanup = {
                val wv = webViewRef
                webViewRef = null
                if (wv != null) {
                    runCatching {
                        wv.stopLoading()
                        wv.loadUrl("about:blank")
                        wv.removeJavascriptInterface(BRIDGE_NAME)
                        wv.removeAllViews()
                        wv.destroy()
                    }
                }
                Unit
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                cleanup()
            } else {
                Handler(Looper.getMainLooper()).post(cleanup)
            }
        }

        return try {
            withContext(Dispatchers.Main) {
                if (!com.varun.obsidian.core.utils.BackgroundWebViewSafety.canCreateHiddenWebView(context)) {
                    ObsidianLog.w(TAG, "Skipping background WebView after native crash guard")
                    result.complete(ChallengeOutcome.Unavailable)
                    return@withContext
                }
                com.varun.obsidian.core.utils.BackgroundWebViewSafety.markCreationStarted(context)
                val wv = try {
                    WebView(context).also {
                        com.varun.obsidian.core.utils.BackgroundWebViewSafety.configureHiddenWebView(it)
                    }
                } catch (t: Throwable) {
                    ObsidianLog.w(TAG, "Background WebView creation failed: ${t.message}")
                    result.complete(ChallengeOutcome.Unavailable)
                    return@withContext
                }
                webViewRef = wv
                wv.settings.javaScriptEnabled = true
                wv.settings.domStorageEnabled = true
                wv.settings.cacheMode = WebSettings.LOAD_DEFAULT
                wv.settings.javaScriptCanOpenWindowsAutomatically = false
                wv.settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                runCatching {
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
                }
                wv.webViewClient = object : WebViewClient() {
                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?,
                    ) {
                        if (isChallengeResourceError(request?.url?.toString(), request?.isForMainFrame == true)) {
                            val msg = "Unable to reach monochrome.st (${error?.description ?: "network error"})"
                            result.complete(ChallengeOutcome.Error(msg))
                        }
                    }

                    override fun onReceivedHttpError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        errorResponse: WebResourceResponse?,
                    ) {
                        val code = errorResponse?.statusCode ?: 0
                        if (code >= 400 && isChallengeResourceError(request?.url?.toString(), request?.isForMainFrame == true)) {
                            result.complete(ChallengeOutcome.Error("Verification service error (HTTP $code)"))
                        }
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?,
                    ): Boolean {
                        result.complete(ChallengeOutcome.Error("WebView renderer exited"))
                        disposeWebView()
                        return true
                    }
                }
                val bridge = object {
                    @JavascriptInterface
                    fun onInteractive() {
                        result.complete(ChallengeOutcome.Interactive)
                    }

                    @JavascriptInterface
                    fun onToken(token: String) {
                        if (token.isNotBlank()) {
                            result.complete(ChallengeOutcome.Token(token))
                        } else {
                            result.complete(ChallengeOutcome.Error("Received empty verification token"))
                        }
                    }

                    @JavascriptInterface
                    fun onError(msg: String) {
                        result.complete(ChallengeOutcome.Error(msg.ifBlank { "Verification failed" }))
                    }
                }
                wv.addJavascriptInterface(bridge, BRIDGE_NAME)
                wv.loadDataWithBaseURL(CHALLENGE_BASE_URL, buildChallengeHtml("#000000"), "text/html", "UTF-8", null)
            }
            withTimeoutOrNull(CHALLENGE_TIMEOUT_MS) {
                result.await()
            } ?: ChallengeOutcome.Error("Verification timed out. Check connection and retry.")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ChallengeOutcome.Error(t.message ?: "Verification failed")
        } finally {
            disposeWebView()
        }
    }
}
