package com.copilotremote.core.network

import com.copilotremote.core.model.ClientWsMessage
import com.copilotremote.core.model.ServerWsEvent
import com.copilotremote.core.security.GatewayConfigStore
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
import kotlinx.serialization.encodeToString
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.Locale

enum class ConnectionState {
    DISCONNECTED,
    AUTHENTICATING,
    CONNECTING,
    CONNECTED,
    UNAUTHORIZED,
}

class GatewayWebSocketClient(
    private val apiClient: GatewayApiClient,
    private val configStore: GatewayConfigStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _events = MutableSharedFlow<ServerWsEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<ServerWsEvent> = _events.asSharedFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    @Volatile
    private var activeSocket: WebSocket? = null
    private var connectJob: Job? = null
    private var keepAliveJob: Job? = null
    private var manuallyClosed = false
    private var reconnectAttempt = 0

    fun connect() {
        manuallyClosed = false
        if (connectJob?.isActive == true || _connectionState.value == ConnectionState.CONNECTED) {
            return
        }
        val baseUrl = configStore.load().baseUrl
        if (baseUrl.isBlank()) {
            _connectionState.value = ConnectionState.DISCONNECTED
            return
        }

        connectJob = scope.launch {
            _lastError.value = null
            _connectionState.value = ConnectionState.AUTHENTICATING
            val token = try {
                apiClient.ensureAuthenticated()
            } catch (e: GatewayApiException) {
                if (e.statusCode == 403 || e.statusCode == 401) {
                    _connectionState.value = ConnectionState.UNAUTHORIZED
                    _lastError.value = e.message
                    return@launch
                }
                _lastError.value = e.message
                _connectionState.value = ConnectionState.DISCONNECTED
                scheduleReconnect()
                return@launch
            } catch (e: Exception) {
                val es = Locale.getDefault().language.equals("es", ignoreCase = true)
                _lastError.value = e.message ?: if (es) "No se pudo conectar al servidor" else "Could not connect to server"
                _connectionState.value = ConnectionState.DISCONNECTED
                scheduleReconnect()
                return@launch
            }

            _connectionState.value = ConnectionState.CONNECTING
            val wsUrl = toWsUrl(baseUrl) + "/api/v1/ws"
            val req = Request.Builder()
                .url(wsUrl)
                .header("Authorization", "Bearer $token")
                .build()

            activeSocket?.cancel()
            activeSocket = apiClient.httpClient.newWebSocket(
                req,
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        reconnectAttempt = 0
                        _lastError.value = null
                        _connectionState.value = ConnectionState.CONNECTED
                        startKeepAlive()
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        runCatching {
                            apiClient.json.decodeFromString<ServerWsEvent>(text)
                        }.onSuccess { ev ->
                            _events.tryEmit(ev)
                        }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        stopKeepAlive()
                        _connectionState.value = ConnectionState.DISCONNECTED
                        if (!manuallyClosed) scheduleReconnect()
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        stopKeepAlive()
                        if (response?.code == 403 || response?.code == 401) {
                            val es = Locale.getDefault().language.equals("es", ignoreCase = true)
                            configStore.clearSessionToken()
                            _connectionState.value = ConnectionState.UNAUTHORIZED
                            _lastError.value = if (es) "Token rechazado por el servidor (403)" else "Token rejected by server (403)"
                        } else {
                            _connectionState.value = ConnectionState.DISCONNECTED
                            val msg = t.message.orEmpty()
                            val isTransientSocketDrop =
                                msg.contains("abort", ignoreCase = true) ||
                                    msg.contains("reset", ignoreCase = true) ||
                                    msg.contains("closed", ignoreCase = true) ||
                                    msg.contains("EOF", ignoreCase = true) ||
                                    t is java.net.SocketException ||
                                    t is java.io.EOFException
                            // Do not spam a red error banner on expected mobile background socket drops;
                            // silently reconnect in the background instead.
                            if (!isTransientSocketDrop) {
                                val es = Locale.getDefault().language.equals("es", ignoreCase = true)
                                _lastError.value = msg.ifBlank { if (es) "Reconectando…" else "Reconnecting…" }
                            }
                            if (!manuallyClosed) scheduleReconnect()
                        }
                    }
                },
            )
        }
    }

    fun send(message: ClientWsMessage): Boolean {
        val ws = activeSocket ?: return false
        val encoded = apiClient.json.encodeToString(message)
        return ws.send(encoded)
    }

    fun disconnect() {
        manuallyClosed = true
        connectJob?.cancel()
        stopKeepAlive()
        activeSocket?.close(1000, "client disconnect")
        activeSocket = null
        _connectionState.value = ConnectionState.DISCONNECTED
    }

    private fun startKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            while (isActive && _connectionState.value == ConnectionState.CONNECTED) {
                delay(25_000)
                send(ClientWsMessage.Ping)
            }
        }
    }

    private fun stopKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = null
    }

    private fun scheduleReconnect() {
        if (manuallyClosed) return
        val delayMs = (1_500L shl reconnectAttempt.coerceAtMost(4)).coerceAtMost(20_000L)
        reconnectAttempt++
        scope.launch {
            delay(delayMs)
            if (!manuallyClosed && _connectionState.value == ConnectionState.DISCONNECTED) {
                connect()
            }
        }
    }

    private fun toWsUrl(baseUrl: String): String {
        val clean = baseUrl.trimEnd('/')
        return when {
            clean.startsWith("https://") -> "wss://" + clean.removePrefix("https://")
            clean.startsWith("http://") -> "ws://" + clean.removePrefix("http://")
            else -> "wss://$clean"
        }
    }
}
