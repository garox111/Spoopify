package com.spoopify.music.data.repository

import com.spoopify.music.data.db.dao.PlaylistDao
import com.spoopify.music.data.db.entities.PlaylistEntity
import com.spoopify.music.data.db.entities.PlaylistTrackEntity
import com.spoopify.music.data.db.entities.TrackEntity
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.Track
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

class PlaylistRepository(private val playlistDao: PlaylistDao) {

    val playlistsFlow: Flow<List<Playlist>> = playlistDao.observePlaylistsWithStats()
        .map { rows ->
            rows.map { r ->
                Playlist(
                    id = r.id,
                    name = r.name,
                    description = r.description,
                    artworkPath = r.artworkPath,
                    trackCount = r.trackCount,
                    totalDurationMs = r.totalDurationMs,
                    createdDate = r.createdDate,
                    updatedDate = r.updatedDate
                )
            }
        }

    fun observePlaylistTracks(playlistId: String): Flow<List<Track>> =
        playlistDao.observeTracksForPlaylist(playlistId).map { list -> list.map { it.toDomain() } }

    suspend fun getPlaylistTracks(playlistId: String): List<Track> =
        playlistDao.getTracksForPlaylist(playlistId).map { it.toDomain() }

    suspend fun getPlaylist(id: String): Playlist? {
        val entity = playlistDao.getPlaylistById(id) ?: return null
        val tracks = playlistDao.getTracksForPlaylist(id)
        return Playlist(
            id = entity.id,
            name = entity.name,
            description = entity.description,
            artworkPath = entity.artworkPath ?: tracks.firstOrNull { it.artworkPath != null }?.artworkPath,
            trackCount = tracks.size,
            totalDurationMs = tracks.sumOf { it.durationMs },
            createdDate = entity.createdDate,
            updatedDate = entity.updatedDate
        )
    }

    suspend fun createPlaylist(name: String, description: String = "", initialTracks: List<Track> = emptyList()): Playlist {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val art = initialTracks.firstNotNullOfOrNull { it.artworkPath }
        val entity = PlaylistEntity(
            id = id,
            name = name.trim().ifBlank { "New Playlist" },
            description = description.trim(),
            artworkPath = art,
            createdDate = now,
            updatedDate = now
        )
        val entries = initialTracks.mapIndexed { idx, track ->
            PlaylistTrackEntity(playlistId = id, trackId = track.id, position = idx)
        }
        val trackEntities = initialTracks.map { TrackEntity.fromDomain(it) }
        playlistDao.createPlaylistWithTracks(entity, trackEntities, entries)
        return Playlist(
            id = id,
            name = entity.name,
            description = entity.description,
            artworkPath = art,
            trackCount = initialTracks.size,
            totalDurationMs = initialTracks.sumOf { it.durationMs },
            createdDate = now,
            updatedDate = now
        )
    }

    suspend fun renamePlaylist(playlistId: String, name: String, description: String = "") {
        playlistDao.updatePlaylistDetails(
            id = playlistId,
            name = name.trim().ifBlank { "Untitled Playlist" },
            description = description.trim(),
            updatedDate = System.currentTimeMillis()
        )
    }

    suspend fun deletePlaylist(playlistId: String) {
        playlistDao.deletePlaylist(playlistId)
    }

    suspend fun duplicatePlaylist(playlistId: String): Playlist? {
        val source = playlistDao.getPlaylistById(playlistId) ?: return null
        val tracks = getPlaylistTracks(playlistId)
        return createPlaylist("${source.name} (Copy)", source.description, tracks)
    }

    suspend fun addTrackToPlaylist(playlistId: String, track: Track) {
        playlistDao.addTrackToPlaylistAtomic(
            playlistId = playlistId,
            trackEntity = TrackEntity.fromDomain(track),
            artworkPath = track.artworkPath,
            now = System.currentTimeMillis()
        )
    }

    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        playlistDao.removeTrackFromPlaylistAtomic(
            playlistId = playlistId,
            trackId = trackId,
            now = System.currentTimeMillis()
        )
    }

    suspend fun moveTrackInPlaylist(playlistId: String, fromIndex: Int, toIndex: Int) {
        playlistDao.moveTrackInPlaylistAtomic(
            playlistId = playlistId,
            fromIndex = fromIndex,
            toIndex = toIndex,
            now = System.currentTimeMillis()
        )
    }
}
