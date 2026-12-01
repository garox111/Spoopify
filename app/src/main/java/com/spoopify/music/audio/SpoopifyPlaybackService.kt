package com.spoopify.music.audio

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionResult
import com.spoopify.music.MainActivity
import com.spoopify.music.R
import com.spoopify.music.SpoopifyApp
import java.util.IdentityHashMap

/**
 * Foreground MediaSessionService backed by ExoPlayer.
 * Handles background playback, audio focus, headphone/Bluetooth unplug (becoming noisy),
 * lock-screen metadata & controls, and system media notification.
 */
class SpoopifyPlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private lateinit var player: ExoPlayer
    private var sessionPlayer: SpoopifySessionPlayer? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("SpoopifyAndroid/1.0")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
        val dataSourceFactory = SpoopifyDataSourceFactory(this, httpFactory)
        val directSeekingExtractors = DefaultExtractorsFactory()
            .setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING)
        val growingPrefixExtractors = DefaultExtractorsFactory()
            .setMp3ExtractorFlags(
                Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING or
                    Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING
            )
        // Use Xing/VBRI/CBR byte-offset seeking on seekable streams and completed files so ExoPlayer
        // jumps directly to target byte offsets instead of linearly scanning from offset 0.
        // Retain IndexSeeker only for actively growing prefix files whose final length is still unknown.
        val extractorsFactory = object : ExtractorsFactory {
            override fun createExtractors(): Array<Extractor> = directSeekingExtractors.createExtractors()

            override fun createExtractors(
                uri: Uri,
                responseHeaders: Map<String, List<String>>
            ): Array<Extractor> {
                val isLocalFile = uri.scheme == null || uri.scheme.equals("file", ignoreCase = true)
                val isActivelyGrowingPrefix = isLocalFile &&
                    !uri.path.isNullOrBlank() &&
                    GrowingDownloadRegistry.getSessionForPath(uri.path!!)?.isRangeSeekActive?.get() == false
                return if (isActivelyGrowingPrefix) {
                    growingPrefixExtractors.createExtractors(uri, responseHeaders)
                } else {
                    directSeekingExtractors.createExtractors(uri, responseHeaders)
                }
            }
        }
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                15_000,  // minBufferMs
                300_000, // maxBufferMs (5m audio buffer prevents pausing mid-song at ~30% until playback catches up)
                250,     // bufferForPlaybackMs (fast initial start as soon as audio frames arrive)
                500      // bufferForPlaybackAfterRebufferMs (snappy resume right after seek)
            )
            .setBackBuffer(30_000, true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory))
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()

        val appContainer = (application as SpoopifyApp).container
        val playbackController = appContainer.playbackController
        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                playbackController.onAudioSessionIdChanged(audioSessionId)
            }
        })

        val sessionActivityIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val forwarding = SpoopifySessionPlayer(
            wrapped = player,
            playbackController = playbackController,
            servicePackageName = packageName
        )
        sessionPlayer = forwarding
        playbackController.setSessionCommandsNotifier {
            forwarding.notifySessionCommandsUpdated()
        }
        playbackController.setDirectSeekHandler { mediaItemIndex, positionMs ->
            val count = player.mediaItemCount
            if (count <= 0) return@setDirectSeekHandler
            val safeIdx = mediaItemIndex.coerceIn(0, count - 1)
            player.seekTo(safeIdx, positionMs.coerceAtLeast(0L))
        }

        val sessionCallback = object : MediaSession.Callback {
            @Deprecated("Deprecated in Java")
            override fun onPlayerCommandRequest(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
                playerCommand: Int
            ): Int {
                val isExternal = session.isMediaNotificationController(controller) ||
                    controller.packageName != packageName
                if (isExternal) {
                    val jam = appContainer.jamManager
                    if (jam.isJamActive()) {
                        when (playerCommand) {
                            Player.COMMAND_PLAY_PAUSE -> {
                                playbackController.togglePlayPause()
                                return SessionResult.RESULT_INFO_SKIPPED
                            }
                            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> {
                                playbackController.skipNext()
                                return SessionResult.RESULT_INFO_SKIPPED
                            }
                            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> {
                                playbackController.skipPrevious()
                                return SessionResult.RESULT_INFO_SKIPPED
                            }
                        }
                    }
                }
                return SessionResult.RESULT_SUCCESS
            }
        }

        mediaSession = MediaSession.Builder(this, forwarding)
            .setSessionActivity(sessionActivityIntent)
            .setCallback(sessionCallback)
            .build().also { created ->
                forwarding.attachMediaSession(created)
            }

        val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId(CHANNEL_ID)
            .setChannelName(R.string.playback_channel_name)
            .build()
        notificationProvider.setSmallIcon(R.drawable.ic_music_notification)
        setMediaNotificationProvider(notificationProvider)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val sessionPlayer = mediaSession?.player
        if (sessionPlayer == null || !sessionPlayer.playWhenReady || sessionPlayer.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        GrowingDownloadRegistry.cancelActiveStreamPlaybacks()
        val appContainer = (application as SpoopifyApp).container
        appContainer.playbackController.setSessionCommandsNotifier(null)
        appContainer.playbackController.setDirectSeekHandler(null)
        appContainer.audioEffectsManager.releaseEffects()
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        sessionPlayer = null
        super.onDestroy()
    }

    /**
     * Bridges MediaSession transport actions (Notification Panel, Lock Screen, Bluetooth AVRCP,
     * Android Auto) directly into [PlaybackController] + [QueueManager] so every surface operates
     * on the exact same queue, progressive streaming trigger, and seek horizon.
     */
    internal class SpoopifySessionPlayer(
        wrapped: Player,
        private val playbackController: PlaybackController,
        private val servicePackageName: String = ""
    ) : ForwardingPlayer(wrapped) {

        private val listenerProxies = IdentityHashMap<Player.Listener, Player.Listener>()
        private val mainHandler = Handler(wrapped.applicationLooper)
        @Volatile
        private var mediaSessionRef: MediaSession? = null
        private var isForwardingSeekToController = false

        fun attachMediaSession(session: MediaSession?) {
            mediaSessionRef = session
        }

        fun notifySessionCommandsUpdated() {
            val emit = Runnable {
                val cmds = availableCommands
                val snapshot = synchronized(listenerProxies) { listenerProxies.keys.toList() }
                snapshot.forEach { listener ->
                    listener.onAvailableCommandsChanged(cmds)
                }
            }
            if (Looper.myLooper() == wrappedPlayer.applicationLooper) {
                emit.run()
            } else {
                mainHandler.post(emit)
            }
        }

        override fun addListener(listener: Player.Listener) {
            val proxy = object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    listener.onEvents(this@SpoopifySessionPlayer, events)
                }

                override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                    listener.onTimelineChanged(timeline, reason)
                }

                override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                    listener.onMediaItemTransition(mediaItem, reason)
                }

                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                    listener.onTracksChanged(tracks)
                }

                override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
                    listener.onMediaMetadataChanged(mediaMetadata)
                }

                override fun onIsLoadingChanged(isLoading: Boolean) {
                    listener.onIsLoadingChanged(isLoading)
                }

                override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                    listener.onAvailableCommandsChanged(this@SpoopifySessionPlayer.availableCommands)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    listener.onPlaybackStateChanged(playbackState)
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    listener.onPlayWhenReadyChanged(playWhenReady, reason)
                }

                override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                    listener.onPlaybackSuppressionReasonChanged(playbackSuppressionReason)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    listener.onIsPlayingChanged(isPlaying)
                }

                override fun onRepeatModeChanged(repeatMode: Int) {
                    listener.onRepeatModeChanged(repeatMode)
                }

                override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                    listener.onShuffleModeEnabledChanged(shuffleModeEnabled)
                }

                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    listener.onPlayerError(error)
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int
                ) {
                    listener.onPositionDiscontinuity(oldPosition, newPosition, reason)
                }

                override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                    listener.onPlaybackParametersChanged(playbackParameters)
                }

                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    listener.onAudioSessionIdChanged(audioSessionId)
                }

                override fun onPlaylistMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
                    listener.onPlaylistMetadataChanged(mediaMetadata)
                }

                override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) {
                    listener.onSeekBackIncrementChanged(seekBackIncrementMs)
                }

                override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) {
                    listener.onSeekForwardIncrementChanged(seekForwardIncrementMs)
                }

                override fun onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs: Long) {
                    listener.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs)
                }
            }
            synchronized(listenerProxies) {
                listenerProxies[listener] = proxy
            }
            wrappedPlayer.addListener(proxy)
        }

        override fun removeListener(listener: Player.Listener) {
            val proxy = synchronized(listenerProxies) { listenerProxies.remove(listener) }
            if (proxy != null) {
                wrappedPlayer.removeListener(proxy)
            } else {
                super.removeListener(listener)
            }
        }

        override fun getAvailableCommands(): Player.Commands {
            val builder = super.getAvailableCommands().buildUpon()
            if (playbackController.hasNextTrack()) {
                builder.add(COMMAND_SEEK_TO_NEXT)
                builder.add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            } else {
                builder.remove(COMMAND_SEEK_TO_NEXT)
                builder.remove(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            }
            if (playbackController.hasPreviousTrack()) {
                builder.add(COMMAND_SEEK_TO_PREVIOUS)
                builder.add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            } else {
                builder.remove(COMMAND_SEEK_TO_PREVIOUS)
                builder.remove(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            }
            return builder.build()
        }

        override fun isCommandAvailable(command: Int): Boolean {
            return when (command) {
                COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> playbackController.hasNextTrack()
                COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> playbackController.hasPreviousTrack()
                else -> super.isCommandAvailable(command)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun hasNext(): Boolean = playbackController.hasNextTrack()

        @Deprecated("Deprecated in Java")
        override fun hasNextWindow(): Boolean = playbackController.hasNextTrack()

        override fun hasNextMediaItem(): Boolean = playbackController.hasNextTrack()

        @Deprecated("Deprecated in Java")
        override fun hasPrevious(): Boolean = playbackController.hasPreviousTrack()

        @Deprecated("Deprecated in Java")
        override fun hasPreviousWindow(): Boolean = playbackController.hasPreviousTrack()

        override fun hasPreviousMediaItem(): Boolean = playbackController.hasPreviousTrack()

        @Deprecated("Deprecated in Java")
        override fun next() {
            playbackController.skipNext()
        }

        @Deprecated("Deprecated in Java")
        override fun seekToNextWindow() {
            playbackController.skipNext()
        }

        override fun seekToNextMediaItem() {
            playbackController.skipNext()
        }

        override fun seekToNext() {
            playbackController.skipNext()
        }

        @Deprecated("Deprecated in Java")
        override fun previous() {
            playbackController.skipPrevious()
        }

        @Deprecated("Deprecated in Java")
        override fun seekToPreviousWindow() {
            playbackController.skipPrevious()
        }

        override fun seekToPreviousMediaItem() {
            playbackController.skipPrevious()
        }

        override fun seekToPrevious() {
            playbackController.skipPrevious()
        }

        override fun seekTo(positionMs: Long) {
            handleControllerSeek(positionMs) {
                super.seekTo(positionMs)
            }
        }

        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            if (mediaItemIndex == wrappedPlayer.currentMediaItemIndex) {
                handleControllerSeek(positionMs) {
                    super.seekTo(mediaItemIndex, positionMs)
                }
            } else {
                super.seekTo(mediaItemIndex, positionMs)
            }
        }

        private inline fun handleControllerSeek(
            positionMs: Long,
            fallbackSuperSeek: () -> Unit
        ) {
            val session = mediaSessionRef
            val caller = runCatching { session?.controllerForCurrentRequest }.getOrNull()
            val fromSameAppController = caller != null &&
                session?.isMediaNotificationController(caller) == false &&
                caller.packageName == servicePackageName
            if (fromSameAppController || isForwardingSeekToController) {
                fallbackSuperSeek()
                return
            }
            isForwardingSeekToController = true
            try {
                playbackController.seekTo(positionMs)
            } finally {
                isForwardingSeekToController = false
            }
        }

        override fun seekForward() {
            val dur = duration.takeIf { it > 0L } ?: Long.MAX_VALUE
            val target = (currentPosition.coerceAtLeast(0L) + seekForwardIncrement).coerceAtMost(dur)
            playbackController.seekTo(target)
        }

        override fun seekBack() {
            val target = (currentPosition.coerceAtLeast(0L) - seekBackIncrement).coerceAtLeast(0L)
            playbackController.seekTo(target)
        }
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.playback_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.playback_channel_description)
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_ID = "spoopify_playback_channel"
    }
}
