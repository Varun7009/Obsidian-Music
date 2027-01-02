package com.varun.obsidian.core.social.listentogether

import android.os.SystemClock
import com.varun.obsidian.core.network.NetworkModule
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val TAG = "ListenTogetherClient"

sealed interface ListenTogetherEvent {
    data class Connected(
        val serverVersion: String,
        val compressionEnabled: Boolean,
        val resumed: Boolean,
    ) : ListenTogetherEvent

    data class Message(
        val type: String,
        val payload: Any?,
    ) : ListenTogetherEvent

    data object ClockReady : ListenTogetherEvent

    data class Disconnected(
        val reason: String?,
        val willRetry: Boolean,
    ) : ListenTogetherEvent
}

private sealed interface SocketSignal {
    data object Opened : SocketSignal
    data class Binary(val bytes: ByteArray) : SocketSignal
    data class Closed(val reason: String?) : SocketSignal
    data class Failure(val message: String?) : SocketSignal
}

/**
 * OkHttp WebSocket transport for Obsidian Music Listen Together rooms (proto3 + gzip envelopes).
 */
class ListenTogetherClient(
    private val clientVersion: String,
    private val userAgent: String,
    private val serverUrl: () -> String = { ListenTogetherPrefs.DEFAULT_SERVER_URL },
    private val elapsedRealtime: () -> Long = { SystemClock.elapsedRealtime() },
    dispatcher: CoroutineContext = Dispatchers.IO,
    baseHttpClient: OkHttpClient? = null,
) : CoroutineScope {
    override val coroutineContext: CoroutineContext = SupervisorJob() + dispatcher

    private val httpClient: OkHttpClient by lazy {
        (baseHttpClient ?: NetworkModule.sharedClient).newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS) // Required for persistent WebSockets
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(0, TimeUnit.SECONDS) // App-level protobuf PING drives ServerClock
            .build()
    }

    private val serverClock = ServerClock(elapsedRealtime)

    private val _events = MutableSharedFlow<ListenTogetherEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<ListenTogetherEvent> = _events.asSharedFlow()

    @Volatile
    private var codec = MessageCodec(compressionEnabled = true)

    @Volatile
    private var socket: WebSocket? = null

    @Volatile
    private var handshake: CompletableDeferred<ServerCapabilities>? = null

    @Volatile
    private var handshakeDone = false

    @Volatile
    private var sessionToken: String? = null

    private var connectionJob: Job? = null
    private var pingSequence = 0L
    private var reconnectDelay: Duration = INITIAL_RECONNECT_DELAY
    private var reconnectAttempts = 0

    @Volatile
    private var fatal = false

    @Volatile
    private var userDisconnected = false

    val isConnected: Boolean
        get() = socket != null && handshakeDone

    fun serverNow(): Long? = serverClock.now()

    fun positionAt(
        position: Long,
        effectiveAtServerTime: Long?,
        isPlaying: Boolean,
    ): Long = serverClock.positionAt(position, effectiveAtServerTime, isPlaying)

    fun connect() {
        userDisconnected = false
        reconnectAttempts = 0
        reconnectDelay = INITIAL_RECONNECT_DELAY
        fatal = false
        startConnection()
    }

    private fun startConnection() {
        if (connectionJob?.isActive == true) {
            return
        }
        connectionJob = launch {
            try {
                openAndRun()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ObsidianLog.w(TAG, "Connection error: ${ObsidianLog.describe(e)}")
                if (!userDisconnected) {
                    scheduleReconnect(e.message)
                }
                return@launch
            }
            if (!userDisconnected) {
                scheduleReconnect(null)
            }
        }
    }

    fun send(msgType: String, payload: Any? = null): Boolean {
        val live = socket ?: return false
        return runCatching {
            val bytes = codec.encode(msgType, payload)
            live.send(bytes.toByteString())
        }.getOrElse { e ->
            ObsidianLog.w(TAG, "Send failed for $msgType: ${ObsidianLog.describe(e)}")
            false
        }
    }

    fun disconnect() {
        userDisconnected = true
        sessionToken = null
        reconnectAttempts = 0
        handshakeDone = false
        connectionJob?.cancel()
        connectionJob = null
        val live = socket
        socket = null
        handshake = null
        runCatching { live?.close(1000, "User disconnected") }
    }

    fun release() {
        disconnect()
        cancel()
    }

    private suspend fun openAndRun() {
        val url = serverUrl().trim().ifBlank { ListenTogetherPrefs.DEFAULT_SERVER_URL }
        ObsidianLog.i(TAG, "Connecting to Listen Together server: $url")

        val signals = Channel<SocketSignal>(Channel.UNLIMITED)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .build()

        serverClock.reset()
        codec = MessageCodec(compressionEnabled = true)
        handshakeDone = false
        val pendingHandshake = CompletableDeferred<ServerCapabilities>()
        handshake = pendingHandshake

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                signals.trySend(SocketSignal.Opened)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                signals.trySend(SocketSignal.Binary(bytes.toByteArray()))
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                signals.trySend(SocketSignal.Closed(reason.ifBlank { null }))
                signals.close()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val detail = response?.let { "HTTP ${it.code}: ${it.message}" } ?: t.message
                signals.trySend(SocketSignal.Failure(detail))
                signals.close()
            }
        }

        val live = httpClient.newWebSocket(request, listener)
        socket = live

        var pinger: Job? = null
        var lastError: String? = null
        try {
            // Wait for WebSocket upgrade
            val openSignal = withTimeoutOrNull(OPEN_TIMEOUT) { signals.receiveCatching().getOrNull() }
            if (openSignal !is SocketSignal.Opened) {
                val err = (openSignal as? SocketSignal.Failure)?.message
                    ?: (openSignal as? SocketSignal.Closed)?.reason
                    ?: "Connection timed out"
                throw IllegalStateException(err)
            }

            // Launch ordered frame reader immediately so capability response isn't missed
            val reader = launch {
                for (sig in signals) {
                    when (sig) {
                        is SocketSignal.Binary -> handleBinaryFrame(sig.bytes)
                        is SocketSignal.Closed -> {
                            lastError = sig.reason
                            break
                        }
                        is SocketSignal.Failure -> {
                            lastError = sig.message
                            break
                        }
                        SocketSignal.Opened -> Unit
                    }
                }
            }

            // Send capability handshake
            send(
                MessageTypes.CLIENT_CAPABILITIES,
                ClientCapabilities(
                    supportsProtobuf = true,
                    supportsCompression = true,
                    clientVersion = clientVersion,
                ),
            )

            val caps = withTimeoutOrNull(HANDSHAKE_TIMEOUT) { pendingHandshake.await() }
                ?: throw IllegalStateException("Server handshake timed out")

            if (!caps.supportsCompression) {
                codec = MessageCodec(compressionEnabled = false)
            }

            handshakeDone = true
            val token = sessionToken
            if (!token.isNullOrBlank()) {
                send(MessageTypes.RECONNECT, ReconnectPayload(sessionToken = token))
            }

            reconnectDelay = INITIAL_RECONNECT_DELAY
            reconnectAttempts = 0
            _events.emit(
                ListenTogetherEvent.Connected(
                    serverVersion = caps.serverVersion,
                    compressionEnabled = caps.supportsCompression,
                    resumed = !token.isNullOrBlank(),
                ),
            )

            pinger = launch { pingLoop() }
            reader.join()
            pinger.cancel()
            if (lastError != null) {
                ObsidianLog.i(TAG, "Socket ended: $lastError")
            }
        } finally {
            pinger?.cancel()
            handshakeDone = false
            handshake = null
            if (socket === live) socket = null
            runCatching { live.close(1000, "Closing") }
            signals.close()
        }
    }

    private suspend fun handleBinaryFrame(bytes: ByteArray) {
        val decoded = runCatching { codec.decode(bytes) }.getOrNull() ?: return
        val (type, payloadBytes) = decoded
        val payload = codec.decodePayload(type, payloadBytes)

        when (type) {
            MessageTypes.SERVER_CAPABILITIES -> {
                val caps = payload as? ServerCapabilities ?: return
                handshake?.complete(caps)
                return
            }
            MessageTypes.PONG -> {
                val pong = payload as? PongPayload ?: return
                val first = serverClock.recordPong(
                    clientTime = pong.clientTime,
                    serverReceiveTime = pong.serverReceiveTime,
                    serverSendTime = pong.serverSendTime,
                )
                if (first) {
                    _events.emit(ListenTogetherEvent.ClockReady)
                }
                return
            }
            MessageTypes.ROOM_CREATED -> (payload as? RoomCreatedPayload)?.let {
                sessionToken = it.sessionToken
            }
            MessageTypes.JOIN_APPROVED -> (payload as? JoinApprovedPayload)?.let {
                sessionToken = it.sessionToken
            }
            MessageTypes.ERROR -> {
                val err = payload as? ErrorPayload
                if (err != null && err.code in NON_RECOVERABLE_ERROR_CODES) {
                    fatal = true
                }
            }
            MessageTypes.KICKED -> sessionToken = null
        }
        _events.emit(ListenTogetherEvent.Message(type, payload))
    }

    private suspend fun pingLoop() {
        var sent = 0
        while (isActive && socket != null) {
            val ok = send(
                MessageTypes.PING,
                PingPayload(clientTime = elapsedRealtime(), sequence = ++pingSequence),
            )
            if (!ok) return
            sent++
            delay(if (sent < CALIBRATION_PINGS) CALIBRATION_PING_INTERVAL else PING_INTERVAL)
        }
    }

    private suspend fun scheduleReconnect(lastReason: String?) {
        if (fatal) {
            _events.emit(
                ListenTogetherEvent.Disconnected(
                    reason = lastReason ?: "Server rejected this client",
                    willRetry = false,
                ),
            )
            return
        }
        if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) {
            sessionToken = null
            _events.emit(
                ListenTogetherEvent.Disconnected(
                    reason = lastReason ?: "Could not reconnect after $MAX_RECONNECT_ATTEMPTS attempts",
                    willRetry = false,
                ),
            )
            return
        }
        reconnectAttempts++
        _events.emit(
            ListenTogetherEvent.Disconnected(
                reason = lastReason ?: "Connection lost",
                willRetry = true,
            ),
        )
        delay(reconnectDelay)
        reconnectDelay = (reconnectDelay * 2).coerceAtMost(MAX_RECONNECT_DELAY)
        connectionJob = null
        if (!userDisconnected) {
            startConnection()
        }
    }

    companion object {
        private val OPEN_TIMEOUT = 15.seconds
        private val HANDSHAKE_TIMEOUT = 10.seconds
        private val PING_INTERVAL = 8.seconds
        private val CALIBRATION_PING_INTERVAL = 250.milliseconds
        private const val CALIBRATION_PINGS = 4
        private val INITIAL_RECONNECT_DELAY: Duration = 1.seconds
        private val MAX_RECONNECT_DELAY: Duration = 60.seconds
        private const val MAX_RECONNECT_ATTEMPTS = 5
        private val NON_RECOVERABLE_ERROR_CODES = setOf("unsupported_client")
    }
}
