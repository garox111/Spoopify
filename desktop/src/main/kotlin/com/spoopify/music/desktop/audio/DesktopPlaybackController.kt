package com.spoopify.music.desktop.audio

import com.spoopify.music.audio.GrowingDownloadRegistry
import com.spoopify.music.desktop.data.DesktopMusicRepository
import com.spoopify.music.desktop.data.DesktopSettingsRepository
import com.spoopify.music.data.prefs.UserSettings
import com.spoopify.music.desktop.importer.DesktopMediaRuntime
import com.spoopify.music.domain.model.PipelineState
import com.spoopify.music.domain.model.PlaybackUiState
import com.spoopify.music.domain.model.RepeatMode
import com.spoopify.music.domain.model.Track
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
import java.io.File

/**
 * Full Spoopify Desktop playback orchestrator & [JamPlayerAdapter], matching Android's PlaybackController
 * across queue navigation, autoplay, crossfade ramp, sleep timer, streaming, unloaded HTTP seek, and Jam sync.
 */
class DesktopPlaybackController(
    runtime: DesktopMediaRuntime,
    private val musicRepository: DesktopMusicRepository,
    val queueManager: DesktopQueueManager,
    private val settingsRepository: DesktopSettingsRepository,
    val effectsManager: DesktopPcmEffects
) : JamPlayerAdapter {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _playbackState = MutableStateFlow(PlaybackUiState())
    override val playbackState: StateFlow<PlaybackUiState> = _playbackState.asStateFlow()

    var onNeedStreamTrack: ((Track) -> Unit)? = null

    private var currentSettings: UserSettings = settingsRepository.getSnapshot()
    private var jamBridge: JamPlaybackBridge? = null
    private var isApplyingRemoteJamSync: Boolean = false
    private var highFrequencyProgressActive: Boolean = false

    private var progressJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var autoplayJob: Job? = null
    private var unloadedSeekWaitJob: Job? = null

    private var confirmedTrackId: String? = null
    private var pendingLinearSeekTarget: PendingSeek? = null
    private var pendingJamConfig: PendingJamConfig? = null
    private var trackEndedInJam: Boolean = false

    private data class PendingSeek(val trackId: String, val positionMs: Long, val autoPlay: Boolean)
    private data class PendingJamConfig(
        val trackId: String,
        val trackTitle: String,
        val trackArtist: String,
        val startPosMs: Long,
        val autoPlay: Boolean,
        val playbackSpeed: Float,
        val sourceLabel: String
    )

    private val player: DesktopAudioPlayer by lazy {
        DesktopAudioPlayer(
            runtime = runtime,
            effects = effectsManager,
            scope = scope,
            listener = object : DesktopAudioPlayer.Listener {
                override fun onFirstAudio(trackId: String, generation: Long) {
                    val active = queueManager.currentTrack
                    if (active != null && active.id == trackId) {
                        confirmTrackAudioStarted(active)
                    }
                }

                override fun onStateChanged(trackId: String, isPlaying: Boolean, isBuffering: Boolean) {
                    val active = queueManager.currentTrack ?: return
                    if (active.id != trackId) return
                    GrowingDownloadRegistry.setPlayerBuffering(trackId, isBuffering)
                    _playbackState.update {
                        it.copy(
                            isPlaying = isPlaying,
                            isBuffering = isBuffering,
                            isPlaybackConfirmed = it.isPlaybackConfirmed || isPlaying
                        )
                    }
                    if (isPlaying) startProgressPolling() else saveCurrentPosition()
                }

                override fun onEnded(trackId: String, generation: Long) {
                    val active = queueManager.currentTrack
                    if (active == null || active.id != trackId) return
                    val session = GrowingDownloadRegistry.getActiveStreamSessionForTrack(trackId)
                    val dur = active.durationMs
                    val pos = player.currentPositionMs()
                    val nearEnd = dur <= 0L || pos >= (dur - 5_000L).coerceAtLeast(0L)
                    if (session != null && session.isDownloading.get() && !session.isFailed.get() && !nearEnd) {
                        // Stream ended early (e.g. HTTP remote transient or growing reader closed early): wait or resume cleanly
                        val horizon = GrowingDownloadRegistry.getPlayableHorizonMs(trackId, active.filePath, 0L, dur) ?: 0L
                        if (pos <= horizon && horizon > 1500L) {
                            loadTrackIntoPlayer(active, pos.coerceIn(0L, horizon), autoPlay = true)
                        } else {
                            pendingLinearSeekTarget = PendingSeek(trackId, pos, autoPlay = true)
                            _playbackState.update { it.copy(isPlaying = false, isBuffering = true, streamStatusMessage = "Buffering...") }
                            startProgressPolling()
                        }
                        return
                    }
                    handleTrackNaturallyEnded()
                }

                override fun onError(trackId: String, message: String, generation: Long) {
                    val active = queueManager.currentTrack
                    val session = GrowingDownloadRegistry.getSessionForTrack(trackId)
                    if (active != null && active.id == trackId && session != null && session.isDownloading.get() && !session.isFailed.get()) {
                        // Remote stream seek error -> gracefully fall back to linear buffer wait
                        val targetPos = _playbackState.value.positionMs.coerceAtLeast(0L)
                        pendingLinearSeekTarget = PendingSeek(trackId, targetPos, autoPlay = player.playWhenReady)
                        _playbackState.update {
                            it.copy(isPlaying = false, isBuffering = true, streamStatusMessage = "Buffering...")
                        }
                        startProgressPolling()
                        return
                    }
                    if (active != null && active.id == trackId && active.isLocalAudioReady(false)) {
                        loadTrackIntoPlayer(active, 0L, autoPlay = false)
                        return
                    }
                    _playbackState.update {
                        it.copy(
                            isPlaying = false,
                            isBuffering = false,
                            pipelineState = PipelineState.FAILED,
                            streamStatusMessage = "Playback failed",
                            errorMessage = message
                        )
                    }
                }
            }
        )
    }

    init {
        scope.launch {
            settingsRepository.settingsFlow.collectLatest { settings ->
                currentSettings = settings
                val inJam = jamBridge?.isJamActive() == true
                _playbackState.update {
                    it.copy(
                        shuffleEnabled = settings.shuffleEnabled,
                        repeatMode = settings.repeatMode,
                        autoplayEnabled = settings.autoplayEnabled,
                        playbackSpeed = if (inJam) it.playbackSpeed else settings.playbackSpeed
                    )
                }
                if (!inJam) {
                    player.setSpeed(settings.playbackSpeed)
                }
                reapplyEffects(queueManager.currentTrack)
            }
        }
        scope.launch {
            musicRepository.allTracksFlow.collectLatest { tracks ->
                queueManager.syncTrackMetadata(tracks)
                queueManager.currentTrack?.let { updated ->
                    _playbackState.update { it.copy(currentTrack = updated) }
                }
            }
        }
        scope.launch {
            queueManager.sourceLabel.collectLatest { label ->
                _playbackState.update { it.copy(sourceLabel = label) }
            }
        }
        scope.launch {
            GrowingDownloadRegistry.activeDownloads.collectLatest { map ->
                val cur = queueManager.currentTrack ?: return@collectLatest
                val info = map[cur.id] ?: return@collectLatest
                _playbackState.update {
                    it.copy(
                        pipelineState = info.pipelineState,
                        streamStatusMessage = info.statusMessage.takeIf { s -> s.isNotBlank() },
                        streamProgress = info.progress,
                        downloadDiagnostics = info.diagnostics
                    )
                }
            }
        }
    }

    fun initialize() {
        scope.launch {
            val settings = settingsRepository.getSnapshot()
            currentSettings = settings
            if (settings.restoreQueueOnStart) {
                val ok = queueManager.restoreQueue(settings.lastQueueIndex)
                if (ok) {
                    val q = queueManager.queue.value
                    val idx = queueManager.currentIndex.value
                    if (idx in q.indices) {
                        val tr = q[idx]
                        _playbackState.update {
                            it.copy(
                                currentTrack = tr,
                                positionMs = settings.lastQueuePositionMs,
                                durationMs = tr.durationMs
                            )
                        }
                        if (tr.isLocalAudioReady(false)) {
                            loadTrackIntoPlayer(tr, settings.lastQueuePositionMs, autoPlay = false)
                        }
                    }
                }
            }
        }
    }

    override fun setJamBridge(bridge: JamPlaybackBridge) {
        this.jamBridge = bridge
    }

    fun setHighFrequencyProgress(active: Boolean) {
        highFrequencyProgressActive = active
    }

    fun playTrack(track: Track, contextTracks: List<Track>? = null, sourceLabel: String = "Library") {
        autoplayJob?.cancel()
        val pendingJam = pendingJamConfig?.takeIf {
            it.trackId == track.id ||
                (it.trackTitle.equals(track.title, ignoreCase = true) && it.trackArtist.equals(track.artist, ignoreCase = true))
        }
        val effectiveLabel = pendingJam?.sourceLabel ?: sourceLabel
        val effectiveAutoPlay = pendingJam?.autoPlay ?: true
        val effectiveStartMs = pendingJam?.startPosMs ?: 0L
        val effectiveSpeed = pendingJam?.playbackSpeed ?: currentSettings.playbackSpeed

        if (pendingJam != null) pendingJamConfig = null
        GrowingDownloadRegistry.cancelActiveStreamPlaybacks(exceptTrackId = track.id)

        if (!contextTracks.isNullOrEmpty()) {
            val idx = contextTracks.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
            val targetIdx = queueManager.setTracksAndPlay(
                tracks = contextTracks,
                startIndex = idx,
                shuffle = currentSettings.shuffleEnabled,
                sourceLabel = effectiveLabel
            )
            val active = queueManager.queue.value.getOrNull(targetIdx) ?: track
            activateTrack(active, effectiveStartMs, effectiveAutoPlay, effectiveSpeed, isJamPayload = pendingJam != null)
        } else {
            queueManager.playImmediately(track, effectiveLabel)
            activateTrack(track, effectiveStartMs, effectiveAutoPlay, effectiveSpeed, isJamPayload = pendingJam != null)
        }
    }

    fun playTracks(tracks: List<Track>, shuffle: Boolean, sourceLabel: String = "Library") {
        if (tracks.isEmpty()) return
        autoplayJob?.cancel()
        if (shuffle != currentSettings.shuffleEnabled) {
            scope.launch { settingsRepository.setShuffleEnabled(shuffle) }
        }
        val idx = queueManager.setTracksAndPlay(tracks, startIndex = 0, shuffle = shuffle, sourceLabel = sourceLabel)
        val active = queueManager.queue.value.getOrNull(idx) ?: return
        GrowingDownloadRegistry.cancelActiveStreamPlaybacks(exceptTrackId = active.id)
        activateTrack(active, 0L, autoPlay = true, speed = currentSettings.playbackSpeed)
    }

    fun playPlaylist(playlist: com.spoopify.music.domain.model.Playlist, tracks: List<Track>, shuffle: Boolean, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        autoplayJob?.cancel()
        if (shuffle != currentSettings.shuffleEnabled) {
            scope.launch { settingsRepository.setShuffleEnabled(shuffle) }
        }
        val idx = queueManager.setTracksAndPlay(
            tracks = tracks,
            startIndex = startIndex,
            shuffle = shuffle,
            sourceLabel = playlist.name,
            sourcePlaylistId = playlist.id
        )
        val active = queueManager.queue.value.getOrNull(idx) ?: return
        GrowingDownloadRegistry.cancelActiveStreamPlaybacks(exceptTrackId = active.id)
        activateTrack(active, 0L, autoPlay = true, speed = currentSettings.playbackSpeed)
    }

    private fun activateTrack(
        track: Track,
        startPosMs: Long,
        autoPlay: Boolean,
        speed: Float,
        isJamPayload: Boolean = false
    ) {
        unloadedSeekWaitJob?.cancel()
        pendingLinearSeekTarget = null
        confirmedTrackId = null
        trackEndedInJam = false

        val session = GrowingDownloadRegistry.getActiveStreamSessionForTrack(track.id)
        val horizon = GrowingDownloadRegistry.getPlayableHorizonMs(track.id, track.filePath, 0L, track.durationMs)
        _playbackState.update {
            it.copy(
                currentTrack = track,
                positionMs = startPosMs,
                durationMs = track.durationMs,
                playableLimitMs = horizon,
                isPlaying = false,
                isBuffering = true,
                isPlaybackConfirmed = false,
                playbackSpeed = speed,
                errorMessage = null
            )
        }
        reapplyEffects(track)

        if (session == null && !track.isLocalAudioReady(false) && track.isStreamable && onNeedStreamTrack != null) {
            player.pause()
            if (isJamPayload || isApplyingRemoteJamSync || startPosMs > 0L) {
                pendingJamConfig = PendingJamConfig(
                    trackId = track.id,
                    trackTitle = track.title,
                    trackArtist = track.artist,
                    startPosMs = startPosMs,
                    autoPlay = autoPlay,
                    playbackSpeed = speed,
                    sourceLabel = _playbackState.value.sourceLabel
                )
            }
            onNeedStreamTrack?.invoke(track)
            return
        }

        if (session != null && session.isDownloading.get() && startPosMs > 2000L && (horizon == null || startPosMs > horizon)) {
            seekBeyondHorizon(track, startPosMs, autoPlay)
        } else {
            loadTrackIntoPlayer(track, startPosMs, autoPlay, speed)
        }
        startProgressPolling()
    }

    private fun loadTrackIntoPlayer(
        track: Track,
        startPosMs: Long,
        autoPlay: Boolean,
        speed: Float = _playbackState.value.playbackSpeed
    ) {
        val activeStream = GrowingDownloadRegistry.getActiveStreamSessionForTrack(track.id)
        val src = when {
            activeStream != null && activeStream.isDownloading.get() -> {
                DesktopAudioPlayer.PlaySource.GrowingFile(track.id, activeStream.filePath)
            }
            track.filePath.startsWith("http", ignoreCase = true) -> {
                DesktopAudioPlayer.PlaySource.RemoteStream(track.id, track.filePath)
            }
            else -> {
                DesktopAudioPlayer.PlaySource.LocalFile(track.id, track.filePath)
            }
        }
        player.load(src, startPosMs, autoPlay, speed)
    }

    fun onDownloadCompletedForTrack(completed: Track) {
        val active = queueManager.currentTrack
        if (active != null && active.id == completed.id) {
            _playbackState.update {
                it.copy(
                    currentTrack = completed,
                    durationMs = if (completed.durationMs > 0L) completed.durationMs else it.durationMs,
                    playableLimitMs = null
                )
            }
        }
    }

    fun onFallbackDownloadReady(track: Track, preservePosition: Boolean) {
        val active = queueManager.currentTrack ?: return
        if (active.id != track.id) return
        val resumePos = if (preservePosition) player.currentPositionMs() else 0L
        loadTrackIntoPlayer(track, resumePos, autoPlay = true)
    }

    fun reportPlaybackError(message: String) {
        _playbackState.update {
            it.copy(isPlaying = false, isBuffering = false, errorMessage = message)
        }
    }

    fun playNext(track: Track) {
        queueManager.playNext(track)
        if (queueManager.queue.value.size == 1) {
            jumpToQueueIndex(0)
        }
    }

    fun addToQueue(track: Track) {
        val wasEmpty = queueManager.queue.value.isEmpty()
        queueManager.addToQueue(track)
        if (wasEmpty && queueManager.queue.value.isNotEmpty()) {
            jumpToQueueIndex(0)
        }
    }

    fun addToQueue(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val wasEmpty = queueManager.queue.value.isEmpty()
        queueManager.addToQueue(tracks)
        if (wasEmpty && queueManager.queue.value.isNotEmpty()) {
            jumpToQueueIndex(0)
        }
    }

    fun jumpToQueueIndex(index: Int) {
        val queue = queueManager.queue.value
        if (index !in queue.indices) return
        GrowingDownloadRegistry.cancelActiveStreamPlaybacks(exceptTrackId = queue[index].id)
        queueManager.updateCurrentIndex(index)
        activateTrack(queue[index], 0L, autoPlay = true, speed = currentSettings.playbackSpeed)
    }

    fun moveQueueItem(from: Int, to: Int) = queueManager.move(from, to)

    fun removeQueueItem(index: Int) {
        val wasCurrent = queueManager.removeAt(index)
        val next = queueManager.currentTrack
        _playbackState.update { it.copy(currentTrack = next) }
        if (wasCurrent && next != null) {
            jumpToQueueIndex(queueManager.currentIndex.value)
        } else if (next == null) {
            player.stop(clearSource = true)
            _playbackState.update { it.copy(isPlaying = false, isBuffering = false, positionMs = 0L, durationMs = 0L) }
        }
    }

    fun clearQueue() {
        autoplayJob?.cancel()
        unloadedSeekWaitJob?.cancel()
        GrowingDownloadRegistry.cancelActiveStreamPlaybacks()
        queueManager.clear()
        player.stop(clearSource = true)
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
                errorMessage = null
            )
        }
    }

    fun togglePlayPause() {
        val bridge = jamBridge
        val wantPlay = !(_playbackState.value.isPlaying || player.playWhenReady)
        if (!isApplyingRemoteJamSync && bridge != null && bridge.isJamActive() &&
            bridge.onUserRequestedPlayPause()
        ) {
            return
        }
        val active = queueManager.currentTrack ?: return
        if (wantPlay) {
            if (!player.isPlaying && !active.isLocalAudioReady(GrowingDownloadRegistry.getActiveStreamSessionForTrack(active.id) != null) && active.isStreamable) {
                activateTrack(active, _playbackState.value.positionMs, autoPlay = true, speed = currentSettings.playbackSpeed)
            } else {
                player.play()
            }
        } else {
            player.pause()
        }
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        val bridge = jamBridge
        if (!isApplyingRemoteJamSync && bridge != null && bridge.isJamActive() &&
            bridge.onUserRequestedSeek(clamped)
        ) {
            return
        }
        seekInternal(clamped, forcePlay = null)
    }

    fun seekToAndPlay(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        val bridge = jamBridge
        if (!isApplyingRemoteJamSync && bridge != null && bridge.isJamActive() &&
            bridge.onUserRequestedSeek(clamped)
        ) {
            return
        }
        seekInternal(clamped, forcePlay = true)
    }

    private fun seekInternal(requestedMs: Long, forcePlay: Boolean?) {
        val active = queueManager.currentTrack ?: return
        val session = GrowingDownloadRegistry.getActiveStreamSessionForTrack(active.id)
        val horizon = GrowingDownloadRegistry.getPlayableHorizonMs(active.id, active.filePath, 0L, active.durationMs)
        val wantPlay = forcePlay ?: (player.playWhenReady || _playbackState.value.isPlaying)

        if (session != null && session.isDownloading.get() && horizon != null && requestedMs > horizon) {
            seekBeyondHorizon(active, requestedMs, wantPlay)
            return
        }
        pendingLinearSeekTarget = null
        trackEndedInJam = false
        unloadedSeekWaitJob?.cancel()
        _playbackState.update { it.copy(positionMs = requestedMs, isBuffering = true) }
        player.seekTo(requestedMs, wantPlay)
    }

    private fun seekBeyondHorizon(track: Track, requestedMs: Long, autoPlay: Boolean) {
        unloadedSeekWaitJob?.cancel()
        pendingLinearSeekTarget = PendingSeek(track.id, requestedMs, autoPlay)
        _playbackState.update {
            it.copy(
                positionMs = requestedMs,
                isBuffering = true,
                streamStatusMessage = "Buffering..."
            )
        }
        unloadedSeekWaitJob = scope.launch {
            val spec = GrowingDownloadRegistry.awaitStreamSpec(track.id, timeoutMs = 4_000L)
            val session = GrowingDownloadRegistry.getSessionForTrack(track.id)
            if (spec != null && (session?.supportsRange?.get() != false) && spec.url.startsWith("http", ignoreCase = true)) {
                pendingLinearSeekTarget = null
                player.load(
                    DesktopAudioPlayer.PlaySource.RemoteStream(track.id, spec.url, spec.headers),
                    startPosMs = requestedMs,
                    autoPlay = autoPlay,
                    speed = currentSettings.playbackSpeed
                )
            } else {
                // Keep waiting linearly as GrowingFile downloads toward requestedMs
                startProgressPolling()
            }
        }
    }

    fun skipNext() {
        autoplayJob?.cancel()
        val bridge = jamBridge
        if (!isApplyingRemoteJamSync && bridge != null && bridge.isJamActive() && bridge.onUserRequestedNext()) {
            return
        }
        val queue = queueManager.queue.value
        if (queue.isEmpty()) return
        val nextIdx = queueManager.peekNextIndex(
            if (currentSettings.repeatMode == RepeatMode.ONE) RepeatMode.ALL else currentSettings.repeatMode
        )
        if (nextIdx != null && (nextIdx > queueManager.currentIndex.value || currentSettings.repeatMode != RepeatMode.OFF)) {
            jumpToQueueIndex(nextIdx)
        } else if (currentSettings.autoplayEnabled) {
            autoplayJob = scope.launch {
                val picked = queueManager.selectAutoplayTrack(currentSettings.autoplaySource)
                if (picked != null) {
                    val idx = queueManager.currentIndex.value
                    if (idx in queueManager.queue.value.indices) jumpToQueueIndex(idx)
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
        if (player.currentPositionMs() > 3_000L) {
            seekTo(0L)
            return
        }
        val cur = queueManager.currentIndex.value
        val prev = queueManager.peekPreviousIndex(currentSettings.repeatMode)
        if (prev != null && prev != cur) {
            jumpToQueueIndex(prev)
        } else {
            seekTo(0L)
        }
    }

    fun toggleShuffle() {
        val next = !currentSettings.shuffleEnabled
        queueManager.applyShuffleState(next)
        scope.launch { settingsRepository.setShuffleEnabled(next) }
    }

    fun cycleRepeatMode() {
        val next = when (currentSettings.repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        scope.launch { settingsRepository.setRepeatMode(next) }
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        player.setSpeed(clamped)
        scope.launch { settingsRepository.setPlaybackSpeed(clamped) }
    }

    fun startSleepTimer(minutes: Int?) {
        sleepTimerJob?.cancel()
        if (minutes == null || minutes <= 0) {
            _playbackState.update { it.copy(sleepTimerRemainingMs = null) }
            return
        }
        val endMs = System.currentTimeMillis() + minutes * 60_000L
        sleepTimerJob = scope.launch {
            while (isActive) {
                val rem = (endMs - System.currentTimeMillis()).coerceAtLeast(0L)
                _playbackState.update { it.copy(sleepTimerRemainingMs = rem) }
                if (rem <= 0L) {
                    player.pause()
                    _playbackState.update { it.copy(sleepTimerRemainingMs = null) }
                    break
                }
                delay(1_000L)
            }
        }
    }

    fun clearError() {
        _playbackState.update { it.copy(errorMessage = null) }
    }

    // --- JamPlayerAdapter Implementation ---
    override fun playJamResolvedTrack(
        track: Track,
        startPosMs: Long,
        autoPlay: Boolean,
        playbackSpeed: Float,
        sourceLabel: String
    ) {
        val clampedPos = startPosMs.coerceAtLeast(0L)
        val clampedSpeed = playbackSpeed.coerceIn(0.5f, 2.0f)
        isApplyingRemoteJamSync = true
        trackEndedInJam = false
        try {
            pendingJamConfig = PendingJamConfig(
                trackId = track.id,
                trackTitle = track.title,
                trackArtist = track.artist,
                startPosMs = clampedPos,
                autoPlay = autoPlay,
                playbackSpeed = clampedSpeed,
                sourceLabel = sourceLabel
            )
            playTrack(track, contextTracks = null, sourceLabel = sourceLabel)
        } finally {
            isApplyingRemoteJamSync = false
        }
    }

    override fun applyRemoteJamPlaybackState(positionMs: Long?, shouldPlay: Boolean, playbackSpeed: Float) {
        isApplyingRemoteJamSync = true
        try {
            val speed = playbackSpeed.coerceIn(0.5f, 2.0f)
            player.setSpeed(speed)
            val active = queueManager.currentTrack
            val dur = active?.durationMs ?: 0L
            if (positionMs != null) {
                val target = positionMs.coerceAtLeast(0L)
                val canResumeEnded = dur <= 0L || target < (dur - 2_000L).coerceAtLeast(0L)
                if (!trackEndedInJam || canResumeEnded) {
                    trackEndedInJam = false
                    seekInternal(target, forcePlay = shouldPlay)
                }
            } else if (!trackEndedInJam) {
                if (shouldPlay && !player.isPlaying) {
                    if (active != null && player.currentPositionMs() <= 0L && _playbackState.value.positionMs > 0L) {
                        loadTrackIntoPlayer(active, _playbackState.value.positionMs, autoPlay = true, speed = speed)
                    } else {
                        player.play()
                    }
                } else if (!shouldPlay && player.isPlaying) {
                    player.pause()
                }
            }
            val finalPlaying = if (trackEndedInJam && !player.isPlaying) false else shouldPlay
            _playbackState.update { it.copy(isPlaying = finalPlaying, playbackSpeed = speed) }
        } finally {
            isApplyingRemoteJamSync = false
        }
    }

    override fun applyOptimisticJamHostControl(positionMs: Long?, shouldPlay: Boolean?) {
        isApplyingRemoteJamSync = true
        try {
            if (positionMs != null) {
                trackEndedInJam = false
                seekInternal(positionMs.coerceAtLeast(0L), forcePlay = shouldPlay)
            } else if (shouldPlay != null) {
                if (shouldPlay) {
                    if (trackEndedInJam) {
                        queueManager.currentTrack?.let { active ->
                            trackEndedInJam = false
                            loadTrackIntoPlayer(active, 0L, autoPlay = true, speed = _playbackState.value.playbackSpeed)
                        }
                    } else {
                        player.play()
                    }
                } else {
                    player.pause()
                }
                _playbackState.update { it.copy(isPlaying = shouldPlay) }
            }
        } finally {
            isApplyingRemoteJamSync = false
        }
    }

    override fun pauseForJamUnavailableTrack(clearTrack: Boolean) {
        isApplyingRemoteJamSync = true
        try {
            if (clearTrack) {
                trackEndedInJam = false
                autoplayJob?.cancel()
                unloadedSeekWaitJob?.cancel()
                GrowingDownloadRegistry.cancelActiveStreamPlaybacks()
                queueManager.clear()
                player.stop(clearSource = true)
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
                player.pause()
                _playbackState.update { it.copy(isPlaying = false, isBuffering = false) }
            }
        } finally {
            isApplyingRemoteJamSync = false
        }
    }

    override fun onJamSessionEnded() {
        trackEndedInJam = false
        player.setSpeed(currentSettings.playbackSpeed)
    }

    private fun handleTrackNaturallyEnded() {
        val bridge = jamBridge
        val active = queueManager.currentTrack
        if (bridge != null && bridge.isJamActive() && active != null && bridge.onJamTrackEnded()) {
            trackEndedInJam = true
            _playbackState.update { it.copy(isPlaying = false, isBuffering = false) }
            return
        }
        val rep = currentSettings.repeatMode
        if (rep == RepeatMode.ONE && active != null) {
            loadTrackIntoPlayer(active, 0L, autoPlay = true)
            return
        }
        val nextIdx = queueManager.peekNextIndex(rep)
        if (nextIdx != null) {
            jumpToQueueIndex(nextIdx)
            return
        }
        if (currentSettings.autoplayEnabled) {
            autoplayJob = scope.launch {
                val picked = queueManager.selectAutoplayTrack(currentSettings.autoplaySource)
                if (picked != null) {
                    val idx = queueManager.currentIndex.value
                    if (idx in queueManager.queue.value.indices) jumpToQueueIndex(idx)
                } else {
                    player.pause()
                    _playbackState.update { it.copy(isPlaying = false, isBuffering = false) }
                }
            }
        } else {
            player.pause()
            _playbackState.update { it.copy(isPlaying = false, isBuffering = false) }
        }
    }

    private fun confirmTrackAudioStarted(track: Track) {
        if (confirmedTrackId == track.id) return
        confirmedTrackId = track.id
        scope.launch(Dispatchers.IO) { musicRepository.recordTrackPlayed(track.id) }
        saveCurrentPosition()
    }

    fun reapplyEffects(track: Track? = queueManager.currentTrack) {
        effectsManager.applySettings(
            eqEnabled = currentSettings.equalizerEnabled,
            presetIndex = currentSettings.equalizerPresetIndex,
            savedBandLevels = currentSettings.equalizerBandLevels,
            bassStrength = currentSettings.bassBoostStrength,
            normalizationEnabled = currentSettings.volumeNormalization,
            trackReplayGainDb = track?.replayGainDb
        )
    }

    private fun startProgressPolling() {
        if (progressJob?.isActive == true) return
        progressJob = scope.launch {
            var lastSave = System.currentTimeMillis()
            while (isActive) {
                val activeTrack = queueManager.currentTrack
                val rawPos = player.currentPositionMs()
                val dur = activeTrack?.durationMs ?: 0L
                val horizon = activeTrack?.let {
                    GrowingDownloadRegistry.getPlayableHorizonMs(it.id, it.filePath, 0L, dur)
                }
                val linear = pendingLinearSeekTarget
                if (activeTrack != null && linear != null && linear.trackId == activeTrack.id &&
                    horizon != null && linear.positionMs <= horizon
                ) {
                    pendingLinearSeekTarget = null
                    loadTrackIntoPlayer(activeTrack, linear.positionMs, linear.autoPlay)
                }

                // Crossfade gain ramp near end/start when crossfadeSeconds > 0
                val fadeSec = currentSettings.crossfadeSeconds
                if (fadeSec > 0 && dur > fadeSec * 1000L && queueManager.peekNextIndex(currentSettings.repeatMode) != null) {
                    val rem = dur - rawPos
                    val fadeMs = fadeSec * 1000L
                    player.volume = when {
                        rem in 1..fadeMs -> (rem.toFloat() / fadeMs).coerceIn(0.15f, 1.0f)
                        rawPos in 0..fadeMs -> (0.35f + 0.65f * (rawPos.toFloat() / fadeMs)).coerceIn(0.35f, 1.0f)
                        else -> 1.0f
                    }
                } else if (player.volume < 0.99f) {
                    player.volume = 1.0f
                }

                val displayPos = linear?.takeIf { it.trackId == activeTrack?.id }?.positionMs ?: rawPos
                val bufferingNow = player.isBuffering || (linear != null && linear.trackId == activeTrack?.id)
                val playingNow = player.isPlaying && !bufferingNow
                val diag = GrowingDownloadRegistry.getDiagnostics(activeTrack?.id)

                _playbackState.update { cur ->
                    val nextStatus = if (!bufferingNow && cur.streamStatusMessage?.startsWith("Buffering", true) == true) {
                        null
                    } else cur.streamStatusMessage
                    cur.copy(
                        positionMs = displayPos,
                        durationMs = dur,
                        playableLimitMs = horizon,
                        isPlaying = playingNow,
                        isBuffering = bufferingNow,
                        streamStatusMessage = nextStatus,
                        downloadDiagnostics = diag ?: cur.downloadDiagnostics
                    )
                }

                val now = System.currentTimeMillis()
                if (playingNow && now - lastSave > 5_000L) {
                    lastSave = now
                    saveCurrentPosition()
                }
                if (!playingNow && !bufferingNow && pendingLinearSeekTarget == null) break
                delay(if (highFrequencyProgressActive) 85L else 140L)
            }
        }
    }

    private fun saveCurrentPosition() {
        val idx = queueManager.currentIndex.value
        val pos = _playbackState.value.positionMs
        scope.launch(Dispatchers.IO) {
            settingsRepository.saveQueuePosition(idx, pos)
        }
    }

    fun release() {
        unloadedSeekWaitJob?.cancel()
        progressJob?.cancel()
        sleepTimerJob?.cancel()
        autoplayJob?.cancel()
        player.release()
        scope.cancel()
    }
}
