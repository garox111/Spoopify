package com.spoopify.music.desktop

import com.spoopify.music.audio.GrowingDownloadRegistry
import com.spoopify.music.data.network.NetworkStatus
import com.spoopify.music.data.network.NetworkUsageSnapshot
import com.spoopify.music.data.prefs.UserSettings
import com.spoopify.music.desktop.data.DesktopMusicRepository
import com.spoopify.music.desktop.importer.YtDlpRuntimeInfo
import com.spoopify.music.domain.SmartMix
import com.spoopify.music.domain.SpotifyMixGenerator
import com.spoopify.music.domain.model.ActiveDownloadInfo
import com.spoopify.music.domain.model.AlbumSummary
import com.spoopify.music.domain.model.ArtistSummary
import com.spoopify.music.domain.model.AudioQualityProfile
import com.spoopify.music.domain.model.AuthUiState
import com.spoopify.music.domain.model.AutoplaySource
import com.spoopify.music.domain.model.DownloadStatus
import com.spoopify.music.domain.model.EmbeddedPlayerState
import com.spoopify.music.domain.model.EqualizerState
import com.spoopify.music.domain.model.FriendSummary
import com.spoopify.music.domain.model.ImportJob
import com.spoopify.music.domain.model.JamParticipant
import com.spoopify.music.domain.model.JamQueueItem
import com.spoopify.music.domain.model.JamUiState
import com.spoopify.music.domain.model.OnlineSearchEngine
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.PlaybackUiState
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.SocialUiState
import com.spoopify.music.domain.model.SortOption
import com.spoopify.music.domain.model.SpotifyLinkMetadata
import com.spoopify.music.domain.model.Track
import com.spoopify.music.jam.JamPlaybackSyncCalculator
import com.spoopify.music.lyrics.LyricsUiState
import com.spoopify.music.sharing.FriendShareTarget
import com.spoopify.music.sharing.SharePublishResult
import com.spoopify.music.sharing.SharedContentUiState
import com.spoopify.music.sharing.SharedPlaylistPayload
import com.spoopify.music.sharing.SharedPlaylistTrackItem
import com.spoopify.music.sharing.SharedSongPayload
import com.spoopify.music.sharing.SpoopifyDeepLink
import com.spoopify.music.sharing.SpoopifyLinkCodec
import com.spoopify.music.ui.theme.CustomThemeConfig
import com.spoopify.music.ui.theme.SpoopifyThemePreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

enum class DesktopLibraryFilterTab(val label: String) {
    SONGS("Songs"),
    PLAYLISTS("Playlists"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    FAVORITES("Favorites")
}

/**
 * Full Desktop controller/ViewModel with functional parity with Android's MainViewModel.
 */
class SpoopifyDesktopViewModel(
    val container: DesktopAppContainer
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val musicRepo = container.musicRepository
    private val playlistRepo = container.playlistRepository
    private val settingsRepo = container.settingsRepository
    private val playback = container.playbackController
    private val importManager = container.importManager
    private val effectsManager = container.effectsManager
    private val jamManager = container.jamManager
    private val socialManager = container.socialManager
    private val shareRepository = container.shareRepository
    private val lyricsRepository = container.lyricsRepository

    val authState: StateFlow<AuthUiState> = jamManager.authState
    val jamState: StateFlow<JamUiState> = jamManager.jamState
    val socialState: StateFlow<SocialUiState> = socialManager.socialState
    val lyricsState: StateFlow<LyricsUiState> = lyricsRepository.uiState

    private val _pendingInviteCode = MutableStateFlow<String?>(null)
    val pendingInviteCode: StateFlow<String?> = _pendingInviteCode.asStateFlow()

    private val _pendingInvitePasscode = MutableStateFlow<String?>(null)
    val pendingInvitePasscode: StateFlow<String?> = _pendingInvitePasscode.asStateFlow()

    private val _sharedContentState = MutableStateFlow<SharedContentUiState>(SharedContentUiState.Idle)
    val sharedContentState: StateFlow<SharedContentUiState> = _sharedContentState.asStateFlow()

    private val _shareSheetEvents = MutableSharedFlow<SharePublishResult>(extraBufferCapacity = 8)
    val shareSheetEvents: SharedFlow<SharePublishResult> = _shareSheetEvents.asSharedFlow()

    private val _friendShareTarget = MutableStateFlow<FriendShareTarget?>(null)
    val friendShareTarget: StateFlow<FriendShareTarget?> = _friendShareTarget.asStateFlow()

    private val _sendingFriendShareUserId = MutableStateFlow<String?>(null)
    val sendingFriendShareUserId: StateFlow<String?> = _sendingFriendShareUserId.asStateFlow()

    private val _friendShareEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val friendShareEvents: SharedFlow<String> = _friendShareEvents.asSharedFlow()

    private val _openSharedPlaylistRequested = MutableStateFlow(false)
    val openSharedPlaylistRequested: StateFlow<Boolean> = _openSharedPlaylistRequested.asStateFlow()

    private val _navigateToJamsRequested = MutableStateFlow(false)
    val navigateToJamsRequested: StateFlow<Boolean> = _navigateToJamsRequested.asStateFlow()

    private val _navigateToFriendsRequested = MutableStateFlow(false)
    val navigateToFriendsRequested: StateFlow<Boolean> = _navigateToFriendsRequested.asStateFlow()

    val networkStatus: StateFlow<NetworkStatus> = container.networkOptimizer.networkStatus
    val networkUsage: StateFlow<NetworkUsageSnapshot> = container.networkOptimizer.usageStats
    val settings: StateFlow<UserSettings> = settingsRepo.settingsFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), settingsRepo.getSnapshot())

    val playbackState: StateFlow<PlaybackUiState> = playback.playbackState
    val equalizerState: StateFlow<EqualizerState> = effectsManager.state
    val queue: StateFlow<List<Track>> = playback.queueManager.queue
    val currentQueueIndex: StateFlow<Int> = playback.queueManager.currentIndex

    val allTracks: StateFlow<List<Track>> = musicRepo.allTracksFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    val favoriteTracks: StateFlow<List<Track>> = musicRepo.favoriteTracksFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentlyPlayed: StateFlow<List<Track>> = musicRepo.observeRecentlyPlayed(10)
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentlyAdded: StateFlow<List<Track>> = musicRepo.observeRecentlyAdded(10)
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    val playlists: StateFlow<List<Playlist>> = playlistRepo.playlistsFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    val albums: StateFlow<List<AlbumSummary>> = allTracks
        .map { DesktopMusicRepository.buildAlbums(it) }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    val artists: StateFlow<List<ArtistSummary>> = allTracks
        .map { DesktopMusicRepository.buildArtists(it) }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    val duplicateGroups: StateFlow<List<List<Track>>> = allTracks
        .map { DesktopMusicRepository.findDuplicateGroups(it) }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    val searchHistory: StateFlow<List<String>> = musicRepo.searchHistoryFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    val importJobs: StateFlow<List<ImportJob>> = importManager.jobsFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _libraryTab = MutableStateFlow(DesktopLibraryFilterTab.SONGS)
    val libraryTab: StateFlow<DesktopLibraryFilterTab> = _libraryTab.asStateFlow()

    private val _sortOption = MutableStateFlow(SortOption.DATE_ADDED)
    val sortOption: StateFlow<SortOption> = _sortOption.asStateFlow()

    private val _sortAscending = MutableStateFlow(false)
    val sortAscending: StateFlow<Boolean> = _sortAscending.asStateFlow()

    private val _libraryFilterQuery = MutableStateFlow("")
    val libraryFilterQuery: StateFlow<String> = _libraryFilterQuery.asStateFlow()

    val sortedLibraryTracks: StateFlow<List<Track>> = combine(
        allTracks,
        _libraryFilterQuery,
        _sortOption,
        _sortAscending,
        _libraryTab
    ) { tracks, query, sort, asc, tab ->
        DesktopMusicRepository.filterAndSort(
            tracks = tracks,
            query = query,
            sortOption = sort,
            ascending = asc,
            favoritesOnly = (tab == DesktopLibraryFilterTab.FAVORITES)
        )
    }.flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    val dailyMixes: StateFlow<List<SmartMix>> = combine(allTracks, favoriteTracks) { all, favs ->
        SpotifyMixGenerator.buildDailyMixes(all, favs)
    }.flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _spotifyPreview = MutableStateFlow<SpotifyLinkMetadata?>(null)
    val spotifyPreview: StateFlow<SpotifyLinkMetadata?> = _spotifyPreview.asStateFlow()

    private val _spotifyPreviewError = MutableStateFlow<String?>(null)
    val spotifyPreviewError: StateFlow<String?> = _spotifyPreviewError.asStateFlow()

    private val _isLookingUpLink = MutableStateFlow(false)
    val isLookingUpLink: StateFlow<Boolean> = _isLookingUpLink.asStateFlow()

    private val _onlineEngine = MutableStateFlow(OnlineSearchEngine.SPOTIFY)
    val onlineEngine: StateFlow<OnlineSearchEngine> = _onlineEngine.asStateFlow()

    private val _onlineResults = MutableStateFlow<List<OnlineSearchResult>>(emptyList())
    val onlineResults: StateFlow<List<OnlineSearchResult>> = _onlineResults.asStateFlow()

    private val _isSearchingOnline = MutableStateFlow(false)
    val isSearchingOnline: StateFlow<Boolean> = _isSearchingOnline.asStateFlow()

    private val _onlineSearchError = MutableStateFlow<String?>(null)
    val onlineSearchError: StateFlow<String?> = _onlineSearchError.asStateFlow()

    private val _embeddedPlayerState = MutableStateFlow<EmbeddedPlayerState?>(null)
    val embeddedPlayerState: StateFlow<EmbeddedPlayerState?> = _embeddedPlayerState.asStateFlow()

    val activeDownloads: StateFlow<Map<String, ActiveDownloadInfo>> = GrowingDownloadRegistry.activeDownloads
    val ytDlpRuntimeInfo: StateFlow<YtDlpRuntimeInfo> = container.mediaRuntime.runtimeInfo

    private val _onlineSearchStatus = MutableStateFlow<String?>(null)
    val onlineSearchStatus: StateFlow<String?> = _onlineSearchStatus.asStateFlow()

    private val _ytDlpUpdateStatus = MutableStateFlow<String?>(null)
    val ytDlpUpdateStatus: StateFlow<String?> = _ytDlpUpdateStatus.asStateFlow()

    private var onlineSearchJob: Job? = null
    private var lastSharedDeepLinkRaw: String? = null

    init {
        playback.initialize()
        scope.launch { container.mediaRuntime.ensureFfmpegReady() }
        scope.launch {
            playback.playbackState
                .distinctUntilChangedBy { state ->
                    state.currentTrack?.let { t ->
                        "${t.id}|${t.title}|${t.artist}|${t.album}|${t.durationMs}|${t.sourceUrl.orEmpty()}"
                    }
                }
                .collectLatest { state ->
                    lyricsRepository.onActiveTrackChanged(state.currentTrack)
                }
        }
        scope.launch {
            combine(playback.playbackState, settings) { pb, st ->
                val share = st.shareListeningActivity && pb.isPlaying && pb.currentTrack != null
                Triple(
                    if (share) pb.currentTrack?.title else null,
                    if (share) pb.currentTrack?.artist else null,
                    share
                )
            }
                .distinctUntilChanged()
                .collectLatest { (title, artist, isPlaying) ->
                    socialManager.updateListeningStatus(title, artist, isPlaying)
                }
        }
    }

    private fun findMatchingLibraryTrack(title: String, artist: String, sourceUrl: String?): Track? =
        SpoopifyLinkCodec.findMatchingLibraryTrack(allTracks.value, title, artist, sourceUrl)

    private fun buildOnlineTrack(
        result: OnlineSearchResult,
        existing: Track? = null,
        isFavorite: Boolean = existing?.isFavorite ?: false
    ): Track {
        if (existing != null && existing.isLocalAudioReady(GrowingDownloadRegistry.getSessionForTrack(existing.id) != null)) {
            return if (existing.isFavorite == isFavorite) existing else existing.copy(isFavorite = isFavorite)
        }
        val sourceUrl = result.sourcePageUrl?.takeIf { it.isNotBlank() } ?: result.streamUrl
        return Track(
            id = existing?.id ?: UUID.randomUUID().toString(),
            title = result.title,
            artist = result.artist,
            album = result.album.ifBlank { existing?.album ?: result.sourceEngine.displayName },
            durationMs = if (result.durationMs > 0L) result.durationMs else (existing?.durationMs ?: 0L),
            filePath = existing?.filePath?.ifBlank { "" } ?: "",
            artworkPath = existing?.artworkPath ?: result.artworkUrl,
            mimeType = result.mimeHint.orEmpty().ifBlank { existing?.mimeType.orEmpty() },
            sourceUrl = sourceUrl,
            isFavorite = isFavorite,
            dateAdded = existing?.dateAdded ?: System.currentTimeMillis(),
            playCount = existing?.playCount ?: 0,
            downloadStatus = existing?.downloadStatus ?: DownloadStatus.NONE
        )
    }

    // --- Library & Search ---
    fun setLibraryTab(tab: DesktopLibraryFilterTab) { _libraryTab.value = tab }
    fun cycleSortOption() { _sortOption.value = _sortOption.value.next() }
    fun setSortOption(option: SortOption) { _sortOption.value = option }
    fun toggleSortDirection() { _sortAscending.value = !_sortAscending.value }
    fun setLibraryFilterQuery(q: String) { _libraryFilterQuery.value = q }
    fun setSearchQuery(q: String) { _searchQuery.value = q }
    fun saveSearchHistory(query: String) { scope.launch(Dispatchers.IO) { musicRepo.addSearchQuery(query) } }
    fun removeSearchHistory(query: String) { scope.launch(Dispatchers.IO) { musicRepo.removeSearchQuery(query) } }
    fun clearSearchHistory() { scope.launch(Dispatchers.IO) { musicRepo.clearSearchHistory() } }

    // --- Playback ---
    fun playTrack(track: Track, contextTracks: List<Track>? = null, sourceLabel: String = "Library") {
        if (jamManager.isJamActive()) {
            jamManager.playTrackInJam(track)
        } else {
            playback.playTrack(track, contextTracks, sourceLabel)
        }
    }

    fun playTracks(tracks: List<Track>, shuffle: Boolean, sourceLabel: String = "Library") {
        if (jamManager.isJamActive() && tracks.isNotEmpty()) {
            jamManager.playTrackInJam(tracks.first())
            if (tracks.size > 1) jamManager.addTracksToQueue(tracks.drop(1), sourceLabel)
        } else {
            playback.playTracks(tracks, shuffle, sourceLabel)
        }
    }

    fun playMix(mix: SmartMix) {
        if (mix.tracks.isEmpty()) return
        if (jamManager.isJamActive()) {
            jamManager.playTrackInJam(mix.tracks.first())
            if (mix.tracks.size > 1) jamManager.addTracksToQueue(mix.tracks.drop(1), mix.title)
        } else {
            playback.playTracks(mix.tracks, shuffle = false, sourceLabel = mix.title)
        }
    }

    fun startSongRadio(seed: Track) {
        val localRadio = SpotifyMixGenerator.buildSongRadioQueue(seed, allTracks.value)
        val radioLabel = "${seed.title} Radio"
        if (jamManager.isJamActive()) {
            jamManager.playTrackInJam(localRadio.first())
            if (localRadio.size > 1) jamManager.addTracksToQueue(localRadio.drop(1), radioLabel)
            return
        }
        playback.playTracks(localRadio, shuffle = false, sourceLabel = radioLabel)
        if (localRadio.size < 10 && networkStatus.value.isConnected && seed.artist.isNotBlank()) {
            scope.launch {
                val res = importManager.onlineSearchService.search(
                    query = "${seed.artist} ${seed.genre}".trim(),
                    engine = OnlineSearchEngine.SPOTIFY,
                    limit = 6
                )
                res.onSuccess { results ->
                    val existingKeys = localRadio.map { "${it.title.lowercase()}|${it.artist.lowercase()}" }.toSet()
                    val extras = results
                        .asSequence()
                        .filter { it.isPlayable }
                        .filter { "${it.title.lowercase()}|${it.artist.lowercase()}" !in existingKeys }
                        .take(4)
                        .map { item ->
                            val su = item.sourcePageUrl?.takeIf { it.isNotBlank() } ?: item.streamUrl
                            buildOnlineTrack(item, findMatchingLibraryTrack(item.title, item.artist, su))
                        }
                        .toList()
                    if (extras.isNotEmpty()) playback.addToQueue(extras)
                }
            }
        }
    }

    fun playPlaylist(playlist: Playlist, tracks: List<Track>, shuffle: Boolean, startIndex: Int = 0) {
        if (jamManager.isJamActive() && tracks.isNotEmpty()) {
            val idx = startIndex.coerceIn(0, tracks.lastIndex)
            val ordered = if (shuffle) tracks.shuffled() else tracks.drop(idx) + tracks.take(idx)
            jamManager.playTrackInJam(ordered.first())
            if (ordered.size > 1) jamManager.addTracksToQueue(ordered.drop(1), "\"${playlist.name}\"")
        } else {
            playback.playPlaylist(playlist, tracks, shuffle, startIndex)
        }
    }

    fun addPlaylistToQueue(playlist: Playlist, onEmpty: (() -> Unit)? = null) {
        scope.launch {
            val tracks = withContext(Dispatchers.IO) { playlistRepo.getPlaylistTracks(playlist.id) }
            if (tracks.isEmpty()) onEmpty?.invoke() else playback.addToQueue(tracks)
        }
    }

    fun addPlaylistToJamQueue(playlist: Playlist, onEmpty: (() -> Unit)? = null) {
        scope.launch {
            val tracks = withContext(Dispatchers.IO) { playlistRepo.getPlaylistTracks(playlist.id) }
            if (tracks.isEmpty()) onEmpty?.invoke() else jamManager.addTracksToQueue(tracks, "\"${playlist.name}\"")
        }
    }

    fun playNext(track: Track) {
        if (jamManager.isJamActive()) jamManager.addTrackToQueue(track) else playback.playNext(track)
    }

    fun addToQueue(track: Track) {
        if (jamManager.isJamActive()) jamManager.addTrackToQueue(track) else playback.addToQueue(track)
    }

    fun addToQueue(tracks: List<Track>) = playback.addToQueue(tracks)
    fun jumpToQueueIndex(index: Int) = playback.jumpToQueueIndex(index)
    fun moveQueueItem(from: Int, to: Int) = playback.moveQueueItem(from, to)
    fun removeQueueItem(index: Int) = playback.removeQueueItem(index)
    fun clearQueue() = playback.clearQueue()
    fun togglePlayPause() = playback.togglePlayPause()
    fun seekTo(posMs: Long) = playback.seekTo(posMs)
    fun tapLyricLine(timeMs: Long) = playback.seekToAndPlay(timeMs)
    fun setLyricsScreenVisible(visible: Boolean) {
        lyricsRepository.setLyricsScreenVisible(visible)
        playback.setHighFrequencyProgress(visible)
    }
    fun retryLyrics() = lyricsRepository.retryCurrentTrack()
    fun adjustLyricsOffset(deltaMs: Long) = lyricsRepository.adjustTimingOffset(deltaMs)
    fun resetLyricsOffset() = lyricsRepository.resetTimingOffset()
    fun skipNext() = playback.skipNext()
    fun skipPrevious() = playback.skipPrevious()
    fun toggleShuffle() = playback.toggleShuffle()
    fun cycleRepeatMode() = playback.cycleRepeatMode()
    fun setPlaybackSpeed(speed: Float) = playback.setPlaybackSpeed(speed)
    fun startSleepTimer(minutes: Int?) = playback.startSleepTimer(minutes)
    fun clearPlaybackError() = playback.clearError()

    // --- Tracks & Playlists ---
    fun toggleFavorite(track: Track) {
        scope.launch(Dispatchers.IO) { musicRepo.toggleFavorite(track.id, track.isFavorite) }
    }

    fun updateTrackMetadata(trackId: String, title: String, artist: String, album: String, genre: String, trackNumber: Int) {
        scope.launch(Dispatchers.IO) { musicRepo.updateMetadata(trackId, title, artist, album, genre, trackNumber) }
    }

    fun deleteTrack(track: Track) { scope.launch(Dispatchers.IO) { musicRepo.deleteTrack(track) } }
    fun deleteTracks(tracks: List<Track>) { scope.launch(Dispatchers.IO) { musicRepo.deleteTracks(tracks) } }
    fun observePlaylistTracks(playlistId: String): Flow<List<Track>> = playlistRepo.observePlaylistTracks(playlistId)
    fun createPlaylist(name: String, description: String = "", initialTracks: List<Track> = emptyList()) {
        scope.launch(Dispatchers.IO) { playlistRepo.createPlaylist(name, description, initialTracks) }
    }
    fun renamePlaylist(playlistId: String, name: String, description: String = "") {
        scope.launch(Dispatchers.IO) { playlistRepo.renamePlaylist(playlistId, name, description) }
    }
    fun deletePlaylist(playlistId: String) { scope.launch(Dispatchers.IO) { playlistRepo.deletePlaylist(playlistId) } }
    fun duplicatePlaylist(playlistId: String) { scope.launch(Dispatchers.IO) { playlistRepo.duplicatePlaylist(playlistId) } }
    fun addTrackToPlaylist(playlistId: String, track: Track) { scope.launch(Dispatchers.IO) { playlistRepo.addTrackToPlaylist(playlistId, track) } }
    fun removeTrackFromPlaylist(playlistId: String, trackId: String) { scope.launch(Dispatchers.IO) { playlistRepo.removeTrackFromPlaylist(playlistId, trackId) } }
    fun moveTrackInPlaylist(playlistId: String, fromIndex: Int, toIndex: Int) { scope.launch(Dispatchers.IO) { playlistRepo.moveTrackInPlaylist(playlistId, fromIndex, toIndex) } }
    fun saveQueueAsPlaylist(name: String) { scope.launch(Dispatchers.IO) { playback.queueManager.saveQueueAsPlaylist(name) } }

    // --- Importing ---
    fun importLocalFiles(files: List<File>) = importManager.importLocalFiles(files)
    fun importLocalFolder(folder: File) = importManager.importLocalFolder(folder)
    fun scanDefaultFolders() = importManager.scanDefaultMusicFolders()
    fun importFromUrl(url: String) = importManager.importFromDirectUrl(url)
    fun cancelImportJob(id: String) = importManager.cancelJob(id)
    fun retryImportJob(job: ImportJob) = importManager.retryJob(job)
    fun removeImportJob(id: String) = importManager.removeJob(id)
    fun clearFinishedImportJobs() = importManager.clearFinishedJobs()

    fun isSpotifyUrl(url: String): Boolean = importManager.externalMetadataResolver.isSpotifyUrl(url)

    fun lookupSpotifyLinkMetadata(url: String) {
        scope.launch {
            _isLookingUpLink.value = true
            _spotifyPreviewError.value = null
            _spotifyPreview.value = null
            importManager.externalMetadataResolver.resolveSpotifyOEmbed(url)
                .onSuccess { _spotifyPreview.value = it }
                .onFailure { _spotifyPreviewError.value = it.message ?: "Lookup failed" }
            _isLookingUpLink.value = false
        }
    }

    fun clearSpotifyPreview() {
        _spotifyPreview.value = null
        _spotifyPreviewError.value = null
    }

    // --- Online Search & Actions ---
    fun setOnlineSearchEngine(engine: OnlineSearchEngine) {
        _onlineEngine.value = engine
        val q = _searchQuery.value.trim()
        if (q.isNotEmpty() && !q.startsWith("http", ignoreCase = true)) {
            searchOnline(q)
        }
    }

    fun searchOnline(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        onlineSearchJob?.cancel()
        onlineSearchJob = scope.launch {
            _isSearchingOnline.value = true
            _onlineSearchError.value = null
            _onlineSearchStatus.value = "Searching..."
            saveSearchHistory(clean)
            val engine = _onlineEngine.value
            val limit = if (container.networkOptimizer.isDataSaverActive(settings.value)) 8 else 15
            importManager.onlineSearchService.search(clean, engine, limit)
                .onSuccess { list ->
                    _onlineResults.value = list
                    _onlineSearchStatus.value = null
                    if (list.isEmpty()) _onlineSearchError.value = "No results found for \"$clean\"."
                }
                .onFailure { err ->
                    _onlineResults.value = emptyList()
                    _onlineSearchStatus.value = null
                    _onlineSearchError.value = err.message ?: "Search failed"
                }
            _isSearchingOnline.value = false
        }
    }

    fun clearOnlineResults() {
        onlineSearchJob?.cancel()
        _onlineResults.value = emptyList()
        _onlineSearchError.value = null
        _onlineSearchStatus.value = null
        _isSearchingOnline.value = false
    }

    fun dismissEmbeddedPlayer() { _embeddedPlayerState.value = null }
    fun cancelActiveDownload(trackId: String) = importManager.cancelTrackOperations(trackId)

    fun updateYtDlpRuntime() {
        scope.launch {
            _ytDlpUpdateStatus.value = "Checking for engine updates..."
            val res = container.mediaRuntime.updateEngine()
            _ytDlpUpdateStatus.value = res.fold(
                onSuccess = { it },
                onFailure = { "Update failed: ${it.message ?: "Unknown error"}" }
            )
        }
    }

    fun playOnlineResult(result: OnlineSearchResult) {
        if (jamManager.isJamActive()) {
            jamManager.playOnlineResultInJam(result)
            return
        }
        val selectedAt = System.currentTimeMillis()
        _embeddedPlayerState.value = null
        importManager.playTrackWithBackgroundDownload(
            result = result,
            playbackController = playback,
            sourceLabel = "Search",
            searchResultSelectedAtMs = selectedAt
        )
    }

    fun downloadOnlineResult(result: OnlineSearchResult, qualityOverride: AudioQualityProfile? = null): Boolean {
        importManager.downloadOnlineResult(result, qualityOverride)
        return true
    }

    fun playNextOnlineResult(result: OnlineSearchResult) {
        if (!result.isPlayable) return
        val su = result.sourcePageUrl?.takeIf { it.isNotBlank() } ?: result.streamUrl
        val tr = buildOnlineTrack(result, findMatchingLibraryTrack(result.title, result.artist, su))
        if (jamManager.isJamActive()) jamManager.addTrackToQueue(tr) else playback.playNext(tr)
    }

    fun queueOnlineResult(result: OnlineSearchResult) {
        if (jamManager.isJamActive()) {
            jamManager.addOnlineResultToQueue(result)
            return
        }
        val su = result.sourcePageUrl?.takeIf { it.isNotBlank() } ?: result.streamUrl
        playback.addToQueue(buildOnlineTrack(result, findMatchingLibraryTrack(result.title, result.artist, su)))
    }

    fun toggleFavoriteOnlineResult(result: OnlineSearchResult): Boolean {
        val su = result.sourcePageUrl?.takeIf { it.isNotBlank() } ?: result.streamUrl
        val existing = findMatchingLibraryTrack(result.title, result.artist, su)
        return if (existing != null) {
            scope.launch(Dispatchers.IO) { musicRepo.toggleFavorite(existing.id, existing.isFavorite) }
            !existing.isFavorite
        } else {
            val stub = buildOnlineTrack(result, existing = null, isFavorite = true)
            scope.launch(Dispatchers.IO) { musicRepo.insertTrack(stub) }
            true
        }
    }

    fun createPlaylistAndAddOnlineResult(playlistName: String, result: OnlineSearchResult) {
        scope.launch(Dispatchers.IO) {
            val created = playlistRepo.createPlaylist(playlistName)
            downloadAndAddOnlineResultToPlaylist(result, created.id)
        }
    }

    fun downloadAndAddOnlineResultToPlaylist(result: OnlineSearchResult, playlistId: String) {
        val su = result.sourcePageUrl?.takeIf { it.isNotBlank() } ?: result.streamUrl
        val existing = findMatchingLibraryTrack(result.title, result.artist, su)
        if (existing != null && existing.isLocalAudioReady(GrowingDownloadRegistry.getSessionForTrack(existing.id) != null)) {
            addTrackToPlaylist(playlistId, existing)
        } else {
            importManager.downloadOnlineResult(result) { saved ->
                scope.launch(Dispatchers.IO) { playlistRepo.addTrackToPlaylist(playlistId, saved) }
            }
        }
    }

    fun transcodeTrack(track: Track, targetQuality: AudioQualityProfile) = importManager.transcodeExistingTrack(track, targetQuality)

    // --- Settings & Effects ---
    fun setAudioQuality(profile: AudioQualityProfile) = scope.launch { settingsRepo.setAudioQuality(profile) }
    fun setDataSaverEnabled(enabled: Boolean) = scope.launch { settingsRepo.setDataSaverEnabled(enabled) }
    fun setAutoDataSaverOnMobile(enabled: Boolean) = scope.launch { settingsRepo.setAutoDataSaverOnMobile(enabled) }
    fun setWifiOnlyArtwork(enabled: Boolean) = scope.launch { settingsRepo.setWifiOnlyArtwork(enabled) }
    fun resetNetworkUsageStats() = container.networkOptimizer.resetUsageStats()
    fun clearHttpCache(): Long {
        val before = container.paths.directorySizeBytes(container.paths.httpCacheDir) +
            container.artworkManager.getCacheSizeBytes()
        container.networkOptimizer.clearHttpCache()
        container.artworkManager.clearCache()
        return before
    }
    fun saveProviderApiKeys(yt: String, spId: String, spSecret: String, scId: String, jmId: String) =
        scope.launch { settingsRepo.saveProviderApiKeys(yt, spId, spSecret, scId, jmId) }
    fun setDarkMode(enabled: Boolean) = scope.launch { settingsRepo.setDarkMode(enabled) }
    fun setShareListeningActivity(enabled: Boolean) = scope.launch { settingsRepo.setShareListeningActivity(enabled) }
    fun selectThemePreset(preset: SpoopifyThemePreset) = scope.launch { settingsRepo.setThemePreset(preset) }
    fun updateCustomTheme(config: CustomThemeConfig, activate: Boolean = true) =
        scope.launch { settingsRepo.setCustomTheme(config, selectPreset = activate) }
    fun resetCustomTheme() = scope.launch { settingsRepo.resetCustomTheme() }
    fun setAutoplayEnabled(enabled: Boolean) = scope.launch { settingsRepo.setAutoplayEnabled(enabled) }
    fun setAutoplaySource(source: AutoplaySource) = scope.launch { settingsRepo.setAutoplaySource(source) }
    fun setCrossfadeSeconds(sec: Int) = scope.launch { settingsRepo.setCrossfadeSeconds(sec) }
    fun setGaplessPlayback(enabled: Boolean) = scope.launch { settingsRepo.setGaplessPlayback(enabled) }
    fun setVolumeNormalization(enabled: Boolean) = scope.launch { settingsRepo.setVolumeNormalization(enabled) }
    fun setRestoreQueueOnStart(enabled: Boolean) = scope.launch { settingsRepo.setRestoreQueueOnStart(enabled) }
    fun setEqualizerEnabled(enabled: Boolean) = scope.launch { settingsRepo.setEqualizerEnabled(enabled) }
    fun setBassBoostStrength(strength: Int) = scope.launch { settingsRepo.setBassBoostStrength(strength) }

    fun selectEqualizerPreset(index: Int) {
        val levels = effectsManager.usePreset(index)
        scope.launch { settingsRepo.setEqualizerPreset(index, levels) }
    }

    fun setEqualizerBand(bandIndex: Int, levelMb: Int) {
        val levels = effectsManager.setBandLevel(bandIndex, levelMb)
        if (levels.isNotEmpty()) scope.launch { settingsRepo.setEqualizerBandLevels(levels) }
    }

    fun getStorageStats(): Pair<Long, Long> =
        importManager.getTracksStorageBytes() to container.artworkManager.getCacheSizeBytes()

    // --- Sharing & Deep Links ---
    fun shareTrack(track: Track) {
        scope.launch { _shareSheetEvents.emit(shareRepository.publishSongShare(track)) }
    }

    fun shareOnlineResult(result: OnlineSearchResult) {
        scope.launch { _shareSheetEvents.emit(shareRepository.publishOnlineResultShare(result)) }
    }

    fun sharePlaylist(playlist: Playlist) {
        scope.launch {
            val tracks = playlistRepo.getPlaylistTracks(playlist.id)
            _shareSheetEvents.emit(shareRepository.publishPlaylistShare(playlist, tracks))
        }
    }

    fun openShareTrackToFriends(track: Track) = openFriendSharePicker(FriendShareTarget.SongTrack(track))
    fun openShareOnlineResultToFriends(result: OnlineSearchResult) = openFriendSharePicker(FriendShareTarget.OnlineSong(result))
    fun openShareSharedSongToFriends(song: SharedSongPayload) = openFriendSharePicker(FriendShareTarget.SharedSong(song))
    fun openSharePlaylistToFriends(playlist: Playlist) = openFriendSharePicker(FriendShareTarget.LocalPlaylist(playlist))
    fun openShareSharedPlaylistToFriends(playlist: SharedPlaylistPayload) = openFriendSharePicker(FriendShareTarget.SharedPlaylist(playlist))
    fun openShareJamInviteToFriends() {
        val state = jamManager.jamState.value
        val room = state.activeRoom ?: return
        openFriendSharePicker(FriendShareTarget.JamInvite(room, state.activeRoomPasscode))
    }

    private fun openFriendSharePicker(target: FriendShareTarget) {
        _friendShareTarget.value = target
        _sendingFriendShareUserId.value = null
        socialManager.refreshAll()
    }

    fun dismissFriendSharePicker() {
        _friendShareTarget.value = null
        _sendingFriendShareUserId.value = null
    }

    fun sendFriendShare(friend: FriendSummary, note: String = "") {
        val target = _friendShareTarget.value ?: return
        if (_sendingFriendShareUserId.value != null) return
        scope.launch {
            _sendingFriendShareUserId.value = friend.friendUserId
            try {
                val published = publishFriendShareTarget(target)
                val body = SpoopifyLinkCodec.buildChatShareMessage(published.shareMessage, published.shareUrl, note)
                socialManager.sendMessageToFriend(friend, body).fold(
                    onSuccess = {
                        _friendShareTarget.value = null
                        _friendShareEvents.emit("Shared \"${target.displayTitle}\" to @${friend.username}")
                    },
                    onFailure = { err ->
                        _friendShareEvents.emit(err.message ?: "Failed to share to @${friend.username}")
                    }
                )
            } catch (t: Throwable) {
                _friendShareEvents.emit(t.message ?: "Unable to share with @${friend.username}")
            } finally {
                _sendingFriendShareUserId.value = null
            }
        }
    }

    private suspend fun publishFriendShareTarget(target: FriendShareTarget): SharePublishResult = when (target) {
        is FriendShareTarget.SongTrack -> shareRepository.publishSongShare(target.track)
        is FriendShareTarget.OnlineSong -> shareRepository.publishOnlineResultShare(target.result)
        is FriendShareTarget.SharedSong -> SharePublishResult(
            shareId = target.song.shareId,
            shareUrl = SpoopifyLinkCodec.buildSongShareUrl(target.song.shareId),
            shareTitle = "${target.song.title} - ${target.song.artist}",
            shareMessage = SpoopifyLinkCodec.buildSongShareMessage(target.song.title, target.song.artist, target.song.shareId),
            syncedRemotely = true
        )
        is FriendShareTarget.LocalPlaylist -> {
            val tracks = playlistRepo.getPlaylistTracks(target.playlist.id)
            shareRepository.publishPlaylistShare(target.playlist, tracks)
        }
        is FriendShareTarget.SharedPlaylist -> SharePublishResult(
            shareId = target.playlist.shareId,
            shareUrl = SpoopifyLinkCodec.buildPlaylistShareUrl(target.playlist.shareId),
            shareTitle = target.playlist.name,
            shareMessage = SpoopifyLinkCodec.buildPlaylistShareMessage(target.playlist.name, target.playlist.trackCount, target.playlist.shareId),
            syncedRemotely = true
        )
        is FriendShareTarget.JamInvite -> {
            val pass = target.passcode?.trim()?.takeIf { it.isNotEmpty() && target.room.hasPasscode }
            SharePublishResult(
                shareId = target.room.roomCode,
                shareUrl = JamPlaybackSyncCalculator.buildInviteWebLink(target.room.roomCode, pass),
                shareTitle = "Join my Spoopify Jam: ${target.room.roomName}",
                shareMessage = JamPlaybackSyncCalculator.buildShareInviteText(target.room, pass),
                syncedRemotely = true
            )
        }
    }

    private fun findMatchingLocalTrack(title: String, artist: String, sourceUrl: String?): Track? {
        val list = allTracks.value
        if (!sourceUrl.isNullOrBlank()) {
            list.firstOrNull { it.sourceUrl.equals(sourceUrl, true) && it.isLocalAudioReady(false) }?.let { return it }
        }
        return list.firstOrNull {
            it.title.equals(title, true) && it.artist.equals(artist, true) && it.isLocalAudioReady(false)
        }
    }

    private suspend fun resolveSharedSongToOnlineResult(song: SharedSongPayload): OnlineSearchResult? {
        song.toOnlineSearchResult()?.let { return it }
        return importManager.onlineSearchService.search(song.resolveQuery, OnlineSearchEngine.SPOTIFY, limit = 1)
            .getOrNull()?.firstOrNull()
    }

    private suspend fun resolveSharedSongToTrack(song: SharedSongPayload): Track {
        findMatchingLocalTrack(song.title, song.artist, song.sourceUrl)?.let { return it }
        val existing = findMatchingLibraryTrack(song.title, song.artist, song.sourceUrl)
        if (!song.sourceUrl.isNullOrBlank()) return song.toPlayableTrack(existing)
        val searched = resolveSharedSongToOnlineResult(song)
        return if (searched != null) {
            song.toPlayableTrack(existing).copy(
                sourceUrl = searched.sourcePageUrl?.takeIf { it.isNotBlank() } ?: searched.streamUrl,
                artworkPath = existing?.artworkPath ?: song.artworkUrl ?: searched.artworkUrl,
                durationMs = if (song.durationMs > 0L) song.durationMs else searched.durationMs
            )
        } else song.toPlayableTrack(existing)
    }

    fun playSharedSong(song: SharedSongPayload) {
        if (jamManager.isJamActive()) {
            val local = findMatchingLocalTrack(song.title, song.artist, song.sourceUrl)
            if (local != null) jamManager.playTrackInJam(local)
            else song.toOnlineSearchResult()?.let { jamManager.playOnlineResultInJam(it) }
                ?: jamManager.playTrackInJam(song.toPlayableTrack(null))
            return
        }
        scope.launch {
            val playable = resolveSharedSongToTrack(song)
            importManager.playTrackWithBackgroundDownload(playable, playback, sourceLabel = "Shared Song")
        }
    }

    fun playNextSharedSong(song: SharedSongPayload) {
        scope.launch {
            val tr = resolveSharedSongToTrack(song)
            if (jamManager.isJamActive()) jamManager.addTrackToQueue(tr) else playback.playNext(tr)
        }
    }

    fun queueSharedSong(song: SharedSongPayload) {
        scope.launch {
            val tr = resolveSharedSongToTrack(song)
            if (jamManager.isJamActive()) jamManager.addTrackToQueue(tr) else playback.addToQueue(tr)
        }
    }

    fun toggleFavoriteSharedSong(song: SharedSongPayload): Boolean {
        val existing = findMatchingLibraryTrack(song.title, song.artist, song.sourceUrl)
        if (existing != null) {
            scope.launch(Dispatchers.IO) { musicRepo.toggleFavorite(existing.id, existing.isFavorite) }
            return !existing.isFavorite
        }
        scope.launch(Dispatchers.IO) {
            musicRepo.insertTrack(resolveSharedSongToTrack(song).copy(isFavorite = true))
        }
        return true
    }

    fun downloadSharedSong(song: SharedSongPayload) {
        scope.launch {
            resolveSharedSongToOnlineResult(song)?.let { importManager.downloadOnlineResult(it) }
        }
    }

    fun addSharedSongToPlaylist(song: SharedSongPayload, playlistId: String) {
        scope.launch(Dispatchers.IO) {
            val local = findMatchingLocalTrack(song.title, song.artist, song.sourceUrl)
            if (local != null && local.isLocalAudioReady(false)) {
                playlistRepo.addTrackToPlaylist(playlistId, local)
                return@launch
            }
            resolveSharedSongToOnlineResult(song)?.let { downloadAndAddOnlineResultToPlaylist(it, playlistId) }
        }
    }

    fun createPlaylistAndAddSharedSong(playlistName: String, song: SharedSongPayload) {
        scope.launch(Dispatchers.IO) {
            val created = playlistRepo.createPlaylist(playlistName)
            addSharedSongToPlaylist(song, created.id)
        }
    }

    fun shareSharedSongLink(song: SharedSongPayload) {
        scope.launch {
            _shareSheetEvents.emit(
                SharePublishResult(
                    shareId = song.shareId,
                    shareUrl = SpoopifyLinkCodec.buildSongShareUrl(song.shareId),
                    shareTitle = "${song.title} - ${song.artist}",
                    shareMessage = SpoopifyLinkCodec.buildSongShareMessage(song.title, song.artist, song.shareId),
                    syncedRemotely = true
                )
            )
        }
    }

    fun shareSharedPlaylistLink(playlist: SharedPlaylistPayload) {
        scope.launch {
            _shareSheetEvents.emit(
                SharePublishResult(
                    shareId = playlist.shareId,
                    shareUrl = SpoopifyLinkCodec.buildPlaylistShareUrl(playlist.shareId),
                    shareTitle = playlist.name,
                    shareMessage = SpoopifyLinkCodec.buildPlaylistShareMessage(playlist.name, playlist.tracks.size, playlist.shareId),
                    syncedRemotely = true
                )
            )
        }
    }

    private fun SharedPlaylistTrackItem.toSharedSongPayload(playlist: SharedPlaylistPayload): SharedSongPayload =
        SharedSongPayload(
            shareId = "${playlist.shareId}_$position",
            title = title,
            artist = artist,
            album = album.ifBlank { playlist.name },
            durationMs = durationMs,
            artworkUrl = artworkUrl ?: playlist.artworkUrl,
            resolveQuery = resolveQuery,
            sourceUrl = sourceUrl
        )

    fun playNextSharedPlaylistTrack(playlist: SharedPlaylistPayload, item: SharedPlaylistTrackItem) =
        playNextSharedSong(item.toSharedSongPayload(playlist))
    fun queueSharedPlaylistTrack(playlist: SharedPlaylistPayload, item: SharedPlaylistTrackItem) =
        queueSharedSong(item.toSharedSongPayload(playlist))
    fun toggleFavoriteSharedPlaylistTrack(playlist: SharedPlaylistPayload, item: SharedPlaylistTrackItem): Boolean =
        toggleFavoriteSharedSong(item.toSharedSongPayload(playlist))
    fun addSharedPlaylistTrackToPlaylist(playlist: SharedPlaylistPayload, item: SharedPlaylistTrackItem, targetPlaylistId: String) =
        addSharedSongToPlaylist(item.toSharedSongPayload(playlist), targetPlaylistId)
    fun createPlaylistAndAddSharedPlaylistTrack(playlistName: String, playlist: SharedPlaylistPayload, item: SharedPlaylistTrackItem) =
        createPlaylistAndAddSharedSong(playlistName, item.toSharedSongPayload(playlist))
    fun downloadSharedPlaylistTrack(playlist: SharedPlaylistPayload, item: SharedPlaylistTrackItem) =
        downloadSharedSong(item.toSharedSongPayload(playlist))

    fun retrySharedContent() {
        val err = _sharedContentState.value as? SharedContentUiState.Error
        val id = err?.shareId
        if (!id.isNullOrBlank()) {
            when (err.kind) {
                "song" -> fetchSharedSongById(id)
                "playlist" -> fetchSharedPlaylistById(id)
            }
        } else {
            lastSharedDeepLinkRaw?.let { handleIncomingDeepLink(it) }
        }
    }

    private fun fetchSharedSongById(shareId: String) {
        _sharedContentState.value = SharedContentUiState.Loading("song", shareId)
        scope.launch {
            _sharedContentState.value = shareRepository.fetchSharedSong(shareId).fold(
                onSuccess = { SharedContentUiState.SongReady(it) },
                onFailure = { SharedContentUiState.Error("song", it.message ?: "Unable to load shared song", shareId) }
            )
        }
    }

    private fun fetchSharedPlaylistById(shareId: String) {
        _openSharedPlaylistRequested.value = true
        _sharedContentState.value = SharedContentUiState.Loading("playlist", shareId)
        scope.launch {
            _sharedContentState.value = shareRepository.fetchSharedPlaylist(shareId).fold(
                onSuccess = { SharedContentUiState.PlaylistReady(it) },
                onFailure = { SharedContentUiState.Error("playlist", it.message ?: "Unable to load shared playlist", shareId) }
            )
        }
    }

    fun playSharedPlaylist(playlist: SharedPlaylistPayload, shuffle: Boolean, startIndex: Int = 0) {
        val tracks = playlist.tracks.map { it.toPlayableTrack(playlist.shareId, findMatchingLocalTrack(it.title, it.artist, it.sourceUrl)) }
        if (tracks.isEmpty()) return
        val pl = Playlist(
            id = "shared_${playlist.shareId}",
            name = playlist.name,
            description = playlist.description,
            artworkPath = playlist.artworkUrl,
            trackCount = tracks.size,
            totalDurationMs = playlist.totalDurationMs
        )
        playback.playPlaylist(pl, tracks, shuffle = shuffle, startIndex = startIndex.coerceIn(0, tracks.lastIndex))
    }

    fun saveSharedPlaylistToLibrary(playlist: SharedPlaylistPayload) {
        scope.launch(Dispatchers.IO) {
            val created = playlistRepo.createPlaylist(playlist.name, playlist.description)
            playlist.tracks.forEach { item ->
                val local = findMatchingLocalTrack(item.title, item.artist, item.sourceUrl)
                if (local != null && local.isLocalAudioReady(false)) {
                    playlistRepo.addTrackToPlaylist(created.id, local)
                } else {
                    val online = OnlineSearchResult(
                        id = "spl_${playlist.shareId}_${item.position}",
                        title = item.title,
                        artist = item.artist,
                        album = item.album.ifBlank { playlist.name },
                        durationMs = item.durationMs,
                        streamUrl = item.sourceUrl ?: item.resolveQuery,
                        artworkUrl = item.artworkUrl,
                        sourceEngine = OnlineSearchEngine.SPOTIFY,
                        sourcePageUrl = item.sourceUrl,
                        matchedSourceLabel = "Spoopify Share"
                    )
                    if (!item.sourceUrl.isNullOrBlank()) {
                        importManager.downloadOnlineResult(online) { saved ->
                            scope.launch(Dispatchers.IO) { playlistRepo.addTrackToPlaylist(created.id, saved) }
                        }
                    } else {
                        val match = importManager.onlineSearchService.search(item.resolveQuery, OnlineSearchEngine.SPOTIFY, 1)
                            .getOrNull()?.firstOrNull()
                        if (match != null) {
                            importManager.downloadOnlineResult(match) { saved ->
                                scope.launch(Dispatchers.IO) { playlistRepo.addTrackToPlaylist(created.id, saved) }
                            }
                        }
                    }
                }
            }
        }
    }

    fun consumeOpenSharedPlaylist() { _openSharedPlaylistRequested.value = false }
    fun dismissSharedContent() { _sharedContentState.value = SharedContentUiState.Idle }

    // --- Deep Links & Auth ---
    fun handleIncomingDeepLink(rawData: String?) {
        val raw = rawData?.trim().orEmpty()
        if (raw.isEmpty()) return
        when (val parsed = SpoopifyLinkCodec.parseDeepLink(raw)) {
            is SpoopifyDeepLink.AuthCallback -> {
                _navigateToJamsRequested.value = true
                jamManager.handleAuthCallbackUri(parsed.rawUri)
            }
            is SpoopifyDeepLink.SharedSong -> {
                lastSharedDeepLinkRaw = raw
                fetchSharedSongById(parsed.shareId)
            }
            is SpoopifyDeepLink.SharedPlaylist -> {
                lastSharedDeepLinkRaw = raw
                fetchSharedPlaylistById(parsed.shareId)
            }
            is SpoopifyDeepLink.JamInvite -> {
                _pendingInviteCode.value = parsed.roomCode
                _pendingInvitePasscode.value = parsed.passcode
                _navigateToJamsRequested.value = true
            }
            null -> Unit
        }
    }

    fun consumeNavigateToJams() { _navigateToJamsRequested.value = false }
    fun consumePendingInviteCode() {
        _pendingInviteCode.value = null
        _pendingInvitePasscode.value = null
    }

    fun signInJam(email: String, password: String) = jamManager.signIn(email, password)
    fun signUpJam(email: String, password: String, username: String) = jamManager.signUp(email, password, username)
    fun resendJamConfirmation(email: String) = jamManager.resendConfirmation(email)
    fun verifyJamEmailInput(email: String, codeOrUrl: String) = jamManager.verifyEmailInput(email, codeOrUrl)
    fun cancelJamEmailConfirmation() = jamManager.cancelEmailConfirmation()
    fun updateJamDisplayName(name: String) = jamManager.updateDisplayName(name)
    fun signOutJam() = jamManager.signOut()

    // --- Friends & Chat ---
    fun refreshSocial() = socialManager.refreshAll()
    fun claimUsername(username: String, onSuccess: (() -> Unit)? = null) = socialManager.claimUsername(username, onSuccess)
    fun searchSocialUsers(query: String) = socialManager.searchUsers(query)
    fun sendFriendRequest(username: String) = socialManager.sendFriendRequest(username)
    fun respondFriendRequest(requestId: String, accept: Boolean) = socialManager.respondFriendRequest(requestId, accept)
    fun cancelFriendRequest(requestId: String) = socialManager.cancelFriendRequest(requestId)
    fun removeFriend(friend: FriendSummary) = socialManager.removeFriend(friend)
    fun openDirectChat(friend: FriendSummary) {
        container.notificationManager.activeDirectChatUserId = friend.friendUserId
        socialManager.openDirectChat(friend)
    }
    fun consumeNavigateToFriends() { _navigateToFriendsRequested.value = false }
    fun closeDirectChat() {
        container.notificationManager.activeDirectChatUserId = null
        socialManager.closeDirectChat()
    }
    fun sendDirectMessage(body: String) = socialManager.sendDirectMessage(body)
    fun sendDirectImageFile(file: File, caption: String = "") {
        scope.launch {
            val encoded = withContext(Dispatchers.IO) {
                container.artworkManager.compressChatImageBytes(file)
            }
            if (encoded == null) {
                socialManager.reportError("Unable to read selected image")
                _friendShareEvents.emit("Unable to read selected image")
                return@launch
            }
            socialManager.sendDirectImageMessage(encoded, "image/jpeg", caption)
        }
    }
    fun clearSocialNotices() = socialManager.clearNotices()

    // --- Jam Controls ---
    fun refreshPublicJams() = jamManager.refreshPublicRooms()
    fun createJam(
        roomName: String,
        displayName: String,
        isPrivate: Boolean,
        maxParticipants: Int,
        passcode: String?,
        allowGuestAddQueue: Boolean,
        allowGuestVoteSkip: Boolean,
        allowGuestPlaybackControl: Boolean,
        skipVoteThreshold: Float
    ) = jamManager.createJam(
        roomName = roomName,
        displayName = displayName,
        isPrivate = isPrivate,
        maxParticipants = maxParticipants,
        passcode = passcode,
        allowGuestAddQueue = allowGuestAddQueue,
        allowGuestVoteSkip = allowGuestVoteSkip,
        allowGuestPlaybackControl = allowGuestPlaybackControl,
        skipVoteThreshold = skipVoteThreshold
    )

    fun startJamFromPlaylist(
        playlist: Playlist,
        roomName: String,
        displayName: String,
        isPrivate: Boolean,
        maxParticipants: Int,
        passcode: String?,
        allowGuestAddQueue: Boolean,
        allowGuestVoteSkip: Boolean,
        allowGuestPlaybackControl: Boolean,
        skipVoteThreshold: Float
    ) {
        scope.launch {
            val tracks = withContext(Dispatchers.IO) { playlistRepo.getPlaylistTracks(playlist.id) }
            _navigateToJamsRequested.value = true
            jamManager.createJam(
                roomName = roomName,
                displayName = displayName,
                isPrivate = isPrivate,
                maxParticipants = maxParticipants,
                passcode = passcode,
                allowGuestAddQueue = allowGuestAddQueue,
                allowGuestVoteSkip = allowGuestVoteSkip,
                allowGuestPlaybackControl = allowGuestPlaybackControl,
                skipVoteThreshold = skipVoteThreshold,
                initialTrack = tracks.firstOrNull(),
                initialPlaylistTracks = tracks
            )
        }
    }

    fun joinJam(codeOrLink: String, displayName: String, passcode: String? = null) =
        jamManager.joinJam(codeOrLink, displayName, passcode)
    fun removeRecentJam(roomCode: String) = jamManager.removeRecentRoom(roomCode)
    fun leaveJam() = jamManager.leaveJam()
    fun endJam() = jamManager.endJam()
    fun syncJamNow() = jamManager.syncNow()
    fun playJamQueueItemNow(item: JamQueueItem) = jamManager.playQueueItemNow(item)
    fun addJamQueueTrack(track: Track) = jamManager.addTrackToQueue(track)
    fun addJamQueueOnline(result: OnlineSearchResult) = jamManager.addOnlineResultToQueue(result)
    fun playJamTrackNow(track: Track) = jamManager.playTrackInJam(track)
    fun playJamOnlineNow(result: OnlineSearchResult) = jamManager.playOnlineResultInJam(result)
    fun removeJamQueueItem(item: JamQueueItem) = jamManager.removeQueueItem(item)
    fun moveJamQueueItem(from: Int, to: Int) = jamManager.moveQueueItem(from, to)
    fun clearJamQueue() = jamManager.clearQueue()
    fun toggleJamSkipVote() = jamManager.toggleSkipVote()
    fun kickJamParticipant(p: JamParticipant) = jamManager.kickParticipant(p)
    fun transferJamHost(p: JamParticipant) = jamManager.transferHost(p)
    fun updateJamRoomSettings(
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
    ) = jamManager.updateRoomSettings(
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
    fun sendJamReaction(emoji: String) = jamManager.sendReaction(emoji)
    fun sendJamChat(text: String) = jamManager.sendChatMessage(text)
    fun clearJamMessages() = jamManager.clearMessages()

    fun release() {
        scope.cancel()
        container.release()
    }
}
