package com.spoopify.music.data.supabase

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.spoopify.music.domain.model.DirectMessageItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

sealed interface SocialRealtimeEvent {
    data class DirectMessageUpsert(val message: DirectMessageItem) : SocialRealtimeEvent
    data object FriendRequestsChanged : SocialRealtimeEvent
    data object FriendshipsChanged : SocialRealtimeEvent
    data object FriendPresenceChanged : SocialRealtimeEvent
}

/**
 * Lightweight Supabase Realtime channel dedicated to Social features
 * (`direct_messages`, `friend_requests`, `friendships`, `profiles`), kept decoupled from
 * active Jam playback sync channels.
 */
class SocialRealtimeClient(
    private val config: SupabaseConfig = SupabaseConfig(),
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()
) {
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refCounter = AtomicInteger(1)
    private val isClosed = AtomicBoolean(true)

    private val _events = MutableSharedFlow<SocialRealtimeEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<SocialRealtimeEvent> = _events.asSharedFlow()

    @Volatile
    private var activeWebSocket: WebSocket? = null
    @Volatile
    private var currentUserId: String? = null
    @Volatile
    private var currentToken: String? = null
    @Volatile
    private var tokenProvider: (suspend () -> String?)? = null

    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempt = 0

    private fun topicForUser(userId: String) = "realtime:public:social_$userId"

    fun connect(
        userId: String,
        initialAccessToken: String,
        tokenProvider: suspend () -> String?
    ) {
        if (currentUserId == userId && activeWebSocket != null && !isClosed.get()) {
            currentToken = initialAccessToken
            return
        }
        disconnect()
        isClosed.set(false)
        currentUserId = userId
        currentToken = initialAccessToken
        this.tokenProvider = tokenProvider
        reconnectAttempt = 0
        openSocket()
    }

    fun updateAccessToken(newAccessToken: String) {
        currentToken = newAccessToken
        val ws = activeWebSocket ?: return
        val uid = currentUserId ?: return
        sendFrame(
            ws,
            topicForUser(uid),
            "access_token",
            JsonObject().apply { addProperty("access_token", newAccessToken) }
        )
    }

    fun disconnect() {
        isClosed.set(true)
        reconnectJob?.cancel()
        reconnectJob = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        val ws = activeWebSocket
        val uid = currentUserId
        activeWebSocket = null
        currentUserId = null
        if (ws != null && uid != null) {
            runCatching { sendFrame(ws, topicForUser(uid), "phx_leave", JsonObject()) }
        }
        runCatching { ws?.close(1000, "Social disconnect") }
    }

    private fun openSocket() {
        val uid = currentUserId ?: return
        val token = currentToken ?: return
        if (isClosed.get()) return
        val req = Request.Builder().url(config.realtimeWebSocketUrl).build()
        activeWebSocket = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (activeWebSocket !== webSocket || isClosed.get()) {
                    webSocket.close(1000, "Stale socket")
                    return
                }
                reconnectAttempt = 0
                val changes = JsonArray().apply {
                    add(pgFilter("direct_messages"))
                    add(pgFilter("friend_requests"))
                    add(pgFilter("friendships"))
                    add(pgFilter("profiles"))
                }
                val cfg = JsonObject().apply {
                    add("broadcast", JsonObject().apply {
                        addProperty("ack", false)
                        addProperty("self", false)
                    })
                    add("presence", JsonObject().apply { addProperty("key", "") })
                    add("postgres_changes", changes)
                }
                val joinPayload = JsonObject().apply {
                    add("config", cfg)
                    addProperty("access_token", token)
                }
                sendFrame(webSocket, topicForUser(uid), "phx_join", joinPayload)
                startHeartbeat(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (activeWebSocket !== webSocket) return
                handleFrame(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (activeWebSocket !== webSocket) return
                activeWebSocket = null
                heartbeatJob?.cancel()
                if (!isClosed.get()) scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (activeWebSocket !== webSocket) return
                activeWebSocket = null
                heartbeatJob?.cancel()
                if (!isClosed.get() && code != 1000) scheduleReconnect()
            }
        })
    }

    fun handleFrame(text: String) {
        val frame = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return
        val event = frame.get("event").asStr() ?: return
        val payload = frame.get("payload")?.takeIf { it.isJsonObject }?.asJsonObject ?: return
        when (event) {
            "postgres_changes" -> {
                val data = payload.get("data")?.takeIf { it.isJsonObject }?.asJsonObject ?: return
                val table = data.get("table").asStr().orEmpty()
                val op = data.get("type").asStr().orEmpty().uppercase()
                val record = data.get("record")?.takeIf { it.isJsonObject }?.asJsonObject
                when (table) {
                    "direct_messages" -> {
                        if (op != "DELETE" && record != null) {
                            runCatching { gson.fromJson(record, DirectMessageDto::class.java).toDomain() }
                                .onSuccess { _events.tryEmit(SocialRealtimeEvent.DirectMessageUpsert(it)) }
                        }
                    }
                    "friend_requests" -> _events.tryEmit(SocialRealtimeEvent.FriendRequestsChanged)
                    "friendships" -> _events.tryEmit(SocialRealtimeEvent.FriendshipsChanged)
                    "profiles" -> _events.tryEmit(SocialRealtimeEvent.FriendPresenceChanged)
                }
            }
            "phx_error" -> scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        if (isClosed.get() || currentUserId == null || reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            reconnectAttempt++
            val backoffMs = min(20_000L, 1_200L * (1L shl (reconnectAttempt - 1).coerceAtMost(4)))
            delay(backoffMs)
            if (isClosed.get() || currentUserId == null) return@launch
            runCatching { tokenProvider?.invoke() }.getOrNull()?.let { fresh ->
                if (fresh.isNotBlank()) currentToken = fresh
            }
            openSocket()
        }
    }

    private fun startHeartbeat(ws: WebSocket) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && activeWebSocket === ws && !isClosed.get()) {
                delay(25_000L)
                sendFrame(ws, "phoenix", "heartbeat", JsonObject())
            }
        }
    }

    private fun pgFilter(table: String): JsonObject = JsonObject().apply {
        addProperty("event", "*")
        addProperty("schema", "public")
        addProperty("table", table)
    }

    private fun sendFrame(ws: WebSocket, topic: String, event: String, payload: JsonObject) {
        val frame = JsonObject().apply {
            addProperty("topic", topic)
            addProperty("event", event)
            add("payload", payload)
            addProperty("ref", refCounter.getAndIncrement().toString())
        }
        ws.send(frame.toString())
    }

    private fun JsonElement?.asStr(): String? =
        this?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asJsonPrimitive?.let {
            runCatching { it.asString }.getOrNull()
        }
}
