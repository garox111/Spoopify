package com.spoopify.music.desktop.data

import com.spoopify.music.data.network.NetworkStatus
import com.spoopify.music.data.network.NetworkUsageSnapshot
import com.spoopify.music.data.prefs.LocalTrackCatalog
import com.spoopify.music.data.prefs.UserSettings
import com.spoopify.music.domain.model.AlbumSummary
import com.spoopify.music.domain.model.ArtistSummary
import com.spoopify.music.domain.model.AutoplaySource
import com.spoopify.music.domain.model.DownloadStatus
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.RepeatMode
import com.spoopify.music.domain.model.SortOption
import com.spoopify.music.domain.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.Source
import okio.buffer
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class DesktopMusicRepository(
    private val db: DesktopDatabase
) : LocalTrackCatalog {
    override val allTracksFlow: Flow<List<Track>> = db.observeAllTracks()
    val favoriteTracksFlow: Flow<List<Track>> = db.observeFavoriteTracks()
    fun observeRecentlyPlayed(limit: Int = 12): Flow<List<Track>> = db.observeRecentlyPlayed(limit)
    fun observeRecentlyAdded(limit: Int = 12): Flow<List<Track>> = db.observeRecentlyAdded(limit)
    val searchHistoryFlow: Flow<List<String>> = db.observeSearchHistory(12)

    suspend fun getAllTracks(): List<Track> = db.getAllTracks()
    suspend fun getTrackById(id: String): Track? = db.getTrackById(id)
    suspend fun findBySourceUrl(sourceUrl: String): Track? = db.findBySourceUrl(sourceUrl)

    suspend fun findDuplicate(
        fileHash: String,
        filePath: String,
        title: String,
        artist: String,
        durationMs: Long,
        sourceUrl: String = ""
    ): Track? {
        if (fileHash.isNotBlank()) db.findByFileHash(fileHash)?.let { return it }
        if (sourceUrl.isNotBlank()) db.findBySourceUrl(sourceUrl)?.let { return it }
        if (filePath.isNotBlank()) db.findByFilePath(filePath)?.let { return it }
        if (title.isNotBlank() && durationMs > 0) {
            db.findPotentialDuplicate(title, artist, durationMs)?.let { return it }
        }
        return null
    }

    suspend fun insertTrack(track: Track) = db.upsertTrack(track)
    suspend fun toggleFavorite(trackId: String, currentFavorite: Boolean) = db.setFavorite(trackId, !currentFavorite)
    suspend fun recordTrackPlayed(trackId: String) = db.recordPlayed(trackId, System.currentTimeMillis())

    suspend fun updateMetadata(
        trackId: String,
        title: String,
        artist: String,
        album: String,
        genre: String,
        trackNumber: Int
    ) = db.updateMetadata(
        id = trackId,
        title = title.trim().ifBlank { "Unknown Title" },
        artist = artist.trim().ifBlank { "Unknown Artist" },
        album = album.trim().ifBlank { "Single" },
        genre = genre.trim(),
        trackNumber = trackNumber.coerceAtLeast(0)
    )

    suspend fun deleteTrack(track: Track, deleteInternalAudioFile: Boolean = true) {
        db.deleteTrackById(track.id)
        if (deleteInternalAudioFile && track.filePath.startsWith("/")) {
            val f = File(track.filePath)
            if (f.exists() && f.absolutePath.contains("spoopify_tracks")) {
                runCatching { f.delete() }
            }
        }
        track.artworkPath?.let { art ->
            val f = File(art)
            if (f.exists() && f.absolutePath.contains("spoopify_artwork")) {
                runCatching { f.delete() }
            }
        }
    }

    suspend fun deleteTracks(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        db.deleteTracksByIds(tracks.map { it.id })
        tracks.forEach { t ->
            if (t.filePath.startsWith("/")) {
                val f = File(t.filePath)
                if (f.exists() && f.absolutePath.contains("spoopify_tracks")) {
                    runCatching { f.delete() }
                }
            }
        }
    }

    suspend fun addSearchQuery(query: String) {
        val clean = query.trim()
        if (clean.isNotEmpty()) {
            db.upsertSearchHistory(clean, System.currentTimeMillis())
        }
    }

    suspend fun removeSearchQuery(query: String) = db.deleteSearchHistory(query)
    suspend fun clearSearchHistory() = db.clearSearchHistory()

    companion object {
        fun filterAndSort(
            tracks: List<Track>,
            query: String,
            sortOption: SortOption,
            ascending: Boolean,
            favoritesOnly: Boolean = false
        ): List<Track> {
            val q = query.trim().lowercase()
            val filtered = tracks.filter { t ->
                (!favoritesOnly || t.isFavorite) &&
                    (q.isEmpty() ||
                        t.title.lowercase().contains(q) ||
                        t.artist.lowercase().contains(q) ||
                        t.album.lowercase().contains(q) ||
                        t.genre.lowercase().contains(q))
            }
            val comparator: Comparator<Track> = when (sortOption) {
                SortOption.TITLE -> compareBy { it.title.lowercase() }
                SortOption.ARTIST -> compareBy<Track> { it.artist.lowercase() }.thenBy { it.title.lowercase() }
                SortOption.ALBUM -> compareBy<Track> { it.album.lowercase() }.thenBy { it.trackNumber }
                SortOption.DURATION -> compareBy { it.durationMs }
                SortOption.DATE_ADDED -> compareBy { it.dateAdded }
                SortOption.PLAY_COUNT -> compareBy { it.playCount }
            }
            val finalComp = if (ascending) comparator else comparator.reversed()
            return filtered.sortedWith(finalComp)
        }

        fun buildAlbums(tracks: List<Track>): List<AlbumSummary> = tracks
            .groupBy { it.album.ifBlank { "Single" } }
            .map { (albumName, albumTracks) ->
                AlbumSummary(
                    name = albumName,
                    artist = albumTracks.firstOrNull()?.displayAlbumArtist ?: "Unknown Artist",
                    trackCount = albumTracks.size,
                    totalDurationMs = albumTracks.sumOf { it.durationMs },
                    artworkPath = albumTracks.firstNotNullOfOrNull { it.artworkPath }
                )
            }
            .sortedBy { it.name.lowercase() }

        fun buildArtists(tracks: List<Track>): List<ArtistSummary> = tracks
            .groupBy { it.artist.ifBlank { "Unknown Artist" } }
            .map { (artistName, artistTracks) ->
                ArtistSummary(
                    name = artistName,
                    trackCount = artistTracks.size,
                    albumCount = artistTracks.map { it.album.lowercase() }.distinct().size,
                    artworkPath = artistTracks.firstNotNullOfOrNull { it.artworkPath }
                )
            }
            .sortedBy { it.name.lowercase() }

        fun findDuplicateGroups(tracks: List<Track>): List<List<Track>> {
            val byHash = tracks.filter { it.fileHash.isNotBlank() }
                .groupBy { it.fileHash }.values.filter { it.size > 1 }
            if (byHash.isNotEmpty()) return byHash
            return tracks.groupBy { "${it.title.trim().lowercase()}|${it.artist.trim().lowercase()}" }
                .values.filter { it.size > 1 }
        }
    }
}

class DesktopPlaylistRepository(private val db: DesktopDatabase) {
    val playlistsFlow: Flow<List<Playlist>> = db.observePlaylists()
    fun observePlaylistTracks(playlistId: String): Flow<List<Track>> = db.observeTracksForPlaylist(playlistId)
    suspend fun getPlaylistTracks(playlistId: String): List<Track> = db.getTracksForPlaylist(playlistId)
    suspend fun getPlaylist(id: String): Playlist? = db.getPlaylistById(id)

    suspend fun createPlaylist(
        name: String,
        description: String = "",
        initialTracks: List<Track> = emptyList()
    ): Playlist {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val art = initialTracks.firstNotNullOfOrNull { it.artworkPath }
        val playlist = Playlist(
            id = id,
            name = name.trim().ifBlank { "New Playlist" },
            description = description.trim(),
            artworkPath = art,
            trackCount = initialTracks.size,
            totalDurationMs = initialTracks.sumOf { it.durationMs },
            createdDate = now,
            updatedDate = now
        )
        db.createPlaylistWithTracks(playlist, initialTracks)
        return playlist
    }

    suspend fun renamePlaylist(playlistId: String, name: String, description: String = "") =
        db.renamePlaylist(playlistId, name.trim().ifBlank { "Untitled Playlist" }, description.trim(), System.currentTimeMillis())

    suspend fun deletePlaylist(playlistId: String) = db.deletePlaylist(playlistId)

    suspend fun duplicatePlaylist(playlistId: String): Playlist? {
        val source = getPlaylist(playlistId) ?: return null
        val tracks = getPlaylistTracks(playlistId)
        return createPlaylist("${source.name} (Copy)", source.description, tracks)
    }

    suspend fun addTrackToPlaylist(playlistId: String, track: Track) =
        db.addTrackToPlaylist(playlistId, track, System.currentTimeMillis())

    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) =
        db.removeTrackFromPlaylist(playlistId, trackId, System.currentTimeMillis())

    suspend fun moveTrackInPlaylist(playlistId: String, fromIndex: Int, toIndex: Int) =
        db.moveTrackInPlaylist(playlistId, fromIndex, toIndex, System.currentTimeMillis())
}

class DesktopNetworkOptimizer(paths: DesktopPaths) {
    private val httpBytes = AtomicLong(0L)
    private val mediaBytes = AtomicLong(0L)
    private val cacheHits = AtomicLong(0L)
    private val savedBytes = AtomicLong(0L)

    private val _networkStatus = MutableStateFlow(NetworkStatus(isConnected = true, isMetered = false, isWifiOrUnmetered = true))
    val networkStatus: StateFlow<NetworkStatus> = _networkStatus.asStateFlow()

    private val _usageStats = MutableStateFlow(NetworkUsageSnapshot())
    val usageStats: StateFlow<NetworkUsageSnapshot> = _usageStats.asStateFlow()

    val httpCacheDir: File = paths.httpCacheDir

    val sharedOkHttpClient: OkHttpClient by lazy {
        val countingInterceptor = Interceptor { chain ->
            val response = chain.proceed(chain.request())
            if (response.networkResponse == null && response.cacheResponse != null) {
                val cachedLen = response.body?.contentLength()?.coerceAtLeast(0L) ?: 0L
                recordCacheHit(cachedLen)
                return@Interceptor response
            }
            val body = response.body ?: return@Interceptor response
            response.newBuilder()
                .body(CountingBody(body) { delta -> recordHttpBytes(delta) })
                .build()
        }
        OkHttpClient.Builder()
            .cache(Cache(httpCacheDir, 25L * 1024L * 1024L))
            .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .retryOnConnectionFailure(true)
            .addNetworkInterceptor(countingInterceptor)
            .addInterceptor { chain ->
                val resp = chain.proceed(chain.request())
                if (resp.networkResponse == null && resp.cacheResponse != null) {
                    val cachedLen = resp.body?.contentLength()?.coerceAtLeast(0L) ?: 0L
                    recordCacheHit(cachedLen)
                }
                resp
            }
            .build()
    }

    fun isDataSaverActive(settings: UserSettings): Boolean = settings.dataSaverEnabled

    fun effectiveStreamBitrateKbps(settings: UserSettings): Int {
        if (isDataSaverActive(settings)) return 96
        val bps = settings.audioQuality.bitrateBps
        return if (bps > 0) (bps / 1000).coerceAtLeast(8) else 192
    }

    fun shouldLoadRemoteArtwork(settings: UserSettings): Boolean = true

    fun refreshConnectivityStatus() {
        _networkStatus.value = NetworkStatus(isConnected = true, isMetered = false, isWifiOrUnmetered = true)
    }

    fun recordCacheHit(bytesSaved: Long = 0L) {
        cacheHits.incrementAndGet()
        if (bytesSaved > 0L) savedBytes.addAndGet(bytesSaved)
        emitStats()
    }

    fun recordMediaBytes(delta: Long) {
        if (delta > 0L) {
            mediaBytes.addAndGet(delta)
            emitStats()
        }
    }

    private fun recordHttpBytes(delta: Long) {
        if (delta > 0L) {
            httpBytes.addAndGet(delta)
            emitStats()
        }
    }

    fun resetUsageStats() {
        httpBytes.set(0L)
        mediaBytes.set(0L)
        cacheHits.set(0L)
        savedBytes.set(0L)
        emitStats()
    }

    fun clearHttpCache() {
        runCatching { sharedOkHttpClient.cache?.evictAll() }
    }

    private fun emitStats() {
        _usageStats.value = NetworkUsageSnapshot(
            httpBytesReceived = httpBytes.get(),
            mediaBytesDownloaded = mediaBytes.get(),
            cacheHitsCount = cacheHits.get(),
            estimatedBytesSaved = savedBytes.get()
        )
    }

    private class CountingBody(
        private val delegate: ResponseBody,
        private val onBytes: (Long) -> Unit
    ) : ResponseBody() {
        private var buffered: BufferedSource? = null
        override fun contentType() = delegate.contentType()
        override fun contentLength() = delegate.contentLength()
        override fun source(): BufferedSource {
            if (buffered == null) buffered = wrapped(delegate.source()).buffer()
            return buffered!!
        }
        private fun wrapped(src: Source): Source = object : ForwardingSource(src) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                val n = super.read(sink, byteCount)
                if (n > 0L) onBytes(n)
                return n
            }
        }
    }
}
