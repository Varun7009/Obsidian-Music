package com.varun.obsidian.core.social.discord

import android.content.Context
import android.content.Intent
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import com.varun.obsidian.core.network.NetworkModule
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Small test seam: production uses the official SDK exclusively. */
internal interface DiscordPresenceTransport {
    val supported: Boolean
    fun publish(activity: DiscordLocalActivity, result: (DiscordPresenceResult) -> Unit)
    fun publishLinked(accessToken: String, expectedAccountId: String, activity: DiscordLocalActivity, result: (DiscordPresenceResult) -> Unit)
    fun clear()
    fun close() = Unit
}

internal interface DiscordSessionStore {
    val account: StateFlow<DiscordAccount?>
    val config: StateFlow<DiscordRpcConfig>
    fun savePendingPkce(pair: DiscordPkcePair)
    fun consumePendingPkce(state: String?): DiscordPkcePair?
    fun saveOAuthSession(tokens: DiscordOAuthTokens, account: DiscordAccount)
    fun updateConfig(transform: (DiscordRpcConfig) -> DiscordRpcConfig)
    fun clearSession()
    fun getTokens(): DiscordOAuthTokens?
    fun updateTokens(tokens: DiscordOAuthTokens)
    val recoveryMessage: String?
}

private class AndroidDiscordSessionStore(private val delegate: DiscordRpcStore) : DiscordSessionStore {
    override val account get() = delegate.account
    override val config get() = delegate.config
    override fun savePendingPkce(pair: DiscordPkcePair) = delegate.savePendingPkce(pair)
    override fun consumePendingPkce(state: String?) = delegate.consumePendingPkce(state)
    override fun saveOAuthSession(tokens: DiscordOAuthTokens, account: DiscordAccount) =
        delegate.saveOAuthSession(tokens, account, enableByDefault = false)
    override fun updateConfig(transform: (DiscordRpcConfig) -> DiscordRpcConfig) = delegate.updateConfig(transform)
    override fun clearSession() = delegate.clearSession()
    override fun getTokens() = delegate.getTokens()
    override fun updateTokens(tokens: DiscordOAuthTokens) = delegate.updateTokens(tokens)
    override val recoveryMessage get() = delegate.recoveryMessage
}

private class AndroidDiscordPresenceTransport(context: Context) : DiscordPresenceTransport {
    private val native = DiscordLocalPresence(context)
    private val gateway = DiscordGatewayPresence()
    override val supported get() = native.supported
    override fun publish(activity: DiscordLocalActivity, result: (DiscordPresenceResult) -> Unit) = native.publish(
        title = activity.title,
        artist = activity.artist,
        artwork = activity.artwork,
        artworkText = activity.artworkText,
        startMs = activity.startMs,
        endMs = activity.endMs,
        buttonUrl = activity.buttonUrl,
        onResult = result,
    )
    override fun publishLinked(accessToken: String, expectedAccountId: String, activity: DiscordLocalActivity, result: (DiscordPresenceResult) -> Unit) =
        gateway.publishLinked(accessToken, expectedAccountId, activity, result)
    override fun clear() {
        gateway.clear()
        native.clear()
    }
    override fun close() {
        gateway.close()
        native.clear()
    }
}

/**
 * Discord OAuth2 (PKCE) identity and explicitly opted-in official SDK presence.
 * No raw Discord tokens or undocumented transports.
 */
@Singleton
class DiscordRpcManager internal constructor(
    private val store: DiscordSessionStore,
    private val localPresence: DiscordPresenceTransport,
    private val scope: CoroutineScope,
) {
    @Inject constructor(store: DiscordRpcStore, @ApplicationContext context: Context) : this(
        AndroidDiscordSessionStore(store),
        AndroidDiscordPresenceTransport(context),
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
    )

    private val apiClient: OkHttpClient by lazy {
        NetworkModule.sharedClient.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private val _connectionState = MutableStateFlow<DiscordConnectionState>(
        store.recoveryMessage?.let { DiscordConnectionState.Error(it, authExpired = true) }
            ?: DiscordConnectionState.Disconnected
    )
    val connectionState: StateFlow<DiscordConnectionState> = _connectionState.asStateFlow()

    private val _nowPlaying = MutableStateFlow<DiscordNowPlaying?>(null)
    val nowPlaying: StateFlow<DiscordNowPlaying?> = _nowPlaying.asStateFlow()

    private val _authMessages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val authMessages: SharedFlow<String> = _authMessages.asSharedFlow()

    val account: StateFlow<DiscordAccount?> get() = store.account
    val config: StateFlow<DiscordRpcConfig> get() = store.config

    // Manager callbacks and playback events share this monitor; the SDK owns its
    // native worker. A generation makes late callbacks harmless after clearing.
    private var presenceGeneration = 0L
    private var authGeneration = 0L
    private var authenticating = false
    private var presenceAttempted = false
    private var lastPublished: DiscordLocalActivity? = null
    private var lastPublishedAtMs = 0L
    private var pendingActivity: DiscordLocalActivity? = null
    private var presencePushJob: Job? = null
    private var keepAliveJob: Job? = null

    private var cachedTokens: DiscordOAuthTokens? = store.getTokens()
    private var refreshJob: Job? = null

    val sdkSupported: Boolean get() = localPresence.supported
    val hasLinkedGrant: Boolean
        @Synchronized get() = cachedTokens?.let {
            DiscordRpcPayloadBuilder.hasLinkedPresenceGrant(it.scope)
        } == true
    val hasPresencePermission: Boolean
        get() = sdkSupported && (!store.config.value.linkedAccount || hasLinkedGrant)

    @Synchronized fun selectLinkedAccount(linked: Boolean) {
        if (store.config.value.linkedAccount == linked) return
        authGeneration++
        authenticating = false
        store.consumePendingPkce(null)
        store.updateConfig { it.copy(linkedAccount = linked, enabled = false) }
        clearPresenceLocked()
    }

    val isConfiguredAndEnabled: Boolean
        get() = store.config.value.enabled && store.account.value != null && hasPresencePermission

    /** Launches Discord's official OAuth2 PKCE authorization page in the user's browser. */
    @Synchronized fun startOAuthLogin(context: Context, linkedGrant: Boolean = false): Boolean {
        authGeneration++
        authenticating = true
        store.updateConfig { it.copy(enabled = false) }
        clearPresenceLocked()
        val pkce = DiscordRpcPayloadBuilder.generatePkcePair(linkedGrant)
        try {
            store.savePendingPkce(pkce)
        } catch (_: DiscordSecureStorageException) {
            authenticating = false
            _connectionState.value = DiscordConnectionState.Error("Secure Discord storage unavailable. Unlock your device and retry.")
            return false
        }
        val url = DiscordRpcPayloadBuilder.buildOAuthAuthorizeUrl(pkce.state, pkce.codeChallenge, pkce.scopes)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            _connectionState.value = DiscordConnectionState.WaitingForBrowser
            true
        }.onFailure { err ->
            ObsidianLog.w(TAG, "Failed to launch Discord OAuth browser")
            authenticating = false
            _connectionState.value = DiscordConnectionState.Error("Couldn't open browser for Discord sign-in.")
        }.getOrDefault(false)
    }

    /** Handles `discord-1557456005737226270:/authorize/callback?code=...&state=...` from MainActivity. */
    @Synchronized fun handleOAuthCallback(uri: Uri?): Boolean {
        if (uri == null) return false
        if (!DiscordRpcPayloadBuilder.isMatchingRedirect(uri.scheme, uri.path)) return false

        val pkce = store.consumePendingPkce(uri.getQueryParameter("state")) ?: return true
        val error = uri.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            val friendly = if (error == "access_denied") "Discord authorization was cancelled."
                else "Discord authorization failed. Try again."
            authenticating = false
            _connectionState.value = DiscordConnectionState.Error(friendly)
            _authMessages.tryEmit(friendly)
            return true
        }

        val code = uri.getQueryParameter("code")?.takeIf { it.isNotBlank() }
        if (code == null) {
            authenticating = false
            _connectionState.value = DiscordConnectionState.Error("Discord authorization returned no code. Please try again.")
            return true
        }

        authenticating = true
        _connectionState.value = DiscordConnectionState.Connecting
        val generation = ++authGeneration
        scope.launch {
            exchangeCodeForSession(code, pkce, generation)
        }
        return true
    }

    private fun exchangeCodeForSession(code: String, pkce: DiscordPkcePair, generation: Long) {
        val result = runCatching {
            val form = FormBody.Builder()
                .add("client_id", DiscordRpcPayloadBuilder.APPLICATION_ID)
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("redirect_uri", DiscordRpcPayloadBuilder.REDIRECT_URI)
                .add("code_verifier", pkce.codeVerifier)
                .build()
            val req = Request.Builder()
                .url(DiscordRpcPayloadBuilder.OAUTH_TOKEN_URL)
                .post(form)
                .build()
            val tokens = apiClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("Discord token exchange failed (HTTP " + resp.code + ").")
                }
                parseTokenResponse(body, previousRefresh = "", previousScope = if (pkce.scopes == DiscordRpcPayloadBuilder.OAUTH_SCOPES) pkce.scopes else "")
            }
            if (pkce.scopes == DiscordRpcPayloadBuilder.LINKED_SCOPES &&
                !DiscordRpcPayloadBuilder.hasLinkedPresenceGrant(tokens.scope))
                error("Discord did not grant linked-account presence. Sharing remains disabled.")
            val account = fetchUserProfile(tokens.accessToken)
            Pair(tokens, account)
        }
        synchronized(this) {
            if (generation != authGeneration) return
            authenticating = false
            result.mapCatching { (tokens, acc) ->
                val isLinkedGrant = pkce.scopes == DiscordRpcPayloadBuilder.LINKED_SCOPES
                val requiredAccount = if (isLinkedGrant) store.account.value?.userId else null
                if (requiredAccount != null && requiredAccount != acc.userId)
                    error("Discord returned a different account. Sign out first to change accounts.")
                clearPresenceLocked()
                store.saveOAuthSession(tokens, acc)
                cachedTokens = tokens
                val canAutoEnable = isLinkedGrant &&
                    localPresence.supported &&
                    DiscordRpcPayloadBuilder.hasLinkedPresenceGrant(tokens.scope)
                if (canAutoEnable) {
                    store.updateConfig { it.copy(linkedAccount = true, enabled = true) }
                } else if (isLinkedGrant) {
                    store.updateConfig { it.copy(linkedAccount = true) }
                }
                Pair(acc, canAutoEnable)
            }.onSuccess { (acc, autoEnabled) ->
                if (autoEnabled) {
                    schedulePresencePushLocked(force = true)
                    _authMessages.tryEmit("Connected Discord as ${acc.displayName}. Rich Presence is on.")
                } else {
                    _connectionState.value = DiscordConnectionState.Disconnected
                    _authMessages.tryEmit("Connected Discord as ${acc.displayName}. Turn sharing on when ready.")
                }
            }.onFailure { err ->
                val msg = when (err) {
                    is DiscordSecureStorageException -> "Secure Discord session storage unavailable. Unlock your device and retry."
                    is IllegalStateException -> err.message ?: "Couldn't complete Discord authorization."
                    else -> "Couldn't complete Discord authorization. Check your connection and retry."
                }
                _connectionState.value = DiscordConnectionState.Error(msg)
                _authMessages.tryEmit(msg)
            }
        }
    }

    private fun parseTokenResponse(body: String, previousRefresh: String, previousScope: String): DiscordOAuthTokens {
        val json = JSONObject(body)
        val accessToken = json.optString("access_token", "")
        if (accessToken.isBlank()) error("Discord returned an empty access token.")
        val refreshToken = json.optString("refresh_token", "").ifBlank { previousRefresh }
        val expiresInSec = json.optLong("expires_in", 604_800L).coerceAtLeast(60L)
        val scope = json.optString("scope", previousScope)
        return DiscordOAuthTokens(
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresAtMs = System.currentTimeMillis() + expiresInSec * 1_000L,
            scope = scope,
        )
    }

    private fun fetchUserProfile(accessToken: String): DiscordAccount {
        val req = Request.Builder()
            .url(DiscordRpcPayloadBuilder.USERS_ME_URL)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        return apiClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("Could not load Discord profile (HTTP ${resp.code}).")
            }
            val json = JSONObject(body)
            val userId = json.optString("id", "")
            val username = json.optString("username", "")
            if (userId.isBlank() || username.isBlank()) {
                error("Unexpected profile response from Discord.")
            }
            val globalName = json.optString("global_name", "").takeUnless { it == "null" }.orEmpty()
            val avatarHash = json.optString("avatar", "").takeUnless { it == "null" }.orEmpty()
            DiscordAccount(
                userId = userId,
                username = username,
                globalName = globalName,
                avatarUrl = DiscordRpcPayloadBuilder.buildAvatarUrl(userId, avatarHash),
            )
        }
    }

    @Synchronized fun disconnectAndLogout() {
        authGeneration++
        authenticating = false
        cachedTokens = null
        store.clearSession()
        clearPresenceLocked()
        localPresence.close()
    }

    @Synchronized fun setEnabled(enabled: Boolean) {
        if (enabled && (authenticating || store.account.value == null || !hasPresencePermission)) {
            _connectionState.value = DiscordConnectionState.Error(
                if (store.config.value.linkedAccount && !hasLinkedGrant) "Authorize linked-account Rich Presence before enabling it." else "Rich Presence requires a connected account and a compatible Discord SDK on this device."
            )
            return
        }
        store.updateConfig { it.copy(enabled = enabled) }
        if (enabled) {
            schedulePresencePushLocked(force = true)
        } else {
            clearPresenceLocked()
        }
    }

    @Synchronized fun updateDisplayConfig(transform: (DiscordRpcConfig) -> DiscordRpcConfig) {
        store.updateConfig { before -> transform(before).copy(linkedAccount = before.linkedAccount, enabled = before.enabled) }
        if (isConfiguredAndEnabled) schedulePresencePushLocked(force = true)
    }

    @Synchronized fun onHostActivityDestroyed() {
        if (!store.config.value.linkedAccount) clearPresenceLocked()
    }

    @Synchronized fun onNetworkChanged() {
        if (isConfiguredAndEnabled) schedulePresencePushLocked(force = true)
    }

    @Synchronized fun updateNowPlaying(track: DiscordNowPlaying) {
        _nowPlaying.value = track
        if (!isConfiguredAndEnabled) return
        if (!track.isPlaying && !store.config.value.showWhenPaused) {
            clearPresenceLocked()
            return
        }
        // No repeatedly cancelled debounce: frequent position events must
        // not starve publication. Deduplication happens before each send.
        schedulePresencePushLocked(force = false)
    }

    @Synchronized fun clearNowPlaying() {
        _nowPlaying.value = null
        clearPresenceLocked()
    }

    private fun clearPresenceLocked() {
        presenceGeneration++
        presencePushJob?.cancel()
        presencePushJob = null
        refreshJob?.cancel()
        refreshJob = null
        keepAliveJob?.cancel()
        keepAliveJob = null
        val hadActivity = presenceAttempted
        presenceAttempted = false
        lastPublished = null
        pendingActivity = null
        lastPublishedAtMs = 0L
        if (hadActivity) localPresence.clear()
        if (!authenticating) _connectionState.value = DiscordConnectionState.Disconnected
    }

    private fun schedulePresencePushLocked(force: Boolean) {
        if (!isConfiguredAndEnabled) return
        if (authenticating) return
        if (force) presencePushJob?.cancel()
        if (presencePushJob?.isActive == true) return
        presencePushJob = scope.launch {
            if (!force) delay(150L)
            synchronized(this@DiscordRpcManager) {
                if (!isActive) return@synchronized
                presencePushJob = null
                publishCurrentLocked(force)
            }
        }
        if (keepAliveJob?.isActive != true) {
            keepAliveJob = scope.launch {
                while (isActive) {
                    delay(RETRY_INTERVAL_MS)
                    synchronized(this@DiscordRpcManager) {
                        if (!isActive) return@synchronized
                        // Periodically retry after Discord restarts or becomes available;
                        // regular playback updates are otherwise deduplicated.
                        val elapsed = System.currentTimeMillis() - lastPublishedAtMs
                        if (elapsed >= REFRESH_INTERVAL_MS || lastPublished == null) {
                            publishCurrentLocked(force = true)
                        }
                    }
                }
            }
        }
    }

    private fun publishCurrentLocked(force: Boolean) {
        if (!isConfiguredAndEnabled || authenticating) return
        val cfg = store.config.value
        val track = _nowPlaying.value
        val now = System.currentTimeMillis()
        val activity = track?.let { DiscordLocalActivity.create(it, cfg, now) }
        if (activity == null) {
            clearPresenceLocked()
            return
        }
        val linked = cfg.linkedAccount
        val token = if (linked) cachedTokens else null
        val expectedAccountId = if (linked) store.account.value?.userId else null
        if (linked) {
            if (expectedAccountId.isNullOrBlank() || expectedAccountId.any { it !in '0'..'9' } ||
                expectedAccountId.toULongOrNull()?.let { it > 0UL } != true) {
                requireLinkedReauthorization("Linked Discord account identity could not be verified. Authorize again.")
                return
            }
            if (refreshJob?.isActive == true) return
            if (token == null || !DiscordRpcPayloadBuilder.hasLinkedPresenceGrant(token.scope)) {
                requireLinkedReauthorization("Authorize linked-account Rich Presence again.")
                return
            }
            if ((token.expiresAtMs - now < TOKEN_REFRESH_MARGIN_MS && token.refreshToken.isNotBlank()) ||
                token.expiresAtMs <= now) {
                refreshLinkedTokenLocked(token)
                return
            }
        }
        if (pendingActivity?.equivalentTo(activity) == true) return
        if (!force && lastPublished?.equivalentTo(activity) == true) return
        if (!force && lastPublished == null && pendingActivity == null &&
            _connectionState.value is DiscordConnectionState.Error &&
            now - lastPublishedAtMs < RETRY_INTERVAL_MS) return

        val generation = ++presenceGeneration
        presenceAttempted = true
        pendingActivity = activity
        lastPublishedAtMs = now
        val alreadyConnected = _connectionState.value is DiscordConnectionState.Connected ||
            _connectionState.value is DiscordConnectionState.LinkedEchoed ||
            _connectionState.value is DiscordConnectionState.AcceptedNoEcho
        if (!alreadyConnected) {
            _connectionState.value = DiscordConnectionState.Connecting
        }
        val result: (DiscordPresenceResult) -> Unit = { receipt ->
            synchronized(this) {
                if (generation != presenceGeneration || !isConfiguredAndEnabled) return@synchronized
                pendingActivity = null
                // A receipt from the wrong transport or account is not success.
                val nextState = when {
                    !linked && receipt == DiscordPresenceResult.LOCAL_ACCEPTED ->
                        DiscordConnectionState.Connected
                    linked && receipt == DiscordPresenceResult.LINKED_ECHOED ->
                        DiscordConnectionState.LinkedEchoed
                    linked && receipt == DiscordPresenceResult.LINKED_ACCEPTED_NO_ECHO ->
                        DiscordConnectionState.AcceptedNoEcho
                    else -> null
                }
                if (nextState != null) {
                    lastPublished = activity
                    _connectionState.value = nextState
                } else {
                    lastPublished = null
                    when (receipt) {
                        DiscordPresenceResult.IDENTITY_MISMATCH -> {
                            // Do not retry or switch to local sharing after the SDK reports a different identity.
                            cachedTokens = null
                            requireLinkedReauthorization("Discord SDK identity did not match Obsidian's linked application/account. Sharing paused. Reauthorize.")
                        }
                        else -> {
                            _connectionState.value = DiscordConnectionState.Error(
                                when (receipt) {
                                    DiscordPresenceResult.SDK_UNAVAILABLE ->
                                        if (linked) "Official Discord SDK unavailable. Check app build and network."
                                        else "Discord app unavailable. Install or update Discord and sign in."
                                    DiscordPresenceResult.UPDATE_TIMEOUT ->
                                        "Discord did not confirm the update in time. Retrying when available."
                                    DiscordPresenceResult.UPDATE_REJECTED ->
                                        "Discord rejected the update. Check authorization and Discord activity settings."
                                    else -> "Discord returned a receipt for an unexpected sharing mode."
                                }
                            )
                        }
                    }
                }
            }
        }
        if (linked && token != null && expectedAccountId != null)
            localPresence.publishLinked(token.accessToken, expectedAccountId, activity, result)
        else if (!linked) localPresence.publish(activity, result)
    }

    private fun requireLinkedReauthorization(message: String) {
        store.updateConfig { it.copy(enabled = false) }
        clearPresenceLocked()
        _connectionState.value = DiscordConnectionState.Error(message, authExpired = true)
    }

    private fun refreshLinkedTokenLocked(token: DiscordOAuthTokens) {
        if (refreshJob?.isActive == true) return
        if (token.refreshToken.isBlank()) {
            requireLinkedReauthorization("Discord authorization expired. Authorize again.")
            return
        }
        if (presenceAttempted) {
            presenceGeneration++
            localPresence.clear()
            presenceAttempted = false
            lastPublished = null
            pendingActivity = null
        }
        if (_connectionState.value is DiscordConnectionState.Error &&
            System.currentTimeMillis() - lastPublishedAtMs < RETRY_INTERVAL_MS) return
        lastPublishedAtMs = System.currentTimeMillis()
        _connectionState.value = DiscordConnectionState.Connecting
        val authVersion = authGeneration
        val presenceVersion = presenceGeneration
        val accountId = store.account.value?.userId
        refreshJob = scope.launch {
            val refreshed = runCatching {
                val form = FormBody.Builder()
                    .add("client_id", DiscordRpcPayloadBuilder.APPLICATION_ID)
                    .add("grant_type", "refresh_token")
                    .add("refresh_token", token.refreshToken)
                    .build()
                val request = Request.Builder().url(DiscordRpcPayloadBuilder.OAUTH_TOKEN_URL).post(form).build()
                val next = apiClient.newCall(request).execute().use { response ->
                    if (response.code == 400 || response.code == 401 || response.code == 403)
                        throw LinkedGrantExpired()
                    if (!response.isSuccessful) error("Discord token refresh failed")
                    parseTokenResponse(response.body?.string().orEmpty(), token.refreshToken, token.scope)
                }
                if (!DiscordRpcPayloadBuilder.hasLinkedPresenceGrant(next.scope) ||
                    fetchUserProfile(next.accessToken).userId != accountId) throw LinkedGrantExpired()
                next
            }
            synchronized(this@DiscordRpcManager) {
                if (!isActive || authVersion != authGeneration || presenceVersion != presenceGeneration ||
                    !store.config.value.linkedAccount || !store.config.value.enabled ||
                    store.account.value?.userId != accountId) return@synchronized
                refreshJob = null
                refreshed.mapCatching { next ->
                    store.updateTokens(next)
                    cachedTokens = next
                }.onSuccess {
                    publishCurrentLocked(force = true)
                }.onFailure { failure ->
                    when (failure) {
                        is LinkedGrantExpired -> {
                            cachedTokens = null
                            requireLinkedReauthorization("Linked Discord authorization expired or changed. Authorize again.")
                        }
                        is DiscordSecureStorageException ->
                            requireLinkedReauthorization("Secure Discord token storage unavailable. Authorize again.")
                        else -> _connectionState.value = DiscordConnectionState.Error("Couldn't refresh Discord authorization. Retrying when connected.")
                    }
                }
            }
        }
    }
    private class LinkedGrantExpired : IllegalStateException()

    companion object {
        private const val TAG = "DiscordRpcManager"
        private const val TOKEN_REFRESH_MARGIN_MS = 120_000L
        private const val RETRY_INTERVAL_MS = 15_000L
        private const val REFRESH_INTERVAL_MS = 60_000L
    }
}
