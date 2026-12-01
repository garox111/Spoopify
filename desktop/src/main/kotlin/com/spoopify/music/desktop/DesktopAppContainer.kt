package com.spoopify.music.desktop

import com.spoopify.music.desktop.audio.DesktopPcmEffects
import com.spoopify.music.desktop.audio.DesktopPlaybackController
import com.spoopify.music.desktop.audio.DesktopQueueManager
import com.spoopify.music.desktop.data.DesktopDatabase
import com.spoopify.music.desktop.data.DesktopMusicRepository
import com.spoopify.music.desktop.data.DesktopNetworkOptimizer
import com.spoopify.music.desktop.data.DesktopPaths
import com.spoopify.music.desktop.data.DesktopPlaylistRepository
import com.spoopify.music.desktop.data.DesktopSettingsRepository
import com.spoopify.music.desktop.importer.DesktopArtworkManager
import com.spoopify.music.desktop.importer.DesktopImportManager
import com.spoopify.music.desktop.importer.DesktopMediaRuntime
import com.spoopify.music.desktop.importer.DesktopMetadataExtractor
import com.spoopify.music.desktop.importer.DesktopYtDlpExecutor
import com.spoopify.music.desktop.social.DesktopNotificationManager
import com.spoopify.music.data.supabase.SocialRealtimeClient
import com.spoopify.music.data.supabase.SupabaseAuthClient
import com.spoopify.music.data.supabase.SupabaseConfig
import com.spoopify.music.data.supabase.SupabaseRealtimeClient
import com.spoopify.music.data.supabase.SupabaseRestClient
import com.spoopify.music.importer.ExternalMetadataResolver
import com.spoopify.music.importer.OnlineMusicSearchService
import com.spoopify.music.importer.YtDlpDownloader
import com.spoopify.music.jam.JamManager
import com.spoopify.music.lyrics.LocalSidecarLyricsProvider
import com.spoopify.music.lyrics.LrclibLyricsProvider
import com.spoopify.music.lyrics.LyricsCacheStore
import com.spoopify.music.lyrics.LyricsRepository
import com.spoopify.music.sharing.ShareRepository
import com.spoopify.music.social.SocialManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.util.concurrent.TimeUnit

/**
 * Dependency injection container for Spoopify Desktop wiring all `:shared` repositories,
 * Supabase realtime/REST/auth infrastructure, native FFmpeg/PCM audio stack, and SQLite DB.
 */
class DesktopAppContainer(
    val paths: DesktopPaths = DesktopPaths()
) {
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val database: DesktopDatabase by lazy { DesktopDatabase(paths) }
    val settingsRepository: DesktopSettingsRepository by lazy { DesktopSettingsRepository(paths) }
    val networkOptimizer: DesktopNetworkOptimizer by lazy { DesktopNetworkOptimizer(paths) }

    val musicRepository: DesktopMusicRepository by lazy { DesktopMusicRepository(database) }
    val playlistRepository: DesktopPlaylistRepository by lazy { DesktopPlaylistRepository(database) }

    val artworkManager: DesktopArtworkManager by lazy {
        DesktopArtworkManager(paths, networkOptimizer.sharedOkHttpClient)
    }

    val mediaRuntime: DesktopMediaRuntime by lazy {
        DesktopMediaRuntime(paths, networkOptimizer.sharedOkHttpClient)
    }

    val metadataExtractor: DesktopMetadataExtractor by lazy {
        DesktopMetadataExtractor(mediaRuntime)
    }

    val ytDlpExecutor: DesktopYtDlpExecutor by lazy {
        DesktopYtDlpExecutor(
            runtime = mediaRuntime,
            isLowDataMode = { networkOptimizer.isDataSaverActive(settingsRepository.getSnapshot()) },
            streamBitrateKbps = { networkOptimizer.effectiveStreamBitrateKbps(settingsRepository.getSnapshot()) }
        )
    }

    val externalMetadataResolver: ExternalMetadataResolver by lazy {
        ExternalMetadataResolver(httpClient = networkOptimizer.sharedOkHttpClient)
    }

    val ytDlpDownloader: YtDlpDownloader by lazy {
        YtDlpDownloader(
            runtime = mediaRuntime,
            httpClient = networkOptimizer.sharedOkHttpClient,
            isLowDataMode = { networkOptimizer.isDataSaverActive(settingsRepository.getSnapshot()) },
            streamBitrateKbps = { networkOptimizer.effectiveStreamBitrateKbps(settingsRepository.getSnapshot()) },
            onCacheHit = { bytes -> networkOptimizer.recordCacheHit(bytes) },
            onMediaBytes = { bytes -> networkOptimizer.recordMediaBytes(bytes) },
            executor = ytDlpExecutor
        )
    }

    val onlineSearchService: OnlineMusicSearchService by lazy {
        OnlineMusicSearchService(
            httpClient = networkOptimizer.sharedOkHttpClient,
            externalMetadataResolver = externalMetadataResolver,
            ytDlpDownloader = ytDlpDownloader
        )
    }

    val effectsManager: DesktopPcmEffects by lazy { DesktopPcmEffects() }

    val queueManager: DesktopQueueManager by lazy {
        DesktopQueueManager(database, musicRepository, playlistRepository, applicationScope)
    }

    val playbackController: DesktopPlaybackController by lazy {
        DesktopPlaybackController(
            runtime = mediaRuntime,
            musicRepository = musicRepository,
            queueManager = queueManager,
            settingsRepository = settingsRepository,
            effectsManager = effectsManager
        ).also { controller ->
            controller.onNeedStreamTrack = { track ->
                importManager.playTrackWithBackgroundDownload(track, controller)
            }
        }
    }

    val importManager: DesktopImportManager by lazy {
        DesktopImportManager(
            paths = paths,
            db = database,
            musicRepository = musicRepository,
            artworkManager = artworkManager,
            metadataExtractor = metadataExtractor,
            settingsRepository = settingsRepository,
            httpClient = networkOptimizer.sharedOkHttpClient,
            onlineSearchService = onlineSearchService,
            externalMetadataResolver = externalMetadataResolver,
            ytDlpDownloader = ytDlpDownloader
        )
    }

    val supabaseConfig: SupabaseConfig by lazy { SupabaseConfig() }

    val supabaseAuthClient: SupabaseAuthClient by lazy {
        SupabaseAuthClient(
            settingsRepository = settingsRepository,
            config = supabaseConfig,
            httpClient = networkOptimizer.sharedOkHttpClient
        )
    }

    val supabaseRestClient: SupabaseRestClient by lazy {
        SupabaseRestClient(
            authClient = supabaseAuthClient,
            config = supabaseConfig,
            httpClient = networkOptimizer.sharedOkHttpClient
        )
    }

    private val realtimeHttpClient by lazy {
        networkOptimizer.sharedOkHttpClient.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .build()
    }

    val supabaseRealtimeClient: SupabaseRealtimeClient by lazy {
        SupabaseRealtimeClient(config = supabaseConfig, httpClient = realtimeHttpClient)
    }

    val socialRealtimeClient: SocialRealtimeClient by lazy {
        SocialRealtimeClient(config = supabaseConfig, httpClient = realtimeHttpClient)
    }

    val notificationManager: DesktopNotificationManager by lazy { DesktopNotificationManager() }

    val jamManager: JamManager by lazy {
        JamManager(
            authClient = supabaseAuthClient,
            restClient = supabaseRestClient,
            realtimeClient = supabaseRealtimeClient,
            playbackController = playbackController,
            musicRepository = musicRepository,
            onlineSearchService = onlineSearchService,
            settingsRepository = settingsRepository
        )
    }

    val socialManager: SocialManager by lazy {
        SocialManager(
            authClient = supabaseAuthClient,
            restClient = supabaseRestClient,
            socialRealtimeClient = socialRealtimeClient,
            onIncomingMessage = { msg, isFromCurrentUser ->
                if (!isFromCurrentUser) {
                    val sender = socialManager.socialState.value.friends
                        .firstOrNull { it.friendUserId == msg.senderId }
                    notificationManager.notifyIncomingDirectMessage(
                        sender = sender,
                        senderId = msg.senderId,
                        body = msg.body,
                        imageUrl = msg.imageUrl
                    )
                }
            }
        )
    }

    val shareRepository: ShareRepository by lazy {
        ShareRepository(
            bindingStore = settingsRepository,
            authClient = supabaseAuthClient,
            config = supabaseConfig,
            httpClient = networkOptimizer.sharedOkHttpClient
        )
    }

    val lyricsCacheStore: LyricsCacheStore by lazy {
        LyricsCacheStore(paths.lyricsCacheDir)
    }

    val lyricsRepository: LyricsRepository by lazy {
        LyricsRepository(
            cacheStore = lyricsCacheStore,
            providers = listOf(
                LocalSidecarLyricsProvider(),
                LrclibLyricsProvider(httpClient = networkOptimizer.sharedOkHttpClient)
            ),
            isOnline = { networkOptimizer.networkStatus.value.isConnected }
        )
    }

    fun release() {
        playbackController.release()
        database.close()
        applicationScope.cancel()
    }
}
