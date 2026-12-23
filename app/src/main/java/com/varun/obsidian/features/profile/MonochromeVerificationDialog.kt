package com.varun.obsidian.features.profile

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.varun.obsidian.core.components.LightModalStyle
import com.varun.obsidian.core.components.ObsidianDialog
import com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager
import com.varun.obsidian.core.sources.monochrome.MonochromeSource
import com.varun.obsidian.core.utils.ObsidianLog
import com.varun.obsidian.theme.ObsidianChrome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Visible WebView dialog for Native Lossless verification.
 * Shown when the user explicitly requests verification in Profile Settings or when the remote
 * challenge requests direct interactive verification (`state === 'interactive'`).
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
fun MonochromeVerificationDialog(
    onVerified: () -> Unit,
    onDismiss: () -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    var challengeInteractive by remember { mutableStateOf(false) }
    var challengeRetryKey by remember { mutableIntStateOf(0) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var dialogAlive by remember { mutableStateOf(true) }

    DisposableEffect(Unit) {
        onDispose { dialogAlive = false }
    }

    LaunchedEffect(challengeRetryKey, challengeInteractive, busy, errorText) {
        if (!challengeInteractive && !busy && errorText == null) {
            delay(MonochromeSessionManager.CHALLENGE_TIMEOUT_MS)
            if (!challengeInteractive && !busy && errorText == null) {
                ObsidianLog.w("MonochromeDialog", "Native Lossless verification timed out")
                errorText = "Verification timed out. Check connection and retry."
            }
        }
    }

    val isLight = ObsidianChrome.lightMode
    val htmlBgHex = if (isLight) "#FFFFFF" else "#000000"
    val nativeBgColor = if (isLight) android.graphics.Color.WHITE else android.graphics.Color.BLACK
    val challengeHtml = remember(htmlBgHex) {
        MonochromeSessionManager.buildChallengeHtml(htmlBgHex)
    }

    ObsidianDialog(
        visible = true,
        onDismissRequest = { if (!busy) onDismiss() },
        useDialogWindow = true,
        hazeState = null,
        containerColor = ObsidianChrome.neutral(Color.Black, LightModalStyle.surface),
        borderColor = ObsidianChrome.neutral(Color.White.copy(alpha = 0.10f), LightModalStyle.border),
        title = "Verify Native Lossless",
        showButtons = false,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            errorText?.let { err ->
                Text(
                    text = err,
                    color = Color(0xFFEF4444),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            val isVerifyingNow = busy || (!challengeInteractive && errorText == null)
            val keepChallengeSurface = errorText == null || challengeInteractive
            if (keepChallengeSurface) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(130.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(ObsidianChrome.background),
                    contentAlignment = Alignment.Center,
                ) {
                    key(challengeRetryKey) {
                        var webViewRef by remember { mutableStateOf<WebView?>(null) }
                        DisposableEffect(Unit) {
                            onDispose {
                                webViewRef?.let { wv ->
                                    runCatching {
                                        wv.stopLoading()
                                        wv.removeJavascriptInterface("ObsidianMonochromeBridge")
                                        wv.destroy()
                                    }
                                }
                                webViewRef = null
                            }
                        }
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.cacheMode = WebSettings.LOAD_DEFAULT
                                    settings.javaScriptCanOpenWindowsAutomatically = false
                                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                    runCatching {
                                        CookieManager.getInstance().setAcceptCookie(true)
                                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                    }
                                    setBackgroundColor(nativeBgColor)
                                    webViewClient = object : WebViewClient() {
                                        override fun onReceivedError(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                            error: WebResourceError?,
                                        ) {
                                            val reqUrl = request?.url?.toString()
                                            if (MonochromeSessionManager.isChallengeResourceError(reqUrl, request?.isForMainFrame == true)) {
                                                val msg = "Unable to reach monochrome.st (${error?.description ?: "network error"})"
                                                ObsidianLog.w("MonochromeDialog", "Native Lossless WebView error for $reqUrl: $msg")
                                                coroutineScope.launch(Dispatchers.Main) {
                                                    if (dialogAlive) errorText = msg
                                                }
                                            }
                                        }

                                        override fun onReceivedHttpError(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                            errorResponse: WebResourceResponse?,
                                        ) {
                                            val reqUrl = request?.url?.toString()
                                            val code = errorResponse?.statusCode ?: 0
                                            if (code >= 400 && MonochromeSessionManager.isChallengeResourceError(reqUrl, request?.isForMainFrame == true)) {
                                                val msg = "Verification service error (HTTP $code)"
                                                ObsidianLog.w("MonochromeDialog", "Native Lossless HTTP error for $reqUrl: $msg")
                                                coroutineScope.launch(Dispatchers.Main) {
                                                    if (dialogAlive) errorText = msg
                                                }
                                            }
                                        }

                                        override fun onRenderProcessGone(
                                            view: WebView?,
                                            detail: RenderProcessGoneDetail?,
                                        ): Boolean {
                                            coroutineScope.launch(Dispatchers.Main) {
                                                if (dialogAlive) errorText = "Verification view crashed. Tap Retry."
                                            }
                                            return true
                                        }
                                    }
                                    val bridge = object {
                                        @JavascriptInterface
                                        fun onInteractive() {
                                            coroutineScope.launch(Dispatchers.Main) {
                                                if (dialogAlive) challengeInteractive = true
                                            }
                                        }

                                        @JavascriptInterface
                                        fun onToken(token: String) {
                                            coroutineScope.launch(Dispatchers.Main) {
                                                if (!dialogAlive || busy || token.isBlank()) return@launch
                                                busy = true
                                                errorText = null
                                                val result = MonochromeSource.exchangeChallengeToken(token)
                                                if (!dialogAlive) return@launch
                                                busy = false
                                                result.onSuccess { (session, expires) ->
                                                    MonochromeSessionManager.onManualSessionVerified(session, expires)
                                                    onVerified()
                                                }.onFailure { ex ->
                                                    errorText = ex.message ?: "Failed to activate session"
                                                }
                                            }
                                        }

                                        @JavascriptInterface
                                        fun onError(msg: String) {
                                            coroutineScope.launch(Dispatchers.Main) {
                                                if (dialogAlive) errorText = msg
                                            }
                                        }
                                    }
                                    addJavascriptInterface(bridge, "ObsidianMonochromeBridge")
                                    loadDataWithBaseURL(
                                        MonochromeSessionManager.CHALLENGE_BASE_URL,
                                        challengeHtml,
                                        "text/html",
                                        "UTF-8",
                                        null,
                                    )
                                    webViewRef = this
                                }
                            },
                        )
                    }
                    if (isVerifyingNow) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(ObsidianChrome.background),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                CircularProgressIndicator(
                                    color = ObsidianChrome.ink,
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = if (busy) "Activating session..." else "Verifying...",
                                    color = ObsidianChrome.ink,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (errorText != null && !busy) {
                    Text(
                        text = "Retry",
                        color = ObsidianChrome.ink,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                errorText = null
                                challengeInteractive = false
                                challengeRetryKey++
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    text = "Cancel",
                    color = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = !busy) { onDismiss() }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}
