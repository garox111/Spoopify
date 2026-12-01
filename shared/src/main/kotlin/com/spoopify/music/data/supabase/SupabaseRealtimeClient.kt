package com.spoopify.music.data.supabase

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.spoopify.music.domain.model.JamChatMessage
import com.spoopify.music.domain.model.JamConnectionStatus
import com.spoopify.music.domain.model.JamParticipant
import com.spoopify.music.domain.model.JamQueueItem
import com.spoopify.music.domain.model.JamRoom
import com.spoopify.music.domain.model.JamVote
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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

sealed interface JamRealtimeEvent {
    data object ConnectedAndJoined : JamRealtimeEvent
    data class RoomUpsert(val room: JamRoom) : JamRealtimeEvent
    data class RoomDeleted(val roomId: String) : JamRealtimeEvent
    data class ParticipantUpsert(val participant: JamParticipant) : JamRealtimeEvent
    data class ParticipantDeleted(val participantId: String?, val userId: String?) : JamRealtimeEvent
    data class QueueUpsert(val item: JamQueueItem) : JamRealtimeEvent
    data class QueueDeleted(val itemId: String) : JamRealtimeEvent
    data class VoteUpsert(val vote: JamVote) : JamRealtimeEvent
    data class VoteDeleted(val voteId: String?, val userId: String?) : JamRealtimeEvent
    data class JamChatUpsert(val message: JamChatMessage) : JamRealtimeEvent
    data class BroadcastMessage(val event: String, val payload: JsonObject) : JamRealtimeEvent
    data class PresenceChanged(val onlineUserIds: Set<String>) : JamRealtimeEvent
    data class ChannelError(val message: String) : JamRealtimeEvent
}

class SupabaseRealtimeClient(
    private val config: SupabaseConfig = SupabaseConfig(),
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
) {
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refCounter = AtomicInteger(1)
    private val isIntentionallyClosed = AtomicBoolean(true)

    private val _connectionState = MutableStateFlow(JamConnectionStatus.DISCONNECTED)
    val connectionState: StateFlow<JamConnectionStatus> = _connectionState.asStateFlow()

    private val _events = MutableSharedFlow<JamRealtimeEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<JamRealtimeEvent> = _events.asSharedFlow()

    @Volatile
    private var activeWebSocket: WebSocket? = null
    @Volatile
    private var currentRoomId: String? = null
    @Volatile
    private var currentUserId: String? = null
    @Volatile
    private var currentDisplayName: String = "Listener"
    @Volatile
    private var currentAccessToken: String? = null
    @Volatile
    private var accessTokenProvider: (suspend () -> String?)? = null

    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempt = 0
    private val presenceUsers = mutableSetOf<String>()
    private val joinedTopics = mutableSetOf<String>()

    private fun postgresTopic(roomId: String) = "realtime:public:jam_$roomId"
    private fun broadcastTopic(roomId: String) = "jam:$roomId"

    fun connect(
        roomId: String,
        userId: String,
        displayName: String,
        initialAccessToken: String,
        tokenProvider: suspend () -> String?
    ) {
        disconnect()
        isIntentionallyClosed.set(false)
        currentRoomId = roomId
        currentUserId = userId
        currentDisplayName = displayName
        currentAccessToken = initialAccessToken
        accessTokenProvider = tokenProvider
        reconnectAttempt = 0
        synchronized(presenceUsers) { presenceUsers.clear() }
        synchronized(joinedTopics) { joinedTopics.clear() }
        openSocket(isReconnect = false)
    }

    fun updateAccessToken(newAccessToken: String) {
        currentAccessToken = newAccessToken
        val ws = activeWebSocket ?: return
        val roomId = currentRoomId ?: return
        val payload = JsonObject().apply { addProperty("access_token", newAccessToken) }
        sendFrame(ws, postgresTopic(roomId), "access_token", payload)
        sendFrame(ws, broadcastTopic(roomId), "access_token", payload)
    }

    fun sendBroadcast(eventName: String, payloadObj: JsonObject) {
        val ws = activeWebSocket ?: return
        val roomId = currentRoomId ?: return
        val wrapper = JsonObject().apply {
            addProperty("type", "broadcast")
            addProperty("event", eventName)
            add("payload", payloadObj)
        }
        sendFrame(ws, broadcastTopic(roomId), "broadcast", wrapper)
    }

    fun disconnect() {
        isIntentionallyClosed.set(true)
        reconnectJob?.cancel()
        reconnectJob = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        val roomId = currentRoomId
        val ws = activeWebSocket
        activeWebSocket = null
        currentRoomId = null
        if (ws != null && roomId != null) {
            runCatching {
                sendFrame(ws, postgresTopic(roomId), "phx_leave", JsonObject())
                sendFrame(ws, broadcastTopic(roomId), "phx_leave", JsonObject())
                ws.close(1000, "Client left Jam")
            }
        }
        synchronized(presenceUsers) { presenceUsers.clear() }
        synchronized(joinedTopics) { joinedTopics.clear() }
        _connectionState.value = JamConnectionStatus.DISCONNECTED
    }

    private fun openSocket(isReconnect: Boolean) {
        val roomId = currentRoomId ?: return
        val token = currentAccessToken ?: return
        if (isIntentionallyClosed.get()) return
        synchronized(joinedTopics) { joinedTopics.clear() }

        _connectionState.value = if (isReconnect) {
            JamConnectionStatus.RECONNECTING
        } else {
            JamConnectionStatus.CONNECTING
        }

        val request = Request.Builder()
            .url(config.realtimeWebSocketUrl)
            .addHeader("x-api-key", config.publishableKey)
            .build()

        val ws = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (activeWebSocket !== webSocket || isIntentionallyClosed.get()) {
                    webSocket.close(1000, "Stale socket")
                    return
                }
                reconnectAttempt = 0
                startHeartbeat(webSocket)
                joinRoomChannels(webSocket, roomId, currentUserId.orEmpty(), token)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (activeWebSocket !== webSocket || isIntentionallyClosed.get()) return
                handleIncomingMessage(webSocket, text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (activeWebSocket === webSocket) {
                    activeWebSocket = null
                    heartbeatJob?.cancel()
                    scheduleReconnect()
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (activeWebSocket === webSocket) {
                    activeWebSocket = null
                    heartbeatJob?.cancel()
                    if (!isIntentionallyClosed.get()) {
                        _connectionState.value = JamConnectionStatus.RECONNECTING
                        scheduleReconnect()
                    }
                }
            }
        })
        activeWebSocket = ws
    }

    private fun joinRoomChannels(ws: WebSocket, roomId: String, userId: String, token: String) {
        // 1. Postgres Changes channel for live tables
        val changes = JsonArray().apply {
            add(pgFilter("jam_rooms", "id=eq.$roomId"))
            add(pgFilter("jam_participants", "room_id=eq.$roomId"))
            add(pgFilter("jam_queue", "room_id=eq.$roomId"))
            add(pgFilter("jam_votes", "room_id=eq.$roomId"))
            add(pgFilter("jam_messages", "room_id=eq.$roomId"))
        }
        val pgConfig = JsonObject().apply {
            add("broadcast", JsonObject().apply {
                addProperty("ack", false)
                addProperty("self", false)
            })
            add("presence", JsonObject().apply { addProperty("key", "") })
            add("postgres_changes", changes)
        }
        val pgPayload = JsonObject().apply {
            add("config", pgConfig)
            addProperty("access_token", token)
        }
        sendFrame(ws, postgresTopic(roomId), "phx_join", pgPayload)

        // 2. Private Broadcast + Presence channel governed by realtime.messages RLS
        val bpConfig = JsonObject().apply {
            addProperty("private", true)
            add("broadcast", JsonObject().apply {
                addProperty("ack", false)
                addProperty("self", false)
            })
            add("presence", JsonObject().apply {
                addProperty("key", userId)
            })
        }
        val bpPayload = JsonObject().apply {
            add("config", bpConfig)
            addProperty("access_token", token)
        }
        sendFrame(ws, broadcastTopic(roomId), "phx_join", bpPayload)
    }

    private fun pgFilter(table: String, filter: String): JsonObject = JsonObject().apply {
        addProperty("event", "*")
        addProperty("schema", "public")
        addProperty("table", table)
        addProperty("filter", filter)
    }

    private fun startHeartbeat(ws: WebSocket) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && activeWebSocket === ws && !isIntentionallyClosed.get()) {
                delay(25_000L)
                sendFrame(ws, "phoenix", "heartbeat", JsonObject())
            }
        }
    }

    private fun scheduleReconnect() {
        if (isIntentionallyClosed.get() || currentRoomId == null) return
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            reconnectAttempt++
            val backoffMs = min(20_000L, 1_000L * (1L shl (reconnectAttempt - 1).coerceAtMost(4)))
            _connectionState.value = JamConnectionStatus.RECONNECTING
            delay(backoffMs)
            if (isIntentionallyClosed.get() || currentRoomId == null) return@launch
            val freshToken = runCatching { accessTokenProvider?.invoke() }.getOrNull()
            if (!freshToken.isNullOrBlank()) {
                currentAccessToken = freshToken
            }
            openSocket(isReconnect = true)
        }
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

    private fun com.google.gson.JsonElement?.asStringOrNull(): String? {
        val prim = this?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asJsonPrimitive ?: return null
        return runCatching { prim.asString }.getOrNull()
    }

    fun handleIncomingMessage(ws: WebSocket?, text: String) {
        val frame = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return
        val topic = frame.get("topic").asStringOrNull().orEmpty()
        val event = frame.get("event").asStringOrNull().orEmpty()
        val payload = frame.get("payload")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
        val roomId = currentRoomId

        when (event) {
            "phx_reply" -> {
                val status = payload.get("status").asStringOrNull()
                if (status == "ok") {
                    if (topic != "phoenix" && topic.isNotBlank()) {
                        synchronized(joinedTopics) { joinedTopics.add(topic) }
                    }
                    if (roomId != null && topic == broadcastTopic(roomId) && ws != null) {
                        val trackPayload = JsonObject().apply {
                            addProperty("type", "presence")
                            addProperty("event", "track")
                            add("payload", JsonObject().apply {
                                addProperty("user_id", currentUserId.orEmpty())
                                addProperty("display_name", currentDisplayName)
                                addProperty("online_at", System.currentTimeMillis())
                            })
                        }
                        sendFrame(ws, topic, "presence", trackPayload)
                    }
                    val dbJoined = roomId != null && synchronized(joinedTopics) {
                        joinedTopics.contains(postgresTopic(roomId))
                    }
                    if (dbJoined && _connectionState.value != JamConnectionStatus.CONNECTED) {
                        _connectionState.value = JamConnectionStatus.CONNECTED
                        _events.tryEmit(JamRealtimeEvent.ConnectedAndJoined)
                    }
                } else if (status == "error") {
                    val reason = payload.get("response")?.takeIf { !it.isJsonNull }?.toString() ?: "Realtime channel error"
                    _events.tryEmit(JamRealtimeEvent.ChannelError(reason))
                }
            }

            "postgres_changes" -> {
                val data = payload.get("data")?.takeIf { it.isJsonObject }?.asJsonObject ?: return
                val table = data.get("table").asStringOrNull().orEmpty()
                val opType = data.get("type").asStringOrNull().orEmpty().uppercase()
                val record = data.get("record")?.takeIf { it.isJsonObject }?.asJsonObject
                val oldRecord = data.get("old_record")?.takeIf { it.isJsonObject }?.asJsonObject

                when (table) {
                    "jam_rooms" -> {
                        if (opType == "DELETE") {
                            val delId = oldRecord?.get("id").asStringOrNull() ?: roomId.orEmpty()
                            _events.tryEmit(JamRealtimeEvent.RoomDeleted(delId))
                        } else if (record != null) {
                            runCatching { gson.fromJson(record, JamRoomDto::class.java).toDomain() }
                                .onSuccess { _events.tryEmit(JamRealtimeEvent.RoomUpsert(it)) }
                        }
                    }

                    "jam_participants" -> {
                        if (opType == "DELETE") {
                            val pid = oldRecord?.get("id").asStringOrNull()
                            val uid = oldRecord?.get("user_id").asStringOrNull()
                            _events.tryEmit(JamRealtimeEvent.ParticipantDeleted(pid, uid))
                        } else if (record != null) {
                            runCatching { gson.fromJson(record, JamParticipantDto::class.java).toDomain() }
                                .onSuccess { _events.tryEmit(JamRealtimeEvent.ParticipantUpsert(it)) }
                        }
                    }

                    "jam_queue" -> {
                        if (opType == "DELETE") {
                            val id = oldRecord?.get("id").asStringOrNull()
                            if (!id.isNullOrBlank()) {
                                _events.tryEmit(JamRealtimeEvent.QueueDeleted(id))
                            }
                        } else if (record != null) {
                            runCatching { gson.fromJson(record, JamQueueItemDto::class.java).toDomain() }
                                .getOrNull()
                                ?.let { _events.tryEmit(JamRealtimeEvent.QueueUpsert(it)) }
                        }
                    }

                    "jam_votes" -> {
                        if (opType == "DELETE") {
                            val id = oldRecord?.get("id").asStringOrNull()
                            val uid = oldRecord?.get("user_id").asStringOrNull()
                            _events.tryEmit(JamRealtimeEvent.VoteDeleted(id, uid))
                        } else if (record != null) {
                            runCatching { gson.fromJson(record, JamVoteDto::class.java).toDomain() }
                                .onSuccess { _events.tryEmit(JamRealtimeEvent.VoteUpsert(it)) }
                        }
                    }

                    "jam_messages" -> {
                        if (opType != "DELETE" && record != null) {
                            runCatching { gson.fromJson(record, JamMessageDto::class.java).toDomain() }
                                .onSuccess { _events.tryEmit(JamRealtimeEvent.JamChatUpsert(it)) }
                        }
                    }
                }
            }

            "broadcast" -> {
                val bEvent = payload.get("event").asStringOrNull() ?: return
                val bBody = payload.get("payload")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
                _events.tryEmit(JamRealtimeEvent.BroadcastMessage(bEvent, bBody))
            }

            "presence_state" -> {
                synchronized(presenceUsers) {
                    presenceUsers.clear()
                    presenceUsers.addAll(payload.keySet())
                    _events.tryEmit(JamRealtimeEvent.PresenceChanged(presenceUsers.toSet()))
                }
            }

            "presence_diff" -> {
                val joins = payload.get("joins")?.takeIf { it.isJsonObject }?.asJsonObject?.keySet().orEmpty()
                val leaves = payload.get("leaves")?.takeIf { it.isJsonObject }?.asJsonObject?.keySet().orEmpty()
                synchronized(presenceUsers) {
                    presenceUsers.addAll(joins)
                    presenceUsers.removeAll(leaves)
                    _events.tryEmit(JamRealtimeEvent.PresenceChanged(presenceUsers.toSet()))
                }
            }

            "phx_error" -> {
                _connectionState.value = JamConnectionStatus.ERROR
                scheduleReconnect()
            }
        }
    }
}
