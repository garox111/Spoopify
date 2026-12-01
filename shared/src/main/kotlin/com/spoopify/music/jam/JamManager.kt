package com.spoopify.music.jam

import com.google.gson.JsonObject
import com.spoopify.music.data.prefs.LocalTrackCatalog
import com.spoopify.music.data.prefs.RecentJamStore
import com.spoopify.music.data.supabase.JamRealtimeEvent
import com.spoopify.music.data.supabase.SignUpOutcome
import com.spoopify.music.data.supabase.SupabaseAuthClient
import com.spoopify.music.data.supabase.SupabaseRealtimeClient
import com.spoopify.music.data.supabase.SupabaseRestClient
import com.spoopify.music.domain.model.AuthUiState
import com.spoopify.music.domain.model.JamChatMessage
import com.spoopify.music.domain.model.JamConnectionStatus
import com.spoopify.music.domain.model.JamParticipant
import com.spoopify.music.domain.model.JamQueueItem
import com.spoopify.music.domain.model.JamReaction
import com.spoopify.music.domain.model.JamRoom
import com.spoopify.music.domain.model.JamSyncStatus
import com.spoopify.music.domain.model.JamTrackPayload
import com.spoopify.music.domain.model.JamUiState
import com.spoopify.music.domain.model.JamVote
import com.spoopify.music.domain.model.OnlineSearchEngine
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.PlaybackMethod
import com.spoopify.music.domain.model.RecentJamEntry
import com.spoopify.music.domain.model.Track
import com.spoopify.music.importer.OnlineMusicSearchService
import com.spoopify.music.importer.TrackMatcher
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

class JamManager(
    private val authClient: SupabaseAuthClient,
    private val restClient: SupabaseRestClient,
    private val realtimeClient: SupabaseRealtimeClient,
    private val playbackController: JamPlayerAdapter,
    private val musicRepository: LocalTrackCatalog,
    private val onlineSearchService: OnlineMusicSearchService,
    private val settingsRepository: RecentJamStore
) : JamPlaybackBridge {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val roomStateMutex = Mutex()

    val authState: StateFlow<AuthUiState> = authClient.authState

    private val _jamState = MutableStateFlow(JamUiState())
    val jamState: StateFlow<JamUiState> = _jamState.asStateFlow()

    private val rawVotes = linkedMapOf<String, JamVote>() // userId -> vote
    private var lastAppliedPlaybackSeq: Long = 0L
    private var lastSelfAppliedSeq: Long = 0L
    private var loadedTrackSignature: String? = null
    private var resolvedTrackCache = mutableMapOf<String, Track?>()
    private var lastSeekCorrectionAtMs: Long = 0L
    private var serverOffsetMs: Long = 0L
    @Volatile
    private var optimisticControlUntilMs: Long = 0L

    private var syncJob: Job? = null
    private var heartbeatJob: Job? = null
    private var trackLoadJob: Job? = null
    private var playbackControlJob: Job? = null
    private var guestEndSyncJob: Job? = null

    init {
        playbackController.setJamBridge(this)

        scope.launch {
            authClient.initialize()
        }

        scope.launch {
            authClient.authState.collectLatest { state ->
                when (state) {
                    is AuthUiState.SignedIn -> {
                        val user = state.session.user
                        val initialUsername = user.resolvedUsernameOrNull
                        _jamState.update {
                            it.copy(
                                currentUserId = user.id,
                                currentUsername = initialUsername,
                                currentDisplayName = initialUsername?.let { u -> "@$u" }.orEmpty()
                            )
                        }
                        realtimeClient.updateAccessToken(state.session.accessToken)
                        refreshPublicRooms()
                        // Hydrate authoritative username from profiles table if not cached locally
                        scope.launch {
                            restClient.getMyProfile().onSuccess { prof ->
                                if (prof != null) {
                                    authClient.updateCachedUsername(prof.username)
                                    _jamState.update {
                                        it.copy(
                                            currentUsername = prof.username,
                                            currentDisplayName = "@${prof.username}"
                                        )
                                    }
                                }
                            }
                        }
                    }
                    AuthUiState.SignedOut -> {
                        teardownActiveRoomState()
                        _jamState.update {
                            it.copy(
                                currentUserId = null,
                                currentUsername = null,
                                currentDisplayName = "",
                                publicRooms = emptyList()
                            )
                        }
                    }
                    else -> Unit
                }
            }
        }

        scope.launch {
            settingsRepository.recentJamsFlow.collectLatest { recents ->
                _jamState.update { it.copy(recentRooms = recents) }
            }
        }

        scope.launch {
            realtimeClient.connectionState.collectLatest { status ->
                _jamState.update { it.copy(connectionStatus = status) }
            }
        }

        scope.launch {
            realtimeClient.events.collect { event ->
                try {
                    handleRealtimeEvent(event)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                }
            }
        }
    }

    // ------------------------------------------------------------------------
    // Authentication
    // ------------------------------------------------------------------------
    fun signIn(email: String, password: String) {
        scope.launch {
            _jamState.update { it.copy(isBusy = true, errorMessage = null, infoMessage = null) }
            val res = authClient.signIn(email, password)
            _jamState.update {
                it.copy(
                    isBusy = false,
                    errorMessage = res.exceptionOrNull()?.message,
                    infoMessage = if (res.isSuccess) "Signed in to Spoopify" else null
                )
            }
        }
    }

    fun signUp(email: String, password: String, username: String) {
        scope.launch {
            _jamState.update { it.copy(isBusy = true, errorMessage = null, infoMessage = null) }
            val res = authClient.signUp(email, password, username)
            res.fold(
                onSuccess = { outcome ->
                    when (outcome) {
                        is SignUpOutcome.SignedIn -> {
                            _jamState.update {
                                it.copy(isBusy = false, infoMessage = "Account created and signed in")
                            }
                        }
                        is SignUpOutcome.ConfirmationRequired -> {
                            _jamState.update {
                                it.copy(
                                    isBusy = false,
                                    infoMessage = if (outcome.resentExisting) {
                                        "Account already created — verification email resent to ${outcome.email} (or sign in if already confirmed)."
                                    } else {
                                        "Verification email sent to ${outcome.email}."
                                    }
                                )
                            }
                        }
                    }
                },
                onFailure = { err ->
                    _jamState.update { it.copy(isBusy = false, errorMessage = err.message ?: "Sign up failed") }
                }
            )
        }
    }

    fun verifyEmailInput(email: String, codeOrUrl: String) {
        val clean = codeOrUrl.trim()
        if (clean.isEmpty()) return
        scope.launch {
            _jamState.update { it.copy(isBusy = true, errorMessage = null, infoMessage = null) }
            val res = if (
                clean.contains("access_token=") ||
                clean.contains("token_hash=") ||
                clean.startsWith("http", ignoreCase = true) ||
                clean.startsWith("spoopify://", ignoreCase = true)
            ) {
                authClient.handleAuthCallbackUrl(clean)
            } else {
                authClient.verifyEmailOtp(email, clean)
            }
            _jamState.update {
                it.copy(
                    isBusy = false,
                    errorMessage = res.exceptionOrNull()?.message,
                    infoMessage = if (res.isSuccess) "Email verified — welcome to Spoopify!" else null
                )
            }
        }
    }

    fun handleAuthCallbackUri(rawUrl: String) {
        scope.launch {
            _jamState.update { it.copy(isBusy = true, errorMessage = null, infoMessage = null) }
            val res = authClient.handleAuthCallbackUrl(rawUrl)
            _jamState.update {
                it.copy(
                    isBusy = false,
                    errorMessage = res.exceptionOrNull()?.message,
                    infoMessage = if (res.isSuccess) "Email confirmed & signed in!" else null
                )
            }
        }
    }

    fun cancelEmailConfirmation() {
        authClient.resetToSignedOut()
        _jamState.update { it.copy(errorMessage = null, infoMessage = null) }
    }

    fun resendConfirmation(email: String) {
        scope.launch {
            _jamState.update { it.copy(isBusy = true, errorMessage = null, infoMessage = null) }
            val res = authClient.resendConfirmation(email)
            _jamState.update {
                it.copy(
                    isBusy = false,
                    infoMessage = if (res.isSuccess) "Verification email resent" else null,
                    errorMessage = res.exceptionOrNull()?.message
                )
            }
        }
    }

    fun updateDisplayName(name: String) {
        scope.launch {
            _jamState.update { it.copy(isBusy = true, errorMessage = null) }
            val profRes = restClient.setMyUsername(name)
            profRes.onSuccess { prof ->
                authClient.updateDisplayName(prof.username)
                _jamState.update {
                    it.copy(
                        currentUsername = prof.username,
                        currentDisplayName = "@${prof.username}"
                    )
                }
            }
            _jamState.update {
                it.copy(
                    isBusy = false,
                    infoMessage = if (profRes.isSuccess) "Username updated to @${profRes.getOrNull()?.username}" else null,
                    errorMessage = profRes.exceptionOrNull()?.message
                )
            }
        }
    }

    fun signOut() {
        scope.launch {
            val activeRoom = _jamState.value.activeRoom
            val uid = _jamState.value.currentUserId
            if (activeRoom != null && uid != null) {
                restClient.leaveJam(activeRoom.id, uid)
            }
            teardownActiveRoomState()
            authClient.signOut()
        }
    }

    // ------------------------------------------------------------------------
    // Room Discovery, Creation, Joining, Leaving
    // ------------------------------------------------------------------------
    fun refreshPublicRooms() {
        if (authClient.currentSessionOrNull() == null) return
        scope.launch {
            _jamState.update { it.copy(isLoadingRooms = true, errorMessage = null) }
            val res = restClient.listPublicJams()
            _jamState.update {
                it.copy(
                    isLoadingRooms = false,
                    publicRooms = res.getOrDefault(it.publicRooms),
                    errorMessage = res.exceptionOrNull()?.message
                )
            }
        }
    }

    fun createJam(
        roomName: String,
        displayName: String,
        isPrivate: Boolean,
        maxParticipants: Int,
        passcode: String?,
        allowGuestAddQueue: Boolean,
        allowGuestVoteSkip: Boolean,
        allowGuestPlaybackControl: Boolean,
        skipVoteThreshold: Float,
        initialTrack: Track? = playbackController.playbackState.value.currentTrack,
        initialPlaylistTracks: List<Track> = emptyList()
    ) {
        scope.launch {
            val activeUsername = _jamState.value.currentUsername
            if (activeUsername.isNullOrBlank()) {
                _jamState.update { it.copy(errorMessage = "Set a unique Spoopify username before hosting a Jam") }
                return@launch
            }
            val cleanPass = passcode?.trim()?.takeIf { it.isNotEmpty() }
            _jamState.update { it.copy(isBusy = true, errorMessage = null, infoMessage = null) }

            val created = restClient.createJamRoom(
                isPrivate = isPrivate,
                maxParticipants = maxParticipants.coerceIn(2, 100),
                displayName = activeUsername,
                roomName = roomName.trim().ifBlank { "Spoopify Jam" }.take(60),
                passcode = cleanPass,
                allowGuestAddQueue = allowGuestAddQueue,
                allowGuestVoteSkip = allowGuestVoteSkip,
                allowGuestPlaybackControl = allowGuestPlaybackControl,
                skipVoteThreshold = skipVoteThreshold.coerceIn(0.1f, 1.0f)
            )

            created.fold(
                onSuccess = { resp ->
                    if (initialPlaylistTracks.isNotEmpty()) {
                        val leadTrack = initialPlaylistTracks.first()
                        val leadPayload = JamTrackPayload.fromTrack(leadTrack)
                        resolvedTrackCache[trackSignature(leadPayload)] = leadTrack
                        restClient.updatePlayback(
                            roomId = resp.roomId,
                            currentTrack = leadPayload,
                            updateTrack = true,
                            playbackPositionMs = 0L,
                            isPlaying = true
                        )
                        initialPlaylistTracks.drop(1).forEach { queuedTrack ->
                            val qPayload = JamTrackPayload.fromTrack(queuedTrack)
                            if (!qPayload.isLocalOnly) resolvedTrackCache[trackSignature(qPayload)] = queuedTrack
                            restClient.addQueueItem(resp.roomId, qPayload, "@$activeUsername")
                        }
                    } else if (initialTrack != null) {
                        val payload = JamTrackPayload.fromTrack(initialTrack)
                        resolvedTrackCache[trackSignature(payload)] = initialTrack
                        // Sample live playback state right after room creation so RPC RTT doesn't stale curPos
                        val livePb = playbackController.playbackState.value
                        val curPos = livePb.positionMs.coerceAtLeast(0L)
                        val curPlay = livePb.isPlaying
                        restClient.updatePlayback(
                            roomId = resp.roomId,
                            currentTrack = payload,
                            updateTrack = true,
                            playbackPositionMs = curPos,
                            isPlaying = curPlay
                        )
                    }
                    enterRoom(resp.roomId, activeUsername, cleanPass)
                },
                onFailure = { err ->
                    _jamState.update {
                        it.copy(isBusy = false, errorMessage = err.message ?: "Unable to create Jam")
                    }
                }
            )
        }
    }

    fun joinJam(roomCodeOrLink: String, displayName: String, passcode: String? = null) {
        scope.launch {
            val activeUsername = _jamState.value.currentUsername
            if (activeUsername.isNullOrBlank()) {
                _jamState.update { it.copy(errorMessage = "Set a unique Spoopify username before joining a Jam") }
                return@launch
            }
            val details = JamPlaybackSyncCalculator.extractInviteDetails(roomCodeOrLink)
            val extracted = details?.roomCode ?: roomCodeOrLink.trim().uppercase()
            val effectivePasscode = passcode?.trim()?.takeIf { it.isNotEmpty() } ?: details?.passcode
            if (extracted.isBlank()) {
                _jamState.update { it.copy(errorMessage = "Enter a valid Jam room code or link") }
                return@launch
            }
            _jamState.update { it.copy(isBusy = true, errorMessage = null, infoMessage = null) }

            val joined = restClient.joinJamRoom(
                roomCode = extracted,
                displayName = activeUsername,
                passcode = effectivePasscode
            )
            joined.fold(
                onSuccess = { resp ->
                    enterRoom(resp.roomId, activeUsername, effectivePasscode)
                },
                onFailure = { err ->
                    _jamState.update {
                        it.copy(isBusy = false, errorMessage = err.message ?: "Unable to join Jam")
                    }
                }
            )
        }
    }

    fun removeRecentRoom(roomCode: String) {
        scope.launch {
            settingsRepository.removeRecentJam(roomCode)
        }
    }

    fun leaveJam() {
        val room = _jamState.value.activeRoom ?: return
        val uid = _jamState.value.currentUserId ?: return
        scope.launch {
            _jamState.update { it.copy(isBusy = true) }
            restClient.leaveJam(room.id, uid)
            teardownActiveRoomState()
            _jamState.update {
                it.copy(
                    isBusy = false,
                    infoMessage = "Left Jam \"${room.roomName}\""
                )
            }
            refreshPublicRooms()
        }
    }

    fun endJam() {
        val room = _jamState.value.activeRoom ?: return
        if (!_jamState.value.isHost) return
        scope.launch {
            _jamState.update { it.copy(isBusy = true) }
            val res = restClient.endJam(room.id)
            if (res.isSuccess) {
                teardownActiveRoomState()
                _jamState.update { it.copy(isBusy = false, infoMessage = "Jam session ended") }
                refreshPublicRooms()
            } else {
                _jamState.update {
                    it.copy(isBusy = false, errorMessage = res.exceptionOrNull()?.message ?: "Failed to end Jam")
                }
            }
        }
    }

    private suspend fun enterRoom(roomId: String, displayName: String, sessionPasscode: String? = null) {
        teardownActiveRoomState()
        calibrateServerClock()

        val roomRes = restClient.getRoom(roomId)
        val room = roomRes.getOrNull()
        if (room == null) {
            _jamState.update {
                it.copy(
                    isBusy = false,
                    errorMessage = roomRes.exceptionOrNull()?.message ?: "Unable to load Jam room"
                )
            }
            return
        }

        val participants = restClient.getParticipants(roomId).getOrDefault(emptyList())
        val queue = restClient.getQueue(roomId).getOrDefault(emptyList())
        val votes = restClient.getVotes(roomId).getOrDefault(emptyList())
        val historyMessages = restClient.getJamMessages(roomId).getOrDefault(emptyList())

        val uid = _jamState.value.currentUserId.orEmpty()
        val token = authClient.getValidAccessToken().getOrNull().orEmpty()

        rawVotes.clear()
        votes.forEach { rawVotes[it.userId] = it }
        lastAppliedPlaybackSeq = room.playbackSeq

        val hostName = participants.firstOrNull { it.userId == room.hostId }?.displayName ?: "Host"
        settingsRepository.recordRecentJam(
            RecentJamEntry(roomCode = room.roomCode, roomName = room.roomName, hostName = hostName)
        )

        _jamState.update {
            it.copy(
                activeRoom = room,
                activeRoomPasscode = sessionPasscode,
                participants = sortParticipants(participants),
                queue = queue,
                activeSkipVoterIds = computeActiveVoterIds(room),
                chatMessages = historyMessages,
                recentReactions = emptyList(),
                isBusy = false,
                unavailableTrackReason = null,
                syncStatus = JamSyncStatus(
                    driftMs = 0L,
                    serverOffsetMs = serverOffsetMs,
                    lastSyncedAtMs = System.currentTimeMillis(),
                    statusText = "Synced"
                )
            )
        }

        applyAuthoritativeRoomPlayback(room, forceTrackReload = true)

        realtimeClient.connect(
            roomId = room.id,
            userId = uid,
            displayName = displayName,
            initialAccessToken = token,
            tokenProvider = { authClient.getValidAccessToken().getOrNull() }
        )
        startHeartbeatAndSyncLoops()
    }

    private suspend fun calibrateServerClock() {
        var bestRtt = Long.MAX_VALUE
        var bestOffset = serverOffsetMs
        repeat(2) {
            val t0 = System.currentTimeMillis()
            val serverRes = restClient.getServerTimeMs()
            val t1 = System.currentTimeMillis()
            serverRes.onSuccess { serverTime ->
                val rtt = (t1 - t0).coerceAtLeast(0L)
                if (rtt < bestRtt) {
                    bestRtt = rtt
                    bestOffset = JamPlaybackSyncCalculator.estimateServerOffsetMs(t0, serverTime, t1)
                }
            }
        }
        serverOffsetMs = bestOffset
    }

    // ------------------------------------------------------------------------
    // JamPlaybackBridge Implementation
    // ------------------------------------------------------------------------
    override fun isJamActive(): Boolean = _jamState.value.activeRoom != null

    override fun canUserControlTransport(): Boolean = _jamState.value.canControlPlayback

    override fun onUserRequestedPlayPause(): Boolean {
        if (!isJamActive()) return false
        togglePlayPause()
        return true
    }

    override fun onUserRequestedSeek(positionMs: Long): Boolean {
        if (!isJamActive()) return false
        seekTo(positionMs)
        return true
    }

    override fun onUserRequestedNext(): Boolean {
        if (!isJamActive()) return false
        skipNext()
        return true
    }

    override fun onUserRequestedPrevious(): Boolean {
        if (!isJamActive()) return false
        skipPrevious()
        return true
    }

    override fun onJamTrackEnded(): Boolean {
        val room = _jamState.value.activeRoom ?: return false
        if (_jamState.value.isHost) {
            scope.launch {
                val res = restClient.advanceTrack(room.id)
                res.onSuccess { updated -> handleRoomUpdate(updated) }
            }
        } else {
            // Guest track finished slightly early or Realtime transition was delayed:
            // actively poll room state shortly after natural end instead of looping old track.
            val endedSig = room.currentTrack?.let { trackSignature(it) }
            guestEndSyncJob?.cancel()
            guestEndSyncJob = scope.launch {
                for (waitMs in listOf(900L, 1800L)) {
                    delay(waitMs)
                    val curRoom = _jamState.value.activeRoom ?: break
                    if (curRoom.id != room.id) break
                    val curSig = curRoom.currentTrack?.let { trackSignature(it) }
                    if (curSig != endedSig) break
                    val fresh = restClient.getRoom(room.id).getOrNull() ?: continue
                    val freshSig = fresh.currentTrack?.let { trackSignature(it) }
                    if (freshSig != endedSig || fresh.playbackSeq > lastAppliedPlaybackSeq) {
                        handleRoomUpdate(fresh)
                        if (freshSig != endedSig) break
                    }
                }
            }
        }
        return true
    }

    // ------------------------------------------------------------------------
    // Transport & Playback Sync Actions
    // ------------------------------------------------------------------------
    fun playTrackInJam(track: Track) {
        val room = _jamState.value.activeRoom ?: return
        if (!_jamState.value.canControlPlayback) {
            // Guests who can queue add to queue instead of hijacking now-playing
            if (_jamState.value.canAddToQueue) {
                addTrackToQueue(track)
                _jamState.update { it.copy(infoMessage = "Added \"${track.title}\" to Jam queue") }
            } else {
                _jamState.update { it.copy(errorMessage = "Only the host can change the active Jam track") }
            }
            return
        }
        scope.launch {
            val payload = JamTrackPayload.fromTrack(track)
            resolvedTrackCache[trackSignature(payload)] = track
            val res = restClient.updatePlayback(
                roomId = room.id,
                currentTrack = payload,
                updateTrack = true,
                playbackPositionMs = 0L,
                isPlaying = true
            )
            res.fold(
                onSuccess = { updated -> handleRoomUpdate(updated) },
                onFailure = { err -> _jamState.update { it.copy(errorMessage = err.message) } }
            )
        }
    }

    fun playOnlineResultInJam(result: OnlineSearchResult) {
        if (!result.isPlayable || result.playbackMethod != PlaybackMethod.EXOPLAYER_STREAM) {
            _jamState.update {
                it.copy(errorMessage = "Only ExoPlayer audio streams sync in Jams (this track uses the embedded player).")
            }
            return
        }
        val room = _jamState.value.activeRoom ?: return
        if (!_jamState.value.canControlPlayback) {
            if (_jamState.value.canAddToQueue) {
                addOnlineResultToQueue(result)
            } else {
                _jamState.update { it.copy(errorMessage = "Only the host can change the active Jam track") }
            }
            return
        }
        scope.launch {
            val payload = JamTrackPayload.fromOnlineResult(result)
            resolvedTrackCache[trackSignature(payload)] = payload.toTrack()
            val res = restClient.updatePlayback(
                roomId = room.id,
                currentTrack = payload,
                updateTrack = true,
                playbackPositionMs = 0L,
                isPlaying = true
            )
            res.fold(
                onSuccess = { updated -> handleRoomUpdate(updated) },
                onFailure = { err -> _jamState.update { it.copy(errorMessage = err.message) } }
            )
        }
    }

    fun togglePlayPause() {
        val room = _jamState.value.activeRoom ?: return
        if (!_jamState.value.canControlPlayback) {
            _jamState.update { it.copy(errorMessage = "Only the Jam host can pause or resume") }
            return
        }
        val pb = playbackController.playbackState.value
        val curPos = pb.positionMs.coerceAtLeast(0L)
        val newPlaying = !room.isPlaying
        optimisticControlUntilMs = System.currentTimeMillis() + 2_500L
        _jamState.update { state ->
            state.copy(
                activeRoom = room.copy(
                    isPlaying = newPlaying,
                    playbackPositionMs = curPos,
                    updatedAtMs = System.currentTimeMillis() + serverOffsetMs
                )
            )
        }
        playbackController.applyOptimisticJamHostControl(positionMs = null, shouldPlay = newPlaying)
        playbackControlJob?.cancel()
        playbackControlJob = scope.launch {
            val res = restClient.updatePlayback(
                roomId = room.id,
                updateTrack = false,
                playbackPositionMs = curPos,
                isPlaying = newPlaying
            )
            res.fold(
                onSuccess = { updated ->
                    optimisticControlUntilMs = 0L
                    lastSelfAppliedSeq = maxOf(lastSelfAppliedSeq, updated.playbackSeq)
                    handleRoomUpdate(updated)
                },
                onFailure = { err ->
                    optimisticControlUntilMs = 0L
                    _jamState.update { it.copy(errorMessage = err.message) }
                }
            )
        }
    }

    fun seekTo(positionMs: Long) {
        val room = _jamState.value.activeRoom ?: return
        if (!_jamState.value.canControlPlayback) {
            _jamState.update { it.copy(errorMessage = "Only the Jam host can seek playback") }
            return
        }
        val clamped = positionMs.coerceAtLeast(0L)
        optimisticControlUntilMs = System.currentTimeMillis() + 2_500L
        _jamState.update { state ->
            state.copy(
                activeRoom = room.copy(
                    playbackPositionMs = clamped,
                    updatedAtMs = System.currentTimeMillis() + serverOffsetMs
                )
            )
        }
        playbackController.applyOptimisticJamHostControl(positionMs = clamped, shouldPlay = null)
        playbackControlJob?.cancel()
        playbackControlJob = scope.launch {
            val res = restClient.updatePlayback(
                roomId = room.id,
                updateTrack = false,
                playbackPositionMs = clamped,
                isPlaying = _jamState.value.activeRoom?.isPlaying ?: room.isPlaying
            )
            res.fold(
                onSuccess = { updated ->
                    optimisticControlUntilMs = 0L
                    lastSelfAppliedSeq = maxOf(lastSelfAppliedSeq, updated.playbackSeq)
                    handleRoomUpdate(updated)
                },
                onFailure = { err ->
                    optimisticControlUntilMs = 0L
                    _jamState.update { it.copy(errorMessage = err.message) }
                }
            )
        }
    }

    fun skipNext() {
        val room = _jamState.value.activeRoom ?: return
        if (!_jamState.value.canControlPlayback) {
            _jamState.update { it.copy(errorMessage = "Host controls skips — tap Vote Skip below!") }
            return
        }
        scope.launch {
            val res = restClient.advanceTrack(room.id)
            res.fold(
                onSuccess = { updated -> handleRoomUpdate(updated) },
                onFailure = { err -> _jamState.update { it.copy(errorMessage = err.message) } }
            )
        }
    }

    fun skipPrevious() {
        _jamState.value.activeRoom ?: return
        if (!_jamState.value.canControlPlayback) {
            _jamState.update { it.copy(errorMessage = "Only the Jam host can restart tracks") }
            return
        }
        seekTo(0L)
    }

    fun playQueueItemNow(item: JamQueueItem) {
        val room = _jamState.value.activeRoom ?: return
        if (!_jamState.value.canControlPlayback) {
            _jamState.update { it.copy(errorMessage = "Only the host can jump to a queued track") }
            return
        }
        scope.launch {
            val res = restClient.advanceTrack(room.id, item.id)
            res.fold(
                onSuccess = { updated ->
                    _jamState.update { state -> state.copy(queue = state.queue.filterNot { it.id == item.id }) }
                    handleRoomUpdate(updated)
                },
                onFailure = { err -> _jamState.update { it.copy(errorMessage = err.message) } }
            )
        }
    }

    fun syncNow() {
        val room = _jamState.value.activeRoom ?: return
        scope.launch {
            calibrateServerClock()
            val refreshed = restClient.getRoom(room.id).getOrNull() ?: return@launch
            lastAppliedPlaybackSeq = refreshed.playbackSeq
            _jamState.update { it.copy(activeRoom = refreshed) }
            applyAuthoritativeRoomPlayback(refreshed, forceTrackReload = false, forceImmediateSeek = true)
            _jamState.update { it.copy(infoMessage = "Resynced with Jam room") }
        }
    }

    // ------------------------------------------------------------------------
    // Queue, Skip Votes, Participants, Host Settings
    // ------------------------------------------------------------------------
    fun addTrackToQueue(track: Track) {
        val room = _jamState.value.activeRoom ?: return
        val name = _jamState.value.currentDisplayName
        scope.launch {
            val payload = JamTrackPayload.fromTrack(track)
            if (!payload.isLocalOnly) resolvedTrackCache[trackSignature(payload)] = track
            val res = restClient.addQueueItem(room.id, payload, name)
            res.fold(
                onSuccess = { inserted ->
                    mergeQueueItem(inserted)
                    _jamState.update { it.copy(infoMessage = "Queued \"${track.title}\"") }
                },
                onFailure = { err -> _jamState.update { it.copy(errorMessage = err.message) } }
            )
        }
    }

    fun addTracksToQueue(tracks: List<Track>, sourceLabel: String = "playlist") {
        val room = _jamState.value.activeRoom ?: return
        if (tracks.isEmpty()) return
        if (!_jamState.value.canAddToQueue) {
            _jamState.update { it.copy(errorMessage = "Only the host can add tracks in this Jam") }
            return
        }
        val name = _jamState.value.currentDisplayName
        scope.launch {
            var tracksToQueue = tracks
            if (room.currentTrack == null && _jamState.value.canControlPlayback) {
                val lead = tracks.first()
                val leadPayload = JamTrackPayload.fromTrack(lead)
                resolvedTrackCache[trackSignature(leadPayload)] = lead
                restClient.updatePlayback(
                    roomId = room.id,
                    currentTrack = leadPayload,
                    updateTrack = true,
                    playbackPositionMs = 0L,
                    isPlaying = true
                ).onSuccess { updated -> handleRoomUpdate(updated) }
                tracksToQueue = tracks.drop(1)
            }
            var addedCount = 0
            tracksToQueue.forEach { track ->
                val payload = JamTrackPayload.fromTrack(track)
                if (!payload.isLocalOnly) resolvedTrackCache[trackSignature(payload)] = track
                restClient.addQueueItem(room.id, payload, name).onSuccess { inserted ->
                    mergeQueueItem(inserted)
                    addedCount++
                }
            }
            val totalQueued = addedCount + (tracks.size - tracksToQueue.size)
            _jamState.update { it.copy(infoMessage = "Added $totalQueued songs from $sourceLabel to Jam queue") }
        }
    }

    fun addOnlineResultToQueue(result: OnlineSearchResult) {
        if (!result.isPlayable || result.playbackMethod != PlaybackMethod.EXOPLAYER_STREAM) {
            _jamState.update {
                it.copy(errorMessage = "Only ExoPlayer audio streams can be added to a Jam queue.")
            }
            return
        }
        val room = _jamState.value.activeRoom ?: return
        val name = _jamState.value.currentDisplayName
        scope.launch {
            val payload = JamTrackPayload.fromOnlineResult(result)
            resolvedTrackCache[trackSignature(payload)] = payload.toTrack()
            val res = restClient.addQueueItem(room.id, payload, name)
            res.fold(
                onSuccess = { inserted ->
                    mergeQueueItem(inserted)
                    _jamState.update { it.copy(infoMessage = "Added \"${result.title}\" to Jam queue") }
                },
                onFailure = { err -> _jamState.update { it.copy(errorMessage = err.message) } }
            )
        }
    }

    fun removeQueueItem(item: JamQueueItem) {
        scope.launch {
            val res = restClient.removeQueueItem(item.id)
            res.fold(
                onSuccess = {
                    _jamState.update { state -> state.copy(queue = state.queue.filterNot { it.id == item.id }) }
                },
                onFailure = { err -> _jamState.update { it.copy(errorMessage = err.message) } }
            )
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val room = _jamState.value.activeRoom ?: return
        if (!_jamState.value.isHost) return
        val current = _jamState.value.queue.toMutableList()
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) return
        val item = current.removeAt(fromIndex)
        current.add(toIndex, item)
        val reindexed = current.mapIndexed { idx, q -> q.copy(position = idx) }
        _jamState.update { it.copy(queue = reindexed) }
        scope.launch {
            val res = restClient.reorderQueue(room.id, reindexed.map { it.id })
            if (res.isFailure) {
                restClient.getQueue(room.id).onSuccess { fresh ->
                    _jamState.update { it.copy(queue = fresh) }
                }
            }
        }
    }

    fun clearQueue() {
        val room = _jamState.value.activeRoom ?: return
        if (!_jamState.value.isHost) return
        scope.launch {
            val res = restClient.clearQueue(room.id)
            res.fold(
                onSuccess = { _jamState.update { it.copy(queue = emptyList(), infoMessage = "Queue cleared") } },
                onFailure = { err -> _jamState.update { it.copy(errorMessage = err.message) } }
            )
        }
    }

    fun toggleSkipVote() {
        val room = _jamState.value.activeRoom ?: return
        scope.launch {
            val res = restClient.castSkipVote(room.id, toggle = true)
            res.fold(
                onSuccess = { outcome ->
                    if (outcome.skipped) {
                        val updatedRoom = restClient.getRoom(room.id).getOrNull()
                        val updatedQueue = restClient.getQueue(room.id).getOrDefault(_jamState.value.queue)
                        _jamState.update { it.copy(queue = updatedQueue, infoMessage = "Vote threshold reached — skipping!") }
                        if (updatedRoom != null) handleRoomUpdate(updatedRoom)
                    } else {
                        val uid = _jamState.value.currentUserId
                        if (uid != null) {
                            _jamState.update { state ->
                                val nextVotes = state.activeSkipVoterIds.toMutableSet()
                                if (outcome.voted) nextVotes.add(uid) else nextVotes.remove(uid)
                                state.copy(activeSkipVoterIds = nextVotes)
                            }
                        }
                    }
                },
                onFailure = { err -> _jamState.update { it.copy(errorMessage = err.message) } }
            )
        }
    }

    fun kickParticipant(participant: JamParticipant) {
        val room = _jamState.value.activeRoom ?: return
        if (!_jamState.value.isHost || participant.userId == room.hostId) return
        scope.launch {
            val res = restClient.kickParticipant(room.id, participant.userId)
            res.fold(
                onSuccess = {
                    _jamState.update { state ->
                        state.copy(
                            participants = state.participants.filterNot { it.userId == participant.userId },
                            infoMessage = "Removed ${participant.displayName}"
                        )
                    }
                },
                onFailure = { err -> _jamState.update { it.copy(errorMessage = err.message) } }
            )
        }
    }

    fun transferHost(participant: JamParticipant) {
        val room = _jamState.value.activeRoom ?: return
        if (!_jamState.value.isHost || participant.userId == room.hostId) return
        scope.launch {
            val res = restClient.transferHost(room.id, participant.userId)
            res.fold(
                onSuccess = {
                    val refreshed = restClient.getRoom(room.id).getOrNull()
                    val parts = restClient.getParticipants(room.id).getOrDefault(_jamState.value.participants)
                    _jamState.update { state ->
                        state.copy(
                            activeRoom = refreshed ?: state.activeRoom?.copy(hostId = participant.userId),
                            participants = sortParticipants(parts),
                            infoMessage = "Transferred host to ${participant.displayName}"
                        )
                    }
                },
                onFailure = { err -> _jamState.update { it.copy(errorMessage = err.message) } }
            )
        }
    }

    fun updateRoomSettings(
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
    ) {
        val room = _jamState.value.activeRoom ?: return
        if (!_jamState.value.isHost) return
        scope.launch {
            val res = restClient.updateRoomSettings(
                roomId = room.id,
                roomName = roomName,
                isPrivate = isPrivate,
                isLocked = isLocked,
                maxParticipants = maxParticipants,
                allowGuestAddQueue = allowGuestAddQueue,
                allowGuestVoteSkip = allowGuestVoteSkip,
                allowGuestPlaybackControl = allowGuestPlaybackControl,
                skipVoteThreshold = skipVoteThreshold,
                newPasscode = newPasscode,
                clearPasscode = clearPasscode
            )
            res.fold(
                onSuccess = { updated ->
                    _jamState.update { state ->
                        val nextPass = when {
                            clearPasscode -> null
                            !newPasscode.isNullOrBlank() -> newPasscode.trim()
                            else -> state.activeRoomPasscode
                        }
                        state.copy(
                            activeRoom = updated,
                            activeRoomPasscode = nextPass,
                            infoMessage = "Room settings updated"
                        )
                    }
                },
                onFailure = { err -> _jamState.update { it.copy(errorMessage = err.message) } }
            )
        }
    }

    // ------------------------------------------------------------------------
    // Live Chat (Persistent + Realtime) & Reactions (Broadcast)
    // ------------------------------------------------------------------------
    fun sendReaction(emoji: String) {
        val uid = _jamState.value.currentUserId ?: return
        val senderLabel = _jamState.value.currentUsername?.let { "@$it" } ?: return
        if (!isJamActive()) return
        val reaction = JamReaction(
            id = UUID.randomUUID().toString(),
            userId = uid,
            senderName = senderLabel,
            emoji = emoji,
            timestampMs = System.currentTimeMillis()
        )
        appendReaction(reaction)
        val obj = JsonObject().apply {
            addProperty("id", reaction.id)
            addProperty("user_id", reaction.userId)
            addProperty("sender_name", reaction.senderName)
            addProperty("emoji", reaction.emoji)
            addProperty("ts", reaction.timestampMs)
        }
        realtimeClient.sendBroadcast("reaction", obj)
    }

    fun sendChatMessage(rawText: String) {
        val clean = rawText.trim().take(500)
        val room = _jamState.value.activeRoom ?: return
        if (clean.isEmpty()) return
        scope.launch {
            val res = restClient.sendJamMessage(room.id, clean)
            res.fold(
                onSuccess = { persisted -> appendChatMessage(persisted) },
                onFailure = { err -> _jamState.update { it.copy(errorMessage = err.message ?: "Unable to send message") } }
            )
        }
    }

    fun clearMessages() {
        _jamState.update { it.copy(errorMessage = null, infoMessage = null) }
    }

    // ------------------------------------------------------------------------
    // Realtime Event Handling & Authoritative Playback Sync
    // ------------------------------------------------------------------------
    private suspend fun handleRealtimeEvent(event: JamRealtimeEvent) {
        val activeRoom = _jamState.value.activeRoom ?: return
        when (event) {
            JamRealtimeEvent.ConnectedAndJoined -> {
                calibrateServerClock()
                val latestRoom = restClient.getRoom(activeRoom.id).getOrNull()
                if (latestRoom == null) {
                    teardownActiveRoomState()
                    _jamState.update { it.copy(infoMessage = "Jam room is no longer active") }
                    return
                }
                val parts = restClient.getParticipants(activeRoom.id).getOrDefault(_jamState.value.participants)
                val queue = restClient.getQueue(activeRoom.id).getOrDefault(_jamState.value.queue)
                val votes = restClient.getVotes(activeRoom.id).getOrDefault(emptyList())
                val chatHistory = restClient.getJamMessages(activeRoom.id).getOrDefault(_jamState.value.chatMessages)
                rawVotes.clear()
                votes.forEach { rawVotes[it.userId] = it }
                _jamState.update {
                    it.copy(
                        participants = sortParticipants(parts),
                        queue = queue,
                        activeSkipVoterIds = computeActiveVoterIds(latestRoom),
                        chatMessages = chatHistory
                    )
                }
                handleRoomUpdate(latestRoom)
            }

            is JamRealtimeEvent.RoomUpsert -> {
                if (event.room.id == activeRoom.id) {
                    handleRoomUpdate(event.room)
                }
            }

            is JamRealtimeEvent.RoomDeleted -> {
                if (event.roomId == activeRoom.id) {
                    teardownActiveRoomState()
                    _jamState.update { it.copy(infoMessage = "The host ended this Jam") }
                    refreshPublicRooms()
                }
            }

            is JamRealtimeEvent.ParticipantUpsert -> {
                if (event.participant.roomId == activeRoom.id) {
                    _jamState.update { state ->
                        val next = state.participants.filterNot { it.userId == event.participant.userId } + event.participant
                        state.copy(participants = sortParticipants(next))
                    }
                }
            }

            is JamRealtimeEvent.ParticipantDeleted -> {
                val deletedUid = event.userId
                val deletedPid = event.participantId
                val myUid = _jamState.value.currentUserId
                if (deletedUid != null && deletedUid == myUid) {
                    teardownActiveRoomState()
                    _jamState.update { it.copy(errorMessage = "You were removed from the Jam") }
                    return
                }
                _jamState.update { state ->
                    val next = state.participants.filterNot {
                        (deletedUid != null && it.userId == deletedUid) || (deletedPid != null && it.id == deletedPid)
                    }
                    state.copy(participants = sortParticipants(next))
                }
            }

            is JamRealtimeEvent.QueueUpsert -> {
                if (event.item.roomId == activeRoom.id) {
                    if (event.item.isPlayed) {
                        _jamState.update { state -> state.copy(queue = state.queue.filterNot { it.id == event.item.id }) }
                    } else {
                        mergeQueueItem(event.item)
                    }
                }
            }

            is JamRealtimeEvent.QueueDeleted -> {
                _jamState.update { state -> state.copy(queue = state.queue.filterNot { it.id == event.itemId }) }
            }

            is JamRealtimeEvent.VoteUpsert -> {
                if (event.vote.roomId == activeRoom.id) {
                    rawVotes[event.vote.userId] = event.vote
                    _jamState.update { it.copy(activeSkipVoterIds = computeActiveVoterIds(activeRoom)) }
                }
            }

            is JamRealtimeEvent.VoteDeleted -> {
                val uid = event.userId
                if (uid != null) {
                    rawVotes.remove(uid)
                } else if (event.voteId != null) {
                    rawVotes.entries.removeAll { it.value.id == event.voteId }
                }
                _jamState.update { it.copy(activeSkipVoterIds = computeActiveVoterIds(activeRoom)) }
            }

            is JamRealtimeEvent.JamChatUpsert -> {
                appendChatMessage(event.message)
            }

            is JamRealtimeEvent.BroadcastMessage -> {
                fun JsonObject.str(key: String): String? =
                    get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString

                fun JsonObject.longOrNull(key: String): Long? =
                    get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.let { el ->
                        runCatching { el.asLong }.getOrNull()
                    }

                when (event.event) {
                    "reaction" -> {
                        val emoji = event.payload.str("emoji") ?: return
                        val reaction = JamReaction(
                            id = event.payload.str("id") ?: UUID.randomUUID().toString(),
                            userId = event.payload.str("user_id").orEmpty(),
                            senderName = event.payload.str("sender_name") ?: "Listener",
                            emoji = emoji,
                            timestampMs = event.payload.longOrNull("ts") ?: System.currentTimeMillis()
                        )
                        appendReaction(reaction)
                    }
                    "chat" -> {
                        val text = event.payload.str("text") ?: return
                        val msg = JamChatMessage(
                            id = event.payload.str("id") ?: UUID.randomUUID().toString(),
                            userId = event.payload.str("user_id").orEmpty(),
                            senderName = event.payload.str("sender_name") ?: "Listener",
                            text = text,
                            timestampMs = event.payload.longOrNull("ts") ?: System.currentTimeMillis()
                        )
                        appendChatMessage(msg)
                    }
                }
            }

            is JamRealtimeEvent.PresenceChanged -> {
                _jamState.update { it.copy(presenceOnlineUserIds = event.onlineUserIds) }
            }

            is JamRealtimeEvent.ChannelError -> {
                _jamState.update { it.copy(errorMessage = "Realtime channel warning: ${event.message}") }
            }
        }
    }

    private suspend fun handleRoomUpdate(incoming: JamRoom) = roomStateMutex.withLock {
        val current = _jamState.value.activeRoom
        if (current != null && !JamPlaybackSyncCalculator.shouldAcceptSequence(incoming.playbackSeq, lastAppliedPlaybackSeq)) {
            return@withLock
        }
        val oldHostId = current?.hostId
        val seqAdvanced = current == null || incoming.playbackSeq > lastAppliedPlaybackSeq
        val incomingSig = incoming.currentTrack?.let { trackSignature(it) }
        val trackChanged = incomingSig != loadedTrackSignature
        lastAppliedPlaybackSeq = maxOf(lastAppliedPlaybackSeq, incoming.playbackSeq)
        val voters = computeActiveVoterIds(incoming)

        _jamState.update {
            it.copy(
                activeRoom = incoming,
                activeSkipVoterIds = voters
            )
        }

        if (oldHostId != null && oldHostId != incoming.hostId) {
            val newHostName = _jamState.value.participants.firstOrNull { it.userId == incoming.hostId }?.displayName ?: "a participant"
            _jamState.update { it.copy(infoMessage = "Host transferred to $newHostName") }
        }

        // Prevent the Host from self-seeking / fighting its own local playback on REST polls or self-RPC echoes.
        // Only apply remote playback sync to Host if track changed or a guest/remote command bumped playbackSeq.
        val isHost = _jamState.value.isHost
        if (isHost && !trackChanged && (!seqAdvanced || incoming.playbackSeq <= lastSelfAppliedSeq)) {
            return@withLock
        }

        applyAuthoritativeRoomPlayback(incoming, forceTrackReload = false)
    }

    private fun applyAuthoritativeRoomPlayback(
        room: JamRoom,
        forceTrackReload: Boolean,
        forceImmediateSeek: Boolean = false
    ) {
        val trackPayload = room.currentTrack
        if (trackPayload == null) {
            loadedTrackSignature = null
            trackLoadJob?.cancel()
            guestEndSyncJob?.cancel()
            _jamState.update { it.copy(unavailableTrackReason = null) }
            playbackController.pauseForJamUnavailableTrack(clearTrack = true)
            return
        }

        val sig = trackSignature(trackPayload)
        val serverNow = System.currentTimeMillis() + serverOffsetMs
        val expectedPos = JamPlaybackSyncCalculator.computeExpectedPositionMs(room, serverNow)

        if (forceTrackReload || loadedTrackSignature != sig) {
            loadedTrackSignature = sig
            guestEndSyncJob?.cancel()
            trackLoadJob?.cancel()
            trackLoadJob = scope.launch {
                val resolved = resolvePlayableTrack(trackPayload)
                if (_jamState.value.activeRoom?.id != room.id) return@launch
                if (resolved == null) {
                    _jamState.update {
                        it.copy(
                            unavailableTrackReason = "Host selected a local-only file (\"${trackPayload.title}\") that has no online stream match."
                        )
                    }
                    playbackController.pauseForJamUnavailableTrack(clearTrack = false)
                } else {
                    val freshRoom = _jamState.value.activeRoom ?: room
                    val freshExpected = JamPlaybackSyncCalculator.computeExpectedPositionMs(
                        freshRoom,
                        System.currentTimeMillis() + serverOffsetMs
                    )
                    _jamState.update { it.copy(unavailableTrackReason = null) }
                    lastSeekCorrectionAtMs = System.currentTimeMillis()
                    val activePb = playbackController.playbackState.value
                    val activeTrack = activePb.currentTrack
                    val sameActiveTrack = activeTrack != null &&
                        activePb.errorMessage == null &&
                        (activeTrack.id == resolved.id ||
                            (TrackMatcher.normalizeText(activeTrack.title) == TrackMatcher.normalizeText(resolved.title) &&
                                TrackMatcher.normalizeText(activeTrack.artist) == TrackMatcher.normalizeText(resolved.artist)))
                    if (sameActiveTrack && forceTrackReload) {
                        // Host already actively playing this track: keep playing seamlessly unless severely drifted
                        val needsSeekNow = kotlin.math.abs(activePb.positionMs - freshExpected) >= 5_000L
                        playbackController.applyRemoteJamPlaybackState(
                            positionMs = if (needsSeekNow) freshExpected else null,
                            shouldPlay = freshRoom.isPlaying,
                            playbackSpeed = freshRoom.playbackSpeed
                        )
                    } else {
                        playbackController.playJamResolvedTrack(
                            track = resolved,
                            startPosMs = freshExpected,
                            autoPlay = freshRoom.isPlaying,
                            playbackSpeed = freshRoom.playbackSpeed,
                            sourceLabel = "Jam • ${freshRoom.roomName}"
                        )
                    }
                }
            }
            return
        }

        // Same track is already loaded: sync play/pause, speed, and large seeks immediately
        val pb = playbackController.playbackState.value
        if (pb.currentTrack == null) {
            applyAuthoritativeRoomPlayback(room, forceTrackReload = true)
            return
        }
        val now = System.currentTimeMillis()
        val drift = pb.positionMs - expectedPos
        val dur = pb.durationMs.takeIf { it > 0L } ?: trackPayload.durationMs
        val guestAlreadyFinishedNearEnd = !_jamState.value.isHost &&
            !pb.isPlaying &&
            !pb.isBuffering &&
            dur > 0L &&
            pb.positionMs >= (dur - 2_000L).coerceAtLeast(0L) &&
            expectedPos >= (dur - 2_000L).coerceAtLeast(0L)
        val allowCorrectiveSeek = !_jamState.value.isHost && !guestAlreadyFinishedNearEnd
        val needsSeek = forceImmediateSeek || (allowCorrectiveSeek && JamPlaybackSyncCalculator.shouldCorrectiveSeek(
            localPositionMs = pb.positionMs,
            expectedPositionMs = expectedPos,
            isBuffering = pb.isBuffering,
            nowMs = now,
            lastSeekCorrectionAtMs = lastSeekCorrectionAtMs
        ))
        if (needsSeek && System.currentTimeMillis() >= optimisticControlUntilMs) {
            lastSeekCorrectionAtMs = now
        }
        if (System.currentTimeMillis() < optimisticControlUntilMs) {
            return
        }
        playbackController.applyRemoteJamPlaybackState(
            positionMs = if (needsSeek) expectedPos else null,
            shouldPlay = if (guestAlreadyFinishedNearEnd) false else room.isPlaying,
            playbackSpeed = room.playbackSpeed
        )
        _jamState.update {
            it.copy(
                syncStatus = JamSyncStatus(
                    driftMs = drift,
                    serverOffsetMs = serverOffsetMs,
                    lastSyncedAtMs = now,
                    statusText = if (kotlin.math.abs(drift) < JamPlaybackSyncCalculator.DEFAULT_DRIFT_THRESHOLD_MS) {
                        "Synced"
                    } else {
                        "Resyncing (${drift / 1000}s)"
                    }
                )
            )
        }
    }

    private suspend fun resolvePlayableTrack(payload: JamTrackPayload): Track? {
        val sig = trackSignature(payload)
        resolvedTrackCache[sig]?.let { cached ->
            if (cached.isLocalAudioReady(false) || payload.isDirectlyStreamable || cached.isStreamable) {
                return cached
            }
        }
        // Check local library match only if audio file is actually playable offline/locally
        val localTracks = runCatching { musicRepository.allTracksFlow.first() }.getOrDefault(emptyList())
        val normTitle = TrackMatcher.normalizeText(payload.title)
        val normArtist = TrackMatcher.normalizeText(payload.artist)
        val localMatch = localTracks.firstOrNull {
            it.isLocalAudioReady(false) &&
                TrackMatcher.normalizeText(it.title) == normTitle &&
                (normArtist.isBlank() || TrackMatcher.normalizeText(it.artist) == normArtist)
        }
        if (localMatch != null) {
            resolvedTrackCache[sig] = localMatch
            return localMatch
        }
        if (payload.isDirectlyStreamable) {
            val direct = payload.toTrack()
            resolvedTrackCache[sig] = direct
            return direct
        }

        // Try matching via OnlineMusicSearchService for local-only track metadata
        val query = TrackMatcher.buildSearchQuery(payload.artist, payload.title)
        val searchRes = onlineSearchService.search(query, OnlineSearchEngine.ALL, limit = 8).getOrNull().orEmpty()
        val matched = TrackMatcher.findBestOpenStreamMatch(
            targetTitle = payload.title,
            targetArtist = payload.artist,
            targetDurationMs = payload.durationMs,
            candidates = searchRes
        ) ?: searchRes.firstOrNull { it.isPlayable }

        val resolved = matched?.let {
            Track(
                id = payload.id,
                title = payload.title,
                artist = payload.artist,
                album = payload.album.ifBlank { it.album },
                durationMs = if (payload.durationMs > 0) payload.durationMs else it.durationMs,
                filePath = it.streamUrl,
                artworkPath = payload.artworkUrl ?: it.artworkUrl,
                mimeType = it.mimeHint.orEmpty(),
                sourceUrl = it.streamUrl
            )
        }
        resolvedTrackCache[sig] = resolved
        return resolved
    }

    private fun startHeartbeatAndSyncLoops() {
        syncJob?.cancel()
        syncJob = scope.launch {
            var pollTick = 0
            while (isActive && _jamState.value.activeRoom != null) {
                delay(2500L)
                pollTick++
                val room = _jamState.value.activeRoom ?: break

                // Fallback REST sync every 5s (2.5s when disconnected) so missed WebSocket transitions or queues converge rapidly
                val needsPoll = pollTick % 2 == 0 ||
                    _jamState.value.connectionStatus != JamConnectionStatus.CONNECTED
                if (needsPoll) {
                    val roomRes = restClient.getRoom(room.id)
                    if (roomRes.isSuccess) {
                        val freshRoom = roomRes.getOrNull()
                        if (freshRoom == null) {
                            teardownActiveRoomState()
                            _jamState.update { it.copy(infoMessage = "Jam room ended") }
                            refreshPublicRooms()
                            break
                        } else {
                            restClient.getQueue(room.id).onSuccess { freshQueue ->
                                _jamState.update { it.copy(queue = freshQueue) }
                            }
                            if (JamPlaybackSyncCalculator.shouldAcceptSequence(freshRoom.playbackSeq, lastAppliedPlaybackSeq)) {
                                handleRoomUpdate(freshRoom)
                            }
                        }
                    }
                }

                val currentRoom = _jamState.value.activeRoom ?: break
                val trackPayload = currentRoom.currentTrack ?: continue
                if (!currentRoom.isPlaying || _jamState.value.unavailableTrackReason != null) continue
                if (loadedTrackSignature != trackSignature(trackPayload)) continue

                val pb = playbackController.playbackState.value
                val serverNow = System.currentTimeMillis() + serverOffsetMs
                val expected = JamPlaybackSyncCalculator.computeExpectedPositionMs(currentRoom, serverNow)
                val drift = pb.positionMs - expected
                val now = System.currentTimeMillis()
                val dur = pb.durationMs.takeIf { it > 0L } ?: trackPayload.durationMs
                val guestAtNaturalEnd = !_jamState.value.isHost &&
                    !pb.isPlaying &&
                    !pb.isBuffering &&
                    dur > 0L &&
                    pb.positionMs >= (dur - 2_000L).coerceAtLeast(0L) &&
                    expected >= (dur - 2_000L).coerceAtLeast(0L)

                // Guests gently self-correct only when drift >= threshold and not already waiting at natural track end
                if (!_jamState.value.isHost && !guestAtNaturalEnd && JamPlaybackSyncCalculator.shouldCorrectiveSeek(
                        localPositionMs = pb.positionMs,
                        expectedPositionMs = expected,
                        isBuffering = pb.isBuffering,
                        nowMs = now,
                        lastSeekCorrectionAtMs = lastSeekCorrectionAtMs
                    )
                ) {
                    lastSeekCorrectionAtMs = now
                    playbackController.applyRemoteJamPlaybackState(
                        positionMs = expected,
                        shouldPlay = currentRoom.isPlaying,
                        playbackSpeed = currentRoom.playbackSpeed
                    )
                }

                _jamState.update {
                    it.copy(
                        syncStatus = JamSyncStatus(
                            driftMs = drift,
                            serverOffsetMs = serverOffsetMs,
                            lastSyncedAtMs = now,
                            statusText = if (_jamState.value.isHost) {
                                "Hosting Live"
                            } else if (kotlin.math.abs(drift) < JamPlaybackSyncCalculator.DEFAULT_DRIFT_THRESHOLD_MS) {
                                "Synced"
                            } else {
                                "Resyncing"
                            }
                        )
                    )
                }
            }
        }

        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            var tick = 0
            while (isActive && _jamState.value.activeRoom != null) {
                val room = _jamState.value.activeRoom ?: break
                restClient.heartbeat(room.id, true)
                tick++
                // Guests monitor host presence and promote new host safely if host disconnects >45s
                if (!_jamState.value.isHost && tick % 2 == 0) {
                    val claim = restClient.claimHostIfDisconnected(room.id).getOrNull()
                    if (claim != null && claim.transferred) {
                        val updatedRoom = restClient.getRoom(room.id).getOrNull()
                        val updatedParts = restClient.getParticipants(room.id).getOrDefault(_jamState.value.participants)
                        _jamState.update {
                            it.copy(
                                activeRoom = updatedRoom ?: it.activeRoom,
                                participants = sortParticipants(updatedParts)
                            )
                        }
                    }
                }
                delay(25_000L)
            }
        }
    }

    private fun mergeQueueItem(item: JamQueueItem) {
        _jamState.update { state ->
            val next = (state.queue.filterNot { it.id == item.id } + item)
                .sortedWith(compareBy({ it.position }, { it.createdAtMs }))
            state.copy(queue = next)
        }
    }

    private fun computeActiveVoterIds(room: JamRoom): Set<String> {
        return rawVotes.values
            .filter { it.createdAtMs >= room.trackChangedAtMs }
            .map { it.userId }
            .toSet()
    }

    private fun sortParticipants(list: List<JamParticipant>): List<JamParticipant> =
        list.sortedWith(compareByDescending<JamParticipant> { it.isHost }.thenBy { it.joinedAtMs })

    private fun appendReaction(reaction: JamReaction) {
        _jamState.update { state ->
            if (state.recentReactions.any { it.id == reaction.id }) return@update state
            state.copy(recentReactions = (state.recentReactions + reaction).takeLast(24))
        }
    }

    private fun appendChatMessage(msg: JamChatMessage) {
        _jamState.update { state ->
            if (state.chatMessages.any { it.id == msg.id }) return@update state
            state.copy(chatMessages = (state.chatMessages + msg).takeLast(150))
        }
    }

    private fun trackSignature(payload: JamTrackPayload): String =
        "${payload.id}|${payload.streamUrl}|${payload.title}|${payload.artist}"

    private fun teardownActiveRoomState() {
        syncJob?.cancel()
        syncJob = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        trackLoadJob?.cancel()
        trackLoadJob = null
        guestEndSyncJob?.cancel()
        guestEndSyncJob = null
        realtimeClient.disconnect()
        rawVotes.clear()
        lastAppliedPlaybackSeq = 0L
        lastSelfAppliedSeq = 0L
        loadedTrackSignature = null
        playbackController.onJamSessionEnded()
        _jamState.update {
            it.copy(
                activeRoom = null,
                activeRoomPasscode = null,
                participants = emptyList(),
                presenceOnlineUserIds = emptySet(),
                queue = emptyList(),
                activeSkipVoterIds = emptySet(),
                chatMessages = emptyList(),
                recentReactions = emptyList(),
                connectionStatus = JamConnectionStatus.DISCONNECTED,
                unavailableTrackReason = null
            )
        }
    }
}
