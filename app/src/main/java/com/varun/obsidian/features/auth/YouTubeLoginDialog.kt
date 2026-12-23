package com.varun.obsidian.features.auth

import com.varun.obsidian.theme.ObsidianChrome
import com.varun.obsidian.core.components.LightModalStyle
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.varun.obsidian.core.data.local.UserAccountManager
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private const val MUSIC_ORIGIN = "https://music.youtube.com"
private const val LOGIN_URL =
    "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&passive=true&continue=https%3A%2F%2Fmusic.youtube.com%2F"

private const val YTCFG_PROBE = """
(function () {
  try {
    if (!window.ytcfg || !window.ytcfg.get) return null;
    var get = function (key) {
      var value = window.ytcfg.get(key);
      return (value === undefined || value === null || value === '') ? null : String(value);
    };
    return JSON.stringify({
      loggedIn: String(!!window.ytcfg.get('LOGGED_IN')),
      visitorData: get('VISITOR_DATA'),
      clientVersion: get('INNERTUBE_CLIENT_VERSION'),
      authUser: get('SESSION_INDEX'),
      pageId: get('DELEGATED_SESSION_ID')
    });
  } catch (e) {
    return null;
  }
})()
"""

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubeLoginDialog(
    userAccountManager: UserAccountManager,
    onDismissRequest: () -> Unit,
    onLoginSuccess: () -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    var isCheckingSession by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    wv.loadUrl("about:blank")
                    wv.removeAllViews()
                    wv.destroy()
                }
            }
            webViewRef = null
        }
    }

    Dialog(
        onDismissRequest = {
            if (!isCheckingSession) onDismissRequest()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !isCheckingSession,
            dismissOnClickOutside = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ObsidianChrome.neutral(Color.Black, LightModalStyle.surface))
                .systemBarsPadding()
                .imePadding()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Sign in to YouTube",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                color = ObsidianChrome.neutral(Color.White, LightModalStyle.title)
                            )
                        )
                        Text(
                            text = "Sync your music, playlists, and recommendations",
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = ObsidianChrome.neutral(Color(0xFF8E95A5), LightModalStyle.supporting)
                            )
                        )
                    }

                    IconButton(
                        onClick = onDismissRequest,
                        enabled = !isCheckingSession,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(ObsidianChrome.neutral(Color(0xFF161820), LightModalStyle.disabled))
                            .border(1.dp, ObsidianChrome.neutral(Color.White.copy(alpha = 0.08f), LightModalStyle.border), CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close",
                            tint = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                HorizontalDivider(
                    color = ObsidianChrome.neutral(Color.White.copy(alpha = 0.08f), LightModalStyle.border),
                    thickness = 1.dp
                )

                // WebView Container
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { context ->
                            WebView(context).apply {
                                CookieManager.getInstance().setAcceptCookie(true)
                                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.databaseEnabled = true

                                // Strip '; wv' and 'Version/X.X' so Google sees standard Chrome for Android mobile browser
                                val rawUa = settings.userAgentString ?: ""
                                val cleanUa = rawUa
                                    .replace("; wv", "")
                                    .replace(Regex("Version/\\d+\\.\\d+ "), "")
                                settings.userAgentString = cleanUa

                                webViewClient = object : WebViewClient() {
                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        super.onPageFinished(view, url)
                                        if (url == null || isCheckingSession) return

                                        if (url.startsWith(MUSIC_ORIGIN)) {
                                            val cookie = CookieManager.getInstance().getCookie(MUSIC_ORIGIN)
                                            if (cookie != null && UserAccountManager.hasApiSid(cookie)) {
                                                view?.evaluateJavascript(YTCFG_PROBE) { result ->
                                                    try {
                                                        val unescaped = if (result.startsWith("\"") && result.endsWith("\"")) {
                                                            org.json.JSONTokener(result).nextValue().toString()
                                                        } else result

                                                        val probeObj = JSONObject(unescaped)
                                                        val loggedIn = probeObj.optString("loggedIn") == "true"
                                                        if (loggedIn) {
                                                            isCheckingSession = true
                                                            val authUser = probeObj.optString("authUser").takeIf { it.isNotBlank() && it != "null" }
                                                            val pageId = probeObj.optString("pageId").takeIf { it.isNotBlank() && it != "null" }
                                                            val visitorData = probeObj.optString("visitorData").takeIf { it.isNotBlank() && it != "null" }
                                                            coroutineScope.launch {
                                                                fetchAndSaveAccount(
                                                                    cookie = cookie,
                                                                    authUser = authUser,
                                                                    pageId = pageId,
                                                                    visitorData = visitorData,
                                                                    userAccountManager = userAccountManager,
                                                                    onSuccess = {
                                                                        onLoginSuccess()
                                                                        onDismissRequest()
                                                                    },
                                                                    onError = {
                                                                        isCheckingSession = false
                                                                    }
                                                                )
                                                            }
                                                        }
                                                    } catch (e: Exception) {
                                                        ObsidianLog.e("YouTubeLogin", "Failed to parse probe", e)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                webViewRef = this
                                loadUrl(LOGIN_URL)
                            }
                        },
                        onRelease = { wv ->
                            if (webViewRef === wv) {
                                webViewRef = null
                                runCatching {
                                    wv.stopLoading()
                                    wv.loadUrl("about:blank")
                                    wv.removeAllViews()
                                    wv.destroy()
                                }
                            }
                        }
                    )

                    // Loading overlay when finalizing session
                    if (isCheckingSession) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color(0xFF000000).copy(alpha = 0.92f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                CircularProgressIndicator(
                                    color = MaterialTheme.colorScheme.primary,
                                    strokeWidth = 3.dp,
                                    modifier = Modifier.size(48.dp)
                                )
                                Spacer(modifier = Modifier.height(20.dp))
                                Text(
                                    text = "Signing in & loading profile...",
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        color = Color.White,
                                        fontWeight = FontWeight.Medium
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private suspend fun fetchAndSaveAccount(
    cookie: String,
    authUser: String?,
    pageId: String?,
    visitorData: String?,
    userAccountManager: UserAccountManager,
    onSuccess: () -> Unit,
    onError: (Throwable) -> Unit
) = withContext(Dispatchers.IO) {
    try {
        val client = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        val jsonBody = JSONObject().apply {
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "WEB_REMIX")
                    put("clientVersion", "1.20250310.01.00")
                    put("hl", "en")
                    put("gl", "US")
                })
                put("user", JSONObject().apply {
                    put("lockedSafetyMode", false)
                })
                put("request", JSONObject().apply {
                    put("useSsl", true)
                })
            })
        }

        val requestBuilder = Request.Builder()
            .url("https://music.youtube.com/youtubei/v1/account/account_menu?prettyPrint=false")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .header("X-Origin", MUSIC_ORIGIN)
            .header("Origin", MUSIC_ORIGIN)
            .header("Referer", "$MUSIC_ORIGIN/")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", "1.20250310.01.00")
            .header("Cookie", cookie)

        authUser?.let { requestBuilder.header("X-Goog-AuthUser", it) }
        pageId?.let { requestBuilder.header("X-Goog-PageId", it) }
        visitorData?.let { requestBuilder.header("X-Goog-Visitor-Id", it) }

        val sapisid = UserAccountManager.extractSapisid(cookie)
        if (sapisid != null) {
            val authHeader = UserAccountManager.generateSapisidHash(sapisid, MUSIC_ORIGIN)
            requestBuilder.header("Authorization", authHeader)
        }

        val request = requestBuilder
            .post(jsonBody.toString().toRequestBody("application/json".toMediaType()))
            .build()

        val (isSuccess, responseBody) = client.newCall(request).execute().use { response ->
            response.isSuccessful to response.body?.string().orEmpty()
        }

        var name = "YouTube User"
        var email = ""
        var avatarUrl = ""

        if (isSuccess && responseBody.isNotBlank()) {
            val parsed = UserAccountManager.parseAccountMenuJson(responseBody)
            if (parsed != null && parsed.name.isNotBlank()) {
                name = parsed.name
                email = parsed.email
                avatarUrl = parsed.avatarUrl
                ObsidianLog.d("YouTubeLogin", "Authenticated account successfully: $name ($email)")
            }
        }

        userAccountManager.saveAccount(
            name = name,
            email = email,
            avatarUrl = avatarUrl,
            cookie = cookie,
            authUser = authUser,
            pageId = pageId,
            visitorData = visitorData
        )

        withContext(Dispatchers.Main) {
            onSuccess()
        }
    } catch (e: Exception) {
        ObsidianLog.e("YouTubeLogin", "Failed to fetch account menu", e)
        // Fallback: save session with cookie so user is still authenticated
        userAccountManager.saveAccount(
            name = "YouTube User",
            email = "",
            avatarUrl = "",
            cookie = cookie,
            authUser = authUser,
            pageId = pageId,
            visitorData = visitorData
        )
        withContext(Dispatchers.Main) {
            onSuccess()
        }
    }
}
