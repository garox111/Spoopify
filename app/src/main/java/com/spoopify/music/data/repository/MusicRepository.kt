package com.spoopify.music.data.repository

import com.spoopify.music.data.db.dao.SearchHistoryDao
import com.spoopify.music.data.db.dao.TrackDao
import com.spoopify.music.data.db.entities.SearchHistoryEntity
import com.spoopify.music.data.db.entities.TrackEntity
import com.spoopify.music.data.prefs.LocalTrackCatalog
import com.spoopify.music.domain.model.AlbumSummary
import com.spoopify.music.domain.model.ArtistSummary
import com.spoopify.music.domain.model.SortOption
import com.spoopify.music.domain.model.Track
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File

class MusicRepository(
    private val trackDao: TrackDao,
    private val searchHistoryDao: SearchHistoryDao
) : LocalTrackCatalog {
    override val allTracksFlow: Flow<List<Track>> = trackDao.observeAllTracks()
        .map { list -> list.map { it.toDomain() } }

    val favoriteTracksFlow: Flow<List<Track>> = trackDao.observeFavoriteTracks()
        .map { list -> list.map { it.toDomain() } }

    fun observeRecentlyPlayed(limit: Int = 12): Flow<List<Track>> =
        trackDao.observeRecentlyPlayed(limit).map { list -> list.map { it.toDomain() } }

    fun observeRecentlyAdded(limit: Int = 12): Flow<List<Track>> =
        trackDao.observeRecentlyAdded(limit).map { list -> list.map { it.toDomain() } }

    val searchHistoryFlow: Flow<List<String>> = searchHistoryDao.observeHistory(12)
        .map { list -> list.map { it.query } }

    suspend fun getAllTracks(): List<Track> = trackDao.getAllTracks().map { it.toDomain() }

    suspend fun getTrackById(id: String): Track? = trackDao.getTrackById(id)?.toDomain()

    suspend fun findBySourceUrl(sourceUrl: String): Track? {
        if (sourceUrl.isBlank()) return null
        return trackDao.findBySourceUrl(sourceUrl)?.toDomain()
    }

    suspend fun findDuplicate(fileHash: String, filePath: String, title: String, artist: String, durationMs: Long, sourceUrl: String = ""): Track? {
        if (fileHash.isNotBlank()) {
            trackDao.findByFileHash(fileHash)?.let { return it.toDomain() }
        }
        if (sourceUrl.isNotBlank()) {
            trackDao.findBySourceUrl(sourceUrl)?.let { return it.toDomain() }
        }
        if (filePath.isNotBlank()) {
            trackDao.findByFilePath(filePath)?.let { return it.toDomain() }
        }
        if (title.isNotBlank() && durationMs > 0) {
            trackDao.findPotentialDuplicate(title, artist, durationMs)?.let { return it.toDomain() }
        }
        return null
    }

    suspend fun insertTrack(track: Track) {
        trackDao.insert(TrackEntity.fromDomain(track))
    }

    suspend fun toggleFavorite(trackId: String, currentFavorite: Boolean) {
        trackDao.setFavorite(trackId, !currentFavorite)
    }

    suspend fun recordTrackPlayed(trackId: String) {
        trackDao.recordPlayed(trackId, System.currentTimeMillis())
    }

    suspend fun updateMetadata(
        trackId: String,
        title: String,
        artist: String,
        album: String,
        genre: String,
        trackNumber: Int
    ) {
        trackDao.updateMetadata(
            id = trackId,
            title = title.trim().ifBlank { "Unknown Title" },
            artist = artist.trim().ifBlank { "Unknown Artist" },
            album = album.trim().ifBlank { "Single" },
            genre = genre.trim(),
            trackNumber = trackNumber.coerceAtLeast(0)
        )
    }

    suspend fun deleteTrack(track: Track, deleteInternalAudioFile: Boolean = true) {
        trackDao.deleteById(track.id)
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
        trackDao.deleteByIds(tracks.map { it.id })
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
            searchHistoryDao.upsert(SearchHistoryEntity(clean, System.currentTimeMillis()))
        }
    }

    suspend fun removeSearchQuery(query: String) {
        searchHistoryDao.delete(query)
    }

    suspend fun clearSearchHistory() {
        searchHistoryDao.clearAll()
    }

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

        fun buildAlbums(tracks: List<Track>): List<AlbumSummary> {
            return tracks
                .groupBy { it.album.ifBlank { "Single" } }
                .map { (albumName, albumTracks) ->
                    val primaryArtist = albumTracks.firstOrNull()?.displayAlbumArtist ?: "Unknown Artist"
                    val art = albumTracks.firstNotNullOfOrNull { it.artworkPath }
                    AlbumSummary(
                        name = albumName,
                        artist = primaryArtist,
                        trackCount = albumTracks.size,
                        totalDurationMs = albumTracks.sumOf { it.durationMs },
                        artworkPath = art
                    )
                }
                .sortedBy { it.name.lowercase() }
        }

        fun buildArtists(tracks: List<Track>): List<ArtistSummary> {
            return tracks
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
        }

        fun findDuplicateGroups(tracks: List<Track>): List<List<Track>> {
            val byHash = tracks.filter { it.fileHash.isNotBlank() }
                .groupBy { it.fileHash }
                .values
                .filter { it.size > 1 }
            if (byHash.isNotEmpty()) return byHash

            return tracks.groupBy { "${it.title.trim().lowercase()}|${it.artist.trim().lowercase()}" }
                .values
                .filter { it.size > 1 }
        }
    }
}
