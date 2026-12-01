package com.spoopify.music.data.supabase

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.spoopify.music.domain.model.DirectMessageItem
import com.spoopify.music.domain.model.FriendRequestItem
import com.spoopify.music.domain.model.FriendSummary
import com.spoopify.music.domain.model.JamChatMessage
import com.spoopify.music.domain.model.JamParticipant
import com.spoopify.music.domain.model.JamQueueItem
import com.spoopify.music.domain.model.JamRoom
import com.spoopify.music.domain.model.JamTrackPayload
import com.spoopify.music.domain.model.JamVote
import com.spoopify.music.domain.model.PublicJamSummary
import com.spoopify.music.domain.model.UserProfile
import com.spoopify.music.domain.model.UsernameSearchResult
import com.spoopify.music.domain.model.UsernameValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

data class CreateJamResponse(
    val roomId: String,
    val roomCode: String
)

data class JoinJamResponse(
    val roomId: String,
    val roomCode: String,
    val hostId: String
)

data class SkipVoteResponse(
    val voted: Boolean,
    val votes: Int,
    val required: Int,
    val skipped: Boolean
)

data class LeaveJamResponse(
    val ended: Boolean,
    val shouldDeleteRoom: Boolean = false,
    val newHostId: String? = null
)

data class HostClaimResponse(
    val transferred: Boolean,
    val hostId: String?
)

data class SendFriendRequestResponse(
    val requestId: String,
    val status: String,
    val targetUserId: String,
    val targetUsername: String
)

data class ConversationCreatedResponse(
    val conversationId: String,
    val friendUserId: String,
    val friendUsername: String
)

class SupabaseRestClient(
    private val authClient: SupabaseAuthClient,
    private val config: SupabaseConfig = SupabaseConfig(),
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    private val gson = Gson()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private inline fun <reified T> decodeDtoList(raw: String): List<T> {
        val type = TypeToken.getParameterized(List::class.java, T::class.java).type
        return gson.fromJson<List<T>>(raw, type) ?: emptyList()
    }

    suspend fun getServerTimeMs(): Result<Long> = callRpc("get_server_time", JsonObject()).mapCatching { raw ->
        raw.trim().removeSurrounding("\"").toLong()
    }

    suspend fun listPublicJams(): Result<List<PublicJamSummary>> = callRpc("list_public_jams", JsonObject()).mapCatching { raw ->
        decodeDtoList<PublicJamDto>(raw)
            .map { it.toDomain() }
            .filter { it.participantCount > 0 }
    }

    suspend fun createJamRoom(
        isPrivate: Boolean,
        maxParticipants: Int,
        displayName: String,
        roomName: String,
        passcode: String?,
        allowGuestAddQueue: Boolean,
        allowGuestVoteSkip: Boolean,
        allowGuestPlaybackControl: Boolean,
        skipVoteThreshold: Float
    ): Result<CreateJamResponse> {
        val params = JsonObject().apply {
            addProperty("p_is_private", isPrivate)
            addProperty("p_max_participants", maxParticipants)
            addProperty("p_display_name", displayName)
            addProperty("p_room_name", roomName)
            if (passcode.isNullOrBlank()) add("p_passcode", null) else addProperty("p_passcode", passcode)
            addProperty("p_allow_guest_add_queue", allowGuestAddQueue)
            addProperty("p_allow_guest_vote_skip", allowGuestVoteSkip)
            addProperty("p_allow_guest_playback_control", allowGuestPlaybackControl)
            addProperty("p_skip_vote_threshold", skipVoteThreshold)
        }
        return callRpc("create_jam_room", params).mapCatching { raw ->
            val arr = JsonParser.parseString(raw).asJsonArray
            val obj = arr.first().asJsonObject
            CreateJamResponse(
                roomId = obj.get("room_id").asString,
                roomCode = obj.get("room_code").asString
            )
        }
    }

    suspend fun joinJamRoom(
        roomCode: String,
        displayName: String,
        passcode: String?
    ): Result<JoinJamResponse> {
        val params = JsonObject().apply {
            addProperty("p_room_code", roomCode.trim().uppercase())
            addProperty("p_display_name", displayName)
            if (passcode.isNullOrBlank()) add("p_passcode", null) else addProperty("p_passcode", passcode)
        }
        return callRpc("join_jam_room", params).mapCatching { raw ->
            val arr = JsonParser.parseString(raw).asJsonArray
            val obj = arr.first().asJsonObject
            JoinJamResponse(
                roomId = obj.get("room_id").asString,
                roomCode = obj.get("room_code").asString,
                hostId = obj.get("host_id").asString
            )
        }
    }

    suspend fun getRoom(roomId: String): Result<JamRoom?> = executeRest(
        method = "GET",
        path = "/jam_rooms?id=eq.$roomId&select=*",
        body = null
    ).mapCatching { raw ->
        decodeDtoList<JamRoomDto>(raw).firstOrNull()?.toDomain()
    }

    suspend fun getParticipants(roomId: String): Result<List<JamParticipant>> = executeRest(
        method = "GET",
        path = "/jam_participants?room_id=eq.$roomId&order=is_host.desc,joined_at.asc&select=*",
        body = null
    ).mapCatching { raw ->
        decodeDtoList<JamParticipantDto>(raw).map { it.toDomain() }
    }

    suspend fun getQueue(roomId: String): Result<List<JamQueueItem>> = executeRest(
        method = "GET",
        path = "/jam_queue?room_id=eq.$roomId&is_played=eq.false&order=position.asc,created_at.asc&select=*",
        body = null
    ).mapCatching { raw ->
        decodeDtoList<JamQueueItemDto>(raw).mapNotNull { it.toDomain() }
    }

    suspend fun getVotes(roomId: String): Result<List<JamVote>> = executeRest(
        method = "GET",
        path = "/jam_votes?room_id=eq.$roomId&select=*",
        body = null
    ).mapCatching { raw ->
        decodeDtoList<JamVoteDto>(raw).map { it.toDomain() }
    }

    suspend fun updatePlayback(
        roomId: String,
        currentTrack: JamTrackPayload? = null,
        updateTrack: Boolean,
        playbackPositionMs: Long,
        isPlaying: Boolean,
        playbackSpeed: Float? = null
    ): Result<JamRoom> {
        val params = JsonObject().apply {
            addProperty("p_room_id", roomId)
            if (updateTrack && currentTrack != null) {
                add("p_current_track", TrackPayloadJson.toJsonObject(currentTrack))
            } else {
                add("p_current_track", null)
            }
            addProperty("p_update_track", updateTrack)
            addProperty("p_playback_position_ms", playbackPositionMs.coerceAtLeast(0L))
            addProperty("p_is_playing", isPlaying)
            if (playbackSpeed != null) addProperty("p_playback_speed", playbackSpeed) else add("p_playback_speed", null)
        }
        return callRpc("update_jam_playback", params).mapCatching { raw ->
            gson.fromJson(raw, JamRoomDto::class.java).toDomain()
        }
    }

    suspend fun advanceTrack(roomId: String, queueItemId: String? = null): Result<JamRoom> {
        val params = JsonObject().apply {
            addProperty("p_room_id", roomId)
            if (queueItemId != null) addProperty("p_queue_item_id", queueItemId) else add("p_queue_item_id", null)
        }
        return callRpc("advance_jam_track", params).mapCatching { raw ->
            gson.fromJson(raw, JamRoomDto::class.java).toDomain()
        }
    }

    suspend fun addQueueItem(
        roomId: String,
        track: JamTrackPayload,
        addedByName: String
    ): Result<JamQueueItem> {
        val params = JsonObject().apply {
            addProperty("p_room_id", roomId)
            add("p_track_data", TrackPayloadJson.toJsonObject(track))
            addProperty("p_added_by_name", addedByName)
        }
        return callRpc("add_jam_queue_item", params).mapCatching { raw ->
            gson.fromJson(raw, JamQueueItemDto::class.java).toDomain()
                ?: throw IllegalStateException("Malformed queue item response")
        }
    }

    suspend fun removeQueueItem(itemId: String): Result<Unit> = executeRest(
        method = "DELETE",
        path = "/jam_queue?id=eq.$itemId",
        body = null
    ).map { Unit }

    suspend fun reorderQueue(roomId: String, orderedIds: List<String>): Result<Unit> {
        val arr = JsonArray().apply { orderedIds.forEach { add(it) } }
        val params = JsonObject().apply {
            addProperty("p_room_id", roomId)
            add("p_ordered_ids", arr)
        }
        return callRpc("reorder_jam_queue", params).map { Unit }
    }

    suspend fun clearQueue(roomId: String): Result<Unit> = callRpc(
        "clear_jam_queue",
        JsonObject().apply { addProperty("p_room_id", roomId) }
    ).map { Unit }

    suspend fun castSkipVote(roomId: String, toggle: Boolean = true): Result<SkipVoteResponse> {
        val params = JsonObject().apply {
            addProperty("p_room_id", roomId)
            addProperty("p_toggle", toggle)
        }
        return callRpc("cast_skip_vote", params).mapCatching { raw ->
            val obj = JsonParser.parseString(raw).asJsonObject
            SkipVoteResponse(
                voted = obj.get("voted").asBoolean,
                votes = obj.get("votes").asInt,
                required = obj.get("required").asInt,
                skipped = obj.get("skipped").asBoolean
            )
        }
    }

    suspend fun leaveJam(roomId: String, myUserId: String): Result<LeaveJamResponse> {
        val params = JsonObject().apply { addProperty("p_room_id", roomId) }
        val rpcRes = callRpc("leave_jam", params).mapCatching { raw ->
            val obj = JsonParser.parseString(raw).asJsonObject
            LeaveJamResponse(
                ended = obj.get("ended")?.asBoolean ?: false,
                shouldDeleteRoom = obj.get("should_delete_room")?.asBoolean ?: false,
                newHostId = obj.get("new_host_id")?.takeIf { !it.isJsonNull }?.asString
            )
        }
        val info = rpcRes.getOrElse { LeaveJamResponse(ended = false) }
        // Clean up participant row under RLS, and delete orphan room if we were the last member/host
        executeRest("DELETE", "/jam_participants?room_id=eq.$roomId&user_id=eq.$myUserId", null)
        if (info.shouldDeleteRoom) {
            executeRest("DELETE", "/jam_rooms?id=eq.$roomId", null)
        }
        return rpcRes
    }

    suspend fun endJam(roomId: String): Result<Unit> = executeRest(
        method = "DELETE",
        path = "/jam_rooms?id=eq.$roomId",
        body = null
    ).map { Unit }

    suspend fun transferHost(roomId: String, newHostUserId: String): Result<Unit> = callRpc(
        "transfer_jam_host",
        JsonObject().apply {
            addProperty("p_room_id", roomId)
            addProperty("p_new_host_id", newHostUserId)
        }
    ).map { Unit }

    suspend fun kickParticipant(roomId: String, targetUserId: String): Result<Unit> {
        val banRes = callRpc(
            "ban_jam_participant",
            JsonObject().apply {
                addProperty("p_room_id", roomId)
                addProperty("p_target_user_id", targetUserId)
            }
        )
        if (banRes.isFailure) return banRes.map { Unit }
        return executeRest(
            method = "DELETE",
            path = "/jam_participants?room_id=eq.$roomId&user_id=eq.$targetUserId",
            body = null
        ).map { Unit }
    }

    suspend fun updateRoomSettings(
        roomId: String,
        roomName: String? = null,
        isPrivate: Boolean? = null,
        isLocked: Boolean? = null,
        maxParticipants: Int? = null,
        allowGuestAddQueue: Boolean? = null,
        allowGuestVoteSkip: Boolean? = null,
        allowGuestPlaybackControl: Boolean? = null,
        skipVoteThreshold: Float? = null,
        newPasscode: String? = null,
        clearPasscode: Boolean = false
    ): Result<JamRoom> {
        val params = JsonObject().apply {
            addProperty("p_room_id", roomId)
            if (roomName != null) addProperty("p_room_name", roomName) else add("p_room_name", null)
            if (isPrivate != null) addProperty("p_is_private", isPrivate) else add("p_is_private", null)
            if (isLocked != null) addProperty("p_is_locked", isLocked) else add("p_is_locked", null)
            if (maxParticipants != null) addProperty("p_max_participants", maxParticipants) else add("p_max_participants", null)
            if (allowGuestAddQueue != null) addProperty("p_allow_guest_add_queue", allowGuestAddQueue) else add("p_allow_guest_add_queue", null)
            if (allowGuestVoteSkip != null) addProperty("p_allow_guest_vote_skip", allowGuestVoteSkip) else add("p_allow_guest_vote_skip", null)
            if (allowGuestPlaybackControl != null) addProperty("p_allow_guest_playback_control", allowGuestPlaybackControl) else add("p_allow_guest_playback_control", null)
            if (skipVoteThreshold != null) addProperty("p_skip_vote_threshold", skipVoteThreshold) else add("p_skip_vote_threshold", null)
            if (newPasscode != null) addProperty("p_new_passcode", newPasscode) else add("p_new_passcode", null)
            addProperty("p_clear_passcode", clearPasscode)
        }
        return callRpc("update_jam_room_settings", params).mapCatching { raw ->
            gson.fromJson(raw, JamRoomDto::class.java).toDomain()
        }
    }

    suspend fun heartbeat(roomId: String, isOnline: Boolean = true): Result<Unit> = callRpc(
        "heartbeat_jam",
        JsonObject().apply {
            addProperty("p_room_id", roomId)
            addProperty("p_is_online", isOnline)
        }
    ).map { Unit }

    suspend fun claimHostIfDisconnected(roomId: String): Result<HostClaimResponse> = callRpc(
        "claim_host_if_disconnected",
        JsonObject().apply { addProperty("p_room_id", roomId) }
    ).mapCatching { raw ->
        val obj = JsonParser.parseString(raw).asJsonObject
        HostClaimResponse(
            transferred = obj.get("transferred")?.asBoolean ?: false,
            hostId = obj.get("host_id")?.takeIf { !it.isJsonNull }?.asString
        )
    }

    // ------------------------------------------------------------------------
    // Profiles & Unique Usernames
    // ------------------------------------------------------------------------

    suspend fun getMyProfile(): Result<UserProfile?> = callRpc("get_my_profile", JsonObject()).mapCatching { raw ->
        decodeDtoList<UserProfileDto>(raw).firstOrNull()?.toDomain()
    }

    suspend fun checkUsernameAvailable(username: String): Result<Boolean> {
        val norm = UsernameValidator.normalize(username)
        if (!UsernameValidator.isValid(norm)) return Result.success(false)
        return callRpc(
            "check_username_available",
            JsonObject().apply { addProperty("p_username", norm) }
        ).mapCatching { raw ->
            raw.trim().equals("true", ignoreCase = true)
        }
    }

    suspend fun setMyUsername(username: String): Result<UserProfile> {
        val norm = UsernameValidator.normalize(username)
        UsernameValidator.validationError(norm)?.let { return Result.failure(IllegalArgumentException(it)) }
        return callRpc(
            "set_my_username",
            JsonObject().apply { addProperty("p_username", norm) }
        ).mapCatching { raw ->
            decodeDtoList<UserProfileDto>(raw).firstOrNull()?.toDomain()
                ?: throw IllegalStateException("Profile update returned empty result")
        }
    }

    @Volatile
    private var presenceSupportsTrackParams: Boolean = true

    suspend fun updatePresenceHeartbeat(
        isOnline: Boolean,
        nowPlayingTitle: String? = null,
        nowPlayingArtist: String? = null
    ): Result<Unit> {
        val cleanTitle = nowPlayingTitle?.trim()?.takeIf { it.isNotEmpty() }?.take(120)
        val cleanArtist = nowPlayingArtist?.trim()?.takeIf { it.isNotEmpty() }?.take(120)
        if (presenceSupportsTrackParams) {
            val res = callRpc(
                "update_presence_heartbeat",
                JsonObject().apply {
                    addProperty("p_is_online", isOnline)
                    if (cleanTitle != null) addProperty("p_now_playing_title", cleanTitle) else add("p_now_playing_title", com.google.gson.JsonNull.INSTANCE)
                    if (cleanArtist != null) addProperty("p_now_playing_artist", cleanArtist) else add("p_now_playing_artist", com.google.gson.JsonNull.INSTANCE)
                }
            )
            if (res.isSuccess) return res.map { Unit }
            val msg = res.exceptionOrNull()?.message.orEmpty()
            if (msg.contains("Could not find the function", ignoreCase = true) ||
                msg.contains("PGRST202", ignoreCase = true)
            ) {
                presenceSupportsTrackParams = false
            } else {
                return res.map { Unit }
            }
        }
        return callRpc(
            "update_presence_heartbeat",
            JsonObject().apply { addProperty("p_is_online", isOnline) }
        ).map { Unit }
    }

    suspend fun searchUsersByUsername(query: String): Result<List<UsernameSearchResult>> {
        val clean = UsernameValidator.normalize(query)
        if (clean.length < 2) return Result.success(emptyList())
        return callRpc(
            "search_users_by_username",
            JsonObject().apply { addProperty("p_query", clean) }
        ).mapCatching { raw ->
            decodeDtoList<UsernameSearchDto>(raw).map { it.toDomain() }
        }
    }

    // ------------------------------------------------------------------------
    // Friends & Requests
    // ------------------------------------------------------------------------

    suspend fun listFriends(): Result<List<FriendSummary>> = callRpc("list_friends", JsonObject()).mapCatching { raw ->
        decodeDtoList<FriendSummaryDto>(raw).map { it.toDomain() }
    }

    suspend fun listFriendRequests(): Result<List<FriendRequestItem>> =
        callRpc("list_friend_requests", JsonObject()).mapCatching { raw ->
            decodeDtoList<FriendRequestDto>(raw).map { it.toDomain() }
        }

    suspend fun sendFriendRequest(targetUsername: String): Result<SendFriendRequestResponse> {
        val norm = UsernameValidator.normalize(targetUsername)
        UsernameValidator.validationError(norm)?.let { return Result.failure(IllegalArgumentException(it)) }
        return callRpc(
            "send_friend_request",
            JsonObject().apply { addProperty("p_target_username", norm) }
        ).mapCatching { raw ->
            val obj = JsonParser.parseString(raw).asJsonArray.first().asJsonObject
            SendFriendRequestResponse(
                requestId = obj.get("request_id").asString,
                status = obj.get("status").asString,
                targetUserId = obj.get("target_user_id").asString,
                targetUsername = obj.get("target_username").asString
            )
        }
    }

    suspend fun respondFriendRequest(requestId: String, accept: Boolean): Result<String> = callRpc(
        "respond_friend_request",
        JsonObject().apply {
            addProperty("p_request_id", requestId)
            addProperty("p_accept", accept)
        }
    ).mapCatching { raw ->
        raw.trim().removeSurrounding("\"")
    }

    suspend fun cancelFriendRequest(requestId: String): Result<Unit> = callRpc(
        "cancel_friend_request",
        JsonObject().apply { addProperty("p_request_id", requestId) }
    ).map { Unit }

    suspend fun removeFriend(myUserId: String, friendUserId: String): Result<Unit> {
        val low = minOf(myUserId, friendUserId)
        val high = maxOf(myUserId, friendUserId)
        return executeRest(
            method = "DELETE",
            path = "/friendships?user_low_id=eq.$low&user_high_id=eq.$high",
            body = null
        ).map { Unit }
    }

    // ------------------------------------------------------------------------
    // Direct Conversations & Messages
    // ------------------------------------------------------------------------

    suspend fun getOrCreateConversation(friendUserId: String): Result<ConversationCreatedResponse> = callRpc(
        "get_or_create_conversation",
        JsonObject().apply { addProperty("p_friend_user_id", friendUserId) }
    ).mapCatching { raw ->
        val obj = JsonParser.parseString(raw).asJsonArray.first().asJsonObject
        ConversationCreatedResponse(
            conversationId = obj.get("conversation_id").asString,
            friendUserId = obj.get("friend_user_id").asString,
            friendUsername = obj.get("friend_username").asString
        )
    }

    suspend fun getDirectMessages(conversationId: String, limit: Int = 80): Result<List<DirectMessageItem>> =
        executeRest(
            method = "GET",
            path = "/direct_messages?conversation_id=eq.$conversationId&order=created_at.asc&limit=$limit&select=*",
            body = null
        ).mapCatching { raw ->
            decodeDtoList<DirectMessageDto>(raw).map { it.toDomain() }
        }

    suspend fun uploadChatImage(
        conversationId: String,
        imageBytes: ByteArray,
        mimeType: String = "image/jpeg"
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val uid = authClient.currentSessionOrNull()?.user?.id
                ?: throw IllegalStateException("Sign in to send images")
            val token = authClient.getValidAccessToken(forceRefresh = false).getOrThrow()
            val cleanMime = when (mimeType.lowercase()) {
                "image/png" -> "image/png"
                "image/webp" -> "image/webp"
                "image/gif" -> "image/gif"
                else -> "image/jpeg"
            }
            val ext = when (cleanMime) {
                "image/png" -> "png"
                "image/webp" -> "webp"
                "image/gif" -> "gif"
                else -> "jpg"
            }
            val media = cleanMime.toMediaTypeOrNull() ?: "image/jpeg".toMediaType()
            val h2Client = httpClient.newBuilder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(45, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .build()
            val h1Client = h2Client.newBuilder()
                .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
                .build()

            var lastCode = 0
            var lastBody = ""
            var uploadedPath: String? = null
            for (attempt in 0 until 3) {
                val activeToken = if (attempt == 0) token else authClient.getValidAccessToken(forceRefresh = true).getOrElse { token }
                val attemptPath = "$uid/$conversationId/${UUID.randomUUID()}.$ext"
                val useMultipart = attempt != 1
                val reqBody = if (useMultipart) {
                    okhttp3.MultipartBody.Builder()
                        .setType(okhttp3.MultipartBody.FORM)
                        .addFormDataPart("cacheControl", "3600")
                        .addFormDataPart("file", "image.$ext", imageBytes.toRequestBody(media))
                        .build()
                } else {
                    imageBytes.toRequestBody(media)
                }
                val req = Request.Builder()
                    .url("${config.url}/storage/v1/object/chat-images/$attemptPath")
                    .addHeader("apikey", config.publishableKey)
                    .addHeader("Authorization", "Bearer $activeToken")
                    .addHeader("x-upsert", "false")
                    .post(reqBody)
                    .build()
                val clientForAttempt = if (attempt == 0) h2Client else h1Client
                val outcome = try {
                    clientForAttempt.newCall(req).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        Triple(resp.isSuccessful, resp.code, body)
                    }
                } catch (err: Throwable) {
                    if (attempt == 2) throw err
                    kotlinx.coroutines.delay(350L * (attempt + 1))
                    null
                }
                if (outcome == null) continue
                val (ok, code, body) = outcome
                if (ok) {
                    uploadedPath = attemptPath
                    break
                }
                lastCode = code
                lastBody = body
                // Retry transient Cloudflare/Storage 5xx (including 520) or auth token edge expiry (401/403 once)
                val transient = code in 500..599 || code == 408 || code == 429 || (attempt == 0 && (code == 401 || code == 403))
                if (!transient || attempt == 2) {
                    break
                }
                kotlinx.coroutines.delay(350L * (attempt + 1))
            }
            val finalPath = uploadedPath
                ?: throw IllegalStateException(parsePostgrestError(lastBody, "Image upload failed ($lastCode)"))
            "${config.url}/storage/v1/object/public/chat-images/$finalPath"
        }
    }

    suspend fun sendDirectMessage(
        conversationId: String,
        body: String,
        imageUrl: String? = null
    ): Result<DirectMessageItem> {
        val clean = body.trim()
        val cleanImage = imageUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (clean.isEmpty() && cleanImage == null) {
            return Result.failure(IllegalArgumentException("Message cannot be empty"))
        }
        return callRpc(
            "send_direct_message",
            JsonObject().apply {
                addProperty("p_conversation_id", conversationId)
                addProperty("p_body", clean)
                if (cleanImage != null) {
                    addProperty("p_image_url", cleanImage)
                }
            }
        ).mapCatching { raw ->
            gson.fromJson(raw, DirectMessageDto::class.java).toDomain()
        }
    }

    suspend fun markConversationRead(conversationId: String): Result<Int> = callRpc(
        "mark_conversation_read",
        JsonObject().apply { addProperty("p_conversation_id", conversationId) }
    ).mapCatching { raw ->
        raw.trim().toIntOrNull() ?: 0
    }

    // ------------------------------------------------------------------------
    // Durable & Realtime Jam Chat Messages
    // ------------------------------------------------------------------------

    suspend fun getJamMessages(roomId: String, limit: Int = 100): Result<List<JamChatMessage>> =
        executeRest(
            method = "GET",
            path = "/jam_messages?room_id=eq.$roomId&order=created_at.asc&limit=$limit&select=*",
            body = null
        ).mapCatching { raw ->
            decodeDtoList<JamMessageDto>(raw).map { it.toDomain() }
        }

    suspend fun sendJamMessage(roomId: String, body: String): Result<JamChatMessage> {
        val clean = body.trim()
        if (clean.isEmpty()) return Result.failure(IllegalArgumentException("Message cannot be empty"))
        return callRpc(
            "send_jam_message",
            JsonObject().apply {
                addProperty("p_room_id", roomId)
                addProperty("p_body", clean)
            }
        ).mapCatching { raw ->
            gson.fromJson(raw, JamMessageDto::class.java).toDomain()
        }
    }

    private suspend fun callRpc(fnName: String, params: JsonElement): Result<String> {
        return executeRest(
            method = "POST",
            path = "/rpc/$fnName",
            body = params.toString()
        )
    }

    private suspend fun executeRest(
        method: String,
        path: String,
        body: String?,
        retriedAfterRefresh: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        val tokenRes = authClient.getValidAccessToken(forceRefresh = false)
        val token = tokenRes.getOrElse { return@withContext Result.failure(it) }

        val (code, text) = executeRestWithTransientRetry(method, path, body, token, retriedAfterRefresh)
            .getOrElse { return@withContext Result.failure(it) }
        if (code == 401 && !retriedAfterRefresh) {
            val refreshed = authClient.refreshIfNeeded(force = true)
            if (refreshed.isSuccess) {
                return@withContext executeRest(method, path, body, retriedAfterRefresh = true)
            } else {
                return@withContext Result.failure(refreshed.exceptionOrNull() ?: IllegalStateException("Session expired"))
            }
        }
        Result.success(text)
    }

    private suspend fun executeRestWithTransientRetry(
        method: String,
        path: String,
        body: String?,
        token: String,
        retriedAfterRefresh: Boolean
    ): Result<Pair<Int, String>> {
        val backoffsMs = longArrayOf(0L, 450L, 1100L)
        var lastError: Throwable? = null
        for (attempt in backoffsMs.indices) {
            if (backoffsMs[attempt] > 0L) {
                kotlinx.coroutines.delay(backoffsMs[attempt])
            }
            val reqBuilder = Request.Builder()
                .url("${config.restBaseUrl}$path")
                .addHeader("apikey", config.publishableKey)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Accept", "application/json")

            when (method) {
                "GET" -> reqBuilder.get()
                "DELETE" -> reqBuilder.delete()
                "POST" -> reqBuilder
                    .addHeader("Content-Type", "application/json")
                    .post((body ?: "{}").toRequestBody(jsonMedia))
                "PATCH" -> reqBuilder
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Prefer", "return=representation")
                    .patch((body ?: "{}").toRequestBody(jsonMedia))
                else -> error("Unsupported HTTP method $method")
            }

            val callResult = runCatching {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val respBody = resp.body?.string().orEmpty()
                    if (resp.code == 401 && !retriedAfterRefresh) {
                        return@use RetryOrDone.Done(401 to respBody)
                    }
                    if (resp.code == 503 && attempt < backoffsMs.lastIndex) {
                        val transientMsg = parsePostgrestError(respBody, "Service reloading (503)")
                        return@use RetryOrDone.Transient(IllegalStateException(transientMsg))
                    }
                    if (!resp.isSuccessful) {
                        throw IllegalStateException(parsePostgrestError(respBody, "Request failed (${resp.code})"))
                    }
                    RetryOrDone.Done(resp.code to respBody)
                }
            }

            val outcome = callResult.getOrElse { err ->
                lastError = err
                return Result.failure(err)
            }
            when (outcome) {
                is RetryOrDone.Done -> return Result.success(outcome.value)
                is RetryOrDone.Transient -> lastError = outcome.error
            }
        }
        return Result.failure(lastError ?: IllegalStateException("Supabase Data API temporarily unavailable"))
    }

    private sealed interface RetryOrDone {
        data class Done(val value: Pair<Int, String>) : RetryOrDone
        data class Transient(val error: Throwable) : RetryOrDone
    }

    private fun parsePostgrestError(body: String, fallback: String): String {
        if (body.isBlank()) return fallback
        return runCatching {
            val obj = JsonParser.parseString(body).asJsonObject
            val errCode = obj.get("code")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
            val msg = obj.get("message")?.takeIf { !it.isJsonNull }?.asString
            val details = obj.get("details")?.takeIf { !it.isJsonNull }?.asString
            if (errCode.equals("PGRST002", ignoreCase = true) ||
                msg.orEmpty().contains("schema cache", ignoreCase = true)
            ) {
                return@runCatching "Could not query Supabase schema cache (PGRST002). Check Data API -> Exposed schemas ('public') in Supabase Dashboard."
            }
            when {
                !msg.isNullOrBlank() -> msg
                !details.isNullOrBlank() -> details
                else -> fallback
            }
        }.getOrDefault(fallback)
    }
}
