package com.varun.obsidian.core.data.canvas

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Canvas video bearer access token and client-token signature engine.
 */
object SpotifyToken {

    private const val TAG = "SpotifyToken"
    private const val BRIDGE_NAME = "ObsidianTokenBridge"
    private const val HARVEST_TIMEOUT_MS = 20_000L
    private const val DEFAULT_TOKEN_LIFETIME_MS = 3_600_000L
    const val CANVAS_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private val httpClient = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()
    private val harvestMutex = Mutex()
    private val clientTokenMutex = Mutex()

    @Volatile private var appContext: Context? = null

    @Volatile private var cachedAccessToken: String? = null
    @Volatile private var accessTokenExpiresAtMs = 0L
    @Volatile private var cachedClientId: String? = null

    @Volatile private var cachedSession: SessionInfo? = null
    @Volatile private var cachedClientToken: String? = null
    @Volatile private var clientTokenExpiresAtMs = 0L

    private data class SessionInfo(val clientVersion: String, val deviceId: String)
    private data class HarvestedToken(val token: String, val expiresAt: Long, val clientId: String?)

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private val epoch = java.util.concurrent.atomic.AtomicLong()
    private val expired = kotlinx.coroutines.flow.MutableStateFlow(false)
    val needsSignIn: kotlinx.coroutines.flow.StateFlow<Boolean> = expired
    @Volatile private var retryAtMs = 0L

    fun invalidate() {
        epoch.incrementAndGet()
        retryAtMs = 0L
        expired.value = false
        clearCachedSession()
        // Only clear the Spotify session this feature owns.
        runCatching {
            CookieManager.getInstance().setCookie("https://open.spotify.com/",
                "sp_dc=; Max-Age=0; Domain=.spotify.com; Path=/; Secure")
        }
    }

    internal suspend fun reject(token: String, status: Int, retryAfterSeconds: Long?, retried: Boolean) =
        harvestMutex.withLock {
            if (token != cachedAccessToken) return@withLock
            if (status == 401) {
                clearCachedSession()
                if (retried) expired.value = true
            }
            if (status != 401 || retried) {
                val wait = (retryAfterSeconds ?: 300L).coerceIn(1, 86400)
                retryAtMs = System.currentTimeMillis() + wait * 1000L
            }
        }

    private fun clearCachedSession() {
        cachedAccessToken = null
        accessTokenExpiresAtMs = 0L
        cachedClientId = null
        cachedClientToken = null
        clientTokenExpiresAtMs = 0L
        cachedSession = null
    }

    /**
     * Obtains the bearer token by harvesting it via offscreen WebView using user's sp_dc cookie.
     */
    suspend fun accessToken(spdcCookie: String): String? {
        val cookie = spdcCookie.trim()
        if (cookie.isBlank()) return null

        val generation = epoch.get()
        return harvestMutex.withLock {
            val stillNow = System.currentTimeMillis()
            if (generation != epoch.get() || stillNow < retryAtMs || expired.value) return@withLock null
            cachedAccessToken?.let { if (stillNow < accessTokenExpiresAtMs - 30_000) return@withLock it }

            val context = appContext
            if (context == null) {
                ObsidianLog.w(TAG, "SpotifyToken.init was never called; no context for harvest")
                return@withLock null
            }

            val harvested = withContext(Dispatchers.Main) { harvestViaWebView(context, cookie) }
            if (generation != epoch.get()) return@withLock null
            if (harvested == null) {
                retryAtMs = System.currentTimeMillis() + 5 * 60_000L
                ObsidianLog.w(TAG, "token harvest failed or timed out")
                return@withLock null
            }

            cachedAccessToken = harvested.token
            accessTokenExpiresAtMs = harvested.expiresAt
            harvested.clientId?.let { cachedClientId = it }
            ObsidianLog.d(TAG, "harvested access token successfully")
            harvested.token
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun harvestViaWebView(context: Context, cookie: String): HarvestedToken? {
        val deferred = CompletableDeferred<HarvestedToken?>()

        val cookieManager = CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setCookie("https://open.spotify.com/", "sp_dc=$cookie; Domain=.spotify.com; Path=/; Secure")
            setCookie("https://accounts.spotify.com/", "sp_dc=$cookie; Domain=.spotify.com; Path=/; Secure")
            flush()
        }


        if (!com.varun.obsidian.core.utils.BackgroundWebViewSafety.canCreateHiddenWebView(context)) {
            ObsidianLog.w(TAG, "Skipping Spotify background WebView after native crash guard")
            return null
        }

        var webView: WebView? = null
        return try {
            com.varun.obsidian.core.utils.BackgroundWebViewSafety.markCreationStarted(context)
            webView = WebView(context).apply {
                com.varun.obsidian.core.utils.BackgroundWebViewSafety.configureHiddenWebView(this)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.blockNetworkImage = true
                settings.mediaPlaybackRequiresUserGesture = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.userAgentString = CANVAS_UA
                cookieManager.setAcceptThirdPartyCookies(this, true)
                addJavascriptInterface(TokenBridge(deferred), BRIDGE_NAME)
                webChromeClient = object : WebChromeClient() {
                    override fun onPermissionRequest(request: PermissionRequest) {
                        request.deny()
                    }
                }

                webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        view.evaluateJavascript(HOOK_SCRIPT, null)
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        super.onPageFinished(view, url)
                        view.evaluateJavascript(HOOK_SCRIPT, null)
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: android.webkit.RenderProcessGoneDetail?,
                    ): Boolean {
                        ObsidianLog.w(TAG, "Spotify WebView renderer exited; skipping safely")
                        if (!deferred.isCompleted) deferred.complete(null)
                        runCatching {
                            view?.removeJavascriptInterface(BRIDGE_NAME)
                            view?.destroy()
                        }
                        webView = null
                        return true
                    }
                }
                loadUrl("https://open.spotify.com/")
            }

            withTimeoutOrNull(HARVEST_TIMEOUT_MS) { deferred.await() }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ObsidianLog.w(TAG, "Canvas session unavailable")
            null
        } finally {
            deferred.cancel()
            runCatching {
                webView?.removeJavascriptInterface(BRIDGE_NAME)
                webView?.stopLoading()
                webView?.destroy()
            }
        }
    }

    private class TokenBridge(private val deferred: CompletableDeferred<HarvestedToken?>) {
        @JavascriptInterface
        fun onTokenPayload(payload: String?) {
            if (payload.isNullOrBlank() || deferred.isCompleted) return
            runCatching {
                val root = JSONObject(payload)
                val token = root.optString("accessToken", "")
                val anonymous = root.optBoolean("isAnonymous", false)
                if (token.isBlank() || anonymous) return

                val rawExpires = root.optLong("accessTokenExpirationTimestampMs", 0L)
                val expiresAt = if (rawExpires > System.currentTimeMillis()) {
                    rawExpires
                } else {
                    System.currentTimeMillis() + DEFAULT_TOKEN_LIFETIME_MS
                }
                val clientId = root.optString("clientId", "").takeIf { it.isNotBlank() }
                deferred.complete(HarvestedToken(token, expiresAt, clientId))
            }
        }
    }

    private val HOOK_SCRIPT = """
        (function () {
          if (window.__obsidianTokenHook) return;
          window.__obsidianTokenHook = true;
          var report = function (body) {
            try { $BRIDGE_NAME.onTokenPayload(body); } catch (e) {}
          };
          var isToken = function (u) {
            try { return String(u).indexOf('/api/token') !== -1; } catch (e) { return false; }
          };
          var origFetch = window.fetch;
          if (origFetch) {
            window.fetch = function (input, init) {
              var url = (input && input.url) ? input.url : input;
              var result = origFetch.apply(this, arguments);
              if (isToken(url)) {
                try {
                  result.then(function (res) {
                    res.clone().text().then(report).catch(function () {});
                  }).catch(function () {});
                } catch (e) {}
              }
              return result;
            };
          }
          var origOpen = XMLHttpRequest.prototype.open;
          XMLHttpRequest.prototype.open = function (method, url) {
            this.__obsidianUrl = url;
            return origOpen.apply(this, arguments);
          };
          var origSend = XMLHttpRequest.prototype.send;
          XMLHttpRequest.prototype.send = function () {
            var xhr = this;
            try {
              xhr.addEventListener('load', function () {
                if (isToken(xhr.__obsidianUrl)) {
                  try { report(xhr.responseText); } catch (e) {}
                }
              });
            } catch (e) {}
            return origSend.apply(this, arguments);
          };
        })();
    """.trimIndent()

    /**
     * Mints Spotify client-token ("signature") for requests to api.spotify.com and spclient.
     * Uses coroutine [Mutex] instead of a JVM monitor lock so waiting callers suspend without pinning worker threads.
     */
    suspend fun clientToken(): String? {
        val fastNow = System.currentTimeMillis()
        cachedClientToken?.let { if (fastNow < clientTokenExpiresAtMs - 30_000) return it }

        return clientTokenMutex.withLock {
            val now = System.currentTimeMillis()
            cachedClientToken?.let { if (now < clientTokenExpiresAtMs - 30_000) return@withLock it }

            val clientId = cachedClientId
            if (clientId == null) {
                ObsidianLog.w(TAG, "no client id yet (access token not minted); skipping client token")
                return@withLock null
            }
            val session = withContext(Dispatchers.IO) { session() } ?: return@withLock null

            val payload = JSONObject().apply {
                put("client_data", JSONObject().apply {
                    put("client_version", session.clientVersion)
                    put("client_id", clientId)
                    put("js_sdk_data", JSONObject().apply {
                        put("device_brand", "unknown")
                        put("device_model", "unknown")
                        put("os", "android")
                        put("os_version", Build.VERSION.RELEASE ?: "")
                        put("device_id", session.deviceId)
                        put("device_type", "smartphone")
                    })
                })
            }

            val request = Request.Builder()
                .url("https://clienttoken.spotify.com/v1/clienttoken")
                .post(payload.toString().toByteArray(Charsets.UTF_8).toRequestBody("application/json".toMediaType()))
                .header("Accept", "application/json")
                .header("User-Agent", CANVAS_UA)
                .build()

            val body = withContext(Dispatchers.IO) {
                runCatching {
                    httpClient.newCall(request).execute().use { response ->
                        if (response.isSuccessful) response.body?.string() else null
                    }
                }.onFailure { ObsidianLog.w(TAG, "client-token request threw: ${it.message}") }.getOrNull()
            } ?: return@withLock null

            val root = runCatching { JSONObject(body) }.getOrNull() ?: return@withLock null
            val responseType = root.optString("response_type")
            if (responseType != "RESPONSE_GRANTED_TOKEN_RESPONSE") {
                ObsidianLog.w(TAG, "client-token request rejected: $responseType")
                return@withLock null
            }

            val granted = root.optJSONObject("granted_token") ?: return@withLock null
            val token = granted.optString("token")
            if (token.isBlank()) return@withLock null

            val ttlSeconds = granted.optLong("expires_after_seconds", 3600L)
            cachedClientToken = token
            clientTokenExpiresAtMs = now + ttlSeconds * 1000
            ObsidianLog.d(TAG, "minted client token successfully")
            token
        }
    }

    private fun session(): SessionInfo? {
        cachedSession?.let { return it }

        val request = Request.Builder()
            .url("https://open.spotify.com")
            .header("User-Agent", CANVAS_UA)
            .build()

        val (html, deviceId) = runCatching {
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string()
                val spT = response.headers("Set-Cookie").firstNotNullOfOrNull { header ->
                    Regex("""sp_t=([^;]+)""").find(header)?.groupValues?.get(1)
                }
                body to spT
            }
        }.getOrNull() ?: (null to null)

        if (html == null) return null

        val configB64 = Regex("""<script id="appServerConfig" type="text/plain">([^<]+)</script>""")
            .find(html)?.groupValues?.get(1) ?: return null

        val clientVersion = runCatching {
            val configJson = String(Base64.getDecoder().decode(configB64), Charsets.UTF_8)
            JSONObject(configJson).optString("clientVersion")
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null

        val session = SessionInfo(clientVersion, deviceId ?: UUID.randomUUID().toString())
        cachedSession = session
        return session
    }
}
