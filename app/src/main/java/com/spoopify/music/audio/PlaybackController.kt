package com.spoopify.music.audio

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.spoopify.music.data.prefs.SettingsRepository
import com.spoopify.music.data.prefs.UserSettings
import com.spoopify.music.data.repository.MusicRepository
import com.spoopify.music.data.repository.PlaylistRepository
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.PipelineState
import com.spoopify.music.domain.model.PlaybackUiState
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.RepeatMode
import com.spoopify.music.domain.model.Track
import com.spoopify.music.importer.YtDlpDownloader
import com.spoopify.music.jam.JamPlaybackBridge
import com.spoopify.music.jam.JamPlayerAdapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class PlaybackController(
    private val context: Context,
    val queueManager: QueueManager,
    private val musicRepository: MusicRepository,
    private val playlistRepository: PlaylistRepository,
    private val settingsRepository: SettingsRepository,
    private val audioEffectsManager: AudioEffectsManager
) : JamPlayerAdapter {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _playbackState = MutableStateFlow(PlaybackUiState())
    override val playbackState: StateFlow<PlaybackUiState> = _playbackState.asStateFlow()

    private var mediaController: MediaController? = null
    private var controllerFutureInitialized = false
    private var progressJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var autoplayJob: Job? = null
    private var activeSeekJob: Job? = null
    private val seekGeneration = AtomicLong(0L)
    private val activeSeekCancel = AtomicReference<AtomicBoolean?>(null)
    private var lastAudioSessionId: Int = 0
    private var currentSettings: UserSettings = UserSettings()
    private var isProgrammaticQueueSync = false
    private var isApplyingRemoteJamSync = false
    private var pendingControllerAction: (() -> Unit)? = null
    private var confirmedTrackId: String? = null
    @Volatile
    private var syncedExoBaseIndex: Int = 0
    @Volatile
    private var activeExpectedTrackId: String? = null
    @Volatile
    private var lastEndedTrackId: String? = null
    @Volatile
    private var pendingFallbackReloadTrackId: String? = null
    @Volatile
    private var sessionCommandsNotifier: (() -> Unit)? = null
    @Volatile
    private var directSeekHandler: ((Int, Long) -> Unit)? = null
    @Volatile
    private var jamBridge: JamPlaybackBridge? = null
    private data class PendingJamPlaybackConfig(
        val trackId: String,
        val startPosMs: Long,
        val autoPlay: Boolean,
        val playbackSpeed: Float,
        val sourceLabel: String
    )

    private data class PendingSeekTarget(
        val trackId: String,
        val positionMs: Long,
        val autoPlay: Boolean? = null,
        val setAtMs: Long = System.currentTimeMillis()
    )

    @Volatile
    private var pendingJamPlaybackConfig: PendingJamPlaybackConfig? = null
    @Volatile
    private var pendingUiSeekTarget: PendingSeekTarget? = null
    @Volatile
    private var pendingUnresolvedSeek: PendingSeekTarget? = null
    @Volatile
    private var pendingLinearSeekTarget: PendingSeekTarget? = null

    @Volatile
    var onNeedStreamTrack: ((Track) -> Unit)? = null

    override fun setJamBridge(bridge: JamPlaybackBridge) {
        jamBridge = bridge
    }

    fun setSessionCommandsNotifier(notifier: (() -> Unit)?) {
        sessionCommandsNotifier = notifier
    }

    fun setDirectSeekHandler(handler: ((Int, Long) -> Unit)?) {
        directSeekHandler = handler
    }

    private fun dispatchPlayerSeek(controller: MediaController, mediaItemIndex: Int, positionMs: Long) {
        val count = controller.mediaItemCount
        val safeIdx = if (count > 0) mediaItemIndex.coerceIn(0, count - 1) else mediaItemIndex.coerceAtLeast(0)
        val safePos = positionMs.coerceAtLeast(0L)
        val direct = directSeekHandler
        if (direct != null) {
            if (count <= 0) return
            direct.invoke(safeIdx, safePos)
        } else {
            controller.seekTo(safeIdx, safePos)
        }
    }

    private fun notifySessionCommandsChanged() {
        sessionCommandsNotifier?.invoke()
    }

    init {
        scope.launch {
            GrowingDownloadRegistry.activeDownloads.collectLatest { map ->
                val cur = _playbackState.value.currentTrack ?: return@collectLatest
                val info = map[cur.id] ?: cur.sourceUrl?.let { src ->
                    map.values.firstOrNull { it.sourceUrl.equals(src, ignoreCase = true) }
                }
                if (info != null) {
                    val visibleStatus = when {
                        info.isManualDownload -> info.statusMessage
                        info.diagnostics.isPlayerBuffering || _playbackState.value.isBuffering -> "Buffering..."
                        info.pipelineState == PipelineState.PREPARING_AUDIO || info.pipelineState == PipelineState.RESOLVING_METADATA -> "Loading..."
                        else -> null
                    }
                    val visibleProg = if (info.isManualDownload) info.progress else 0f
                    val controller = mediaController
                    val dur = controller?.duration?.takeIf { it > 0 } ?: cur.durationMs
                    val updatedHorizon = computePlayableHorizonMs(controller, cur, dur)
                    _playbackState.update {
                        it.copy(
                            pipelineState = info.pipelineState,
                            streamStatusMessage = visibleStatus,
                            streamProgress = visibleProg,
                            playableLimitMs = updatedHorizon,
                            downloadDiagnostics = info.diagnostics
                        )
                    }
                    flushPendingLinearSeekIfReady(controller, cur, dur, updatedHorizon)
                } else if (_playbackState.value.pipelineState in setOf(
                        PipelineState.PREPARING_AUDIO,
                        PipelineState.STREAMING,
                        PipelineState.DOWNLOADING
                    )
                ) {
                    val lastDiag = GrowingDownloadRegistry.getDiagnostics(cur.id)
                    val controller = mediaController
                    val dur = controller?.duration?.takeIf { it > 0 } ?: cur.durationMs
                    _playbackState.update {
                        it.copy(
                            pipelineState = if (it.isPlaying) PipelineState.PLAYING else PipelineState.COMPLETED,
                            streamStatusMessage = null,
                            streamProgress = 1f,
                            playableLimitMs = null,
                            downloadDiagnostics = lastDiag ?: it.downloadDiagnostics
                        )
                    }
                    flushPendingLinearSeekIfReady(controller, cur, dur, null)
                }
            }
        }
        scope.launch {
            settingsRepository.settingsFlow.collectLatest { settings ->
                currentSettings = settings
                _playbackState.update {
                    it.copy(
                        shuffleEnabled = settings.shuffleEnabled,
                        repeatMode = settings.repeatMode,
                        autoplayEnabled = settings.autoplayEnabled,
                        playbackSpeed = settings.playbackSpeed
                    )
                }
                applyPlayerSettings(settings)
            }
        }

        scope.launch {
            musicRepository.allTracksFlow.collectLatest { allTracks ->
                queueManager.syncTrackMetadata(allTracks)
                val updated = queueManager.currentTrack
                _playbackState.update { it.copy(currentTrack = updated) }
            }
        }

        scope.launch {
            queueManager.sourceLabel.collectLatest { label ->
                _playbackState.update { it.copy(sourceLabel = label) }
            }
        }
    }

    fun initialize() {
        if (controllerFutureInitialized) return
        controllerFutureInitialized = true

        val token = SessionToken(context, ComponentName(context, SpoopifyPlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            runCatching {
                val controller = future.get()
                mediaController = controller
                attachControllerListener(controller)
                val pending = pendingControllerAction
                pendingControllerAction = null
                if (pending != null) {
                    pending.invoke()
                } else {
                    scope.launch { restoreQueueIfNeeded(controller) }
                }
            }
        }, context.mainExecutor)
    }

    private suspend fun restoreQueueIfNeeded(controller: MediaController) {
        val settings = settingsRepository.getSnapshot()
        currentSettings = settings
        if (!settings.restoreQueueOnStart) return
        val restored = queueManager.restoreQueue(settings.lastQueueIndex)
        if (restored) {
            val queue = queueManager.queue.value
            val idx = queueManager.currentIndex.value
            if (idx in queue.indices && controller.mediaItemCount == 0) {
                syncMediaItemsToPlayer(controller, queue, idx, settings.lastQueuePositionMs, autoPlay = false)
                _playbackState.update {
                    it.copy(
                        currentTrack = queue[idx],
                        positionMs = settings.lastQueuePositionMs,
                        durationMs = queue[idx].durationMs
                    )
                }
            }
        }
    }

    private fun attachControllerListener(controller: MediaController) {
        controller.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                val active = queueManager.currentTrack
                if (isPlaying && active != null) {
                    confirmTrackAudioStarted(active)
                }
                _playbackState.update {
                    it.copy(
                        isPlaying = isPlaying,
                        isBuffering = !isPlaying && controller.playbackState == Player.STATE_BUFFERING,
                        isPlaybackConfirmed = it.isPlaybackConfirmed || isPlaying
                    )
                }
                if (isPlaying) {
                    startProgressPolling()
                } else {
                    stopProgressPolling()
                    saveCurrentPosition()
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
                    val active = queueManager.currentTrack
                    val pos = newPosition.positionMs.coerceAtLeast(0L)
                    val displayPos = resolveDisplayPositionMs(
                        controller = controller,
                        activeTrack = active,
                        rawPositionMs = pos
                    )
                    _playbackState.update {
                        it.copy(
                            positionMs = displayPos,
                            isBuffering = it.isBuffering && controller.playbackState == Player.STATE_BUFFERING
                        )
                    }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val buffering = playbackState == Player.STATE_BUFFERING
                val readyAndPlaying = playbackState == Player.STATE_READY && controller.playWhenReady
                val active = queueManager.currentTrack
                if (active != null) {
                    GrowingDownloadRegistry.setPlayerBuffering(active.id, buffering)
                }
                if (readyAndPlaying && active != null) {
                    confirmTrackAudioStarted(active)
                }
                val pos = controller.currentPosition.coerceAtLeast(0L)
                val dur = controller.duration.takeIf { it > 0 } ?: active?.durationMs ?: 0L
                val horizon = computePlayableHorizonMs(controller, active, dur)
                val diag = GrowingDownloadRegistry.getDiagnostics(active?.id)
                val displayPos = resolveDisplayPositionMs(
                    controller = controller,
                    activeTrack = active,
                    rawPositionMs = pos
                )
                val activeSession = active?.let { GrowingDownloadRegistry.getSessionForTrack(it.id) }
                val waitingLinear = active != null && pendingLinearSeekTarget?.trackId == active.id
                val effectiveBuffering = buffering || (activeSeekJob?.isActive == true) || waitingLinear
                GrowingDownloadRegistry.recordSeekDiagnostic(
                    event = "state_change",
                    trackId = active?.id,
                    seekGen = seekGeneration.get(),
                    targetMs = displayPos,
                    playerState = playbackState,
                    withinHorizon = horizon?.let { displayPos <= it },
                    rangeSeek = activeSession?.isRangeSeekActive?.get() == true,
                    detail = if (effectiveBuffering) "buffering" else "ready_or_other"
                )
                _playbackState.update {
                    it.copy(
                        isBuffering = effectiveBuffering,
                        isPlaybackConfirmed = it.isPlaybackConfirmed || readyAndPlaying,
                        durationMs = dur,
                        playableLimitMs = horizon,
                        positionMs = displayPos,
                        downloadDiagnostics = diag ?: it.downloadDiagnostics,
                        streamStatusMessage = if (!effectiveBuffering &&
                            it.streamStatusMessage?.startsWith("Buffering", ignoreCase = true) == true
                        ) null else it.streamStatusMessage
                    )
                }

                if (playbackState == Player.STATE_ENDED) {
                    if (handlePrematureStateEndedIfNeeded(controller, active, activeSession, dur, pos, horizon)) {
                        return
                    }
                    handlePlaybackEnded()
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (isProgrammaticQueueSync) return
                val targetId = mediaItem?.mediaId ?: return
                if ((reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED ||
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) &&
                    targetId == activeExpectedTrackId
                ) {
                    return
                }
                if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO &&
                    targetId == queueManager.currentTrack?.id
                ) {
                    return
                }

                val queue = queueManager.queue.value
                val candidateIdx = syncedExoBaseIndex + controller.currentMediaItemIndex
                val idx = when {
                    candidateIdx in queue.indices && queue[candidateIdx].id == targetId -> candidateIdx
                    else -> queue.indexOfFirst { it.id == targetId }
                }
                if (idx !in queue.indices) return
                if (idx == queueManager.currentIndex.value && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    // Already at this queue index (single-track repeat or redundant transition)
                    return
                }

                val track = queue[idx]
                cancelActiveUnloadedSeek(abortOngoingRangeCache = true)
                GrowingDownloadRegistry.cancelActiveStreamPlaybacks(exceptTrackId = track.id)
                GrowingDownloadRegistry.releaseSeekCaches(exceptTrackId = track.id)
                queueManager.updateCurrentIndex(idx)
                activeExpectedTrackId = track.id
                lastEndedTrackId = null
                val activeSession = GrowingDownloadRegistry.getActiveStreamSessionForTrack(track.id)
                if (activeSession == null && !track.isLocalAudioReady(false) && track.isStreamable && onNeedStreamTrack != null) {
                    controller.pause()
                    onTrackBecameActive(track)
                    onNeedStreamTrack?.invoke(track)
                    return
                }
                onTrackBecameActive(track)
                saveCurrentPosition()
                notifySessionCommandsChanged()
            }

            override fun onPlayerError(error: PlaybackException) {
                val failingTrack = queueManager.currentTrack
                val activeSession = failingTrack?.let {
                    GrowingDownloadRegistry.getSessionForTrack(it.id)
                        ?: GrowingDownloadRegistry.getSessionForPath(it.filePath)
                }
                // If active Range seek failed (e.g. CDN 200 OK / mid-stream Range rejection / transient expiry):
                // fall back immediately to active growing file or completed local file instead of staying silent in STATE_IDLE.
                if (activeSession != null && activeSession.isRangeSeekActive.get()) {
                    activeSession.isRangeSeekActive.set(false)
                    if (activeSession.isDownloading.get() && !activeSession.isFailed.get()) {
                        val desiredTarget = pendingUiSeekTarget?.takeIf { it.trackId == failingTrack.id }?.positionMs
                            ?: _playbackState.value.positionMs.coerceAtLeast(0L)
                        val dur = controller.duration.takeIf { it > 0 } ?: failingTrack.durationMs
                        val growingHorizon = GrowingDownloadRegistry.getPlayableHorizonMs(
                            trackId = failingTrack.id,
                            filePath = failingTrack.filePath,
                            bufferedPosMs = 0L,
                            totalDurationMs = dur
                        ) ?: 0L
                        val safeResumePos = desiredTarget.coerceIn(0L, growingHorizon)
                        val keepLinearDeferred = desiredTarget > growingHorizon + 1_500L
                        if (keepLinearDeferred) {
                            pendingLinearSeekTarget = PendingSeekTarget(
                                trackId = failingTrack.id,
                                positionMs = desiredTarget,
                                autoPlay = true
                            )
                            pendingUiSeekTarget = PendingSeekTarget(failingTrack.id, desiredTarget, autoPlay = true)
                        }
                        GrowingDownloadRegistry.recordSeekDiagnostic(
                            event = "range_error_fallback_growing",
                            trackId = failingTrack.id,
                            seekGen = seekGeneration.get(),
                            targetMs = desiredTarget,
                            playerState = controller.playbackState,
                            rangeSeek = false,
                            detail = "${error.errorCodeName} safePos=$safeResumePos"
                        )
                        playTrackInternal(
                            failingTrack,
                            null,
                            _playbackState.value.sourceLabel,
                            forceReload = true,
                            startPosMs = safeResumePos
                        )
                        if (keepLinearDeferred) {
                            pendingLinearSeekTarget = PendingSeekTarget(
                                trackId = failingTrack.id,
                                positionMs = desiredTarget,
                                autoPlay = true
                            )
                            pendingUiSeekTarget = PendingSeekTarget(failingTrack.id, desiredTarget, autoPlay = true)
                            _playbackState.update {
                                it.copy(
                                    positionMs = desiredTarget,
                                    isBuffering = true,
                                    streamStatusMessage = "Buffering..."
                                )
                            }
                        }
                        return
                    }
                }
                if (failingTrack != null && failingTrack.isLocalAudioReady(false)) {
                    onFallbackDownloadReady(failingTrack, preservePosition = true)
                    return
                }
                // If primary stream failed while fallback downloadAudio() is still running, wait for fallback completion
                if (activeSession != null && activeSession.isDownloading.get() && !activeSession.isFailed.get()) {
                    pendingFallbackReloadTrackId = failingTrack.id
                    _playbackState.update {
                        it.copy(
                            isPlaying = false,
                            isBuffering = true,
                            pipelineState = PipelineState.DOWNLOADING,
                            streamStatusMessage = "Buffering..."
                        )
                    }
                    return
                }
                val wasUnconfirmedOnline = failingTrack != null &&
                    confirmedTrackId != failingTrack.id &&
                    failingTrack.filePath.startsWith("http")
                if (wasUnconfirmedOnline) {
                    val idx = queueManager.currentIndex.value
                    if (idx >= 0) queueManager.removeAt(idx)
                }
                val errText = activeSession?.errorMessage
                    ?: error.localizedMessage
                    ?: "Unable to play this audio source"
                _playbackState.update {
                    it.copy(
                        currentTrack = if (wasUnconfirmedOnline) queueManager.currentTrack else it.currentTrack,
                        isPlaying = false,
                        isBuffering = false,
                        isPlaybackConfirmed = false,
                        pipelineState = PipelineState.FAILED,
                        streamStatusMessage = "Download failed",
                        errorMessage = "Unable to play audio: $errText"
                    )
                }
            }
        })
        applyPlayerSettings(currentSettings)
    }

    fun onAudioSessionIdChanged(audioSessionId: Int) {
        lastAudioSessionId = audioSessionId
        reapplyAudioEffects(queueManager.currentTrack)
    }

    private fun reapplyAudioEffects(track: Track?) {
        if (lastAudioSessionId == 0) return
        audioEffectsManager.attachToAudioSession(
            audioSessionId = lastAudioSessionId,
            eqEnabled = currentSettings.equalizerEnabled,
            presetIndex = currentSettings.equalizerPresetIndex,
            savedBandLevels = currentSettings.equalizerBandLevels,
            bassStrength = currentSettings.bassBoostStrength,
            normalizationEnabled = currentSettings.volumeNormalization,
            trackReplayGainDb = track?.replayGainDb
        )
    }

    private fun handlePrematureStateEndedIfNeeded(
        controller: MediaController,
        activeTrack: Track?,
        activeSession: GrowingDownloadRegistry.ActiveSession?,
        durationMs: Long,
        rawPositionMs: Long,
        horizonMs: Long?
    ): Boolean {
        if (activeTrack == null) return false
        val hasActiveSeekPreflight = activeSeekJob?.isActive == true
        val activeDownloading = activeSession != null &&
            activeSession.isDownloading.get() &&
            !activeSession.isFailed.get() &&
            !activeSession.isCancelled.get()
        val nearNaturalEnd = durationMs > 0L && rawPositionMs >= (durationMs - 5_000L).coerceAtLeast(0L)
        val rangeEndedEarly = activeSession?.isRangeSeekActive?.get() == true && durationMs > 8_000L && !nearNaturalEnd
        val prematureDownloadingEnd = activeDownloading && (!nearNaturalEnd || durationMs <= 0L)
        if (!hasActiveSeekPreflight && !rangeEndedEarly && !prematureDownloadingEnd) {
            return false
        }

        val desiredTarget = pendingUiSeekTarget?.takeIf { it.trackId == activeTrack.id }?.positionMs
            ?: pendingLinearSeekTarget?.takeIf { it.trackId == activeTrack.id }?.positionMs
            ?: _playbackState.value.positionMs.coerceAtLeast(rawPositionMs)

        GrowingDownloadRegistry.recordSeekDiagnostic(
            event = "premature_state_ended_recovered",
            trackId = activeTrack.id,
            seekGen = seekGeneration.get(),
            targetMs = desiredTarget,
            playerState = Player.STATE_ENDED,
            withinHorizon = horizonMs?.let { desiredTarget <= it },
            rangeSeek = activeSession?.isRangeSeekActive?.get() == true,
            detail = "pos=$rawPositionMs dur=$durationMs activeSeek=$hasActiveSeekPreflight"
        )

        if (hasActiveSeekPreflight) {
            _playbackState.update {
                it.copy(
                    positionMs = desiredTarget,
                    isBuffering = true,
                    streamStatusMessage = "Buffering..."
                )
            }
            return true
        }

        if (activeSession?.isRangeSeekActive?.get() == true) {
            activeSession.isRangeSeekActive.set(false)
            val growingHorizon = GrowingDownloadRegistry.getPlayableHorizonMs(
                trackId = activeTrack.id,
                filePath = activeTrack.filePath,
                bufferedPosMs = 0L,
                totalDurationMs = durationMs
            ) ?: 0L
            val safeResume = desiredTarget.coerceIn(0L, growingHorizon)
            val keepDeferred = desiredTarget > growingHorizon + 1_500L
            playTrackInternal(
                activeTrack,
                null,
                _playbackState.value.sourceLabel,
                forceReload = true,
                startPosMs = safeResume
            )
            if (keepDeferred) {
                pendingLinearSeekTarget = PendingSeekTarget(activeTrack.id, desiredTarget, autoPlay = true)
                pendingUiSeekTarget = PendingSeekTarget(activeTrack.id, desiredTarget, autoPlay = true)
                _playbackState.update {
                    it.copy(
                        positionMs = desiredTarget,
                        isBuffering = true,
                        streamStatusMessage = "Buffering..."
                    )
                }
            }
            return true
        }

        val safeGrowingHorizon = GrowingDownloadRegistry.getPlayableHorizonMs(
            trackId = activeTrack.id,
            filePath = activeTrack.filePath,
            bufferedPosMs = 0L,
            totalDurationMs = durationMs
        ) ?: 0L
        val resumeAt = desiredTarget.coerceIn(0L, (safeGrowingHorizon - 1_000L).coerceAtLeast(0L))
        if (desiredTarget > safeGrowingHorizon) {
            pendingLinearSeekTarget = PendingSeekTarget(
                trackId = activeTrack.id,
                positionMs = desiredTarget,
                autoPlay = controller.playWhenReady || controller.isPlaying
            )
            pendingUiSeekTarget = PendingSeekTarget(activeTrack.id, desiredTarget, autoPlay = true)
        }
        dispatchPlayerSeek(controller, controller.currentMediaItemIndex.coerceAtLeast(0), resumeAt)
        controller.playWhenReady = true
        controller.prepare()
        controller.play()
        _playbackState.update {
            it.copy(
                positionMs = if (desiredTarget > safeGrowingHorizon) desiredTarget else resumeAt,
                isBuffering = true,
                streamStatusMessage = "Buffering..."
            )
        }
        return true
    }

    private fun handlePlaybackEnded() {
        val curTrack = queueManager.currentTrack
        val endedKey = curTrack?.id ?: return
        if (lastEndedTrackId == endedKey) return
        lastEndedTrackId = endedKey

        val bridge = jamBridge
        if (bridge != null && bridge.isJamActive() && bridge.onJamTrackEnded()) {
            return
        }
        val settings = currentSettings
        if (settings.repeatMode == RepeatMode.ONE) {
            mediaController?.let { c ->
                dispatchPlayerSeek(c, c.currentMediaItemIndex.coerceAtLeast(0), 0L)
                c.play()
            }
            return
        }
        val nextIdx = queueManager.peekNextIndex(settings.repeatMode)
        if (nextIdx != null) {
            jumpToQueueIndex(nextIdx)
            return
        }
        if (settings.repeatMode == RepeatMode.OFF && settings.autoplayEnabled) {
            autoplayJob?.cancel()
            autoplayJob = scope.launch {
                val picked = queueManager.selectAutoplayTrack(settings.autoplaySource)
                if (picked != null) {
                    val newIdx = queueManager.currentIndex.value
                    jumpToQueueIndex(newIdx)
                }
            }
        }
    }

    fun reportPlaybackError(message: String) {
        _playbackState.update {
            it.copy(
                isBuffering = false,
                isPlaying = false,
                pipelineState = PipelineState.FAILED,
                streamStatusMessage = "Download failed",
                errorMessage = message
            )
        }
    }

    fun needsFallbackReload(trackId: String): Boolean {
        val state = _playbackState.value
        if (pendingFallbackReloadTrackId == trackId) return true
        return state.currentTrack?.id == trackId && !state.isPlaybackConfirmed && state.errorMessage != null
    }

    fun onDownloadCompletedForTrack(completedTrack: Track) {
        queueManager.replaceTrackInPlace(completedTrack)
        if (_playbackState.value.currentTrack?.id == completedTrack.id) {
            _playbackState.update {
                it.copy(
                    currentTrack = completedTrack,
                    durationMs = maxOf(it.durationMs, completedTrack.durationMs),
                    playableLimitMs = null
                )
            }
            val pending = pendingLinearSeekTarget?.takeIf { it.trackId == completedTrack.id }
            if (pending != null) {
                pendingLinearSeekTarget = null
                mediaController?.let { c ->
                    playTrackInternal(
                        track = completedTrack,
                        contextTracks = null,
                        sourceLabel = _playbackState.value.sourceLabel,
                        forceReload = true,
                        startPosMs = pending.positionMs
                    )
                    if (pending.autoPlay == true) {
                        c.playWhenReady = true
                        c.play()
                    }
                }
            }
        }
    }

    fun onFallbackDownloadReady(track: Track, preservePosition: Boolean = false) {
        if (pendingFallbackReloadTrackId == track.id) {
            pendingFallbackReloadTrackId = null
        }
        queueManager.replaceTrackInPlace(track)
        if (mediaController == null) return
        val cur = queueManager.currentTrack
        if (cur != null && cur.id == track.id) {
            val pending = pendingLinearSeekTarget?.takeIf { it.trackId == track.id }
            pendingLinearSeekTarget = null
            val startPos = pending?.positionMs
                ?: if (preservePosition) _playbackState.value.positionMs.coerceAtLeast(0L) else 0L
            playTrackInternal(track, null, _playbackState.value.sourceLabel, forceReload = true, startPosMs = startPos)
        }
    }

    fun playOnlineStream(result: OnlineSearchResult, sourceLabel: String = result.matchedSourceLabel) {
        if (!result.isPlayable) {
            reportPlaybackError("Full audio requires an authorized provider or local file (${result.matchedSourceLabel}).")
            return
        }
        val streamTrack = Track(
            id = result.id,
            title = result.title,
            artist = result.artist,
            album = result.album,
            durationMs = result.durationMs,
            filePath = result.streamUrl,
            artworkPath = result.artworkUrl,
            mimeType = result.mimeHint.orEmpty(),
            sourceUrl = result.streamUrl
        )
        confirmedTrackId = null
        _playbackState.update {
            it.copy(
                currentTrack = streamTrack,
                isPlaying = false,
                isBuffering = true,
                isPlaybackConfirmed = false,
                durationMs = streamTrack.durationMs,
                positionMs = 0L,
                errorMessage = null
            )
        }
        playTrack(streamTrack, null, sourceLabel)
    }

    fun playTrack(track: Track, contextTracks: List<Track>? = null, sourceLabel: String = "Library") {
        playTrackInternal(track, contextTracks, sourceLabel, forceReload = false, startPosMs = 0L)
    }

    private fun playTrackInternal(
        track: Track,
        contextTracks: List<Track>?,
        sourceLabel: String,
        forceReload: Boolean,
        startPosMs: Long = 0L
    ) {
        autoplayJob?.cancel()
        cancelActiveUnloadedSeek(abortOngoingRangeCache = true)
        GrowingDownloadRegistry.cancelActiveStreamPlaybacks(exceptTrackId = track.id)
        GrowingDownloadRegistry.releaseSeekCaches(exceptTrackId = track.id)
        val controller = mediaController
        if (controller == null) {
            pendingControllerAction = { playTrackInternal(track, contextTracks, sourceLabel, forceReload, startPosMs) }
            return
        }
        val activeSession = GrowingDownloadRegistry.getActiveStreamSessionForTrack(track.id)
        if (activeSession == null && !track.isLocalAudioReady(false) && track.isStreamable && onNeedStreamTrack != null) {
            onNeedStreamTrack?.invoke(track)
            return
        }
        val pendingJam = pendingJamPlaybackConfig?.takeIf { it.trackId == track.id }
        if (pendingJam != null) {
            pendingJamPlaybackConfig = null
        }
        val effectiveSourceLabel = pendingJam?.sourceLabel ?: sourceLabel
        val effectiveAutoPlay = pendingJam?.autoPlay ?: true
        val effectiveStartPos = if (startPosMs > 0L) startPosMs else (pendingJam?.startPosMs ?: 0L)
        if (!forceReload &&
            contextTracks == null &&
            controller.currentMediaItem?.mediaId == track.id &&
            controller.mediaItemCount > 0 &&
            controller.playerError == null &&
            pendingFallbackReloadTrackId != track.id &&
            (controller.playbackState == Player.STATE_READY || controller.playbackState == Player.STATE_BUFFERING)
        ) {
            if (pendingJam == null && !controller.isPlaying && !controller.playWhenReady) {
                controller.playWhenReady = true
                controller.play()
            }
            return
        }
        if (pendingFallbackReloadTrackId == track.id) {
            pendingFallbackReloadTrackId = null
        }
        lastEndedTrackId = null
        if (contextTracks != null && contextTracks.isNotEmpty()) {
            val startIndex = contextTracks.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
            val targetIdx = queueManager.setTracksAndPlay(
                tracks = contextTracks,
                startIndex = startIndex,
                shuffle = currentSettings.shuffleEnabled,
                sourceLabel = effectiveSourceLabel
            )
            val queue = queueManager.queue.value
            val active = queue.getOrNull(targetIdx) ?: track
            if (GrowingDownloadRegistry.getActiveStreamSessionForTrack(active.id) == null &&
                !isTrackReadyForExoPlayer(active) &&
                active.isStreamable &&
                onNeedStreamTrack != null
            ) {
                if (controller.isPlaying) controller.pause()
                onTrackBecameActive(active)
                notifySessionCommandsChanged()
                onNeedStreamTrack?.invoke(active)
            } else {
                syncMediaItemsToPlayer(controller, queue, targetIdx, effectiveStartPos, autoPlay = effectiveAutoPlay)
                onTrackBecameActive(active)
            }
        } else {
            val idx = queueManager.playImmediately(track, effectiveSourceLabel)
            val queue = queueManager.queue.value
            val deferredJamSeek = pendingJam != null && effectiveStartPos > 2_000L && activeSession != null
            syncMediaItemsToPlayer(
                controller,
                queue,
                idx,
                if (deferredJamSeek) 0L else effectiveStartPos,
                autoPlay = effectiveAutoPlay
            )
            if (pendingJam != null) {
                controller.repeatMode = Player.REPEAT_MODE_OFF
                controller.playbackParameters = PlaybackParameters(pendingJam.playbackSpeed)
            }
            onTrackBecameActive(track)
            if (deferredJamSeek && pendingJam != null) {
                _playbackState.update {
                    it.copy(
                        positionMs = effectiveStartPos,
                        playbackSpeed = pendingJam.playbackSpeed,
                        sourceLabel = effectiveSourceLabel
                    )
                }
                launchUnloadedRangeSeek(
                    track = track,
                    requestedMs = effectiveStartPos,
                    durationMs = track.durationMs,
                    shouldAutoPlay = effectiveAutoPlay
                )
            }
        }
    }

    fun playPlaylist(playlist: Playlist, tracks: List<Track>, shuffle: Boolean, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        autoplayJob?.cancel()
        val controller = mediaController ?: run {
            pendingControllerAction = { playPlaylist(playlist, tracks, shuffle, startIndex) }
            return
        }
        if (shuffle != currentSettings.shuffleEnabled) {
            scope.launch { settingsRepository.setShuffleEnabled(shuffle) }
        }
        val targetIdx = queueManager.setTracksAndPlay(
            tracks = tracks,
            startIndex = startIndex,
            shuffle = shuffle,
            sourceLabel = playlist.name,
            sourcePlaylistId = playlist.id
        )
        val queue = queueManager.queue.value
        val active = queue.getOrNull(targetIdx) ?: return
        GrowingDownloadRegistry.cancelActiveStreamPlaybacks(exceptTrackId = active.id)
        lastEndedTrackId = null
        if (GrowingDownloadRegistry.getActiveStreamSessionForTrack(active.id) == null &&
            !isTrackReadyForExoPlayer(active) &&
            active.isStreamable &&
            onNeedStreamTrack != null
        ) {
            if (controller.isPlaying) controller.pause()
            onTrackBecameActive(active)
            notifySessionCommandsChanged()
            onNeedStreamTrack?.invoke(active)
        } else {
            syncMediaItemsToPlayer(controller, queue, targetIdx, 0L, autoPlay = true)
            onTrackBecameActive(active)
        }
    }

    fun playTracks(tracks: List<Track>, shuffle: Boolean, sourceLabel: String = "Library") {
        if (tracks.isEmpty()) return
        autoplayJob?.cancel()
        val controller = mediaController ?: run {
            pendingControllerAction = { playTracks(tracks, shuffle, sourceLabel) }
            return
        }
        if (shuffle != currentSettings.shuffleEnabled) {
            scope.launch { settingsRepository.setShuffleEnabled(shuffle) }
        }
        val targetIdx = queueManager.setTracksAndPlay(
            tracks = tracks,
            startIndex = 0,
            shuffle = shuffle,
            sourceLabel = sourceLabel
        )
        val queue = queueManager.queue.value
        val active = queue.getOrNull(targetIdx) ?: return
        GrowingDownloadRegistry.cancelActiveStreamPlaybacks(exceptTrackId = active.id)
        lastEndedTrackId = null
        if (GrowingDownloadRegistry.getActiveStreamSessionForTrack(active.id) == null &&
            !isTrackReadyForExoPlayer(active) &&
            active.isStreamable &&
            onNeedStreamTrack != null
        ) {
            if (controller.isPlaying) controller.pause()
            onTrackBecameActive(active)
            notifySessionCommandsChanged()
            onNeedStreamTrack?.invoke(active)
        } else {
            syncMediaItemsToPlayer(controller, queue, targetIdx, 0L, autoPlay = true)
            onTrackBecameActive(active)
        }
    }

    fun playNext(track: Track) {
        val controller = mediaController ?: return
        val wasEmpty = queueManager.queue.value.isEmpty()
        queueManager.playNext(track)
        if (wasEmpty) {
            val activeSession = GrowingDownloadRegistry.getActiveStreamSessionForTrack(track.id)
            if (activeSession == null && !track.isLocalAudioReady(false) && track.isStreamable && onNeedStreamTrack != null) {
                onTrackBecameActive(track)
                notifySessionCommandsChanged()
                onNeedStreamTrack?.invoke(track)
            } else {
                val queue = queueManager.queue.value
                syncMediaItemsToPlayer(controller, queue, 0, 0L, autoPlay = true)
                onTrackBecameActive(track)
            }
        } else {
            val curQueueIdx = queueManager.currentIndex.value
            val insertQueueIdx = curQueueIdx + 1
            val exoEndQueueIdx = syncedExoBaseIndex + controller.mediaItemCount
            if (insertQueueIdx in syncedExoBaseIndex..exoEndQueueIdx) {
                val exoInsertIdx = (insertQueueIdx - syncedExoBaseIndex).coerceIn(0, controller.mediaItemCount)
                if (isTrackReadyForExoPlayer(track)) {
                    controller.addMediaItem(exoInsertIdx, toMediaItem(track))
                } else if (exoInsertIdx < controller.mediaItemCount) {
                    // Trim trailing cached items after an inserted unready track so ExoPlayer does not skip over it.
                    controller.removeMediaItems(exoInsertIdx, controller.mediaItemCount)
                }
            }
            notifySessionCommandsChanged()
        }
    }

    fun addToQueue(track: Track) {
        val controller = mediaController ?: return
        val shouldStart = queueManager.addToQueue(track)
        if (shouldStart) {
            val activeSession = GrowingDownloadRegistry.getActiveStreamSessionForTrack(track.id)
            if (activeSession == null && !track.isLocalAudioReady(false) && track.isStreamable && onNeedStreamTrack != null) {
                onTrackBecameActive(track)
                notifySessionCommandsChanged()
                onNeedStreamTrack?.invoke(track)
            } else {
                val queue = queueManager.queue.value
                syncMediaItemsToPlayer(controller, queue, 0, 0L, autoPlay = true)
                onTrackBecameActive(track)
            }
        } else {
            val queueBeforeAppendLastIdx = queueManager.queue.value.lastIndex - 1
            val exoEndQueueIdx = syncedExoBaseIndex + controller.mediaItemCount
            if (isTrackReadyForExoPlayer(track) && exoEndQueueIdx - 1 == queueBeforeAppendLastIdx) {
                controller.addMediaItem(toMediaItem(track))
            }
            notifySessionCommandsChanged()
        }
    }

    fun addToQueue(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val controller = mediaController ?: return
        val sizeBefore = queueManager.queue.value.size
        val shouldStart = queueManager.addToQueue(tracks)
        if (shouldStart) {
            val queue = queueManager.queue.value
            val first = tracks.first()
            if (GrowingDownloadRegistry.getActiveStreamSessionForTrack(first.id) == null &&
                !isTrackReadyForExoPlayer(first) &&
                first.isStreamable &&
                onNeedStreamTrack != null
            ) {
                onTrackBecameActive(first)
                notifySessionCommandsChanged()
                onNeedStreamTrack?.invoke(first)
            } else {
                syncMediaItemsToPlayer(controller, queue, 0, 0L, autoPlay = true)
                onTrackBecameActive(first)
            }
        } else {
            val exoEndQueueIdx = syncedExoBaseIndex + controller.mediaItemCount
            if (exoEndQueueIdx == sizeBefore) {
                val contiguousReady = tracks.takeWhile { isTrackReadyForExoPlayer(it) }
                if (contiguousReady.isNotEmpty()) {
                    controller.addMediaItems(contiguousReady.map { toMediaItem(it) })
                }
            }
            notifySessionCommandsChanged()
        }
    }

    fun jumpToQueueIndex(index: Int) {
        autoplayJob?.cancel()
        cancelActiveUnloadedSeek(abortOngoingRangeCache = true)
        val controller = mediaController ?: return
        val queue = queueManager.queue.value
        if (index !in queue.indices) return
        val track = queue[index]
        GrowingDownloadRegistry.cancelActiveStreamPlaybacks(exceptTrackId = track.id)
        GrowingDownloadRegistry.releaseSeekCaches(exceptTrackId = track.id)
        pendingFallbackReloadTrackId = null
        confirmedTrackId = null
        lastEndedTrackId = null
        queueManager.updateCurrentIndex(index)
        activeExpectedTrackId = track.id
        onTrackBecameActive(track)
        saveCurrentPosition()
        notifySessionCommandsChanged()

        val activeSession = GrowingDownloadRegistry.getActiveStreamSessionForTrack(track.id)
        if (activeSession == null && !track.isLocalAudioReady(false) && track.isStreamable && onNeedStreamTrack != null) {
            if (controller.isPlaying) {
                controller.pause()
            }
            onNeedStreamTrack?.invoke(track)
            return
        }
        val exoIdx = index - syncedExoBaseIndex
        if (exoIdx in 0 until controller.mediaItemCount &&
            controller.getMediaItemAt(exoIdx).mediaId == track.id &&
            isTrackReadyForExoPlayer(track)
        ) {
            dispatchPlayerSeek(controller, exoIdx, 0L)
            controller.prepare()
            controller.playWhenReady = true
            controller.play()
        } else {
            syncMediaItemsToPlayer(controller, queue, index, 0L, autoPlay = true)
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val controller = mediaController ?: return
        queueManager.move(fromIndex, toIndex)
        val exoFrom = fromIndex - syncedExoBaseIndex
        val exoTo = toIndex - syncedExoBaseIndex
        if (exoFrom in 0 until controller.mediaItemCount && exoTo in 0 until controller.mediaItemCount) {
            controller.moveMediaItem(exoFrom, exoTo)
        } else if (fromIndex != queueManager.currentIndex.value && toIndex != queueManager.currentIndex.value) {
            // Keep syncedExoBaseIndex aligned with queueManager.currentIndex
            syncedExoBaseIndex = (queueManager.currentIndex.value - controller.currentMediaItemIndex).coerceAtLeast(0)
        }
        notifySessionCommandsChanged()
    }

    fun removeQueueItem(index: Int) {
        val controller = mediaController ?: return
        val wasCurrent = queueManager.removeAt(index)
        val exoIdx = index - syncedExoBaseIndex
        if (exoIdx in 0 until controller.mediaItemCount) {
            controller.removeMediaItem(exoIdx)
        } else if (index < syncedExoBaseIndex) {
            syncedExoBaseIndex = (syncedExoBaseIndex - 1).coerceAtLeast(0)
        }
        val nextTrack = queueManager.currentTrack
        _playbackState.update { it.copy(currentTrack = nextTrack) }
        if (wasCurrent && nextTrack != null) {
            jumpToQueueIndex(queueManager.currentIndex.value)
        } else if (nextTrack == null) {
            activeExpectedTrackId = null
            controller.stop()
            controller.clearMediaItems()
            _playbackState.update { it.copy(isPlaying = false, positionMs = 0L, durationMs = 0L, playableLimitMs = null) }
            notifySessionCommandsChanged()
        } else {
            notifySessionCommandsChanged()
        }
    }

    fun clearQueue() {
        autoplayJob?.cancel()
        cancelActiveUnloadedSeek(abortOngoingRangeCache = true)
        GrowingDownloadRegistry.cancelActiveStreamPlaybacks()
        GrowingDownloadRegistry.releaseSeekCaches(exceptTrackId = null)
        activeExpectedTrackId = null
        syncedExoBaseIndex = 0
        lastEndedTrackId = null
        mediaController?.stop()
        mediaController?.clearMediaItems()
        queueManager.clear()
        _playbackState.update {
            it.copy(
                currentTrack = null,
                isPlaying = false,
                isBuffering = false,
                positionMs = 0L,
                durationMs = 0L,
                playableLimitMs = null,
                pipelineState = PipelineState.IDLE,
                streamStatusMessage = null,
                streamProgress = 0f,
                errorMessage = null
            )
        }
        notifySessionCommandsChanged()
    }

    fun hasNextTrack(): Boolean {
        if (jamBridge?.isJamActive() == true) return true
        val q = queueManager.queue.value
        if (q.isEmpty()) return false
        val idx = queueManager.currentIndex.value.coerceIn(0, q.lastIndex)
        return idx < q.lastIndex ||
            currentSettings.repeatMode == RepeatMode.ALL ||
            currentSettings.repeatMode == RepeatMode.ONE ||
            currentSettings.autoplayEnabled
    }

    fun hasPreviousTrack(): Boolean {
        return queueManager.queue.value.isNotEmpty()
    }

    fun togglePlayPause() {
        val bridge = jamBridge
        if (!isApplyingRemoteJamSync && bridge != null && bridge.isJamActive() && bridge.onUserRequestedPlayPause()) {
            return
        }
        val controller = mediaController ?: return
        if (controller.isPlaying) {
            controller.pause()
        } else {
            if (controller.mediaItemCount == 0) {
                val track = queueManager.currentTrack ?: return
                val activeSession = GrowingDownloadRegistry.getActiveStreamSessionForTrack(track.id)
                if (activeSession == null && !track.isLocalAudioReady(false) && track.isStreamable && onNeedStreamTrack != null) {
                    onTrackBecameActive(track)
                    onNeedStreamTrack?.invoke(track)
                } else {
                    syncMediaItemsToPlayer(controller, queueManager.queue.value, queueManager.currentIndex.value.coerceAtLeast(0), _playbackState.value.positionMs, autoPlay = true)
                    onTrackBecameActive(track)
                }
                return
            }
            if (controller.playbackState == Player.STATE_ENDED) {
                dispatchPlayerSeek(controller, controller.currentMediaItemIndex.coerceAtLeast(0), 0L)
            }
            controller.play()
        }
    }

    private fun flushPendingLinearSeekIfReady(
        controller: MediaController?,
        activeTrack: Track?,
        durationMs: Long,
        horizonMs: Long?
    ) {
        val pending = pendingLinearSeekTarget ?: return
        if (activeTrack == null || pending.trackId != activeTrack.id) {
            pendingLinearSeekTarget = null
            return
        }
        if (horizonMs != null && pending.positionMs > horizonMs) {
            return
        }
        pendingLinearSeekTarget = null
        val c = controller ?: return
        pendingUiSeekTarget = PendingSeekTarget(activeTrack.id, pending.positionMs, autoPlay = pending.autoPlay)
        val curIdx = c.currentMediaItemIndex.coerceAtLeast(0)
        dispatchPlayerSeek(c, curIdx, pending.positionMs)
        if (c.playbackState == Player.STATE_IDLE || c.playbackState == Player.STATE_ENDED) {
            c.prepare()
        }
        if (pending.autoPlay == true || c.playWhenReady) {
            c.playWhenReady = true
            c.play()
        }
    }

    private fun resolveDisplayPositionMs(
        controller: MediaController,
        activeTrack: Track?,
        rawPositionMs: Long
    ): Long {
        val pending = pendingUiSeekTarget ?: return rawPositionMs
        if (activeTrack == null || pending.trackId != activeTrack.id) {
            pendingUiSeekTarget = null
            return rawPositionMs
        }
        if (pendingLinearSeekTarget?.trackId == activeTrack.id) {
            return pending.positionMs
        }
        val elapsedMs = System.currentTimeMillis() - pending.setAtMs
        val settled = controller.playbackState == Player.STATE_READY &&
            activeSeekJob?.isActive != true &&
            kotlin.math.abs(rawPositionMs - pending.positionMs) <= 2_500L
        val expiredWhileReady = controller.playbackState == Player.STATE_READY &&
            activeSeekJob?.isActive != true &&
            elapsedMs > 4_000L
        if (settled || expiredWhileReady) {
            pendingUiSeekTarget = null
            return rawPositionMs
        }
        if (activeSeekJob?.isActive == true ||
            controller.playbackState == Player.STATE_BUFFERING ||
            elapsedMs < 1_500L
        ) {
            return pending.positionMs
        }
        pendingUiSeekTarget = null
        return rawPositionMs
    }

    private fun cancelActiveUnloadedSeek(abortOngoingRangeCache: Boolean = false) {
        val hadPreflightJob = activeSeekJob != null || activeSeekCancel.get() != null
        val gen = seekGeneration.incrementAndGet()
        activeSeekJob?.cancel()
        activeSeekJob = null
        activeSeekCancel.getAndSet(null)?.let { token ->
            token.set(true)
        }
        queueManager.currentTrack?.id?.let { id ->
            GrowingDownloadRegistry.getSessionForTrack(id)?.let { s ->
                if (hadPreflightJob || abortOngoingRangeCache) {
                    s.httpRangeCache?.cancelActiveRequests()
                }
                s.bumpSeekEpoch()
                s.signalDataChanged()
            }
            if (hadPreflightJob || abortOngoingRangeCache) {
                GrowingDownloadRegistry.recordSeekDiagnostic(
                    event = "seek_cancelled",
                    trackId = id,
                    seekGen = gen,
                    targetMs = pendingUiSeekTarget?.positionMs ?: _playbackState.value.positionMs
                )
            }
        }
        pendingUiSeekTarget = null
        pendingLinearSeekTarget = null
    }

    fun seekTo(positionMs: Long) {
        seekToInternal(positionMs = positionMs, forcePlayWhenReady = null)
    }

    private fun seekToInternal(positionMs: Long, forcePlayWhenReady: Boolean?) {
        val controller = mediaController
        val active = queueManager.currentTrack
        val dur = controller?.duration?.takeIf { it > 0 } ?: active?.durationMs ?: 0L
        val horizon = computePlayableHorizonMs(controller, active, dur)
        val requested = positionMs.coerceAtLeast(0L).let { req ->
            if (dur > 0L) req.coerceAtMost(dur) else req
        }
        val seekingBeyondDownloaded = horizon != null && requested > horizon
        val bridge = jamBridge
        if (!isApplyingRemoteJamSync && bridge != null && bridge.isJamActive() && bridge.onUserRequestedSeek(requested)) {
            return
        }
        lastEndedTrackId = null
        val activeSession = active?.let { GrowingDownloadRegistry.getSessionForTrack(it.id) }
        val rangeSeekActive = activeSession?.isRangeSeekActive?.get() == true

        // Record deferred seek if ExoPlayer timeline is currently empty (e.g. still resolving stream) so it applies on load
        if (active != null && (controller == null || controller.mediaItemCount == 0)) {
            pendingUnresolvedSeek = PendingSeekTarget(
                trackId = active.id,
                positionMs = requested,
                autoPlay = forcePlayWhenReady
            )
            GrowingDownloadRegistry.recordSeekDiagnostic(
                event = "seek_deferred_resolving",
                trackId = active.id,
                seekGen = seekGeneration.get(),
                targetMs = requested,
                playerState = controller?.playbackState,
                withinHorizon = !seekingBeyondDownloaded,
                rangeSeek = false
            )
        }
        if (controller == null) {
            if (active != null) {
                pendingUiSeekTarget = PendingSeekTarget(active.id, requested)
                _playbackState.update {
                    it.copy(
                        positionMs = requested,
                        isBuffering = true,
                        streamStatusMessage = "Buffering..."
                    )
                }
            }
            return
        }

        val c = controller
        val shouldJumpViaRange = seekingBeyondDownloaded &&
            activeSession != null &&
            activeSession.isDownloading.get() &&
            activeSession.supportsRange.get() &&
            !rangeSeekActive &&
            activeSession.streamSpec != null &&
            activeSession.streamHttpClient != null

        GrowingDownloadRegistry.recordSeekDiagnostic(
            event = "seek_requested",
            trackId = active?.id,
            seekGen = seekGeneration.get(),
            targetMs = requested,
            playerState = c.playbackState,
            withinHorizon = !seekingBeyondDownloaded,
            rangeSeek = rangeSeekActive || shouldJumpViaRange
        )

        if (shouldJumpViaRange && active != null) {
            launchUnloadedRangeSeek(
                track = active,
                requestedMs = requested,
                durationMs = dur,
                shouldAutoPlay = forcePlayWhenReady ?: (c.playWhenReady || c.isPlaying),
                backgroundUpgradeOnly = false
            )
            return
        }

        val shouldQueueBackgroundUpgrade = seekingBeyondDownloaded &&
            active != null &&
            activeSession != null &&
            activeSession.isDownloading.get() &&
            activeSession.isStreamPlayback &&
            activeSession.supportsRange.get() &&
            !activeSession.isRangeSeekActive.get() &&
            activeSession.streamSpec == null

        val wantPlay = forcePlayWhenReady ?: (c.playWhenReady || c.isPlaying)
        // Only cancel active seek preflight when NOT queueing a background Range upgrade
        if (!shouldQueueBackgroundUpgrade) {
            cancelActiveUnloadedSeek()
        }
        if (active != null) {
            pendingUiSeekTarget = PendingSeekTarget(active.id, requested, autoPlay = wantPlay)
        }

        if (seekingBeyondDownloaded && active != null && !rangeSeekActive) {
            if (shouldQueueBackgroundUpgrade) {
                dispatchPlayerSeek(c, c.currentMediaItemIndex.coerceAtLeast(0), requested)
                launchUnloadedRangeSeek(
                    track = active,
                    requestedMs = requested,
                    durationMs = dur,
                    shouldAutoPlay = wantPlay,
                    backgroundUpgradeOnly = true
                )
            } else if (activeSession != null && activeSession.isDownloading.get() && !activeSession.isFailed.get()) {
                // Non-range server (200 OK) or Stage 2 linear download: buffer target safely and auto-jump once downloaded.
                pendingLinearSeekTarget = PendingSeekTarget(active.id, requested, autoPlay = wantPlay)
                val clampPos = ((horizon ?: 0L) - 500L).coerceAtLeast(0L)
                if (clampPos > 0L && c.currentPosition < clampPos) {
                    dispatchPlayerSeek(c, c.currentMediaItemIndex.coerceAtLeast(0), clampPos)
                }
                if (wantPlay) {
                    c.playWhenReady = true
                    if (c.playbackState == Player.STATE_IDLE || c.playbackState == Player.STATE_ENDED) {
                        c.prepare()
                    }
                    c.play()
                }
            }
            _playbackState.update {
                it.copy(
                    positionMs = requested,
                    playableLimitMs = horizon,
                    isBuffering = true,
                    streamStatusMessage = "Buffering..."
                )
            }
            return
        }

        // Seeking within downloaded window OR already on HTTP Range seekable stream:
        if (rangeSeekActive && activeSession != null) {
            // Abort superseded background read-ahead prefetches without invalidating active DataSource generation.
            activeSession.httpRangeCache?.abortPrefetches()
        }
        val curIdx = c.currentMediaItemIndex.coerceAtLeast(0)
        if (rangeSeekActive && c.playbackState == Player.STATE_IDLE && active != null && activeSession?.streamSpec != null) {
            // Recover silently-idle range item cleanly back into ExoPlayer at requested position
            switchCurrentItemToSeekStream(
                controller = c,
                track = active,
                ext = activeSession.streamSpec!!.ext,
                generation = seekGeneration.incrementAndGet(),
                startPosMs = requested,
                autoPlay = wantPlay
            )
            return
        }
        if (c.playbackState == Player.STATE_IDLE || c.playbackState == Player.STATE_ENDED) {
            c.prepare()
        }
        dispatchPlayerSeek(c, curIdx, requested)
        if (forcePlayWhenReady == true || (forcePlayWhenReady == null && c.playWhenReady)) {
            c.playWhenReady = true
            c.play()
        }

        val newHorizon = if (activeSession?.isRangeSeekActive?.get() == true) null else horizon
        val showBuffering = seekingBeyondDownloaded ||
            (activeSession?.isRangeSeekActive?.get() == true && (c.playbackState == Player.STATE_BUFFERING || horizon == null))
        _playbackState.update {
            it.copy(
                positionMs = requested,
                playableLimitMs = newHorizon,
                isBuffering = it.isBuffering || showBuffering,
                streamStatusMessage = if (showBuffering) "Buffering..." else it.streamStatusMessage
            )
        }
    }

    private fun launchUnloadedRangeSeek(
        track: Track,
        requestedMs: Long,
        durationMs: Long,
        shouldAutoPlay: Boolean,
        backgroundUpgradeOnly: Boolean = false
    ) {
        val gen = seekGeneration.incrementAndGet()
        activeSeekJob?.cancel()
        activeSeekCancel.getAndSet(null)?.set(true)
        GrowingDownloadRegistry.getSessionForTrack(track.id)?.let { s ->
            s.httpRangeCache?.cancelActiveRequests()
            s.bumpSeekEpoch()
        }

        val localCancel = AtomicBoolean(false)
        activeSeekCancel.set(localCancel)
        pendingUiSeekTarget = PendingSeekTarget(track.id, requestedMs)

        _playbackState.update {
            it.copy(
                positionMs = requestedMs,
                isBuffering = true,
                streamStatusMessage = "Buffering..."
            )
        }

        GrowingDownloadRegistry.recordSeekDiagnostic(
            event = "range_seek_launch",
            trackId = track.id,
            seekGen = gen,
            targetMs = requestedMs,
            playerState = mediaController?.playbackState,
            withinHorizon = false,
            rangeSeek = true,
            detail = if (backgroundUpgradeOnly) "await_spec_upgrade" else "direct_prepare"
        )

        activeSeekJob = scope.launch(Dispatchers.IO) {
            val startedMs = System.currentTimeMillis()
            try {
                val spec = GrowingDownloadRegistry.awaitStreamSpec(
                    trackId = track.id,
                    timeoutMs = 6_000L,
                    shouldAbort = { localCancel.get() || seekGeneration.get() != gen || !isActive }
                )
                val preparedReady = if (spec != null && !localCancel.get() && seekGeneration.get() == gen && isActive) {
                    val session = GrowingDownloadRegistry.getSessionForTrack(track.id)
                    val cache = if (session != null && session.supportsRange.get()) {
                        GrowingDownloadRegistry.getOrCreateRangeCache(track.id)
                    } else {
                        null
                    }
                    if (cache != null) {
                        runCatching {
                            cache.prepareForSeek(
                                requestedMs = requestedMs,
                                durationMs = durationMs.coerceAtLeast(spec.durationMs),
                                cancelToken = localCancel
                            )
                        }.getOrDefault(false)
                    } else {
                        false
                    }
                } else {
                    false
                }

                if (localCancel.get() || seekGeneration.get() != gen || !isActive) {
                    GrowingDownloadRegistry.recordSeekDiagnostic(
                        event = "range_seek_superseded",
                        trackId = track.id,
                        seekGen = gen,
                        targetMs = requestedMs,
                        rangeSeek = true,
                        detail = "waitMs=${System.currentTimeMillis() - startedMs}"
                    )
                    return@launch
                }
                if (queueManager.currentTrack?.id != track.id) return@launch

                withContext(Dispatchers.Main) {
                    if (localCancel.get() || seekGeneration.get() != gen || !isActive) return@withContext
                    if (queueManager.currentTrack?.id != track.id) return@withContext

                    val c = mediaController ?: return@withContext
                    val currentDur = c.duration.takeIf { it > 0 } ?: durationMs.takeIf { it > 0 } ?: track.durationMs
                    val updatedHorizon = computePlayableHorizonMs(c, track, currentDur)

                    // If background linear download already passed requestedMs, seek cleanly without switching source
                    if (updatedHorizon == null || requestedMs <= updatedHorizon) {
                        dispatchPlayerSeek(c, c.currentMediaItemIndex.coerceAtLeast(0), requestedMs)
                        if (shouldAutoPlay && !c.isPlaying) {
                            c.playWhenReady = true
                            c.play()
                        }
                        _playbackState.update {
                            it.copy(
                                positionMs = requestedMs,
                                playableLimitMs = updatedHorizon
                            )
                        }
                        return@withContext
                    }

                    val session = GrowingDownloadRegistry.getSessionForTrack(track.id)
                    val activeSpec = session?.streamSpec
                    if (!preparedReady || activeSpec == null || !session.supportsRange.get()) {
                        // Graceful fallback on non-range 200 OK server or unresolved pipeline: wait cleanly on linear download
                        pendingLinearSeekTarget = PendingSeekTarget(
                            trackId = track.id,
                            positionMs = requestedMs,
                            autoPlay = shouldAutoPlay
                        )
                        pendingUiSeekTarget = PendingSeekTarget(track.id, requestedMs, autoPlay = shouldAutoPlay)
                        if (shouldAutoPlay) {
                            c.playWhenReady = true
                            if (c.playbackState == Player.STATE_IDLE || c.playbackState == Player.STATE_ENDED) {
                                c.prepare()
                            }
                            c.play()
                        }
                        GrowingDownloadRegistry.recordSeekDiagnostic(
                            event = "range_seek_fallback_linear",
                            trackId = track.id,
                            seekGen = gen,
                            targetMs = requestedMs,
                            playerState = c.playbackState,
                            rangeSeek = false,
                            detail = "prepared=$preparedReady waitMs=${System.currentTimeMillis() - startedMs}"
                        )
                        return@withContext
                    }

                    GrowingDownloadRegistry.recordSeekDiagnostic(
                        event = "range_seek_switch",
                        trackId = track.id,
                        seekGen = gen,
                        targetMs = requestedMs,
                        playerState = c.playbackState,
                        rangeSeek = true,
                        detail = "waitMs=${System.currentTimeMillis() - startedMs}"
                    )
                    GrowingDownloadRegistry.activateRangeSeek(track.id)
                    switchCurrentItemToSeekStream(
                        controller = c,
                        track = track,
                        ext = activeSpec.ext,
                        generation = gen,
                        startPosMs = requestedMs,
                        autoPlay = shouldAutoPlay
                    )
                }
            } finally {
                activeSeekCancel.compareAndSet(localCancel, null)
            }
        }
    }

    private fun switchCurrentItemToSeekStream(
        controller: MediaController,
        track: Track,
        ext: String,
        generation: Long,
        startPosMs: Long,
        autoPlay: Boolean
    ) {
        val seekUri = Uri.parse(SessionHttpRangeCache.buildSeekUriString(track.id, ext, generation))
        val seekItem = toMediaItem(track, overrideUri = seekUri, overrideMimeType = SessionHttpRangeCache.mimeTypeForExtension(ext))
        val curIdx = controller.currentMediaItemIndex.coerceIn(0, maxOf(0, controller.mediaItemCount - 1))

        isProgrammaticQueueSync = true
        try {
            activeExpectedTrackId = track.id
            if (controller.mediaItemCount > 0 && controller.getMediaItemAt(curIdx).mediaId == track.id) {
                val rebuilt = MutableList(controller.mediaItemCount) { idx ->
                    if (idx == curIdx) seekItem else controller.getMediaItemAt(idx)
                }
                controller.setMediaItems(rebuilt, curIdx, startPosMs.coerceAtLeast(0L))
            } else {
                controller.setMediaItem(seekItem, startPosMs.coerceAtLeast(0L))
            }
            controller.prepare()
            controller.playWhenReady = autoPlay
            if (autoPlay) {
                controller.play()
            }
        } finally {
            isProgrammaticQueueSync = false
        }

        _playbackState.update {
            it.copy(
                positionMs = startPosMs,
                playableLimitMs = null,
                isBuffering = true,
                streamStatusMessage = "Buffering..."
            )
        }
    }

    fun seekToAndPlay(positionMs: Long) {
        val bridge = jamBridge
        if (!isApplyingRemoteJamSync && bridge != null && bridge.isJamActive()) {
            if (bridge.onUserRequestedSeek(positionMs.coerceAtLeast(0L))) {
                return
            }
        }
        val controller = mediaController
        if (controller != null && controller.mediaItemCount == 0) {
            togglePlayPause()
        }
        val targetMs = positionMs.coerceAtLeast(0L)
        seekToInternal(positionMs = targetMs, forcePlayWhenReady = true)
        val c = mediaController ?: return
        val session = queueManager.currentTrack?.let { GrowingDownloadRegistry.getSessionForTrack(it.id) }
        if (activeSeekJob?.isActive != true && session?.isRangeSeekActive?.get() != false) {
            if (!c.isPlaying) {
                if (c.playbackState == Player.STATE_IDLE && c.mediaItemCount > 0) {
                    c.prepare()
                }
                c.play()
            }
        } else if (activeSeekJob?.isActive != true && !c.isPlaying) {
            if (c.playbackState == Player.STATE_IDLE && c.mediaItemCount > 0) {
                c.prepare()
            }
            c.play()
        }
    }

    @Volatile
    private var highFrequencyProgressActive: Boolean = false

    fun setHighFrequencyProgress(active: Boolean) {
        highFrequencyProgressActive = active
    }

    fun skipNext() {
        autoplayJob?.cancel()
        val bridge = jamBridge
        if (!isApplyingRemoteJamSync && bridge != null && bridge.isJamActive() && bridge.onUserRequestedNext()) {
            return
        }
        if (mediaController == null) return
        val queue = queueManager.queue.value
        if (queue.isEmpty()) return
        val curIdx = queueManager.currentIndex.value.coerceIn(0, queue.lastIndex)

        val targetIdx = when {
            curIdx < queue.lastIndex -> curIdx + 1
            currentSettings.repeatMode == RepeatMode.ALL -> 0
            currentSettings.repeatMode == RepeatMode.ONE -> 0
            else -> null
        }

        if (targetIdx != null) {
            jumpToQueueIndex(targetIdx)
        } else if (currentSettings.autoplayEnabled) {
            autoplayJob = scope.launch {
                val picked = queueManager.selectAutoplayTrack(currentSettings.autoplaySource)
                if (picked != null) {
                    val idx = queueManager.currentIndex.value
                    if (idx in queueManager.queue.value.indices) {
                        jumpToQueueIndex(idx)
                    }
                }
            }
        }
    }

    fun skipPrevious() {
        autoplayJob?.cancel()
        val bridge = jamBridge
        if (!isApplyingRemoteJamSync && bridge != null && bridge.isJamActive() && bridge.onUserRequestedPrevious()) {
            return
        }
        val controller = mediaController ?: return
        val queue = queueManager.queue.value
        if (queue.isEmpty()) return
        if (controller.currentPosition > 3000L) {
            seekTo(0L)
            return
        }
        val curIdx = queueManager.currentIndex.value.coerceIn(0, queue.lastIndex)
        val prevIdx = queueManager.peekPreviousIndex(currentSettings.repeatMode)
        if (prevIdx != null && prevIdx != curIdx) {
            jumpToQueueIndex(prevIdx)
        } else {
            seekTo(0L)
        }
    }

    override fun playJamResolvedTrack(
        track: Track,
        startPosMs: Long,
        autoPlay: Boolean,
        playbackSpeed: Float,
        sourceLabel: String
    ) {
        val controller = mediaController
        if (controller == null) {
            pendingControllerAction = {
                playJamResolvedTrack(track, startPosMs, autoPlay, playbackSpeed, sourceLabel)
            }
            return
        }
        cancelActiveUnloadedSeek(abortOngoingRangeCache = true)
        GrowingDownloadRegistry.cancelActiveStreamPlaybacks(exceptTrackId = track.id)
        GrowingDownloadRegistry.releaseSeekCaches(exceptTrackId = track.id)
        val clampedPos = startPosMs.coerceAtLeast(0L)
        val clampedSpeed = playbackSpeed.coerceIn(0.5f, 2.0f)
        val activeStream = GrowingDownloadRegistry.getActiveStreamSessionForTrack(track.id)

        isApplyingRemoteJamSync = true
        try {
            controller.repeatMode = Player.REPEAT_MODE_OFF
            if (activeStream == null &&
                !isTrackReadyForExoPlayer(track) &&
                track.isStreamable &&
                onNeedStreamTrack != null
            ) {
                queueManager.playImmediately(track, sourceLabel)
                pendingJamPlaybackConfig = PendingJamPlaybackConfig(
                    trackId = track.id,
                    startPosMs = clampedPos,
                    autoPlay = autoPlay,
                    playbackSpeed = clampedSpeed,
                    sourceLabel = sourceLabel
                )
                if (controller.isPlaying) controller.pause()
                controller.playbackParameters = PlaybackParameters(clampedSpeed)
                onTrackBecameActive(track)
                _playbackState.update {
                    it.copy(
                        currentTrack = track,
                        positionMs = clampedPos,
                        isPlaying = autoPlay,
                        isBuffering = true,
                        playbackSpeed = clampedSpeed,
                        sourceLabel = sourceLabel,
                        errorMessage = null
                    )
                }
                onNeedStreamTrack?.invoke(track)
                return
            }

            pendingJamPlaybackConfig = null
            val idx = queueManager.playImmediately(track, sourceLabel)
            val queue = queueManager.queue.value
            syncMediaItemsToPlayer(controller, queue, idx, clampedPos, autoPlay = autoPlay)
            controller.playbackParameters = PlaybackParameters(clampedSpeed)
            onTrackBecameActive(track)
            _playbackState.update {
                it.copy(
                    currentTrack = track,
                    positionMs = clampedPos,
                    isPlaying = autoPlay,
                    isBuffering = true,
                    playbackSpeed = clampedSpeed,
                    sourceLabel = sourceLabel,
                    errorMessage = null
                )
            }
        } finally {
            isApplyingRemoteJamSync = false
        }
    }

    override fun applyRemoteJamPlaybackState(
        positionMs: Long?,
        shouldPlay: Boolean,
        playbackSpeed: Float
    ) {
        val controller = mediaController ?: return
        isApplyingRemoteJamSync = true
        try {
            if (controller.repeatMode != Player.REPEAT_MODE_OFF) {
                controller.repeatMode = Player.REPEAT_MODE_OFF
            }
            val speed = playbackSpeed.coerceIn(0.5f, 2.0f)
            if (controller.playbackParameters.speed != speed) {
                controller.playbackParameters = PlaybackParameters(speed)
            }
            var handledRangeSeek = false
            val active = queueManager.currentTrack
            val dur = controller.duration.takeIf { it > 0 } ?: active?.durationMs ?: 0L
            if (positionMs != null) {
                val clamped = positionMs.coerceAtLeast(0L)
                val horizon = computePlayableHorizonMs(controller, active, dur)
                val activeSession = active?.let { GrowingDownloadRegistry.getActiveStreamSessionForTrack(it.id) }
                if (active != null &&
                    activeSession != null &&
                    activeSession.isDownloading.get() &&
                    horizon != null &&
                    clamped > horizon &&
                    activeSession.supportsRange.get() &&
                    !activeSession.isRangeSeekActive.get() &&
                    activeSession.streamSpec != null &&
                    activeSession.streamHttpClient != null
                ) {
                    launchUnloadedRangeSeek(active, clamped, dur, shouldPlay)
                    handledRangeSeek = true
                } else {
                    dispatchPlayerSeek(controller, controller.currentMediaItemIndex.coerceAtLeast(0), clamped)
                    _playbackState.update { it.copy(positionMs = clamped) }
                }
            }
            if (!handledRangeSeek) {
                if (shouldPlay && !controller.isPlaying) {
                    if (controller.playbackState == Player.STATE_ENDED) {
                        // Never loop back to 0:00 if a guest finished playing the song before the room transitioned.
                        val explicitTarget = positionMs?.coerceAtLeast(0L)
                        val canResumeEnded = explicitTarget != null && (dur <= 0L || explicitTarget < (dur - 2_000L).coerceAtLeast(0L))
                        if (canResumeEnded) {
                            dispatchPlayerSeek(controller, controller.currentMediaItemIndex.coerceAtLeast(0), explicitTarget!!)
                            controller.play()
                        }
                    } else {
                        controller.play()
                    }
                } else if (!shouldPlay && controller.isPlaying) {
                    controller.pause()
                }
            }
            val finalPlaying = if (controller.playbackState == Player.STATE_ENDED && !controller.isPlaying) false else shouldPlay
            _playbackState.update { it.copy(isPlaying = finalPlaying, playbackSpeed = speed) }
        } finally {
            isApplyingRemoteJamSync = false
        }
    }

    /** Immediately applies local host Play/Pause/Seek before Supabase RPC completes so UI and audio stay locked. */
    override fun applyOptimisticJamHostControl(positionMs: Long?, shouldPlay: Boolean?) {
        val controller = mediaController ?: return
        isApplyingRemoteJamSync = true
        try {
            if (positionMs != null) {
                seekToInternal(positionMs = positionMs.coerceAtLeast(0L), forcePlayWhenReady = shouldPlay)
            }
            if (shouldPlay != null) {
                if (shouldPlay && !controller.isPlaying) {
                    if (controller.playbackState == Player.STATE_ENDED) {
                        dispatchPlayerSeek(controller, controller.currentMediaItemIndex.coerceAtLeast(0), 0L)
                    } else if (controller.playbackState == Player.STATE_IDLE && controller.mediaItemCount > 0) {
                        controller.prepare()
                    }
                    controller.play()
                } else if (!shouldPlay && controller.isPlaying) {
                    controller.pause()
                }
                _playbackState.update { it.copy(isPlaying = shouldPlay) }
            }
        } finally {
            isApplyingRemoteJamSync = false
        }
    }

    override fun pauseForJamUnavailableTrack(clearTrack: Boolean) {
        val controller = mediaController ?: return
        isApplyingRemoteJamSync = true
        try {
            if (clearTrack) {
                GrowingDownloadRegistry.cancelActiveStreamPlaybacks()
                controller.stop()
                controller.clearMediaItems()
                queueManager.clear()
                _playbackState.update {
                    it.copy(
                        currentTrack = null,
                        positionMs = 0L,
                        durationMs = 0L,
                        playableLimitMs = null,
                        isPlaying = false,
                        isBuffering = false,
                        streamStatusMessage = null
                    )
                }
            } else {
                if (controller.isPlaying) controller.pause()
                _playbackState.update { it.copy(isPlaying = false, isBuffering = false) }
            }
        } finally {
            isApplyingRemoteJamSync = false
        }
    }

    override fun onJamSessionEnded() {
        applyPlayerSettings(currentSettings)
    }

    fun pauseForExternalPlayer() {
        val controller = mediaController ?: return
        if (controller.isPlaying) {
            controller.pause()
        }
        _playbackState.update { it.copy(isPlaying = false, isBuffering = false) }
    }

    fun toggleShuffle() {
        val newShuffle = !currentSettings.shuffleEnabled
        scope.launch { settingsRepository.setShuffleEnabled(newShuffle) }
        val controller = mediaController ?: return
        val queueBefore = queueManager.queue.value
        if (queueBefore.size > 1) {
            val pos = controller.currentPosition
            val wasPlaying = controller.isPlaying
            val newIdx = queueManager.toggleShuffle(newShuffle)
            val newQueue = queueManager.queue.value
            if (newIdx in newQueue.indices) {
                syncMediaItemsToPlayer(controller, newQueue, newIdx, pos, autoPlay = wasPlaying)
            }
        }
    }

    fun cycleRepeatMode() {
        val next = currentSettings.repeatMode.next()
        scope.launch { settingsRepository.setRepeatMode(next) }
    }

    fun setPlaybackSpeed(speed: Float) {
        scope.launch { settingsRepository.setPlaybackSpeed(speed) }
    }

    fun startSleepTimer(minutes: Int?) {
        sleepTimerJob?.cancel()
        if (minutes == null || minutes <= 0) {
            _playbackState.update { it.copy(sleepTimerRemainingMs = null) }
            return
        }
        val totalMs = minutes * 60_000L
        _playbackState.update { it.copy(sleepTimerRemainingMs = totalMs) }
        sleepTimerJob = scope.launch {
            var remaining = totalMs
            while (remaining > 0L && isActive) {
                delay(1000L)
                remaining -= 1000L
                _playbackState.update { it.copy(sleepTimerRemainingMs = remaining.coerceAtLeast(0L)) }
            }
            if (isActive) {
                mediaController?.pause()
                _playbackState.update { it.copy(sleepTimerRemainingMs = null) }
            }
        }
    }

    fun clearError() {
        _playbackState.update { it.copy(errorMessage = null) }
    }

    private fun applyPlayerSettings(settings: UserSettings) {
        val controller = mediaController ?: return
        val inJam = jamBridge?.isJamActive() == true
        // Only REPEAT_MODE_ONE uses native ExoPlayer single-item looping outside Jams; inside Jams looping is disabled
        // so guests never replay finished Jam songs while the host transitions.
        controller.repeatMode = if (!inJam && settings.repeatMode == RepeatMode.ONE) {
            Player.REPEAT_MODE_ONE
        } else {
            Player.REPEAT_MODE_OFF
        }
        if (!inJam) {
            controller.playbackParameters = PlaybackParameters(settings.playbackSpeed)
        }
        val paramsBuilder = controller.trackSelectionParameters.buildUpon()
        if (settings.audioQuality.isLowBitrate) {
            paramsBuilder.setMaxAudioBitrate(settings.audioQuality.bitrateBps)
        } else {
            paramsBuilder.setMaxAudioBitrate(Int.MAX_VALUE)
        }
        controller.trackSelectionParameters = paramsBuilder.build()
        reapplyAudioEffects(queueManager.currentTrack)
        notifySessionCommandsChanged()
    }

    private fun isTrackReadyForExoPlayer(track: Track): Boolean {
        if (GrowingDownloadRegistry.getActiveStreamSessionForTrack(track.id) != null) return true
        if (track.isLocalAudioReady(false)) return true
        return track.filePath.startsWith("http", ignoreCase = true) &&
            YtDlpDownloader.isLikelyDirectAudioFile(track.filePath)
    }

    private fun computePlayableHorizonMs(
        controller: MediaController?,
        track: Track? = queueManager.currentTrack,
        durationMs: Long = controller?.duration?.takeIf { it > 0 } ?: track?.durationMs ?: 0L
    ): Long? {
        if (track == null) return null
        val buffered = controller?.bufferedPosition?.coerceAtLeast(0L) ?: 0L
        return GrowingDownloadRegistry.getPlayableHorizonMs(
            trackId = track.id,
            filePath = track.filePath,
            bufferedPosMs = buffered,
            totalDurationMs = durationMs
        )
    }

    private fun syncMediaItemsToPlayer(
        controller: MediaController,
        tracks: List<Track>,
        startIndex: Int,
        startPosMs: Long,
        autoPlay: Boolean
    ) {
        if (tracks.isEmpty()) return
        isProgrammaticQueueSync = true
        try {
            val baseIdx = startIndex.coerceIn(0, tracks.lastIndex)
            val activeTrack = tracks[baseIdx]
            val deferredSeek = pendingUnresolvedSeek?.takeIf { it.trackId == activeTrack.id }
            if (deferredSeek != null) {
                pendingUnresolvedSeek = null
            }
            val effectivePosMs = if (startPosMs > 0L) startPosMs else (deferredSeek?.positionMs ?: 0L)
            if (effectivePosMs > 0L) {
                pendingUiSeekTarget = PendingSeekTarget(activeTrack.id, effectivePosMs)
            }
            val readySlice = mutableListOf<Track>()
            readySlice.add(activeTrack)
            for (i in (baseIdx + 1)..tracks.lastIndex) {
                val candidate = tracks[i]
                if (!isTrackReadyForExoPlayer(candidate)) break
                readySlice.add(candidate)
            }
            syncedExoBaseIndex = baseIdx
            activeExpectedTrackId = activeTrack.id
            val items = readySlice.map { toMediaItem(it) }
            controller.setMediaItems(items, 0, effectivePosMs.coerceAtLeast(0L))
            controller.prepare()
            val targetAutoPlay = deferredSeek?.autoPlay ?: autoPlay
            controller.playWhenReady = targetAutoPlay
            if (targetAutoPlay) {
                controller.play()
            }
        } finally {
            isProgrammaticQueueSync = false
        }
        notifySessionCommandsChanged()
    }

    private fun confirmTrackAudioStarted(track: Track) {
        GrowingDownloadRegistry.recordFirstAudioStarted(track.id)
        if (confirmedTrackId == track.id) return
        confirmedTrackId = track.id
        scope.launch(Dispatchers.IO) {
            musicRepository.recordTrackPlayed(track.id)
        }
        saveCurrentPosition()
    }

    private fun onTrackBecameActive(track: Track) {
        confirmedTrackId = null
        lastEndedTrackId = null
        if (pendingUiSeekTarget?.trackId != track.id) {
            pendingUiSeekTarget = null
        }
        if (pendingUnresolvedSeek?.trackId != track.id) {
            pendingUnresolvedSeek = null
        }
        if (pendingLinearSeekTarget?.trackId != track.id) {
            pendingLinearSeekTarget = null
        }
        val horizon = computePlayableHorizonMs(mediaController, track, track.durationMs)
        val preservedPos = pendingUnresolvedSeek?.takeIf { it.trackId == track.id }?.positionMs
            ?: pendingUiSeekTarget?.takeIf { it.trackId == track.id }?.positionMs
            ?: 0L
        _playbackState.update {
            it.copy(
                currentTrack = track,
                isPlaying = false,
                isBuffering = true,
                isPlaybackConfirmed = false,
                positionMs = preservedPos,
                durationMs = track.durationMs,
                playableLimitMs = horizon,
                errorMessage = null
            )
        }
        reapplyAudioEffects(track)
    }

    private fun toMediaItem(
        track: Track,
        overrideUri: Uri? = null,
        overrideMimeType: String? = null
    ): MediaItem {
        val uri = overrideUri ?: if (track.filePath.startsWith("content://") || track.filePath.startsWith("http")) {
            Uri.parse(track.filePath)
        } else {
            Uri.fromFile(File(track.filePath))
        }
        val artworkUri = track.artworkPath?.let { path ->
            when {
                path.startsWith("http://", ignoreCase = true) || path.startsWith("https://", ignoreCase = true) -> Uri.parse(path)
                else -> File(path).takeIf { it.exists() }?.let { Uri.fromFile(it) }
            }
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .setArtworkUri(artworkUri)
            .build()
        return MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(uri)
            .apply {
                if (!overrideMimeType.isNullOrBlank()) {
                    setMimeType(overrideMimeType)
                }
            }
            .setMediaMetadata(metadata)
            .build()
    }

    private fun startProgressPolling() {
        progressJob?.cancel()
        progressJob = scope.launch {
            var lastSave = System.currentTimeMillis()
            while (isActive) {
                val controller = mediaController ?: break
                val pos = controller.currentPosition.coerceAtLeast(0L)
                val activeTrack = queueManager.currentTrack
                val dur = controller.duration.takeIf { it > 0 } ?: activeTrack?.durationMs ?: 0L
                val horizon = computePlayableHorizonMs(controller, activeTrack, dur)
                flushPendingLinearSeekIfReady(controller, activeTrack, dur, horizon)

                // Optional smooth crossfade volume ramp near end of track
                val fadeSec = currentSettings.crossfadeSeconds
                if (fadeSec > 0 && dur > fadeSec * 1000L && controller.hasNextMediaItem()) {
                    val remaining = dur - pos
                    val fadeMs = fadeSec * 1000L
                    val vol = when {
                        remaining in 1..fadeMs -> (remaining.toFloat() / fadeMs).coerceIn(0.15f, 1.0f)
                        pos in 0..fadeMs -> (0.35f + 0.65f * (pos.toFloat() / fadeMs)).coerceIn(0.35f, 1.0f)
                        else -> 1.0f
                    }
                    controller.volume = vol
                } else if (controller.volume < 0.99f) {
                    controller.volume = 1.0f
                }

                val diag = GrowingDownloadRegistry.getDiagnostics(activeTrack?.id)
                val waitingLinear = activeTrack != null && pendingLinearSeekTarget?.trackId == activeTrack.id
                val bufferingNow = controller.playbackState == Player.STATE_BUFFERING || (activeSeekJob?.isActive == true) || waitingLinear
                val playingNow = controller.isPlaying
                val displayPos = resolveDisplayPositionMs(
                    controller = controller,
                    activeTrack = activeTrack,
                    rawPositionMs = pos
                )
                val nextDiag = diag ?: _playbackState.value.downloadDiagnostics
                val curState = _playbackState.value
                val nextStatusMsg = if (!bufferingNow &&
                    curState.streamStatusMessage?.startsWith("Buffering", ignoreCase = true) == true
                ) null else curState.streamStatusMessage

                if (curState.positionMs != displayPos ||
                    curState.durationMs != dur ||
                    curState.playableLimitMs != horizon ||
                    curState.isPlaying != playingNow ||
                    curState.isBuffering != bufferingNow ||
                    curState.downloadDiagnostics != nextDiag ||
                    curState.streamStatusMessage != nextStatusMsg
                ) {
                    _playbackState.update {
                        it.copy(
                            positionMs = displayPos,
                            durationMs = dur,
                            playableLimitMs = horizon,
                            isPlaying = playingNow,
                            isBuffering = bufferingNow,
                            downloadDiagnostics = nextDiag,
                            streamStatusMessage = if (!bufferingNow &&
                                it.streamStatusMessage?.startsWith("Buffering", ignoreCase = true) == true
                            ) null else it.streamStatusMessage
                        )
                    }
                }

                val now = System.currentTimeMillis()
                if ((playingNow || curState.positionMs != displayPos) && now - lastSave > 5000L) {
                    lastSave = now
                    saveCurrentPosition()
                }
                val delayMs = when {
                    !playingNow && !bufferingNow && !controller.isLoading -> 450L
                    highFrequencyProgressActive -> 90L
                    else -> 140L
                }
                delay(delayMs)
            }
        }
    }

    private fun stopProgressPolling() {
        progressJob?.cancel()
        progressJob = null
    }

    private fun saveCurrentPosition() {
        val idx = queueManager.currentIndex.value
        val pos = mediaController?.currentPosition ?: _playbackState.value.positionMs
        scope.launch(Dispatchers.IO) {
            settingsRepository.saveQueuePosition(idx, pos)
        }
    }

    internal fun release() {
        cancelActiveUnloadedSeek(abortOngoingRangeCache = true)
        progressJob?.cancel()
        sleepTimerJob?.cancel()
        autoplayJob?.cancel()
        scope.cancel()
    }
}
