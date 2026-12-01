package com.spoopify.music.domain.model

import kotlin.math.ceil

data class SupabaseUser(
    val id: String,
    val email: String,
    val username: String? = null,
    val displayName: String = username.orEmpty()
) {
    val resolvedUsernameOrNull: String? get() = username?.takeIf { UsernameValidator.isValid(it) }
    val handleText: String get() = resolvedUsernameOrNull?.let { "@$it" }.orEmpty()
}

data class SupabaseSession(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtEpochSec: Long,
    val user: SupabaseUser
) {
    fun isExpiredOrExpiring(nowEpochSec: Long = System.currentTimeMillis() / 1000L, leewaySec: Long = 60L): Boolean {
        return expiresAtEpochSec <= (nowEpochSec + leewaySec)
    }
}

sealed interface AuthUiState {
    data object Loading : AuthUiState
    data object SignedOut : AuthUiState
    data class AwaitingEmailConfirmation(val email: String) : AuthUiState
    data class SignedIn(val session: SupabaseSession) : AuthUiState
}

data class JamTrackPayload(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val artworkUrl: String? = null,
    val streamUrl: String = "",
    val mimeHint: String? = null,
    val sourceLabel: String = "Online",
    val isLocalOnly: Boolean = false
) {
    val isDirectlyStreamable: Boolean
        get() = streamUrl.startsWith("http://", ignoreCase = true) || streamUrl.startsWith("https://", ignoreCase = true)

    fun toTrack(): Track = Track(
        id = id,
        title = title,
        artist = artist,
        album = album.ifBlank { "Jam Session" },
        durationMs = durationMs,
        filePath = streamUrl,
        artworkPath = artworkUrl,
        mimeType = mimeHint.orEmpty(),
        sourceUrl = streamUrl.ifBlank { null }
    )

    companion object {
        fun fromOnlineResult(res: OnlineSearchResult): JamTrackPayload = JamTrackPayload(
            id = res.id,
            title = res.title,
            artist = res.artist,
            album = res.album,
            durationMs = res.durationMs,
            artworkUrl = res.artworkUrl,
            streamUrl = res.streamUrl,
            mimeHint = res.mimeHint,
            sourceLabel = res.matchedSourceLabel,
            isLocalOnly = false
        )

        fun fromTrack(track: Track): JamTrackPayload {
            val remoteUrl = track.sourceUrl?.takeIf {
                it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
            } ?: track.filePath.takeIf {
                it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
            }
            val artworkRemote = track.artworkPath?.takeIf {
                it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
            }
            return JamTrackPayload(
                id = track.id,
                title = track.title,
                artist = track.artist,
                album = track.album,
                durationMs = track.durationMs,
                artworkUrl = artworkRemote,
                streamUrl = remoteUrl.orEmpty(),
                mimeHint = track.mimeType.takeIf { it.isNotBlank() },
                sourceLabel = if (remoteUrl != null) "Online" else "Local Library",
                isLocalOnly = remoteUrl == null
            )
        }
    }
}

data class JamRoom(
    val id: String,
    val roomCode: String,
    val roomName: String,
    val hostId: String,
    val isPrivate: Boolean,
    val maxParticipants: Int,
    val hasPasscode: Boolean = false,
    val isLocked: Boolean = false,
    val allowGuestAddQueue: Boolean = true,
    val allowGuestVoteSkip: Boolean = true,
    val allowGuestPlaybackControl: Boolean = false,
    val skipVoteThreshold: Float = 0.5f,
    val playbackSpeed: Float = 1.0f,
    val playbackSeq: Long = 1L,
    val currentTrack: JamTrackPayload? = null,
    val playbackPositionMs: Long = 0L,
    val isPlaying: Boolean = false,
    val updatedAtMs: Long = 0L,
    val trackChangedAtMs: Long = 0L,
    val createdAtMs: Long = 0L
) {
    fun canControlPlayback(userId: String): Boolean = userId == hostId || allowGuestPlaybackControl
    fun canAddToQueue(userId: String): Boolean = userId == hostId || allowGuestAddQueue
    fun canVoteSkip(userId: String): Boolean = userId == hostId || allowGuestVoteSkip
}

data class PublicJamSummary(
    val id: String,
    val roomCode: String,
    val roomName: String,
    val hostId: String,
    val hostName: String,
    val maxParticipants: Int,
    val participantCount: Int,
    val hasPasscode: Boolean,
    val isLocked: Boolean,
    val currentTrack: JamTrackPayload?,
    val isPlaying: Boolean,
    val updatedAtMs: Long
)

data class RecentJamEntry(
    val roomCode: String,
    val roomName: String,
    val hostName: String = "",
    val joinedAtMs: Long = System.currentTimeMillis()
)

data class JamParticipant(
    val id: String,
    val roomId: String,
    val userId: String,
    val displayName: String,
    val isHost: Boolean,
    val isOnline: Boolean,
    val lastSeenAtMs: Long,
    val joinedAtMs: Long
)

data class JamQueueItem(
    val id: String,
    val roomId: String,
    val track: JamTrackPayload,
    val addedBy: String?,
    val addedByName: String,
    val position: Int,
    val createdAtMs: Long,
    val isPlayed: Boolean = false
)

data class JamVote(
    val id: String,
    val roomId: String,
    val userId: String,
    val vote: String,
    val createdAtMs: Long
)

data class JamChatMessage(
    val id: String,
    val userId: String,
    val senderName: String,
    val text: String,
    val timestampMs: Long
)

data class JamReaction(
    val id: String,
    val userId: String,
    val senderName: String,
    val emoji: String,
    val timestampMs: Long
)

enum class JamConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR
}

data class JamSyncStatus(
    val driftMs: Long = 0L,
    val serverOffsetMs: Long = 0L,
    val lastSyncedAtMs: Long = 0L,
    val statusText: String = "Synced"
)

data class JamUiState(
    val activeRoom: JamRoom? = null,
    val activeRoomPasscode: String? = null,
    val participants: List<JamParticipant> = emptyList(),
    val presenceOnlineUserIds: Set<String> = emptySet(),
    val queue: List<JamQueueItem> = emptyList(),
    val activeSkipVoterIds: Set<String> = emptySet(),
    val chatMessages: List<JamChatMessage> = emptyList(),
    val recentReactions: List<JamReaction> = emptyList(),
    val connectionStatus: JamConnectionStatus = JamConnectionStatus.DISCONNECTED,
    val syncStatus: JamSyncStatus = JamSyncStatus(),
    val publicRooms: List<PublicJamSummary> = emptyList(),
    val recentRooms: List<RecentJamEntry> = emptyList(),
    val isLoadingRooms: Boolean = false,
    val isBusy: Boolean = false,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val unavailableTrackReason: String? = null,
    val currentUserId: String? = null,
    val currentUsername: String? = null,
    val currentDisplayName: String = currentUsername.orEmpty()
) {
    val isInJam: Boolean get() = activeRoom != null
    val isHost: Boolean get() = activeRoom != null && activeRoom.hostId == currentUserId
    val canControlPlayback: Boolean get() = activeRoom != null && currentUserId != null && activeRoom.canControlPlayback(currentUserId)
    val canAddToQueue: Boolean get() = activeRoom != null && currentUserId != null && activeRoom.canAddToQueue(currentUserId)
    val canVoteSkip: Boolean get() = activeRoom != null && currentUserId != null && activeRoom.canVoteSkip(currentUserId)
    val hasVotedToSkip: Boolean get() = currentUserId != null && activeSkipVoterIds.contains(currentUserId)

    val requiredSkipVotes: Int
        get() {
            val room = activeRoom ?: return 1
            val activeCount = participants.count {
                it.isOnline || presenceOnlineUserIds.contains(it.userId)
            }.coerceAtLeast(participants.size).coerceAtLeast(1)
            return ceil(activeCount * room.skipVoteThreshold.toDouble()).toInt().coerceAtLeast(1)
        }
}
