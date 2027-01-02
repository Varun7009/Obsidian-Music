package com.varun.obsidian.core.data.local

import android.content.Context
import android.content.SharedPreferences
import android.webkit.CookieManager
import com.varun.obsidian.core.utils.ObsidianLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class UserAccount(
    val name: String,
    val email: String,
    val avatarUrl: String,
    val cookie: String,
    val authUser: String? = null,
    val pageId: String? = null,
    val visitorData: String? = null
)

data class ParsedAccountInfo(
    val name: String,
    val email: String,
    val avatarUrl: String
)

@Singleton
class UserAccountManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("obsidian_user_account", Context.MODE_PRIVATE)

    private val _accountState = MutableStateFlow<UserAccount?>(loadAccount())
    val accountState: StateFlow<UserAccount?> = _accountState.asStateFlow()

    private val _needsRelogin = MutableStateFlow(loadInitialNeedsRelogin())
    val needsRelogin: StateFlow<Boolean> = _needsRelogin.asStateFlow()

    private val authRejectionTracker = CookieAuthRejectionTracker()
    private val sessionListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    val isLoggedIn: Boolean
        get() = _accountState.value != null && !getCookie().isNullOrBlank()

    @Volatile
    private var transientCookiePauseUntilMs: Long = 0L

    private fun isCookiePaused(): Boolean =
        _needsRelogin.value || System.currentTimeMillis() < transientCookiePauseUntilMs

    /** A new route can clear a temporary pause. Only account validation can restore an expired session. */
    fun onNetworkChanged() {
        transientCookiePauseUntilMs = 0L
        authRejectionTracker.reset()
    }

    /** True only when a signed-in account has a usable auth cookie and has not been marked expired or paused. */
    fun hasValidSessionCookie(): Boolean {
        val cookie = getCookie()?.takeIf { it.isNotBlank() } ?: return false
        return _accountState.value != null && !isCookiePaused() && hasApiSid(cookie)
    }

    /** Returns the persisted cookie only while the session has not been marked expired or temporarily paused. */
    fun getActiveCookie(): String? {
        if (isCookiePaused()) return null
        return getCookie()?.takeIf { it.isNotBlank() }
    }

    fun getCookie(): String? = prefs.getString(KEY_COOKIE, null)

    fun getAuthUser(): String? = _accountState.value?.authUser ?: prefs.getString(KEY_AUTH_USER, null)

    fun getPageId(): String? = _accountState.value?.pageId ?: prefs.getString(KEY_PAGE_ID, null)

    fun getVisitorData(): String? = _accountState.value?.visitorData ?: prefs.getString(KEY_VISITOR_DATA, null)

    fun getAuthHeader(origin: String = "https://music.youtube.com"): String? {
        val cookie = getActiveCookie() ?: return null
        val sapisid = extractSapisid(cookie) ?: return null
        return generateSapisidHash(sapisid, origin)
    }

    internal fun getAuthHeaderForRawCookie(cookie: String, origin: String = "https://music.youtube.com"): String? {
        val sapisid = extractSapisid(cookie) ?: return null
        return generateSapisidHash(sapisid, origin)
    }

    fun addSessionChangeListener(listener: () -> Unit) {
        sessionListeners.addIfAbsent(listener)
    }

    private fun notifySessionListeners() {
        com.varun.obsidian.core.sources.YouTubeInnertubeResolver.onSessionChanged()
        sessionListeners.forEach { listener ->
            runCatching { listener() }
        }
    }

    private fun loadInitialNeedsRelogin(): Boolean {
        val account = _accountState.value ?: return false
        if (prefs.getBoolean(KEY_NEEDS_RELOGIN, false)) return true
        return !hasApiSid(account.cookie)
    }

    fun markSessionExpired(reason: String? = null) {
        val cookie = getCookie()?.takeIf { it.isNotBlank() }
        if (_accountState.value == null && cookie == null) return
        val wasExpired = _needsRelogin.value
        prefs.edit().putBoolean(KEY_NEEDS_RELOGIN, true).apply()
        _needsRelogin.value = true
        authRejectionTracker.reset()
        if (!wasExpired) {
            ObsidianLog.w("UserAccountManager", "YouTube session marked expired (${reason ?: "auth rejected"}); pausing cookie usage until re-login")
            notifySessionListeners()
        }
    }

    fun recordCookieRejected(sourceKey: String, cookie: String?) {
        val activeCookie = getActiveCookie() ?: return
        if (cookie.isNullOrBlank() || cookie != activeCookie) return
        if (authRejectionTracker.recordRejection(sourceKey, activeCookie)) {
            // Pause cookie usage temporarily in memory instead of persisting a permanent logout,
            // because VPN/IP changes frequently trigger transient multi-client 403/LOGIN_REQUIRED errors.
            transientCookiePauseUntilMs = System.currentTimeMillis() + TRANSIENT_COOKIE_PAUSE_MS
            authRejectionTracker.reset()
            ObsidianLog.w(
                "UserAccountManager",
                "Temporarily pausing YouTube cookie for ${TRANSIENT_COOKIE_PAUSE_MS / 1000}s after repeated rejections ($sourceKey)"
            )
            // This is the same account. Keep active streams and the provider's cooldown intact.
        }
    }

    fun recordCookieAccepted(cookie: String?) {
        val activeCookie = getActiveCookie() ?: return
        if (cookie.isNullOrBlank() || cookie != activeCookie) return
        transientCookiePauseUntilMs = 0L
        authRejectionTracker.recordSuccess(activeCookie)
    }

    fun toInnertubeAuthSession(): com.varun.obsidian.core.sources.YouTubeInnertubeResolver.AuthSession? {
        val cookie = getActiveCookie() ?: return null
        if (!hasApiSid(cookie)) return null
        return com.varun.obsidian.core.sources.YouTubeInnertubeResolver.AuthSession(
            cookie = cookie,
            authUser = getAuthUser(),
            pageId = getPageId(),
            visitorData = getVisitorData(),
            sapisidHashFor = { origin -> getAuthHeaderForRawCookie(cookie, origin) },
        )
    }

    private fun loadAccount(): UserAccount? {
        val cookie = prefs.getString(KEY_COOKIE, null) ?: return null
        val name = prefs.getString(KEY_NAME, "") ?: ""
        if (name.isBlank()) return null
        val email = prefs.getString(KEY_EMAIL, "") ?: ""
        val avatarUrl = prefs.getString(KEY_AVATAR_URL, "") ?: ""
        val authUser = prefs.getString(KEY_AUTH_USER, null)?.takeIf { it.isNotBlank() }
        val pageId = prefs.getString(KEY_PAGE_ID, null)?.takeIf { it.isNotBlank() }
        val visitorData = prefs.getString(KEY_VISITOR_DATA, null)?.takeIf { it.isNotBlank() }
        return UserAccount(
            name = name,
            email = email,
            avatarUrl = avatarUrl,
            cookie = cookie,
            authUser = authUser,
            pageId = pageId,
            visitorData = visitorData
        )
    }

    fun saveAccount(
        name: String,
        email: String,
        avatarUrl: String,
        cookie: String,
        authUser: String? = getAuthUser(),
        pageId: String? = getPageId(),
        visitorData: String? = getVisitorData()
    ) {
        val cleanAuthUser = authUser?.takeIf { it.isNotBlank() }
        val cleanPageId = pageId?.takeIf { it.isNotBlank() }
        val cleanVisitorData = visitorData?.takeIf { it.isNotBlank() }
        prefs.edit()
            .putString(KEY_NAME, name)
            .putString(KEY_EMAIL, email)
            .putString(KEY_AVATAR_URL, avatarUrl)
            .putString(KEY_COOKIE, cookie)
            .putBoolean(KEY_NEEDS_RELOGIN, false)
            .apply {
                if (cleanAuthUser != null) putString(KEY_AUTH_USER, cleanAuthUser) else remove(KEY_AUTH_USER)
                if (cleanPageId != null) putString(KEY_PAGE_ID, cleanPageId) else remove(KEY_PAGE_ID)
                if (cleanVisitorData != null) putString(KEY_VISITOR_DATA, cleanVisitorData) else remove(KEY_VISITOR_DATA)
            }
            .apply()

        _needsRelogin.value = false
        transientCookiePauseUntilMs = 0L
        authRejectionTracker.reset()
        _accountState.value = UserAccount(
            name = name,
            email = email,
            avatarUrl = avatarUrl,
            cookie = cookie,
            authUser = cleanAuthUser,
            pageId = cleanPageId,
            visitorData = cleanVisitorData
        )
        notifySessionListeners()
    }

    /**
     * Re-queries YouTube Music account menu using the authenticated SAPISIDHASH header
     * and self-heals any missing or fallback account details (name, email, avatar).
     */
    suspend fun refreshAccountDetails(): Boolean = withContext(Dispatchers.IO) {
        val cookie = getCookie()?.takeIf { it.isNotBlank() } ?: return@withContext false
        val authHeader = getAuthHeaderForRawCookie(cookie) ?: run {
            markSessionExpired("cookie missing auth token")
            return@withContext false
        }

        try {
            val client = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build()

            val visitor = getVisitorData()?.takeIf { it.isNotBlank() }
            val jsonBody = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "WEB_REMIX")
                        put("clientVersion", com.varun.obsidian.core.music.MusicService.WEB_REMIX_CLIENT_VERSION)
                        put("hl", "en")
                        put("gl", "US")
                        if (visitor != null) put("visitorData", visitor)
                    })
                    put("user", JSONObject().apply {
                        put("lockedSafetyMode", false)
                    })
                    put("request", JSONObject().apply {
                        put("useSsl", true)
                    })
                })
            }

            val reqBuilder = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/account/account_menu?prettyPrint=false")
                .header("User-Agent", com.varun.obsidian.core.sources.YouTubeInnertubeResolver.WEB_USER_AGENT)
                .header("X-Origin", "https://music.youtube.com")
                .header("Origin", "https://music.youtube.com")
                .header("Referer", "https://music.youtube.com/")
                .header("X-YouTube-Client-Name", "67")
                .header("X-YouTube-Client-Version", com.varun.obsidian.core.music.MusicService.WEB_REMIX_CLIENT_VERSION)
                .header("Cookie", cookie)
                .header("Authorization", authHeader)
            getAuthUser()?.takeIf { it.isNotBlank() }?.let { reqBuilder.header("X-Goog-AuthUser", it) }
            getPageId()?.takeIf { it.isNotBlank() }?.let { reqBuilder.header("X-Goog-PageId", it) }
            visitor?.let { reqBuilder.header("X-Goog-Visitor-Id", it) }
            val request = reqBuilder
                .post(jsonBody.toString().toRequestBody("application/json".toMediaType()))
                .build()

            val (code, body) = client.newCall(request).execute().use { response ->
                response.code to response.body?.string().orEmpty()
            }
            if (code == 401 || code == 403) {
                recordCookieRejected("account_menu", cookie)
                return@withContext false
            }
            if (code in 200..299 && body.isNotBlank()) {
                val parsed = parseAccountMenuJson(body)
                if (parsed != null && parsed.name.isNotBlank()) {
                    saveAccount(
                        name = parsed.name,
                        email = parsed.email,
                        avatarUrl = parsed.avatarUrl,
                        cookie = cookie
                    )
                    ObsidianLog.d("UserAccountManager", "Successfully refreshed account for: ${parsed.name}")
                    return@withContext true
                }
                // HTTP 200 JSON without activeAccountHeaderRenderer means the server treated the session as signed out.
                if (runCatching { JSONObject(body) }.isSuccess) {
                    markSessionExpired("account check signed out")
                }
            }
        } catch (e: Exception) {
            ObsidianLog.w("UserAccountManager", "Failed to refresh account details: ${e.message}")
        }
        false
    }

    fun signOut() {
        prefs.edit().clear().apply()
        _needsRelogin.value = false
        transientCookiePauseUntilMs = 0L
        authRejectionTracker.reset()
        _accountState.value = null
        notifySessionListeners()
        try {
            val cookieManager = CookieManager.getInstance()
            cookieManager.removeAllCookies(null)
            cookieManager.flush()
        } catch (_: Exception) {}
    }

    /**
     * Tracks cookie auth rejections across cookie-supporting Innertube clients and MusicService
     * within a short window, expiring the session only once 2+ rejections confirm the cookie is stale.
     */
    internal class CookieAuthRejectionTracker(
        private val windowMs: Long = AUTH_REJECTION_WINDOW_MS,
        private val threshold: Int = AUTH_REJECTIONS_BEFORE_EXPIRY,
        private val clockMs: () -> Long = { System.currentTimeMillis() },
    ) {
        private var trackedCookieHash: Int = 0
        private val rejectedSources = LinkedHashMap<String, Long>()

        @Synchronized
        fun recordRejection(sourceKey: String, cookie: String): Boolean {
            val now = clockMs()
            val hash = cookie.hashCode()
            if (trackedCookieHash != hash) {
                trackedCookieHash = hash
                rejectedSources.clear()
            } else {
                rejectedSources.entries.removeIf { (_, ts) -> now - ts > windowMs }
            }
            rejectedSources[sourceKey] = now
            return rejectedSources.size >= threshold
        }

        @Synchronized
        fun recordSuccess(cookie: String) {
            if (trackedCookieHash == cookie.hashCode()) {
                rejectedSources.clear()
            }
        }

        @Synchronized
        fun reset() {
            trackedCookieHash = 0
            rejectedSources.clear()
        }
    }

    companion object {
        internal const val AUTH_REJECTION_WINDOW_MS = 60_000L
        internal const val AUTH_REJECTIONS_BEFORE_EXPIRY = 2
        private const val TRANSIENT_COOKIE_PAUSE_MS = 2 * 60_000L

        private const val KEY_NAME = "account_name"
        private const val KEY_EMAIL = "account_email"
        private const val KEY_AVATAR_URL = "account_avatar_url"
        private const val KEY_COOKIE = "account_cookie"
        private const val KEY_AUTH_USER = "account_auth_user"
        private const val KEY_PAGE_ID = "account_page_id"
        private const val KEY_VISITOR_DATA = "account_visitor_data"
        private const val KEY_NEEDS_RELOGIN = "account_needs_relogin"

        private val API_SID_NAMES = listOf("SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID")

        fun hasApiSid(cookieHeader: String): Boolean =
            cookieHeader.split(';').any { entry ->
                val name = entry.substringBefore('=').trim()
                val value = entry.substringAfter('=', "").trim()
                name in API_SID_NAMES && value.isNotEmpty()
            }

        fun extractSapisid(cookie: String): String? {
            val jar = cookie.split(';').associate {
                val key = it.substringBefore('=').trim()
                val value = it.substringAfter('=', "").trim()
                key to value
            }
            return API_SID_NAMES.firstNotNullOfOrNull { jar[it]?.takeIf { v -> v.isNotEmpty() } }
        }

        fun generateSapisidHash(sapisid: String, origin: String = "https://music.youtube.com"): String {
            val timestamp = System.currentTimeMillis() / 1000
            val digest = MessageDigest.getInstance("SHA-1")
                .digest("$timestamp $sapisid $origin".toByteArray())
                .joinToString("") { "%02x".format(it) }
            return "SAPISIDHASH ${timestamp}_$digest"
        }

        fun parseAccountMenuJson(jsonStr: String): ParsedAccountInfo? {
            return try {
                if (jsonStr.isBlank()) return null
                val root = JSONObject(jsonStr)
                val header = findActiveAccountHeader(root) ?: return null
                val name = extractRunsText(header.optJSONObject("accountName"))
                if (name.isBlank()) return null
                val email = extractRunsText(header.optJSONObject("email"))
                    .ifBlank { header.optJSONObject("email")?.optString("simpleText", "").orEmpty() }
                    .ifBlank { extractRunsText(header.optJSONObject("channelHandle")) }
                    .ifBlank { header.optJSONObject("channelHandle")?.optString("simpleText", "").orEmpty() }
                val avatarUrl = extractThumbnail(header.optJSONObject("accountPhoto"))
                ParsedAccountInfo(name = name, email = email, avatarUrl = avatarUrl)
            } catch (e: Exception) {
                ObsidianLog.e("UserAccountManager", "Error parsing account menu JSON", e)
                null
            }
        }

        private fun findActiveAccountHeader(json: JSONObject): JSONObject? {
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key == "activeAccountHeaderRenderer") {
                    return json.optJSONObject(key)
                }
                val obj = json.optJSONObject(key)
                if (obj != null) {
                    val found = findActiveAccountHeader(obj)
                    if (found != null) return found
                }
                val arr = json.optJSONArray(key)
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i)
                        if (item != null) {
                            val found = findActiveAccountHeader(item)
                            if (found != null) return found
                        }
                    }
                }
            }
            return null
        }

        private fun extractRunsText(obj: JSONObject?): String {
            if (obj == null) return ""
            val runs = obj.optJSONArray("runs")
            if (runs != null && runs.length() > 0) {
                val sb = StringBuilder()
                for (i in 0 until runs.length()) {
                    sb.append(runs.optJSONObject(i)?.optString("text", "") ?: "")
                }
                val text = sb.toString().trim()
                if (text.isNotEmpty()) return text
            }
            return obj.optString("simpleText", "").trim()
        }

        private fun extractThumbnail(accountPhoto: JSONObject?): String {
            if (accountPhoto == null) return ""
            val thumbnails = accountPhoto.optJSONArray("thumbnails") ?: return ""
            var bestUrl = ""
            var maxWidth = 0
            for (i in 0 until thumbnails.length()) {
                val thumb = thumbnails.optJSONObject(i) ?: continue
                val url = thumb.optString("url", "")
                val width = thumb.optInt("width", 0)
                if (width >= maxWidth && url.isNotBlank()) {
                    maxWidth = width
                    bestUrl = url
                }
            }
            if (bestUrl.isBlank() && thumbnails.length() > 0) {
                bestUrl = thumbnails.optJSONObject(0)?.optString("url", "").orEmpty()
            }
            return if (bestUrl.startsWith("//")) "https:$bestUrl" else bestUrl
        }
    }
}
