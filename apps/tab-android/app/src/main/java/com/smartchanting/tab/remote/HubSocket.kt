package com.smartchanting.tab.remote

import android.util.Log
import com.smartchanting.tab.BuildConfig
import com.smartchanting.tab.audio.VolumeController
import com.smartchanting.tab.audio.VolumeSnapshot
import com.smartchanting.tab.data.AuthRepository
import com.smartchanting.tab.data.RefreshOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import android.content.Context
import com.smartchanting.tab.sanctum.playback.SanctumPlaybackRegistry

class HubSocket(
    rivate val context: Context,
    private val scope: CoroutineScope,
    private val authRepository: AuthRepository,
    private val volumeController: VolumeController,
    private val commandRouter: CommandRouter,
    private val baseApiUrl: String = BuildConfig.API_BASE_URL,
    private val appVersion: String = BuildConfig.VERSION_NAME,
    private val httpClient: OkHttpClient = defaultSocketHttpClient()
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lifecycleMutex = Mutex()
    private val socketSendMutex = Mutex()

    @Volatile
    private var started: Boolean = false

    @Volatile
    private var activeWebSocket: WebSocket? = null

    @Volatile
    private var helloSentForCurrentSocket: Boolean = false

    @Volatile
    private var lastReportedStep: Int? = null

    @Volatile
    private var stabilityProvedForCurrentSocket: Boolean = false

    @Volatile
    private var lastPongReceivedAtMs: Long = 0L

    @Volatile
    private var awaitPongDeadlineMs: Long = 0L

    private var connectionLoopJob: Job? = null
    private var heartbeatJob: Job? = null
    private var volumeObserverJob: Job? = null
    private var statusJob: Job? = null
    private var backoffAttempt: Int = 0

    fun start() {
        scope.launch {
            lifecycleMutex.withLock {
                if (started) return@withLock
                started = true
                backoffAttempt = 0
                Log.i(TAG, "HubSocket starting")

                volumeObserverJob?.cancel()
                volumeObserverJob = launch {
                    volumeController.volumeChanges.collect { snapshot ->
                        if (started && activeWebSocket != null && helloSentForCurrentSocket) {
                            activeWebSocket?.let { sendStatus(it, snapshot) }
                        }
                    }
                }

                connectionLoopJob?.cancel()
                connectionLoopJob = launch {
                    try {
                        runConnectionLoop()
                    } finally {
                        closeCurrentSocket("Connection loop ended")
                    }
                }
            }
        }
    }

    fun stop() {
        scope.launch {
            lifecycleMutex.withLock {
                if (!started) return@withLock
                started = false
                Log.i(TAG, "HubSocket stopping")
                heartbeatJob?.cancel()
                heartbeatJob = null
                volumeObserverJob?.cancel()
                volumeObserverJob = null
                connectionLoopJob?.cancel()
                connectionLoopJob = null
                closeCurrentSocket("Client stopped")
            }
        }
    }

    private suspend fun runConnectionLoop() {
        try {
            while (started && scope.isActive) {
                val tokenOutcome = authRepository.refreshAccessToken(force = false)
                val accessToken = when (tokenOutcome) {
                    is RefreshOutcome.Refreshed -> tokenOutcome.accessToken
                    is RefreshOutcome.SessionDead -> {
                        Log.w(TAG, "Session dead before socket connect -> Locked")
                        authRepository.clearLocalState()
                        stop()
                        return
                    }
                    is RefreshOutcome.DeviceDeleted -> {
                        Log.w(TAG, "Device deleted before socket connect -> Locked")
                        authRepository.clearLocalState()
                        stop()
                        return
                    }
                    is RefreshOutcome.TransientFailure -> {
                        val delayMs = computeBackoffMs(baseSeconds = 1, attempt = backoffAttempt++)
                        Log.i(TAG, "Token refresh transient failure; reconnect delay=${delayMs}ms")
                        delay(delayMs)
                        continue
                    }
                }

                val connectOutcome = connectOnceAndWaitForClose(accessToken)
                if (!started || !scope.isActive) break

                when (connectOutcome) {
                    is ConnectOutcome.UpgradeRefused -> {
                        val code = connectOutcome.httpCode
                        Log.w(TAG, "WebSocket upgrade refused httpCode=$code")
                        when (code) {
                            401 -> {
                                when (authRepository.refreshAccessToken(force = true)) {
                                    is RefreshOutcome.Refreshed -> {
                                        val delayMs = computeBackoffMs(baseSeconds = 1, attempt = backoffAttempt++)
                                        Log.i(TAG, "Refreshed after 401 upgrade; reconnect delay=${delayMs}ms")
                                        delay(delayMs)
                                    }
                                    is RefreshOutcome.SessionDead, is RefreshOutcome.DeviceDeleted -> {
                                        authRepository.clearLocalState()
                                        stop()
                                        return
                                    }
                                    is RefreshOutcome.TransientFailure -> {
                                        val delayMs = computeBackoffMs(baseSeconds = 1, attempt = backoffAttempt++)
                                        Log.i(TAG, "401 refresh transient failure; reconnect delay=${delayMs}ms")
                                        delay(delayMs)
                                    }
                                }
                            }
                            410 -> {
                                authRepository.refreshAccessToken(force = true)
                                authRepository.clearLocalState()
                                stop()
                                return
                            }
                            403 -> {
                                authRepository.clearLocalState()
                                stop()
                                return
                            }
                            else -> {
                                val delayMs = computeBackoffMs(baseSeconds = 1, attempt = backoffAttempt++)
                                Log.i(TAG, "Upgrade refused code=$code; reconnect delay=${delayMs}ms")
                                delay(delayMs)
                            }
                        }
                    }
                    is ConnectOutcome.Closed -> {
                        val closeCode = connectOutcome.closeCode
                        Log.i(TAG, "WebSocket closed code=$closeCode reason=${connectOutcome.reason}")
                        when (closeCode) {
                            4400 -> {
                                val delayMs = computeBackoffMs(baseSeconds = 1, attempt = backoffAttempt++)
                                Log.i(TAG, "Close 4400 protocol error; reconnect delay=${delayMs}ms")
                                delay(delayMs)
                            }
                            4401 -> {
                                when (authRepository.refreshAccessToken(force = true)) {
                                    is RefreshOutcome.Refreshed -> {
                                        val delayMs = computeBackoffMs(baseSeconds = 1, attempt = backoffAttempt++)
                                        Log.i(TAG, "Close 4401 refreshed; reconnect delay=${delayMs}ms")
                                        delay(delayMs)
                                    }
                                    is RefreshOutcome.SessionDead, is RefreshOutcome.DeviceDeleted -> {
                                        authRepository.clearLocalState()
                                        stop()
                                        return
                                    }
                                    is RefreshOutcome.TransientFailure -> {
                                        val delayMs = computeBackoffMs(baseSeconds = 1, attempt = backoffAttempt++)
                                        Log.i(TAG, "Close 4401 refresh transient; reconnect delay=${delayMs}ms")
                                        delay(delayMs)
                                    }
                                }
                            }
                            4409 -> {
                                val waitMs = 60_000L
                                Log.i(TAG, "Close 4409 replaced by newer socket; reconnect delay=${waitMs}ms")
                                delay(waitMs)
                            }
                            4410 -> {
                                authRepository.refreshAccessToken(force = true)
                                authRepository.clearLocalState()
                                stop()
                                return
                            }
                            else -> {
                                val delayMs = computeBackoffMs(baseSeconds = 1, attempt = backoffAttempt++)
                                Log.i(TAG, "Close code=$closeCode; reconnect delay=${delayMs}ms")
                                delay(delayMs)
                            }
                        }
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            closeCurrentSocket("Connection loop cancelled or exited")
        }
    }

    private suspend fun connectOnceAndWaitForClose(accessToken: String): ConnectOutcome {
        val wsUrl = buildWebSocketUrl(baseApiUrl)
        val request = Request.Builder()
            .url(wsUrl)
            .header("Authorization", "Bearer $accessToken")
            .build()

        val resultDeferred = CompletableDeferred<ConnectOutcome>()

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!started) {
                    webSocket.close(1000, "Stopped")
                    if (!resultDeferred.isCompleted) {
                        resultDeferred.complete(ConnectOutcome.Closed(1000, "Stopped"))
                    }
                    return
                }
                activeWebSocket = webSocket
                helloSentForCurrentSocket = false
                lastReportedStep = null
                stabilityProvedForCurrentSocket = false
                lastPongReceivedAtMs = 0L
                awaitPongDeadlineMs = 0L
                authRepository.setOnlineStatus(true)
                Log.i(TAG, "WebSocket connected")

                scope.launch {
                    sendHelloThenInitialStatus(webSocket)
                    startStatusLoop(webSocket)
                    startHeartbeatLoop(webSocket)
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text == "pong") {
                    val now = System.currentTimeMillis()
                    lastPongReceivedAtMs = now
                    awaitPongDeadlineMs = 0L
                    if (!stabilityProvedForCurrentSocket) {
                        stabilityProvedForCurrentSocket = true
                        backoffAttempt = 0
                        Log.i(TAG, "WebSocket stability proved on first pong; backoff reset")
                    }
                    return
                }
                handleIncomingJson(webSocket, text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                heartbeatJob?.cancel()
                heartbeatJob = null
                statusJob?.cancel()
                statusJob = null
                helloSentForCurrentSocket = false
                if (activeWebSocket === webSocket) {
                    activeWebSocket = null
                }
                if (!resultDeferred.isCompleted) {
                    resultDeferred.complete(ConnectOutcome.Closed(code, reason))
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                heartbeatJob?.cancel()
                heartbeatJob = null
                statusJob?.cancel()
                statusJob = null
                helloSentForCurrentSocket = false
                if (activeWebSocket === webSocket) {
                    activeWebSocket = null
                }
                val code = response?.code
                if (code == 401 || code == 403 || code == 410) {
                    if (!resultDeferred.isCompleted) {
                        resultDeferred.complete(ConnectOutcome.UpgradeRefused(code))
                    }
                } else {
                    if (!resultDeferred.isCompleted) {
                        resultDeferred.complete(
                            ConnectOutcome.Closed(
                                closeCode = code ?: -1,
                                reason = t.message ?: "Socket failure"
                            )
                        )
                    }
                }
            }
        }

        val ws = httpClient.newWebSocket(request, listener)
        activeWebSocket = ws

        return try {
            resultDeferred.await()
        } catch (ce: CancellationException) {
            ws.cancel()
            throw ce
        } finally {
            heartbeatJob?.cancel()
            heartbeatJob = null
            if (activeWebSocket === ws) {
                helloSentForCurrentSocket = false
                activeWebSocket = null
            }
            ws.close(1000, "Closing connection")
        }
    }

    private suspend fun sendHelloThenInitialStatus(webSocket: WebSocket) {
        val hello = HubHelloMessage(
            kind = "hello",
            protocol = 1,
            appVersion = appVersion
        )
        val helloOk = sendJson(webSocket, json.encodeToString(hello))
        if (!helloOk) return
        helloSentForCurrentSocket = true

        val snapshot = volumeController.readSnapshot()
        lastReportedStep = snapshot.volumeStep
        val status = HubStatusMessage(
            kind = "status",
            volume = snapshot.volume,
            volumeStep = snapshot.volumeStep,
            volumeSteps = snapshot.volumeSteps,
            reportedAt = formatIsoUtcNow()
        )
        sendJson(webSocket, json.encodeToString(status))
    }


    private suspend fun sendHelloThenInitialStatus(webSocket: WebSocket) {
        val hello = HubHelloMessage(
            kind = "hello",
            protocol = 1,
            appVersion = appVersion
        )

        val helloOk = sendJson(webSocket, json.encodeToString(hello))
        if (!helloOk) return

        helloSentForCurrentSocket = true
        sendStatus(webSocket)
    }

    private suspend fun sendStatus(
        webSocket: WebSocket,
        snapshot: VolumeSnapshot = volumeController.readSnapshot()
    ) {
        if (!helloSentForCurrentSocket || activeWebSocket !== webSocket) return

        val sanctum = SanctumPlaybackRegistry.snapshot()
        val externalPlaying =
            ExternalMediaSessionMonitor.isExternalPlaybackActive(context)

        val player = when {
            externalPlaying -> "external"
            sanctum != null -> "sanctum"
            else -> "none"
        }

        val playback = if (player == "sanctum" && sanctum != null) {
            HubPlaybackStatusMessage(
                state = sanctum.state,
                trackId = sanctum.trackId,
                trackTitle = sanctum.trackTitle,
                isAlbum = sanctum.isAlbum,
                albumId = sanctum.albumId,
                albumName = sanctum.albumName,
                loop = sanctum.loop,
                autoplay = sanctum.autoplay,
                positionMs = sanctum.positionMs,
                durationMs = sanctum.durationMs
            )
        } else {
            null
        }

        val status = HubStatusMessage(
            kind = "status",
            player = player,
            playback = playback,
            volume = snapshot.volume,
            volumeStep = snapshot.volumeStep,
            volumeSteps = snapshot.volumeSteps,
            reportedAt = formatIsoUtcNow()
        )

        sendJson(webSocket, json.encodeToString(status))
    }

    private fun startStatusLoop(webSocket: WebSocket) {
        statusJob?.cancel()

        statusJob = scope.launch {
            while (
                started &&
                isActive &&
                activeWebSocket === webSocket &&
                helloSentForCurrentSocket
            ) {
                delay(1_000L)
                sendStatus(webSocket)
            }
        }
    }


    private fun startHeartbeatLoop(webSocket: WebSocket) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            delay(PING_INTERVAL_MS)
            while (started && isActive && activeWebSocket === webSocket) {
                val pingSentAt = System.currentTimeMillis()
                awaitPongDeadlineMs = pingSentAt + PONG_TIMEOUT_MS
                val sent = sendPlainText(webSocket, "ping")
                if (!sent) {
                    webSocket.cancel()
                    break
                }

                delay(PONG_TIMEOUT_MS)
                if (!started || !isActive || activeWebSocket !== webSocket) break

                if (awaitPongDeadlineMs > 0L && lastPongReceivedAtMs < awaitPongDeadlineMs) {
                    Log.w(TAG, "Pong timeout after ${PONG_TIMEOUT_MS}ms; forcing reconnect")
                    webSocket.cancel()
                    break
                }

                val elapsedSincePingMs = (System.currentTimeMillis() - pingSentAt).coerceAtLeast(0L)
                val remainingInIntervalMs = (PING_INTERVAL_MS - elapsedSincePingMs).coerceAtLeast(0L)
                if (remainingInIntervalMs > 0L) {
                    delay(remainingInIntervalMs)
                }
            }
        }
    }

    private fun handleIncomingJson(webSocket: WebSocket, rawText: String) {
        val envelope = runCatching {
            json.decodeFromString<HubInboundEnvelope>(rawText)
        }.getOrNull() ?: return

        if (envelope.kind == "command") {
            val seq = envelope.seq
            val commandId = envelope.commandId
            val type = envelope.type
            if (seq == null || commandId.isNullOrBlank() || type.isNullOrBlank()) {
                return
            }
            val cmd = HubCommandMessage(
                kind = "command",
                seq = seq,
                commandId = commandId,
                type = type,
                args = envelope.args ?: kotlinx.serialization.json.JsonObject(emptyMap())
            )
            scope.launch {
                val ack = commandRouter.handleCommand(cmd)
                sendJson(webSocket, json.encodeToString(ack))
            }
        }
    }

    private suspend fun sendJson(webSocket: WebSocket, text: String): Boolean {
        return socketSendMutex.withLock {
            if (activeWebSocket !== webSocket) return@withLock false
            webSocket.send(text)
        }
    }

    private suspend fun sendPlainText(webSocket: WebSocket, text: String): Boolean {
        return socketSendMutex.withLock {
            if (activeWebSocket !== webSocket) return@withLock false
            webSocket.send(text)
        }
    }

    private fun closeCurrentSocket(reason: String) {
        val ws = activeWebSocket
        helloSentForCurrentSocket = false
        activeWebSocket = null
        statusJob?.cancel()
        statusJob = null
        ws?.close(1000, reason)
    }

    private sealed interface ConnectOutcome {
        data class UpgradeRefused(val httpCode: Int) : ConnectOutcome
        data class Closed(val closeCode: Int, val reason: String) : ConnectOutcome
    }

    companion object {
        private const val TAG = "HubSocket"
        private const val PING_INTERVAL_MS = 30_000L
        private const val PONG_TIMEOUT_MS = 10_000L
        private const val MAX_BACKOFF_SECONDS = 60L

        fun buildWebSocketUrl(apiBaseUrl: String): String {
            val trimmed = apiBaseUrl.trimEnd('/')
            val wsSchemeBase = when {
                trimmed.startsWith("https://", ignoreCase = true) ->
                    "wss://" + trimmed.removePrefix("https://")
                trimmed.startsWith("http://", ignoreCase = true) ->
                    "ws://" + trimmed.removePrefix("http://")
                else -> trimmed
            }
            return "$wsSchemeBase/ws/tab"
        }

        fun computeBackoffMs(baseSeconds: Long, attempt: Int): Long {
            val exp = attempt.coerceAtMost(10)
            val rawSec = (baseSeconds shl exp).coerceAtMost(MAX_BACKOFF_SECONDS)
            val jitterMs = Random.nextLong(0L, 400L)
            return (rawSec * 1_000L) + jitterMs
        }

        fun defaultSocketHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .pingInterval(0, TimeUnit.MILLISECONDS)
                .build()
        }
    }
}