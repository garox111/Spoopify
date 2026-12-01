package com.spoopify.music.social

import com.spoopify.music.data.supabase.SocialRealtimeClient
import com.spoopify.music.data.supabase.SocialRealtimeEvent
import com.spoopify.music.data.supabase.SupabaseAuthClient
import com.spoopify.music.data.supabase.SupabaseRestClient
import com.spoopify.music.domain.model.AuthUiState
import com.spoopify.music.domain.model.DirectMessageItem
import com.spoopify.music.domain.model.FriendRequestDirection
import com.spoopify.music.domain.model.FriendSummary
import com.spoopify.music.domain.model.SocialUiState
import com.spoopify.music.domain.model.UsernameValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Coordinates Spoopify social identity (`public.profiles.username`), friends & requests,
 * 1-to-1 Direct Messaging, and online presence without interfering with active Jam audio sync.
 */
class SocialManager(
    private val authClient: SupabaseAuthClient,
    private val restClient: SupabaseRestClient,
    private val socialRealtimeClient: SocialRealtimeClient,
    private val onIncomingMessage: ((DirectMessageItem, Boolean) -> Unit)? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _socialState = MutableStateFlow(SocialUiState())
    val socialState: StateFlow<SocialUiState> = _socialState.asStateFlow()

    private var presenceJob: Job? = null
    private var searchJob: Job? = null
    private var statusPublishJob: Job? = null

    @Volatile
    private var currentListeningTitle: String? = null
    @Volatile
    private var currentListeningArtist: String? = null

    init {
        scope.launch {
            authClient.authState.collectLatest { state ->
                when (state) {
                    is AuthUiState.SignedIn -> {
                        val user = state.session.user
                        _socialState.update {
                            it.copy(myUsername = user.resolvedUsernameOrNull)
                        }
                        socialRealtimeClient.connect(
                            userId = user.id,
                            initialAccessToken = state.session.accessToken,
                            tokenProvider = { authClient.getValidAccessToken().getOrNull() }
                        )
                        hydrateProfileAndSocialData()
                        startPresenceHeartbeat()
                    }
                    AuthUiState.SignedOut -> {
                        presenceJob?.cancel()
                        presenceJob = null
                        searchJob?.cancel()
                        searchJob = null
                        socialRealtimeClient.disconnect()
                        _socialState.value = SocialUiState()
                    }
                    else -> Unit
                }
            }
        }

        scope.launch {
            socialRealtimeClient.events.collect { ev ->
                try {
                    handleRealtimeEvent(ev)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                }
            }
        }
    }

    private suspend fun handleRealtimeEvent(ev: SocialRealtimeEvent) {
        when (ev) {
            is SocialRealtimeEvent.DirectMessageUpsert -> {
                val activeConv = _socialState.value.activeConversationId
                val myUid = (authClient.authState.value as? AuthUiState.SignedIn)?.session?.user?.id
                val isFromMe = myUid != null && ev.message.senderId == myUid
                onIncomingMessage?.invoke(ev.message, isFromMe)
                if (activeConv != null && ev.message.conversationId == activeConv) {
                    appendDirectMessage(ev.message)
                    if (!isFromMe) {
                        restClient.markConversationRead(activeConv)
                    }
                }
                refreshFriendsOnly()
            }
            SocialRealtimeEvent.FriendRequestsChanged -> refreshRequestsOnly()
            SocialRealtimeEvent.FriendshipsChanged -> {
                refreshFriendsOnly()
                refreshRequestsOnly()
            }
            SocialRealtimeEvent.FriendPresenceChanged -> refreshFriendsOnly()
        }
    }

    private fun startPresenceHeartbeat() {
        presenceJob?.cancel()
        presenceJob = scope.launch {
            while (isActive && authClient.authState.value is AuthUiState.SignedIn) {
                restClient.updatePresenceHeartbeat(true, currentListeningTitle, currentListeningArtist)
                val previousUnreadByConv = _socialState.value.friends
                    .mapNotNull { f -> f.conversationId?.let { id -> id to f.unreadCount } }
                    .toMap()
                refreshFriendsOnly()
                val myUid = (authClient.authState.value as? AuthUiState.SignedIn)?.session?.user?.id
                _socialState.value.friends.forEach { f ->
                    val cid = f.conversationId ?: return@forEach
                    val prev = previousUnreadByConv[cid] ?: f.unreadCount
                    if (f.unreadCount > prev && cid != _socialState.value.activeConversationId) {
                        restClient.getDirectMessages(cid, limit = 1).getOrNull()?.lastOrNull()?.let { latest ->
                            onIncomingMessage?.invoke(latest, myUid != null && latest.senderId == myUid)
                        }
                    }
                }
                delay(20_000L)
            }
        }
    }

    fun refreshAll() {
        if (authClient.authState.value !is AuthUiState.SignedIn) return
        scope.launch { hydrateProfileAndSocialData() }
    }

    private suspend fun hydrateProfileAndSocialData() {
        val profRes = restClient.getMyProfile()
        val prof = profRes.getOrNull()
        if (profRes.isSuccess) {
            if (prof != null) {
                authClient.updateCachedUsername(prof.username)
                _socialState.update {
                    it.copy(
                        myUsername = prof.username,
                        needsUsernameSetup = false
                    )
                }
            } else {
                _socialState.update {
                    it.copy(
                        myUsername = null,
                        needsUsernameSetup = true
                    )
                }
            }
        }
        refreshFriendsOnly()
        refreshRequestsOnly()
    }

    private suspend fun refreshFriendsOnly() {
        val res = restClient.listFriends()
        res.onSuccess { list ->
            val currentFriendId = _socialState.value.activeChatFriend?.friendUserId
            val updatedActiveFriend = currentFriendId?.let { id -> list.firstOrNull { it.friendUserId == id } }
            _socialState.update { state ->
                state.copy(
                    friends = list,
                    activeChatFriend = updatedActiveFriend ?: state.activeChatFriend
                )
            }
        }
    }

    private suspend fun refreshRequestsOnly() {
        val res = restClient.listFriendRequests()
        res.onSuccess { items ->
            _socialState.update { state ->
                state.copy(
                    incomingRequests = items.filter { it.direction == FriendRequestDirection.INCOMING },
                    outgoingRequests = items.filter { it.direction == FriendRequestDirection.OUTGOING }
                )
            }
        }
    }

    fun claimUsername(rawUsername: String, onSuccess: (() -> Unit)? = null) {
        val norm = UsernameValidator.normalize(rawUsername)
        val validationErr = UsernameValidator.validationError(norm)
        if (validationErr != null) {
            _socialState.update { it.copy(errorMessage = validationErr) }
            return
        }
        scope.launch {
            _socialState.update { it.copy(isBusy = true, errorMessage = null, infoMessage = null) }
            val res = restClient.setMyUsername(norm)
            res.fold(
                onSuccess = { profile ->
                    authClient.updateDisplayName(profile.username)
                    _socialState.update {
                        it.copy(
                            isBusy = false,
                            myUsername = profile.username,
                            needsUsernameSetup = false,
                            infoMessage = "Username set to @${profile.username}"
                        )
                    }
                    refreshAll()
                    onSuccess?.invoke()
                },
                onFailure = { err ->
                    _socialState.update {
                        it.copy(isBusy = false, errorMessage = err.message ?: "Unable to set username")
                    }
                }
            )
        }
    }

    fun searchUsers(query: String) {
        _socialState.update { it.copy(searchQuery = query) }
        val clean = UsernameValidator.normalize(query)
        searchJob?.cancel()
        if (clean.length < 2) {
            _socialState.update { it.copy(searchResults = emptyList(), isSearching = false) }
            return
        }
        searchJob = scope.launch {
            delay(260L)
            _socialState.update { it.copy(isSearching = true) }
            val res = restClient.searchUsersByUsername(clean)
            res.fold(
                onSuccess = { rows ->
                    _socialState.update { it.copy(isSearching = false, searchResults = rows) }
                },
                onFailure = { err ->
                    _socialState.update { it.copy(isSearching = false, errorMessage = err.message) }
                }
            )
        }
    }

    fun sendFriendRequest(targetUsername: String) {
        scope.launch {
            _socialState.update { it.copy(isBusy = true, errorMessage = null, infoMessage = null) }
            val res = restClient.sendFriendRequest(targetUsername)
            res.fold(
                onSuccess = { resp ->
                    val msg = if (resp.status == "accepted") {
                        "You and @${resp.targetUsername} are now friends!"
                    } else {
                        "Friend request sent to @${resp.targetUsername}"
                    }
                    _socialState.update { it.copy(isBusy = false, infoMessage = msg) }
                    refreshFriendsOnly()
                    refreshRequestsOnly()
                    if (_socialState.value.searchQuery.length >= 2) {
                        searchUsers(_socialState.value.searchQuery)
                    }
                },
                onFailure = { err ->
                    _socialState.update { it.copy(isBusy = false, errorMessage = err.message ?: "Failed to send request") }
                }
            )
        }
    }

    fun respondFriendRequest(requestId: String, accept: Boolean) {
        scope.launch {
            _socialState.update { it.copy(isBusy = true, errorMessage = null, infoMessage = null) }
            val res = restClient.respondFriendRequest(requestId, accept)
            res.fold(
                onSuccess = { newStatus ->
                    _socialState.update {
                        it.copy(
                            isBusy = false,
                            infoMessage = if (newStatus == "accepted") "Friend request accepted" else "Friend request declined"
                        )
                    }
                    refreshFriendsOnly()
                    refreshRequestsOnly()
                },
                onFailure = { err ->
                    _socialState.update { it.copy(isBusy = false, errorMessage = err.message) }
                }
            )
        }
    }

    fun cancelFriendRequest(requestId: String) {
        scope.launch {
            _socialState.update { it.copy(isBusy = true, errorMessage = null, infoMessage = null) }
            val res = restClient.cancelFriendRequest(requestId)
            res.fold(
                onSuccess = {
                    _socialState.update { it.copy(isBusy = false, infoMessage = "Request cancelled") }
                    refreshRequestsOnly()
                },
                onFailure = { err ->
                    _socialState.update { it.copy(isBusy = false, errorMessage = err.message) }
                }
            )
        }
    }

    fun removeFriend(friend: FriendSummary) {
        val myUid = (authClient.authState.value as? AuthUiState.SignedIn)?.session?.user?.id ?: return
        scope.launch {
            _socialState.update { it.copy(isBusy = true, errorMessage = null, infoMessage = null) }
            val res = restClient.removeFriend(myUid, friend.friendUserId)
            res.fold(
                onSuccess = {
                    _socialState.update { state ->
                        val closeActive = state.activeChatFriend?.friendUserId == friend.friendUserId
                        state.copy(
                            isBusy = false,
                            infoMessage = "Removed @${friend.username} from friends",
                            activeConversationId = if (closeActive) null else state.activeConversationId,
                            activeChatFriend = if (closeActive) null else state.activeChatFriend,
                            activeMessages = if (closeActive) emptyList() else state.activeMessages
                        )
                    }
                    refreshFriendsOnly()
                },
                onFailure = { err ->
                    _socialState.update { it.copy(isBusy = false, errorMessage = err.message) }
                }
            )
        }
    }

    fun openDirectChatByUserId(userId: String) {
        scope.launch {
            var friend = _socialState.value.friends.firstOrNull { it.friendUserId == userId }
            if (friend == null) {
                refreshFriendsOnly()
                friend = _socialState.value.friends.firstOrNull { it.friendUserId == userId }
            }
            if (friend != null) {
                openDirectChat(friend)
            }
        }
    }

    fun openDirectChat(friend: FriendSummary) {
        scope.launch {
            _socialState.update {
                it.copy(
                    activeChatFriend = friend,
                    activeConversationId = friend.conversationId,
                    activeMessages = emptyList(),
                    isLoadingMessages = true,
                    errorMessage = null
                )
            }
            val convRes = restClient.getOrCreateConversation(friend.friendUserId)
            val conv = convRes.getOrElse { err ->
                _socialState.update { it.copy(isLoadingMessages = false, errorMessage = err.message) }
                return@launch
            }
            val messagesRes = restClient.getDirectMessages(conv.conversationId)
            val messages = messagesRes.getOrDefault(emptyList())
            restClient.markConversationRead(conv.conversationId)
            _socialState.update {
                it.copy(
                    activeConversationId = conv.conversationId,
                    activeMessages = messages,
                    isLoadingMessages = false,
                    errorMessage = messagesRes.exceptionOrNull()?.message
                )
            }
            refreshFriendsOnly()
        }
    }

    fun closeDirectChat() {
        _socialState.update {
            it.copy(
                activeConversationId = null,
                activeChatFriend = null,
                activeMessages = emptyList(),
                isLoadingMessages = false
            )
        }
    }

    fun sendDirectMessage(rawBody: String) {
        val convId = _socialState.value.activeConversationId ?: return
        val clean = rawBody.trim().take(1000)
        if (clean.isEmpty()) return
        val session = (authClient.authState.value as? AuthUiState.SignedIn)?.session ?: return
        val myUid = session.user.id
        val myUsername = _socialState.value.myUsername
            ?: session.user.resolvedUsernameOrNull
            ?: "me"
        val nowMs = System.currentTimeMillis()
        val localId = "local_${java.util.UUID.randomUUID()}"
        val optimisticMsg = DirectMessageItem(
            id = localId,
            conversationId = convId,
            senderId = myUid,
            senderUsername = myUsername,
            body = clean,
            imageUrl = null,
            createdAtMs = nowMs
        )
        _socialState.update { state ->
            val updatedFriends = state.friends.map { f ->
                if (f.conversationId == convId) {
                    f.copy(lastMessagePreview = clean, lastMessageAtMs = nowMs, unreadCount = 0)
                } else {
                    f
                }
            }
            state.copy(
                errorMessage = null,
                friends = updatedFriends,
                activeMessages = (state.activeMessages + optimisticMsg).takeLast(200)
            )
        }
        scope.launch {
            val res = restClient.sendDirectMessage(convId, clean)
            res.fold(
                onSuccess = { msg ->
                    reconcileOptimisticMessage(localId, msg)
                    refreshFriendsOnly()
                },
                onFailure = { err ->
                    _socialState.update { state ->
                        state.copy(
                            activeMessages = state.activeMessages.filterNot { it.id == localId },
                            errorMessage = err.message ?: "Message failed to send"
                        )
                    }
                }
            )
        }
    }

    fun sendDirectImageMessage(imageBytes: ByteArray, mimeType: String, caption: String = "") {
        val convId = _socialState.value.activeConversationId ?: return
        val cleanCaption = caption.trim().take(1000)
        scope.launch {
            _socialState.update { it.copy(isSendingMessage = true, errorMessage = null) }
            val uploadRes = restClient.uploadChatImage(convId, imageBytes, mimeType)
            val imageUrl = uploadRes.getOrElse { err ->
                _socialState.update {
                    it.copy(isSendingMessage = false, errorMessage = err.message ?: "Image upload failed")
                }
                return@launch
            }
            val res = restClient.sendDirectMessage(convId, cleanCaption, imageUrl)
            res.fold(
                onSuccess = { msg ->
                    appendDirectMessage(msg)
                    _socialState.update { it.copy(isSendingMessage = false) }
                    refreshFriendsOnly()
                },
                onFailure = { err ->
                    _socialState.update {
                        it.copy(isSendingMessage = false, errorMessage = err.message ?: "Failed to send image")
                    }
                }
            )
        }
    }

    /** Sends a direct chat message (such as a shared song or playlist link) to [friend]. */
    suspend fun sendMessageToFriend(friend: FriendSummary, rawBody: String): Result<DirectMessageItem> {
        val clean = rawBody.trim().take(1000)
        if (clean.isEmpty()) {
            return Result.failure(IllegalArgumentException("Message cannot be empty"))
        }
        val convId = friend.conversationId?.takeIf { it.isNotBlank() }
            ?: restClient.getOrCreateConversation(friend.friendUserId).getOrElse { err ->
                return Result.failure(err)
            }.conversationId

        val res = restClient.sendDirectMessage(convId, clean)
        res.onSuccess { msg ->
            if (_socialState.value.activeConversationId == convId) {
                appendDirectMessage(msg)
            }
            refreshFriendsOnly()
        }
        return res
    }

    fun updateListeningStatus(title: String?, artist: String?, isPlaying: Boolean) {
        val nextTitle = if (isPlaying) title?.trim()?.takeIf { it.isNotEmpty() }?.take(120) else null
        val nextArtist = if (nextTitle != null) artist?.trim()?.takeIf { it.isNotEmpty() }?.take(120) else null
        if (nextTitle == currentListeningTitle && nextArtist == currentListeningArtist) return
        currentListeningTitle = nextTitle
        currentListeningArtist = nextArtist
        if (authClient.authState.value !is AuthUiState.SignedIn) return
        statusPublishJob?.cancel()
        statusPublishJob = scope.launch {
            delay(450L)
            restClient.updatePresenceHeartbeat(true, nextTitle, nextArtist)
        }
    }

    fun clearNotices() {
        _socialState.update { it.copy(errorMessage = null, infoMessage = null) }
    }

    fun reportError(message: String) {
        _socialState.update { it.copy(isSendingMessage = false, errorMessage = message) }
    }

    private fun reconcileOptimisticMessage(localId: String, confirmed: DirectMessageItem) {
        _socialState.update { state ->
            val hasConfirmed = state.activeMessages.any { it.id == confirmed.id }
            val updated = if (hasConfirmed) {
                state.activeMessages.filterNot { it.id == localId }
            } else {
                val idx = state.activeMessages.indexOfFirst { it.id == localId }
                if (idx >= 0) {
                    state.activeMessages.toMutableList().apply { set(idx, confirmed) }
                } else {
                    state.activeMessages + confirmed
                }
            }
            state.copy(activeMessages = updated.takeLast(200))
        }
    }

    private fun appendDirectMessage(msg: DirectMessageItem) {
        _socialState.update { state ->
            if (state.activeMessages.any { it.id == msg.id }) return@update state
            val matchingLocalIdx = state.activeMessages.indexOfFirst {
                it.id.startsWith("local_") &&
                    it.senderId == msg.senderId &&
                    it.body == msg.body &&
                    it.imageUrl == msg.imageUrl
            }
            val next = if (matchingLocalIdx >= 0) {
                state.activeMessages.toMutableList().apply { set(matchingLocalIdx, msg) }
            } else {
                state.activeMessages + msg
            }
            state.copy(activeMessages = next.takeLast(200))
        }
    }
}
