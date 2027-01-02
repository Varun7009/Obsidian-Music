package com.varun.obsidian.core.sources

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.varun.obsidian.core.network.NetworkModule
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Headers.Companion.toHeaders
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.services.youtube.PoTokenProvider
import org.schabi.newpipe.extractor.services.youtube.PoTokenResult
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * On-device YouTube BotGuard PoToken minter and NewPipe [PoTokenProvider] bridge.
 *
 * Maintains a single warm offscreen WebView minter per session (visitorData) so
 * player/streaming tokens can be minted quickly for web and media-verification clients
 * without blocking playback when WebView is unavailable or slow.
 */
object ObsidianPoTokenBridge : PoTokenProvider {

    private const val TAG = "ObsidianPoToken"
    private const val JNN_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
    private const val JNN_REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
    private const val JNN_CREATE_URL = "https://www.youtube.com/api/jnn/v1/Create"
    private const val JNN_GENERATE_IT_URL = "https://www.youtube.com/api/jnn/v1/GenerateIT"
    private const val WEB_ORIGIN = "https://www.youtube.com"
    private const val BRIDGE_NAME = "ObsidianBotGuardBridge"
    private const val BOTGUARD_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"

    private const val INIT_TIMEOUT_MS = 25_000L
    private const val MINT_TIMEOUT_MS = 4_000L
    private const val LIVE_MINT_TIMEOUT_MS = 2_500L
    private const val TOKEN_CACHE_TTL_MS = 15 * 60_000L
    private const val EXPIRY_SAFETY_MARGIN_MS = 10 * 60_000L
    private const val MAX_CACHED_TOKENS = 64

    data class MintedPair(
        val visitorData: String,
        val sessionPoToken: String,
        val contentPoToken: String,
        val mintedAtMs: Long = System.currentTimeMillis(),
    )

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var webViewUnsupported: Boolean = false

    @Volatile
    private var activeSession: BotGuardSession? = null

    @Volatile
    private var activeSessionVisitorData: String? = null

    @Volatile
    private var activeSessionCookieHash: Int = 0

    @Volatile
    private var activeSessionPot: String? = null

    private val sessionLock = Mutex()
    private val warmScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cachedVideoTokens = ConcurrentHashMap<String, MintedPair>()

    private val jnnHttpClient by lazy {
        NetworkModule.sharedClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    @Volatile
    private var defaultRegionProvider: (() -> String)? = null

    fun init(context: Context, warmDelayMs: Long = 2_500L, regionProvider: (() -> String)? = null) {
        appContext = context.applicationContext
        if (regionProvider != null) {
            defaultRegionProvider = regionProvider
        }
        if (warmDelayMs >= 0L) {
            warmScope.launch {
                if (warmDelayMs > 0L) delay(warmDelayMs)
                val country = com.varun.obsidian.core.music.MusicService.normalizeMusicRegionCode(
                    defaultRegionProvider?.invoke() ?: java.util.Locale.getDefault().country
                )
                val visitor = YouTubeInnertubeResolver.fetchOrReuseVisitorData(country) ?: return@launch
                runCatching { mintPair(videoId = visitor, visitorData = visitor, cookie = null) }
            }
        }
    }

    fun isAvailable(): Boolean {
        val ctx = appContext ?: return false
        if (webViewUnsupported) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val pkg = runCatching { WebView.getCurrentWebViewPackage() }.getOrNull()
            if (pkg == null) return false
        }
        return runCatching { ctx.packageManager != null }.getOrDefault(false)
    }

    /** True only when a live BotGuard session is already warm and won't stall live playback. */
    fun isWarmReady(): Boolean =
        isAvailable() && activeSession?.let { !it.isDead && !it.isExpired } == true

    fun onSessionChanged() {
        cachedVideoTokens.clear()
        warmScope.launch {
            resetSession()
        }
    }

    /** Clears IP/visitor-bound BotGuard tokens and session when the network or VPN route changes. */
    fun onNetworkChanged() {
        onSessionChanged()
    }

    private suspend fun resetSession() {
        sessionLock.withLock {
            runCatching { activeSession?.close() }
            activeSession = null
            activeSessionVisitorData = null
            activeSessionCookieHash = 0
            activeSessionPot = null
        }
    }

    suspend fun mintPair(
        videoId: String,
        visitorData: String,
        cookie: String? = null,
    ): MintedPair? {
        if (visitorData.isBlank() || !isAvailable()) return null
        val cookieHash = cookie?.hashCode() ?: 0
        val cacheKey = "$visitorData|$cookieHash|$videoId"
        val now = System.currentTimeMillis()
        cachedVideoTokens[cacheKey]?.let { hit ->
            if (now - hit.mintedAtMs < TOKEN_CACHE_TTL_MS) return hit
            cachedVideoTokens.remove(cacheKey)
        }

        return try {
            withTimeout(MINT_TIMEOUT_MS) {
                mintPairInternal(videoId, visitorData, cookieHash, forceRecreate = false)
            }?.also { pair ->
                if (cachedVideoTokens.size >= MAX_CACHED_TOKENS) {
                    cachedVideoTokens.entries.removeIf { now - it.value.mintedAtMs >= TOKEN_CACHE_TTL_MS }
                    if (cachedVideoTokens.size >= MAX_CACHED_TOKENS) cachedVideoTokens.clear()
                }
                cachedVideoTokens[cacheKey] = pair
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnusableWebViewException) {
            ObsidianLog.w(TAG, "WebView cannot host BotGuard minter: ${e.message}")
            webViewUnsupported = true
            null
        } catch (e: Exception) {
            ObsidianLog.w(TAG, "PoToken mint skipped for $videoId: ${e.message}")
            null
        }
    }

    private suspend fun mintPairInternal(
        videoId: String,
        visitorData: String,
        cookieHash: Int,
        forceRecreate: Boolean,
    ): MintedPair? {
        val ctx = appContext ?: return null
        val (session, sessionPot, recreated) = sessionLock.withLock {
            val current = activeSession
            val needsNew = forceRecreate ||
                current == null ||
                current.isDead ||
                current.isExpired ||
                activeSessionVisitorData != visitorData ||
                activeSessionCookieHash != cookieHash

            if (needsNew) {
                runCatching { current?.close() }
                activeSession = null
                activeSessionPot = null
                activeSessionVisitorData = null
                activeSessionCookieHash = 0

                val created = BotGuardSession.create(ctx)
                val sPot = try {
                    created.mintToken(visitorData)
                } catch (t: Throwable) {
                    runCatching { created.close() }
                    throw t
                }
                activeSession = created
                activeSessionPot = sPot
                activeSessionVisitorData = visitorData
                activeSessionCookieHash = cookieHash
                Triple(created, sPot, true)
            } else {
                Triple(current!!, activeSessionPot!!, false)
            }
        }

        val contentPot = try {
            if (videoId == visitorData) sessionPot else session.mintToken(videoId)
        } catch (t: Throwable) {
            if (recreated || t is UnusableWebViewException || (!session.isDead && !session.isExpired)) throw t
            ObsidianLog.d(TAG, "Recreating BotGuard session after mint failure: ${t.message}")
            return mintPairInternal(videoId, visitorData, cookieHash, forceRecreate = true)
        }

        return MintedPair(
            visitorData = visitorData,
            sessionPoToken = sessionPot,
            contentPoToken = contentPot,
        )
    }

    fun mintBlocking(
        videoId: String,
        visitorData: String,
        cookie: String? = null,
        timeoutMs: Long = LIVE_MINT_TIMEOUT_MS,
    ): MintedPair? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val cookieHash = cookie?.hashCode() ?: 0
        val cacheKey = "$visitorData|$cookieHash|$videoId"
        val now = System.currentTimeMillis()
        cachedVideoTokens[cacheKey]?.let { hit ->
            if (now - hit.mintedAtMs < TOKEN_CACHE_TTL_MS) return hit
        }
        val warmReady = activeSession?.let { !it.isDead && !it.isExpired } == true &&
            activeSessionVisitorData == visitorData &&
            activeSessionCookieHash == cookieHash
        if (!warmReady) {
            // Do not stall live playback or hold NewPipe's extractionGate on a cold WebView BotGuard init.
            warmScope.launch {
                runCatching { mintPair(videoId, visitorData, cookie) }
            }
            return null
        }
        return runCatching {
            runBlocking {
                withTimeoutOrNull(timeoutMs) {
                    mintPair(videoId, visitorData, cookie)
                }
            }
        }.getOrNull()
    }

    // ── NewPipe / BravePipeExtractor PoTokenProvider ─────────────────────────

    override fun getWebClientPoToken(videoId: String): PoTokenResult? = mintForExtractor(videoId)

    override fun getWebEmbedClientPoToken(videoId: String): PoTokenResult? = mintForExtractor(videoId)

    override fun getAndroidClientPoToken(videoId: String): PoTokenResult? = null

    override fun getIosClientPoToken(videoId: String): PoTokenResult? = null

    private fun mintForExtractor(videoId: String): PoTokenResult? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val country = com.varun.obsidian.core.music.MusicService.normalizeMusicRegionCode(
            defaultRegionProvider?.invoke() ?: java.util.Locale.getDefault().country
        )
        // The watch-page downloader has no signed-in cookie. Never borrow the active account's visitor.
        val visitor = YouTubeInnertubeResolver.fetchOrReuseVisitorData(country) ?: return null
        val pair = mintBlocking(videoId = videoId, visitorData = visitor) ?: return null
        return PoTokenResult(pair.visitorData, pair.sessionPoToken, pair.contentPoToken)
    }

    // ── Protocol Parsing & Encoding Helpers (JVM-testable) ───────────────────

    internal fun parseChallengePayload(rawBody: String): String {
        val root = JSONArray(rawBody)
        val challengeArr = if (root.length() > 1 && root.opt(1) is String) {
            val descrambled = descrambleChallenge(root.getString(1))
            JSONArray(descrambled)
        } else {
            root.getJSONArray(0)
        }

        val messageId = challengeArr.optString(0)
        val safeScript = firstStringInArray(challengeArr.optJSONArray(1))
        val trustedUrl = firstStringInArray(challengeArr.optJSONArray(2))
        val interpreterHash = challengeArr.optString(3)
        val program = challengeArr.optString(4)
        val globalName = challengeArr.optString(5)
        val experimentsBlob = challengeArr.optString(7)

        val scriptObj = JSONObject().apply {
            put("safeScript", safeScript ?: JSONObject.NULL)
            put("trustedUrl", trustedUrl ?: JSONObject.NULL)
        }
        return JSONObject().apply {
            put("messageId", messageId)
            put("interpreter", scriptObj)
            put("interpreterHash", interpreterHash)
            put("program", program)
            put("globalName", globalName)
            put("experimentsBlob", experimentsBlob)
        }.toString()
    }

    internal fun parseIntegrityToken(rawBody: String): Pair<String, Long> {
        val arr = JSONArray(rawBody)
        val tokenBase64 = arr.getString(0)
        val ttlSec = arr.getLong(1)
        val bytes = decodeWebSafeBase64(tokenBase64)
        return toJsUint8Array(bytes) to ttlSec
    }

    internal fun descrambleChallenge(scrambled: String): String {
        val bytes = decodeWebSafeBase64(scrambled)
        val shifted = ByteArray(bytes.size) { i -> (bytes[i] + 97).toByte() }
        return shifted.decodeToString()
    }

    internal fun encodePoTokenBytes(commaSeparatedU8: String): String {
        val bytes = commaSeparatedU8.split(',')
            .map { it.trim().toInt().toByte() }
            .toByteArray()
        return bytes.toByteString()
            .base64()
            .replace('+', '-')
            .replace('/', '_')
    }

    internal fun decodeWebSafeBase64(input: String): ByteArray {
        val standard = input.trim()
            .replace('-', '+')
            .replace('_', '/')
        val padded = when (standard.length % 4) {
            2 -> "$standard=="
            3 -> "$standard="
            else -> standard
        }
        return padded.decodeBase64()?.toByteArray()
            ?: throw IllegalArgumentException("Invalid base64 payload")
    }

    internal fun toJsUint8Array(bytes: ByteArray): String =
        bytes.joinToString(prefix = "new Uint8Array([", postfix = "])", separator = ",") {
            (it.toInt() and 0xFF).toString()
        }

    private fun firstStringInArray(arr: JSONArray?): String? {
        if (arr == null) return null
        for (i in 0 until arr.length()) {
            val v = arr.opt(i)
            if (v is String && v.isNotEmpty()) return v
        }
        return null
    }

    private class UnusableWebViewException(message: String, cause: Throwable? = null) : Exception(message, cause)

    private class BotGuardSession private constructor(
        private val webView: WebView,
        private val readyDeferred: CompletableDeferred<BotGuardSession>,
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val pendingMints = ConcurrentHashMap<String, CompletableDeferred<String>>()
        private val requestSeq = AtomicLong(0L)
        private val closedFlag = AtomicBoolean(false)

        @Volatile
        var isDead: Boolean = false
            private set

        @Volatile
        private var expiresAtMs: Long = Long.MAX_VALUE

        val isExpired: Boolean
            get() = System.currentTimeMillis() >= expiresAtMs

        @android.webkit.JavascriptInterface
        fun onPageReady() {
            postJnnCall(JNN_CREATE_URL, "[\"$JNN_REQUEST_KEY\"]") { body ->
                val challengeJson = parseChallengePayload(body)
                evalMain(
                    """
                    (function() {
                      try {
                        var challenge = $challengeJson;
                        obsidianInitBotGuard(challenge).then(function(res) {
                          window.__obsSignalOutput = res.signalOutput;
                          $BRIDGE_NAME.onSnapshotComplete(res.botguardResponse);
                        }).catch(function(err) {
                          $BRIDGE_NAME.onInitFailed(String(err));
                        });
                      } catch (e) {
                        $BRIDGE_NAME.onInitFailed(String(e));
                      }
                    })();
                    """.trimIndent()
                )
            }
        }

        @android.webkit.JavascriptInterface
        fun onSnapshotComplete(botguardResponse: String) {
            val escaped = JSONObject.quote(botguardResponse)
            postJnnCall(JNN_GENERATE_IT_URL, "[\"$JNN_REQUEST_KEY\", $escaped]") { body ->
                val (u8Literal, ttlSec) = parseIntegrityToken(body)
                val safeTtlMs = (ttlSec * 1000L - EXPIRY_SAFETY_MARGIN_MS).coerceAtLeast(60_000L)
                expiresAtMs = System.currentTimeMillis() + safeTtlMs
                evalMain(
                    """
                    (function() {
                      try {
                        var tokenBytes = $u8Literal;
                        obsidianBuildMinter(window.__obsSignalOutput, tokenBytes).then(function() {
                          $BRIDGE_NAME.onMinterReady();
                        }).catch(function(err) {
                          $BRIDGE_NAME.onInitFailed(String(err));
                        });
                      } catch (e) {
                        $BRIDGE_NAME.onInitFailed(String(e));
                      }
                    })();
                    """.trimIndent()
                )
            }
        }

        @android.webkit.JavascriptInterface
        fun onMinterReady() {
            readyDeferred.complete(this)
        }

        @android.webkit.JavascriptInterface
        fun onInitFailed(reason: String) {
            isDead = true
            val ex = if (isWebViewBrokenError(reason)) {
                UnusableWebViewException(reason)
            } else {
                IllegalStateException("BotGuard init error: $reason")
            }
            readyDeferred.completeExceptionally(ex)
            close()
        }

        @android.webkit.JavascriptInterface
        fun onMintSuccess(requestKey: String, commaU8: String) {
            consecutiveMintTimeouts.set(0)
            val deferred = pendingMints.remove(requestKey) ?: return
            runCatching { encodePoTokenBytes(commaU8) }
                .onSuccess { deferred.complete(it) }
                .onFailure { deferred.completeExceptionally(it) }
        }

        @android.webkit.JavascriptInterface
        fun onMintFailed(requestKey: String, reason: String) {
            pendingMints.remove(requestKey)?.completeExceptionally(IllegalStateException(reason))
        }

        private val consecutiveMintTimeouts = java.util.concurrent.atomic.AtomicInteger(0)

        suspend fun mintToken(identifier: String): String {
            if (isDead || closedFlag.get()) {
                throw IllegalStateException("BotGuard session closed")
            }
            val reqKey = "${requestSeq.incrementAndGet()}"
            val deferred = CompletableDeferred<String>()
            pendingMints[reqKey] = deferred
            val u8Id = toJsUint8Array(identifier.toByteArray(Charsets.UTF_8))
            evalMain(
                """
                (function() {
                  var key = "$reqKey";
                  try {
                    obsidianMintToken($u8Id).then(function(u8) {
                      $BRIDGE_NAME.onMintSuccess(key, u8.join(","));
                    }).catch(function(err) {
                      $BRIDGE_NAME.onMintFailed(key, String(err));
                    });
                  } catch (e) {
                    $BRIDGE_NAME.onMintFailed(key, String(e));
                  }
                })();
                """.trimIndent()
            )
            return try {
                withTimeout(MINT_TIMEOUT_MS) {
                    deferred.await()
                }
            } catch (t: Throwable) {
                pendingMints.remove(reqKey)
                // Only kill a warm BotGuard session after repeated consecutive timeouts, not one transient hiccup.
                if (t is kotlinx.coroutines.TimeoutCancellationException &&
                    consecutiveMintTimeouts.incrementAndGet() >= 2
                ) {
                    isDead = true
                }
                throw t
            }
        }

        private fun postJnnCall(url: String, jsonArrayBody: String, onSuccess: (String) -> Unit) {
            scope.launch {
                try {
                    val req = Request.Builder()
                        .url(url)
                        .headers(
                            mapOf(
                                "User-Agent" to BOTGUARD_USER_AGENT,
                                "Accept" to "application/json",
                                "Content-Type" to "application/json+protobuf",
                                "x-goog-api-key" to JNN_API_KEY,
                                "x-user-agent" to "grpc-web-javascript/0.1",
                            ).toHeaders()
                        )
                        .post(jsonArrayBody.toRequestBody())
                        .build()
                    val (code, body) = jnnHttpClient.newCall(req).execute().use { resp ->
                        resp.code to (if (resp.code == 200) resp.body?.string() else null)
                    }
                    if (body.isNullOrBlank()) {
                        onInitFailed("Empty JNN response (HTTP $code)")
                    } else {
                        onSuccess(body)
                    }
                } catch (e: Exception) {
                    if (e !is CancellationException) {
                        onInitFailed("JNN network failure: ${e.message}")
                    }
                }
            }
        }

        private fun evalMain(script: String) {
            if (closedFlag.get() || isDead) return
            Handler(Looper.getMainLooper()).post {
                if (!closedFlag.get() && !isDead) {
                    runCatching { webView.evaluateJavascript(script, null) }
                }
            }
        }

        fun close() {
            if (!closedFlag.compareAndSet(false, true)) return
            isDead = true
            scope.cancel()
            pendingMints.values.forEach { it.cancel() }
            pendingMints.clear()
            val teardown = {
                runCatching {
                    webView.stopLoading()
                    webView.loadUrl("about:blank")
                    webView.removeJavascriptInterface(BRIDGE_NAME)
                    webView.removeAllViews()
                    webView.destroy()
                }
                Unit
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                teardown()
            } else {
                Handler(Looper.getMainLooper()).post(teardown)
            }
        }

        companion object {
            private fun isWebViewBrokenError(msg: String): Boolean {
                val lower = msg.lowercase()
                return lower.contains("syntaxerror") ||
                    lower.contains("referenceerror") ||
                    lower.contains("webassembly") ||
                    lower.contains("no webview")
            }

            @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
            suspend fun create(context: Context): BotGuardSession {
                val ready = CompletableDeferred<BotGuardSession>()
                var session: BotGuardSession? = null
                try {
                    return withTimeout(INIT_TIMEOUT_MS) {
                        withContext(Dispatchers.Main) {
                            if (!com.varun.obsidian.core.utils.BackgroundWebViewSafety.canCreateHiddenWebView(context)) {
                                throw UnusableWebViewException("Background WebView disabled on this device after crash guard")
                            }
                            com.varun.obsidian.core.utils.BackgroundWebViewSafety.markCreationStarted(context)
                            val wv = try {
                                WebView(context).also {
                                    com.varun.obsidian.core.utils.BackgroundWebViewSafety.configureHiddenWebView(it)
                                }
                            } catch (t: Throwable) {
                                throw UnusableWebViewException("WebView creation failed: ${t.message}", t)
                            }
                            val created = BotGuardSession(wv, ready)
                            session = created
                            wv.settings.javaScriptEnabled = true
                            wv.settings.domStorageEnabled = true
                            wv.addJavascriptInterface(created, BRIDGE_NAME)
                            wv.webViewClient = object : WebViewClient() {
                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?,
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        created.onInitFailed("WebView load error: ${error?.description}")
                                    }
                                }

                                override fun onRenderProcessGone(
                                    view: WebView?,
                                    detail: RenderProcessGoneDetail?,
                                ): Boolean {
                                    created.isDead = true
                                    val crashErr = IllegalStateException("WebView renderer exited")
                                    created.readyDeferred.completeExceptionally(crashErr)
                                    created.pendingMints.values.forEach { it.completeExceptionally(crashErr) }
                                    created.pendingMints.clear()
                                    created.close()
                                    return true
                                }
                            }
                            wv.loadDataWithBaseURL(
                                WEB_ORIGIN,
                                BOTGUARD_HARNESS_HTML,
                                "text/html",
                                "utf-8",
                                null,
                            )
                        }
                        ready.await()
                    }
                } catch (t: Throwable) {
                    session?.close()
                    throw t
                }
            }
        }
    }

    private const val BOTGUARD_HARNESS_HTML = """<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8"><script>
var __obsMinterFn = null;

function obsidianInitBotGuard(challenge) {
  var code = challenge && challenge.interpreter && challenge.interpreter.safeScript;
  if (!code) {
    return Promise.reject(new Error("Missing BotGuard VM interpreter script"));
  }
  new Function(code)();
  var vm = window[challenge.globalName];
  if (!vm || typeof vm.a !== "function") {
    return Promise.reject(new Error("BotGuard VM entry not found"));
  }
  var signalOutput = [];
  return new Promise(function(resolve, reject) {
    var snapshotFn = null;
    try {
      vm.a(challenge.program, function(asyncSnapshot) {
        snapshotFn = asyncSnapshot;
      }, true, undefined, function() {}, [[], []]);
    } catch (e) {
      reject(e);
      return;
    }
    var ticks = 0;
    var timer = setInterval(function() {
      if (snapshotFn) {
        clearInterval(timer);
        try {
          snapshotFn(function(response) {
            resolve({ signalOutput: signalOutput, botguardResponse: response });
          }, [undefined, undefined, signalOutput, undefined]);
        } catch (err) {
          reject(err);
        }
      } else if (++ticks > 8000) {
        clearInterval(timer);
        reject(new Error("Timed out waiting for BotGuard snapshot callback"));
      }
    }, 1);
  });
}

async function obsidianBuildMinter(signalOutput, integrityBytes) {
  var factory = signalOutput && signalOutput[0];
  if (typeof factory !== "function") {
    throw new Error("Missing PoToken minter factory");
  }
  var res = factory(integrityBytes);
  var minter = (res && typeof res.then === "function") ? await res : res;
  if (typeof minter !== "function") {
    throw new Error("Invalid PoToken minter callback");
  }
  __obsMinterFn = minter;
}

async function obsidianMintToken(identifierBytes) {
  if (typeof __obsMinterFn !== "function") {
    throw new Error("PoToken minter is not initialized");
  }
  var out = __obsMinterFn(identifierBytes);
  var bytes = (out && typeof out.then === "function") ? await out : out;
  if (!(bytes instanceof Uint8Array)) {
    throw new Error("PoToken minter returned non-Uint8Array");
  }
  return bytes;
}

window.addEventListener("DOMContentLoaded", function() {
  if (window.$BRIDGE_NAME) {
    window.$BRIDGE_NAME.onPageReady();
  }
});
</script></head><body></body></html>"""
}
