package com.varun.obsidian.core.social.discord

import android.util.Log
import com.varun.obsidian.core.network.NetworkModule
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * Pure-Kotlin Discord Gateway v10 presence client authenticated strictly with an
 * official OAuth2 PKCE Bearer token (`openid sdk.social_layer_presence`).
 *
 * Pure-Kotlin Discord Gateway v10 Rich Presence client using OkHttp WebSocket.
 * - Direct Gateway v10 (`wss://gateway.discord.gg/?v=10&encoding=json`) with Bearer IDENTIFY/RESUME
 * - Heartbeat loop with jitter, reconnect/invalid-session handling, and close-code backoff
 * - External artwork resolution via `POST /api/v9/applications/{id}/external-assets` -> `mp:...`
 * - `OP_PRESENCE_UPDATE` (op 3) with `type=2` (Listening), `status_display_type=0` (Name),
 *   `application_id`, `timestamps`, `assets`, `buttons` + `metadata.button_urls`,
 *   `status="online"`, `afk=true`, and `since=nowMs`.
 *
 * Zero raw user tokens. Never logs tokens, song metadata, or artwork URLs.
 */
internal class DiscordGatewayPresence {
    private val worker = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "Obsidian-Discord-GW").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }

    private val httpClient: OkHttpClient by lazy {
        NetworkModule.sharedClient.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .pingInterval(0, TimeUnit.SECONDS)
            .build()
    }

    private val artworkCache = ConcurrentHashMap<String, String>()
    private val generation = AtomicLong(0L)

    // All mutable session state below is owned strictly by `worker`.
    private var webSocket: WebSocket? = null
    private var activeBearer: String? = null
    private var activeAccountId: String? = null
    private var sessionId: String? = null
    private var resumeGatewayUrl: String? = null
    private var sequence: Int? = null
    private var ready = false
    private var verifiedAccount = false
    private var connecting = false
    private var awaitingHeartbeatAck = false
    private var heartbeatFuture: ScheduledFuture<*>? = null
    private var connectTimeoutFuture: ScheduledFuture<*>? = null
    private var reconnectFuture: ScheduledFuture<*>? = null
    private var reconnectDelayMs = INITIAL_RECONNECT_DELAY_MS
    private var pendingSend: PendingUpdate? = null

    private class PendingUpdate(
        val gen: Long,
        val bearer: String,
        val expectedAccountId: String,
        val activity: DiscordLocalActivity,
        val onResult: (DiscordPresenceResult) -> Unit,
    )

    fun publishLinked(
        accessToken: String,
        expectedAccountId: String,
        activity: DiscordLocalActivity,
        onResult: (DiscordPresenceResult) -> Unit,
    ) {
        if (accessToken.isBlank() || expectedAccountId.isBlank()) {
            clear()
            onResult(DiscordPresenceResult.IDENTITY_MISMATCH)
            return
        }
        val gen = generation.incrementAndGet()
        worker.execute {
            if (gen != generation.get()) return@execute
            val update = PendingUpdate(gen, accessToken, expectedAccountId, activity, onResult)
            pendingSend = update

            val credentialsChanged = activeBearer != accessToken || activeAccountId != expectedAccountId
            if (credentialsChanged) {
                Log.i(TAG, "Credentials changed, resetting gateway session")
                resetSocketLocked(clearResume = true)
                activeBearer = accessToken
                activeAccountId = expectedAccountId
            }

            if (ready && webSocket != null) {
                flushPendingLocked()
            } else if (!connecting) {
                if (webSocket != null) {
                    Log.w(TAG, "Resetting stale gateway socket before reconnect")
                    resetSocketLocked(clearResume = false)
                }
                openSocketLocked()
            } else {
                Log.i(TAG, "Queued update while gateway connects (connecting=$connecting ready=$ready)")
            }
        }
    }

    fun clear() {
        val gen = generation.incrementAndGet()
        worker.execute {
            if (gen < generation.get()) return@execute
            pendingSend = null
            reconnectFuture?.cancel(false)
            reconnectFuture = null
            if (ready && webSocket != null) {
                val empty = JSONObject()
                    .put("op", OP_PRESENCE_UPDATE)
                    .put(
                        "d",
                        JSONObject()
                            .put("activities", JSONArray())
                            .put("afk", true)
                            .put("since", System.currentTimeMillis())
                            .put("status", "online")
                    )
                val sent = runCatching { webSocket?.send(empty.toString()) == true }.getOrDefault(false)
                Log.i(TAG, "Cleared presence activities sent=$sent")
            }
        }
    }

    fun close() {
        generation.incrementAndGet()
        worker.execute {
            pendingSend = null
            resetSocketLocked(clearResume = true)
            activeBearer = null
            activeAccountId = null
        }
    }

    private fun openSocketLocked() {
        val bearer = activeBearer ?: return
        val url = resumeGatewayUrl?.takeIf { it.startsWith("wss://") }
            ?.let { "${it.trimEnd('/')}/?v=10&encoding=json" }
            ?: GATEWAY_URL
        connecting = true
        ready = false
        reconnectFuture?.cancel(false)
        reconnectFuture = null
        connectTimeoutFuture?.cancel(false)
        connectTimeoutFuture = worker.schedule({
            if (!ready && connecting) {
                Log.w(TAG, "Gateway connect timeout after ${READY_TIMEOUT_MS}ms")
                val pending = pendingSend
                pendingSend = null
                resetSocketLocked(clearResume = false)
                pending?.let {
                    if (it.gen == generation.get()) it.onResult(DiscordPresenceResult.UPDATE_TIMEOUT)
                }
            }
        }, READY_TIMEOUT_MS, TimeUnit.MILLISECONDS)

        val currentBearer = bearer
        val request = Request.Builder().url(url).build()
        Log.i(TAG, "Opening gateway resume=${sessionId != null && sequence != null}")
        val ws = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                worker.execute {
                    if (this@DiscordGatewayPresence.webSocket !== webSocket) return@execute
                    Log.i(TAG, "Gateway WebSocket opened http=${response.code}")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                worker.execute {
                    if (this@DiscordGatewayPresence.webSocket !== webSocket) return@execute
                    handleFrameLocked(webSocket, currentBearer, text)
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                worker.execute {
                    if (this@DiscordGatewayPresence.webSocket !== webSocket) return@execute
                    handleDisconnectLocked(code, "closed")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                worker.execute {
                    if (this@DiscordGatewayPresence.webSocket !== webSocket) return@execute
                    Log.w(TAG, "Gateway failure type=${t.javaClass.simpleName} http=${response?.code ?: 0}")
                    handleDisconnectLocked(CODE_UNKNOWN, "failure")
                }
            }
        })
        webSocket = ws
    }

    private fun handleFrameLocked(ws: WebSocket, bearer: String, text: String) {
        val payload = runCatching { JSONObject(text) }.getOrNull() ?: return
        val op = payload.optInt("op", -1)
        if (!payload.isNull("s")) {
            sequence = payload.optInt("s")
        }
        when (op) {
            OP_HELLO -> {
                val intervalMs = payload.optJSONObject("d")?.optLong("heartbeat_interval", 41_250L)
                    ?.coerceAtLeast(5_000L) ?: 41_250L
                Log.i(TAG, "Gateway HELLO interval_ms=$intervalMs")
                startHeartbeatLocked(intervalMs)
                val sid = sessionId
                val seq = sequence
                val authToken = "Bearer $bearer"
                if (sid != null && seq != null) {
                    val resume = JSONObject()
                        .put("op", OP_RESUME)
                        .put(
                            "d",
                            JSONObject()
                                .put("token", authToken)
                                .put("session_id", sid)
                                .put("seq", seq)
                        )
                    ws.send(resume.toString())
                    Log.i(TAG, "Sent RESUME")
                } else {
                    val identify = JSONObject()
                        .put("op", OP_IDENTIFY)
                        .put(
                            "d",
                            JSONObject()
                                .put("token", authToken)
                                .put("intents", 0)
                                .put("compress", false)
                                .put(
                                    "properties",
                                    JSONObject()
                                        .put("os", "android")
                                        .put("browser", "Discord Android")
                                        .put("device", DiscordRpcPayloadBuilder.APPLICATION_ID)
                                )
                        )
                    ws.send(identify.toString())
                    Log.i(TAG, "Sent IDENTIFY")
                }
            }

            OP_DISPATCH -> {
                val event = payload.optString("t", "")
                when (event) {
                    "READY" -> {
                        val d = payload.optJSONObject("d")
                        sessionId = d?.optString("session_id")?.takeIf { it.isNotBlank() }
                        resumeGatewayUrl = d?.optString("resume_gateway_url")?.takeIf { it.isNotBlank() }
                        val userId = d?.optJSONObject("user")?.optString("id").orEmpty()
                        val expected = activeAccountId.orEmpty()
                        if (expected.isNotBlank() && userId.isNotBlank() && userId != expected) {
                            Log.w(TAG, "Gateway READY account mismatch")
                            val pending = pendingSend
                            pendingSend = null
                            resetSocketLocked(clearResume = true)
                            pending?.let {
                                if (it.gen == generation.get()) it.onResult(DiscordPresenceResult.IDENTITY_MISMATCH)
                            }
                            return
                        }
                        verifiedAccount = userId.isNotBlank() && userId == expected
                        ready = true
                        connecting = false
                        reconnectDelayMs = INITIAL_RECONNECT_DELAY_MS
                        connectTimeoutFuture?.cancel(false)
                        connectTimeoutFuture = null
                        Log.i(TAG, "Gateway READY account_match=$verifiedAccount has_resume=${resumeGatewayUrl != null}")
                        flushPendingLocked()
                    }

                    "RESUMED" -> {
                        ready = true
                        connecting = false
                        reconnectDelayMs = INITIAL_RECONNECT_DELAY_MS
                        connectTimeoutFuture?.cancel(false)
                        connectTimeoutFuture = null
                        Log.i(TAG, "Gateway RESUMED account_match=$verifiedAccount")
                        flushPendingLocked()
                    }
                }
            }

            OP_HEARTBEAT -> sendHeartbeatNowLocked()

            OP_HEARTBEAT_ACK -> {
                awaitingHeartbeatAck = false
            }

            OP_RECONNECT -> {
                Log.i(TAG, "Gateway requested RECONNECT")
                resetSocketLocked(clearResume = false)
                scheduleReconnectLocked(250L)
            }

            OP_INVALID_SESSION -> {
                val resumable = payload.optBoolean("d", false)
                Log.w(TAG, "Gateway INVALID_SESSION resumable=$resumable")
                resetSocketLocked(clearResume = !resumable)
                scheduleReconnectLocked(Random.nextLong(1_000L, 4_000L))
            }
        }
    }

    private fun handleDisconnectLocked(code: Int, source: String) {
        Log.w(TAG, "Gateway disconnected source=$source code=$code")
        val hadPending = pendingSend
        pendingSend = null
        val fatal = code in FATAL_CLOSE_CODES
        val authFailed = code == CLOSE_AUTHENTICATION_FAILED
        resetSocketLocked(clearResume = authFailed || fatal || code == 4007 || code == 4009)
        if (authFailed) {
            hadPending?.let {
                if (it.gen == generation.get()) it.onResult(DiscordPresenceResult.IDENTITY_MISMATCH)
            }
            return
        }
        if (fatal) {
            hadPending?.let {
                if (it.gen == generation.get()) it.onResult(DiscordPresenceResult.UPDATE_REJECTED)
            }
            return
        }
        hadPending?.let {
            if (it.gen == generation.get()) it.onResult(DiscordPresenceResult.UPDATE_TIMEOUT)
        }
        if (activeBearer != null) {
            val delay = reconnectDelayMs
            reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(MAX_RECONNECT_DELAY_MS)
            scheduleReconnectLocked(delay)
        }
    }

    private fun scheduleReconnectLocked(delayMs: Long) {
        if (reconnectFuture?.isDone == false || activeBearer == null) return
        reconnectFuture = worker.schedule({
            reconnectFuture = null
            if (activeBearer != null && webSocket == null && !connecting) {
                openSocketLocked()
            }
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun startHeartbeatLocked(intervalMs: Long) {
        heartbeatFuture?.cancel(false)
        val initialDelay = (intervalMs * Random.nextDouble(0.1, 0.9)).toLong()
        heartbeatFuture = worker.scheduleAtFixedRate({
            sendHeartbeatLocked()
        }, initialDelay, intervalMs, TimeUnit.MILLISECONDS)
    }

    private fun sendHeartbeatLocked() {
        val ws = webSocket ?: return
        if (awaitingHeartbeatAck) {
            Log.w(TAG, "Gateway heartbeat ACK timed out; reconnecting")
            resetSocketLocked(clearResume = false)
            scheduleReconnectLocked(250L)
            return
        }
        val sent = sendHeartbeatNowLocked(ws)
        if (sent) {
            awaitingHeartbeatAck = true
        } else {
            Log.w(TAG, "Gateway heartbeat send failed; reconnecting")
            resetSocketLocked(clearResume = false)
            scheduleReconnectLocked(INITIAL_RECONNECT_DELAY_MS)
        }
    }

    private fun sendHeartbeatNowLocked(ws: WebSocket? = webSocket): Boolean {
        val socket = ws ?: return false
        val seq = sequence
        val hb = JSONObject()
            .put("op", OP_HEARTBEAT)
            .put("d", if (seq != null) seq else JSONObject.NULL)
        return runCatching { socket.send(hb.toString()) }.getOrDefault(false)
    }

    private fun flushPendingLocked() {
        val update = pendingSend ?: return
        val ws = webSocket ?: return
        if (!ready) return
        pendingSend = null
        if (update.gen != generation.get()) return

        // Resolve external artwork URLs to Discord's `mp:...` proxy path.
        val resolvedImage = update.activity.artwork?.takeIf { it.isNotBlank() }?.let { rawUrl ->
            resolveExternalAsset(rawUrl, update.bearer)
        }
        val resolvedSmallImage = resolveExternalAsset(APP_ICON_URL, update.bearer)

        val nowMs = System.currentTimeMillis()
        val activity = JSONObject()
            .put("name", DiscordRpcPayloadBuilder.APP_NAME)
            .put("type", DiscordRpcPayloadBuilder.ACTIVITY_TYPE_LISTENING)
            .put("status_display_type", STATUS_DISPLAY_NAME)
            .put("application_id", DiscordRpcPayloadBuilder.APPLICATION_ID)
            .put("details", update.activity.title)
            .put("state", update.activity.artist)

        if (update.activity.startMs > 0L) {
            val timestamps = JSONObject().put("start", update.activity.startMs)
            if (update.activity.endMs > update.activity.startMs) {
                timestamps.put("end", update.activity.endMs)
            }
            activity.put("timestamps", timestamps)
        }

        val largeText = update.activity.qualityLabel.trim()
            .ifBlank { update.activity.artworkText.orEmpty() }
            .takeIf { it.isNotBlank() }
            ?.let { DiscordRpcPayloadBuilder.clampPresenceField(it) }
        if (!resolvedImage.isNullOrBlank() || !resolvedSmallImage.isNullOrBlank() || !largeText.isNullOrBlank()) {
            val assets = JSONObject()
            if (!resolvedImage.isNullOrBlank()) {
                assets.put("large_image", resolvedImage)
            }
            if (!largeText.isNullOrBlank()) {
                assets.put("large_text", largeText)
            }
            if (!resolvedSmallImage.isNullOrBlank()) {
                assets.put("small_image", resolvedSmallImage)
                assets.put("small_text", DiscordRpcPayloadBuilder.APP_NAME)
            }
            activity.put("assets", assets)
        }

        val buttonLabels = JSONArray()
        val buttonUrls = JSONArray()
        if (!update.activity.buttonUrl.isNullOrBlank()) {
            buttonLabels.put("Listen on Obsidian")
            buttonUrls.put(update.activity.buttonUrl)
            buttonLabels.put("Get Obsidian Music")
            buttonUrls.put(DiscordRpcPayloadBuilder.APP_WEBSITE_URL)
        }
        if (buttonLabels.length() > 0) {
            activity.put("buttons", buttonLabels)
            activity.put("metadata", JSONObject().put("button_urls", buttonUrls))
        }

        val frame = JSONObject()
            .put("op", OP_PRESENCE_UPDATE)
            .put(
                "d",
                JSONObject()
                    .put("activities", JSONArray().put(activity))
                    .put("afk", true)
                    .put("since", nowMs)
                    .put("status", "online")
            )

        val sent = runCatching { ws.send(frame.toString()) }.getOrDefault(false)
        Log.i(
            TAG,
            "PRESENCE_UPDATE sent=$sent has_art=${!resolvedImage.isNullOrBlank()} " +
                "small_art=${!resolvedSmallImage.isNullOrBlank()} " +
                "art_proxied=${resolvedImage?.startsWith("mp:") == true} " +
                "has_ts=${update.activity.startMs > 0L} has_btn=${!update.activity.buttonUrl.isNullOrBlank()}"
        )
        if (update.gen == generation.get()) {
            update.onResult(
                when {
                    !sent -> DiscordPresenceResult.UPDATE_REJECTED
                    verifiedAccount -> DiscordPresenceResult.LINKED_ECHOED
                    else -> DiscordPresenceResult.LINKED_ACCEPTED_NO_ECHO
                }
            )
        }
    }

    private fun resolveExternalAsset(url: String, bearer: String): String? {
        artworkCache[url]?.let { return it }
        return try {
            val body = JSONObject().put("urls", JSONArray().put(url)).toString()
                .toRequestBody(JSON_MEDIA_TYPE)
            val request = Request.Builder()
                .url("https://discord.com/api/v9/applications/${DiscordRpcPayloadBuilder.APPLICATION_ID}/external-assets")
                .header("Authorization", "Bearer $bearer")
                .header("User-Agent", DISCORD_USER_AGENT)
                .post(body)
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.w(TAG, "external-assets http=${response.code}")
                    return null
                }
                val arr = JSONArray(response.body?.string().orEmpty())
                val rawPath = arr.optJSONObject(0)?.optString("external_asset_path").orEmpty()
                val resolved = DiscordRpcPayloadBuilder.normalizeExternalAssetPath(rawPath)
                if (resolved != null) {
                    Log.i(TAG, "external-assets resolved=mp")
                    artworkCache[url] = resolved
                    resolved
                } else {
                    Log.w(TAG, "external-assets empty_path")
                    null
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "external-assets error=${e.javaClass.simpleName}")
            null
        }
    }

    private fun resetSocketLocked(clearResume: Boolean) {
        heartbeatFuture?.cancel(false)
        heartbeatFuture = null
        connectTimeoutFuture?.cancel(false)
        connectTimeoutFuture = null
        reconnectFuture?.cancel(false)
        reconnectFuture = null
        val ws = webSocket
        webSocket = null
        if (ws != null) {
            runCatching { ws.close(1000, "reset") }
        }
        ready = false
        connecting = false
        awaitingHeartbeatAck = false
        if (clearResume) {
            verifiedAccount = false
            sessionId = null
            resumeGatewayUrl = null
            sequence = null
        }
    }

    companion object {
        private const val TAG = "ObsidianDiscordGW"
        private const val GATEWAY_URL = "wss://gateway.discord.gg/?v=10&encoding=json"
        private const val DISCORD_USER_AGENT = "Discord-Android/314013;RNA"
        private const val APP_ICON_URL = "https://raw.githubusercontent.com/Varun7009/Obsidian-Music/main/Preview/obsidian.png"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private const val OP_DISPATCH = 0
        private const val OP_HEARTBEAT = 1
        private const val OP_IDENTIFY = 2
        private const val OP_PRESENCE_UPDATE = 3
        private const val OP_RESUME = 6
        private const val OP_RECONNECT = 7
        private const val OP_INVALID_SESSION = 9
        private const val OP_HELLO = 10
        private const val OP_HEARTBEAT_ACK = 11

        private const val STATUS_DISPLAY_NAME = 0
        private const val CLOSE_AUTHENTICATION_FAILED = 4004
        private val FATAL_CLOSE_CODES = setOf(4010, 4011, 4012, 4013, 4014)
        private const val CODE_UNKNOWN = -1

        private const val READY_TIMEOUT_MS = 20_000L
        private const val INITIAL_RECONNECT_DELAY_MS = 1_500L
        private const val MAX_RECONNECT_DELAY_MS = 60_000L
    }
}
