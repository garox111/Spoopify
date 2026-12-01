package com.spoopify.music.jam

import com.spoopify.music.domain.model.PlaybackUiState
import com.spoopify.music.domain.model.Track
import kotlinx.coroutines.flow.StateFlow

/**
 * Shared playback contract allowing [JamManager] to synchronize seamlessly with either
 * Android Media3 (`PlaybackController`) or Spoopify Desktop (`DesktopPlaybackController`).
 */
interface JamPlayerAdapter {
    val playbackState: StateFlow<PlaybackUiState>
    fun setJamBridge(bridge: JamPlaybackBridge)
    fun playJamResolvedTrack(
        track: Track,
        startPosMs: Long,
        autoPlay: Boolean,
        playbackSpeed: Float,
        sourceLabel: String
    )
    fun applyRemoteJamPlaybackState(
        positionMs: Long?,
        shouldPlay: Boolean,
        playbackSpeed: Float
    )
    fun applyOptimisticJamHostControl(positionMs: Long?, shouldPlay: Boolean?)
    fun pauseForJamUnavailableTrack(clearTrack: Boolean = false)
    fun onJamSessionEnded() {}
}
