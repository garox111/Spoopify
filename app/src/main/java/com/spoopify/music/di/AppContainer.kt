package com.spoopify.music.di

import android.app.Application
import android.content.Context
import com.spoopify.music.social.ChatNotificationManager
import com.spoopify.music.audio.AudioEffectsManager
import com.spoopify.music.audio.PlaybackController
import com.spoopify.music.audio.QueueManager
import com.spoopify.music.data.db.SpoopifyDatabase
import com.spoopify.music.data.network.NetworkOptimizer
import com.spoopify.music.data.prefs.SettingsRepository
import com.spoopify.music.data.prefs.UserSettings
import com.spoopify.music.data.repository.MusicRepository
import com.spoopify.music.data.repository.PlaylistRepository
import com.spoopify.music.data.supabase.SocialRealtimeClient
import com.spoopify.music.data.supabase.SupabaseAuthClient
import com.spoopify.music.data.supabase.SupabaseConfig
import com.spoopify.music.data.supabase.SupabaseRealtimeClient
import com.spoopify.music.data.supabase.SupabaseRestClient
import com.spoopify.music.social.SocialManager
import com.spoopify.music.importer.ArtworkManager
import com.spoopify.music.importer.ImportManager
import com.spoopify.music.importer.OnlineMusicSearchService
import com.spoopify.music.importer.YtDlpAndroidRuntime
import com.spoopify.music.importer.YtDlpDownloader
import com.spoopify.music.jam.JamManager
import com.spoopify.music.lyrics.LocalSidecarLyricsProvider
import com.spoopify.music.lyrics.LrclibLyricsProvider
import com.spoopify.music.lyrics.LyricsCacheStore
import com.spoopify.music.lyrics.LyricsRepository
import com.spoopify.music.sharing.ShareRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File

class AppContainer(context: Context) {
    internal val appContext: Context = context.applicationContext
    private val containerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var latestSettings: UserSettings = UserSettings()

    val database: SpoopifyDatabase by lazy { SpoopifyDatabase.build(appContext) }
    val settingsRepository: SettingsRepository by lazy {
        SettingsRepository(appContext).also { repo ->
            containerScope.launch {
                repo.settingsFlow.collectLatest { latestSettings = it }
            }
        }
    }
    val networkOptimizer: NetworkOptimizer by lazy { NetworkOptimizer(appContext) }
    val artworkManager: ArtworkManager by lazy { ArtworkManager(appContext) }
    val ytDlpRuntime: YtDlpAndroidRuntime by lazy { YtDlpAndroidRuntime(appContext) }
    val ytDlpDownloader: YtDlpDownloader by lazy {
        // Ensure DataStore settings flow collection starts before downloader checks Data Saver preferences.
        settingsRepository
        YtDlpDownloader(
            runtime = ytDlpRuntime,
            httpClient = networkOptimizer.sharedOkHttpClient,
            isLowDataMode = { networkOptimizer.isDataSaverActive(latestSettings) },
            streamBitrateKbps = { networkOptimizer.effectiveStreamBitrateKbps(latestSettings) },
            onCacheHit = { saved -> networkOptimizer.recordCacheHit(saved) },
            onMediaBytes = { bytes -> networkOptimizer.recordMediaBytes(bytes) },
            executor = com.spoopify.music.importer.AndroidYtDlpExecutor(
                runtime = ytDlpRuntime,
                isLowDataMode = { networkOptimizer.isDataSaverActive(latestSettings) },
                streamBitrateKbps = { networkOptimizer.effectiveStreamBitrateKbps(latestSettings) }
            )
        )
    }
    val onlineSearchService: OnlineMusicSearchService by lazy {
        OnlineMusicSearchService(
            httpClient = networkOptimizer.sharedOkHttpClient,
            ytDlpDownloader = ytDlpDownloader
        )
    }

    val musicRepository: MusicRepository by lazy {
        MusicRepository(database.trackDao(), database.searchHistoryDao())
    }

    val playlistRepository: PlaylistRepository by lazy {
        PlaylistRepository(database.playlistDao())
    }

    val queueManager: QueueManager by lazy {
        QueueManager(database.queueDao(), musicRepository, playlistRepository)
    }

    val audioEffectsManager: AudioEffectsManager by lazy { AudioEffectsManager() }

    val playbackController: PlaybackController by lazy {
        PlaybackController(
            context = appContext,
            queueManager = queueManager,
            musicRepository = musicRepository,
            playlistRepository = playlistRepository,
            settingsRepository = settingsRepository,
            audioEffectsManager = audioEffectsManager
        ).also { controller ->
            controller.onNeedStreamTrack = { track ->
                importManager.playTrackWithBackgroundDownload(track, controller)
            }
        }
    }

    val importManager: ImportManager by lazy {
        ImportManager(
            context = appContext,
            musicRepository = musicRepository,
            artworkManager = artworkManager,
            importJobDao = database.importJobDao(),
            settingsRepository = settingsRepository,
            onlineSearchService = onlineSearchService,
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
            .connectTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
            .pingInterval(25, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    val supabaseRealtimeClient: SupabaseRealtimeClient by lazy {
        SupabaseRealtimeClient(config = supabaseConfig, httpClient = realtimeHttpClient)
    }
    val socialRealtimeClient: SocialRealtimeClient by lazy {
        SocialRealtimeClient(config = supabaseConfig, httpClient = realtimeHttpClient)
    }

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

    val chatNotificationManager: ChatNotificationManager? by lazy {
        (appContext.applicationContext as? Application)?.let { ChatNotificationManager(it) }
    }

    val socialManager: SocialManager by lazy {
        SocialManager(
            authClient = supabaseAuthClient,
            restClient = supabaseRestClient,
            socialRealtimeClient = socialRealtimeClient,
            onIncomingMessage = { msg, isFromCurrentUser ->
                chatNotificationManager?.notifyIncomingMessageIfNotInApp(msg, isFromCurrentUser)
            }
        )
    }

    val shareRepository: ShareRepository by lazy {
        ShareRepository(
            context = appContext,
            authClient = supabaseAuthClient,
            config = supabaseConfig,
            httpClient = networkOptimizer.sharedOkHttpClient
        )
    }

    val lyricsCacheStore: LyricsCacheStore by lazy {
        LyricsCacheStore(File(appContext.filesDir, "lyrics_cache"))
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
}
