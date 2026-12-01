package com.spoopify.music.domain.model

object UsernameValidator {
    private val VALID_REGEX = Regex("^[a-z0-9_]{3,24}$")

    fun normalize(raw: String?): String = raw.orEmpty().trim().removePrefix("@").lowercase()

    fun isValid(raw: String?): Boolean = VALID_REGEX.matches(normalize(raw))

    fun validationError(raw: String?): String? {
        val norm = normalize(raw)
        return when {
            norm.isEmpty() -> "Enter a username"
            norm.length < 3 -> "Username must be at least 3 characters"
            norm.length > 24 -> "Username must be at most 24 characters"
            !VALID_REGEX.matches(norm) -> "Use only lowercase letters, numbers, and underscores"
            else -> null
        }
    }
}

data class UserProfile(
    val id: String,
    val username: String,
    val isOnline: Boolean = false,
    val lastSeenAtMs: Long = 0L
)

data class UsernameSearchResult(
    val userId: String,
    val username: String,
    val isOnline: Boolean = false,
    val lastSeenAtMs: Long = 0L,
    val isFriend: Boolean = false,
    val outgoingPending: Boolean = false,
    val incomingPending: Boolean = false
)

enum class FriendRequestDirection { INCOMING, OUTGOING }

data class FriendRequestItem(
    val id: String,
    val senderId: String,
    val receiverId: String,
    val direction: FriendRequestDirection,
    val counterpartyUserId: String,
    val counterpartyUsername: String,
    val status: String,
    val createdAtMs: Long = 0L
)

data class FriendSummary(
    val friendUserId: String,
    val username: String,
    val isOnline: Boolean = false,
    val lastSeenAtMs: Long = 0L,
    val conversationId: String? = null,
    val unreadCount: Int = 0,
    val lastMessagePreview: String? = null,
    val lastMessageAtMs: Long = 0L,
    val nowPlayingTitle: String? = null,
    val nowPlayingArtist: String? = null,
    val nowPlayingUpdatedAtMs: Long = 0L
) {
    val listeningStatusText: String?
        get() {
            if (!isOnline) return null
            val title = nowPlayingTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val artist = nowPlayingArtist?.trim()?.takeIf {
                it.isNotEmpty() && !it.equals("Unknown Artist", ignoreCase = true)
            }
            return if (artist != null) "Listening to $title — $artist" else "Listening to $title"
        }
}

data class DirectMessageItem(
    val id: String,
    val conversationId: String,
    val senderId: String,
    val senderUsername: String,
    val body: String,
    val imageUrl: String? = null,
    val createdAtMs: Long,
    val readAtMs: Long? = null
)

data class SocialUiState(
    val myUsername: String? = null,
    val needsUsernameSetup: Boolean = false,
    val isCheckingUsername: Boolean = false,
    val isBusy: Boolean = false,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val friends: List<FriendSummary> = emptyList(),
    val incomingRequests: List<FriendRequestItem> = emptyList(),
    val outgoingRequests: List<FriendRequestItem> = emptyList(),
    val searchQuery: String = "",
    val searchResults: List<UsernameSearchResult> = emptyList(),
    val isSearching: Boolean = false,
    val activeConversationId: String? = null,
    val activeChatFriend: FriendSummary? = null,
    val activeMessages: List<DirectMessageItem> = emptyList(),
    val isLoadingMessages: Boolean = false,
    val isSendingMessage: Boolean = false
) {
    val totalUnreadMessages: Int get() = friends.sumOf { it.unreadCount.coerceAtLeast(0) }
    val pendingBadgeCount: Int get() = incomingRequests.size + totalUnreadMessages
}
