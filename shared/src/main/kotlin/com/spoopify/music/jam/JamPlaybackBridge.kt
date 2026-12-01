package com.spoopify.music.jam

interface JamPlaybackBridge {
    fun isJamActive(): Boolean
    fun canUserControlTransport(): Boolean
    fun onUserRequestedPlayPause(): Boolean
    fun onUserRequestedSeek(positionMs: Long): Boolean
    fun onUserRequestedNext(): Boolean
    fun onUserRequestedPrevious(): Boolean
    fun onJamTrackEnded(): Boolean
}
