package com.spoopify.music.data.supabase

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import com.spoopify.music.domain.model.DirectMessageItem
import com.spoopify.music.domain.model.FriendRequestDirection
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
import java.time.Instant
import java.time.OffsetDateTime

object SupabaseTimestamps {
    fun parseEpochMs(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val trimmed = raw.trim()
        return runCatching { OffsetDateTime.parse(trimmed).toInstant().toEpochMilli() }
            .recoverCatching { Instant.parse(trimmed).toEpochMilli() }
            .recoverCatching {
                // Handle space separator returned by some Postgres casts: "2026-11-25 21:30:00.123+00"
                val iso = trimmed.replace(' ', 'T').let {
                    if (it.endsWith("+00")) "${it}:00" else it
                }
                OffsetDateTime.parse(iso).toInstant().toEpochMilli()
            }
            .getOrDefault(0L)
    }
}

data class JamRoomDto(
    @SerializedName("id") val id: String = "",
    @SerializedName("room_code") val room_code: String = "",
    @SerializedName("room_name") val room_name: String? = null,
    @SerializedName("host_id") val host_id: String = "",
    @SerializedName("is_private") val is_private: Boolean = true,
    @SerializedName("max_participants") val max_participants: Int = 20,
    @SerializedName("has_passcode") val has_passcode: Boolean = false,
    @SerializedName("is_locked") val is_locked: Boolean = false,
    @SerializedName("allow_guest_add_queue") val allow_guest_add_queue: Boolean = true,
    @SerializedName("allow_guest_vote_skip") val allow_guest_vote_skip: Boolean = true,
    @SerializedName("allow_guest_playback_control") val allow_guest_playback_control: Boolean = false,
    @SerializedName("skip_vote_threshold") val skip_vote_threshold: Float = 0.5f,
    @SerializedName("playback_speed") val playback_speed: Float = 1.0f,
    @SerializedName("playback_seq") val playback_seq: Long = 1L,
    @SerializedName("current_track") val current_track: JsonElement? = null,
    @SerializedName("playback_position_ms") val playback_position_ms: Long = 0L,
    @SerializedName("is_playing") val is_playing: Boolean = false,
    @SerializedName("updated_at") val updated_at: String? = null,
    @SerializedName("track_changed_at") val track_changed_at: String? = null,
    @SerializedName("created_at") val created_at: String? = null
) {
    fun toDomain(): JamRoom = JamRoom(
        id = id,
        roomCode = room_code,
        roomName = room_name?.takeIf { it.isNotBlank() } ?: "Spoopify Jam",
        hostId = host_id,
        isPrivate = is_private,
        maxParticipants = max_participants,
        hasPasscode = has_passcode,
        isLocked = is_locked,
        allowGuestAddQueue = allow_guest_add_queue,
        allowGuestVoteSkip = allow_guest_vote_skip,
        allowGuestPlaybackControl = allow_guest_playback_control,
        skipVoteThreshold = skip_vote_threshold.coerceIn(0.1f, 1.0f),
        playbackSpeed = playback_speed.coerceIn(0.5f, 2.0f),
        playbackSeq = playback_seq,
        currentTrack = TrackPayloadJson.parse(current_track),
        playbackPositionMs = playback_position_ms.coerceAtLeast(0L),
        isPlaying = is_playing,
        updatedAtMs = SupabaseTimestamps.parseEpochMs(updated_at),
        trackChangedAtMs = SupabaseTimestamps.parseEpochMs(track_changed_at),
        createdAtMs = SupabaseTimestamps.parseEpochMs(created_at)
    )
}

data class PublicJamDto(
    @SerializedName("id") val id: String = "",
    @SerializedName("room_code") val room_code: String = "",
    @SerializedName("room_name") val room_name: String? = null,
    @SerializedName("host_id") val host_id: String = "",
    @SerializedName("host_name") val host_name: String? = null,
    @SerializedName("max_participants") val max_participants: Int = 20,
    @SerializedName("participant_count") val participant_count: Int = 1,
    @SerializedName("has_passcode") val has_passcode: Boolean = false,
    @SerializedName("is_locked") val is_locked: Boolean = false,
    @SerializedName("current_track") val current_track: JsonElement? = null,
    @SerializedName("is_playing") val is_playing: Boolean = false,
    @SerializedName("updated_at") val updated_at: String? = null
) {
    fun toDomain(): PublicJamSummary = PublicJamSummary(
        id = id,
        roomCode = room_code,
        roomName = room_name?.takeIf { it.isNotBlank() } ?: "Spoopify Jam",
        hostId = host_id,
        hostName = host_name?.takeIf { it.isNotBlank() }?.let { if (it.startsWith("@")) it else "@$it" } ?: "Host",
        maxParticipants = max_participants,
        participantCount = participant_count,
        hasPasscode = has_passcode,
        isLocked = is_locked,
        currentTrack = TrackPayloadJson.parse(current_track),
        isPlaying = is_playing,
        updatedAtMs = SupabaseTimestamps.parseEpochMs(updated_at)
    )
}

data class JamParticipantDto(
    @SerializedName("id") val id: String = "",
    @SerializedName("room_id") val room_id: String = "",
    @SerializedName("user_id") val user_id: String = "",
    @SerializedName("display_name") val display_name: String? = null,
    @SerializedName("is_host") val is_host: Boolean = false,
    @SerializedName("is_online") val is_online: Boolean = true,
    @SerializedName("last_seen_at") val last_seen_at: String? = null,
    @SerializedName("joined_at") val joined_at: String? = null
) {
    fun toDomain(): JamParticipant = JamParticipant(
        id = id,
        roomId = room_id,
        userId = user_id,
        displayName = display_name?.takeIf { it.isNotBlank() }?.let { if (it.startsWith("@")) it else "@$it" } ?: "@user",
        isHost = is_host,
        isOnline = is_online,
        lastSeenAtMs = SupabaseTimestamps.parseEpochMs(last_seen_at),
        joinedAtMs = SupabaseTimestamps.parseEpochMs(joined_at)
    )
}

data class JamQueueItemDto(
    @SerializedName("id") val id: String = "",
    @SerializedName("room_id") val room_id: String = "",
    @SerializedName("track_data") val track_data: JsonElement? = null,
    @SerializedName("added_by") val added_by: String? = null,
    @SerializedName("added_by_name") val added_by_name: String? = null,
    @SerializedName("position") val position: Int = 0,
    @SerializedName("created_at") val created_at: String? = null,
    @SerializedName("is_played") val is_played: Boolean = false
) {
    fun toDomain(): JamQueueItem? {
        val parsed = TrackPayloadJson.parse(track_data) ?: return null
        return JamQueueItem(
            id = id,
            roomId = room_id,
            track = parsed,
            addedBy = added_by,
            addedByName = added_by_name?.takeIf { it.isNotBlank() }?.let { if (it.startsWith("@")) it else "@$it" } ?: "@user",
            position = position,
            createdAtMs = SupabaseTimestamps.parseEpochMs(created_at),
            isPlayed = is_played
        )
    }
}

data class JamVoteDto(
    @SerializedName("id") val id: String = "",
    @SerializedName("room_id") val room_id: String = "",
    @SerializedName("user_id") val user_id: String = "",
    @SerializedName("vote") val vote: String = "skip",
    @SerializedName("created_at") val created_at: String? = null
) {
    fun toDomain(): JamVote = JamVote(
        id = id,
        roomId = room_id,
        userId = user_id,
        vote = vote,
        createdAtMs = SupabaseTimestamps.parseEpochMs(created_at)
    )
}

object TrackPayloadJson {
    fun parse(element: JsonElement?): JamTrackPayload? {
        if (element == null || element.isJsonNull) return null
        val obj = when {
            element.isJsonObject -> element.asJsonObject
            element.isJsonPrimitive && element.asJsonPrimitive.isString -> {
                runCatching { JsonParser.parseString(element.asString).asJsonObject }.getOrNull()
            }
            else -> null
        } ?: return null

        val title = obj.getStringOrNull("title") ?: return null
        return JamTrackPayload(
            id = obj.getStringOrNull("id") ?: "jam_${title.hashCode()}",
            title = title,
            artist = obj.getStringOrNull("artist") ?: "Unknown Artist",
            album = obj.getStringOrNull("album") ?: "",
            durationMs = obj.getLongOrDefault("durationMs", 0L),
            artworkUrl = obj.getStringOrNull("artworkUrl"),
            streamUrl = obj.getStringOrNull("streamUrl") ?: "",
            mimeHint = obj.getStringOrNull("mimeHint"),
            sourceLabel = obj.getStringOrNull("sourceLabel") ?: "Online",
            isLocalOnly = obj.getBooleanOrDefault("isLocalOnly", false)
        )
    }

    fun toJsonObject(payload: JamTrackPayload): JsonObject = JsonObject().apply {
        addProperty("id", payload.id)
        addProperty("title", payload.title)
        addProperty("artist", payload.artist)
        addProperty("album", payload.album)
        addProperty("durationMs", payload.durationMs)
        payload.artworkUrl?.let { addProperty("artworkUrl", it) }
        addProperty("streamUrl", payload.streamUrl)
        payload.mimeHint?.let { addProperty("mimeHint", it) }
        addProperty("sourceLabel", payload.sourceLabel)
        addProperty("isLocalOnly", payload.isLocalOnly)
    }

    private fun JsonObject.getStringOrNull(key: String): String? =
        get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString

    private fun JsonObject.getLongOrDefault(key: String, default: Long): Long =
        get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.let {
            runCatching { it.asLong }.getOrDefault(default)
        } ?: default

    private fun JsonObject.getBooleanOrDefault(key: String, default: Boolean): Boolean =
        get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.let {
            runCatching { it.asBoolean }.getOrDefault(default)
        } ?: default
}

data class UserProfileDto(
    @SerializedName("id") val id: String = "",
    @SerializedName("username") val username: String = "",
    @SerializedName("is_online") val is_online: Boolean = false,
    @SerializedName("last_seen_at") val last_seen_at: String? = null
) {
    fun toDomain(): UserProfile = UserProfile(
        id = id,
        username = username,
        isOnline = is_online,
        lastSeenAtMs = SupabaseTimestamps.parseEpochMs(last_seen_at)
    )
}

data class UsernameSearchDto(
    @SerializedName("user_id") val user_id: String = "",
    @SerializedName("username") val username: String = "",
    @SerializedName("is_online") val is_online: Boolean = false,
    @SerializedName("last_seen_at") val last_seen_at: String? = null,
    @SerializedName("is_friend") val is_friend: Boolean = false,
    @SerializedName("outgoing_pending") val outgoing_pending: Boolean = false,
    @SerializedName("incoming_pending") val incoming_pending: Boolean = false
) {
    fun toDomain(): UsernameSearchResult = UsernameSearchResult(
        userId = user_id,
        username = username,
        isOnline = is_online,
        lastSeenAtMs = SupabaseTimestamps.parseEpochMs(last_seen_at),
        isFriend = is_friend,
        outgoingPending = outgoing_pending,
        incomingPending = incoming_pending
    )
}

data class FriendRequestDto(
    @SerializedName("id") val id: String = "",
    @SerializedName("sender_id") val sender_id: String = "",
    @SerializedName("receiver_id") val receiver_id: String = "",
    @SerializedName("direction") val direction: String = "incoming",
    @SerializedName("counterparty_user_id") val counterparty_user_id: String = "",
    @SerializedName("counterparty_username") val counterparty_username: String = "",
    @SerializedName("status") val status: String = "pending",
    @SerializedName("created_at") val created_at: String? = null
) {
    fun toDomain(): FriendRequestItem = FriendRequestItem(
        id = id,
        senderId = sender_id,
        receiverId = receiver_id,
        direction = if (direction.equals("outgoing", ignoreCase = true)) {
            FriendRequestDirection.OUTGOING
        } else {
            FriendRequestDirection.INCOMING
        },
        counterpartyUserId = counterparty_user_id,
        counterpartyUsername = counterparty_username,
        status = status,
        createdAtMs = SupabaseTimestamps.parseEpochMs(created_at)
    )
}

data class FriendSummaryDto(
    @SerializedName("friend_user_id") val friend_user_id: String = "",
    @SerializedName("username") val username: String = "",
    @SerializedName("is_online") val is_online: Boolean = false,
    @SerializedName("last_seen_at") val last_seen_at: String? = null,
    @SerializedName("conversation_id") val conversation_id: String? = null,
    @SerializedName("unread_count") val unread_count: Int = 0,
    @SerializedName("last_message_preview") val last_message_preview: String? = null,
    @SerializedName("last_message_at") val last_message_at: String? = null,
    @SerializedName("now_playing_title") val now_playing_title: String? = null,
    @SerializedName("now_playing_artist") val now_playing_artist: String? = null,
    @SerializedName("now_playing_updated_at") val now_playing_updated_at: String? = null
) {
    fun toDomain(): FriendSummary = FriendSummary(
        friendUserId = friend_user_id,
        username = username,
        isOnline = is_online,
        lastSeenAtMs = SupabaseTimestamps.parseEpochMs(last_seen_at),
        conversationId = conversation_id,
        unreadCount = unread_count,
        lastMessagePreview = last_message_preview,
        lastMessageAtMs = SupabaseTimestamps.parseEpochMs(last_message_at),
        nowPlayingTitle = now_playing_title?.takeIf { it.isNotBlank() },
        nowPlayingArtist = now_playing_artist?.takeIf { it.isNotBlank() },
        nowPlayingUpdatedAtMs = SupabaseTimestamps.parseEpochMs(now_playing_updated_at)
    )
}

data class DirectMessageDto(
    @SerializedName("id") val id: String = "",
    @SerializedName("conversation_id") val conversation_id: String = "",
    @SerializedName("sender_id") val sender_id: String = "",
    @SerializedName("sender_username") val sender_username: String = "",
    @SerializedName("body") val body: String = "",
    @SerializedName("image_url") val image_url: String? = null,
    @SerializedName("created_at") val created_at: String? = null,
    @SerializedName("read_at") val read_at: String? = null
) {
    fun toDomain(): DirectMessageItem = DirectMessageItem(
        id = id,
        conversationId = conversation_id,
        senderId = sender_id,
        senderUsername = sender_username,
        body = body,
        imageUrl = image_url?.takeIf { it.isNotBlank() },
        createdAtMs = SupabaseTimestamps.parseEpochMs(created_at).let { if (it > 0L) it else System.currentTimeMillis() },
        readAtMs = SupabaseTimestamps.parseEpochMs(read_at).takeIf { it > 0L }
    )
}

data class JamMessageDto(
    @SerializedName("id") val id: String = "",
    @SerializedName("room_id") val room_id: String = "",
    @SerializedName("sender_id") val sender_id: String = "",
    @SerializedName("sender_username") val sender_username: String = "",
    @SerializedName("body") val body: String = "",
    @SerializedName("created_at") val created_at: String? = null
) {
    fun toDomain(): JamChatMessage = JamChatMessage(
        id = id,
        userId = sender_id,
        senderName = sender_username.let { if (it.startsWith("@")) it else "@$it" },
        text = body,
        timestampMs = SupabaseTimestamps.parseEpochMs(created_at).let { if (it > 0L) it else System.currentTimeMillis() }
    )
}
