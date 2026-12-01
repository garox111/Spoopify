package com.spoopify.music.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.spoopify.music.data.db.entities.PlaylistEntity
import com.spoopify.music.data.db.entities.PlaylistTrackEntity
import com.spoopify.music.data.db.entities.TrackEntity
import kotlinx.coroutines.flow.Flow

data class PlaylistWithCountRow(
    val id: String,
    val name: String,
    val description: String,
    val artworkPath: String?,
    val createdDate: Long,
    val updatedDate: Long,
    val trackCount: Int,
    val totalDurationMs: Long
)

@Dao
interface PlaylistDao {
    @Query("""
        SELECT p.id, p.name, p.description, p.artworkPath, p.createdDate, p.updatedDate,
               COUNT(pt.trackId) AS trackCount,
               COALESCE(SUM(t.durationMs), 0) AS totalDurationMs
        FROM playlists p
        LEFT JOIN playlist_tracks pt ON p.id = pt.playlistId
        LEFT JOIN tracks t ON pt.trackId = t.id
        GROUP BY p.id
        ORDER BY p.updatedDate DESC
    """)
    fun observePlaylistsWithStats(): Flow<List<PlaylistWithCountRow>>

    @Query("SELECT * FROM playlists WHERE id = :id LIMIT 1")
    suspend fun getPlaylistById(id: String): PlaylistEntity?

    @Query("""
        SELECT t.* FROM tracks t
        INNER JOIN playlist_tracks pt ON t.id = pt.trackId
        WHERE pt.playlistId = :playlistId
        ORDER BY pt.position ASC
    """)
    fun observeTracksForPlaylist(playlistId: String): Flow<List<TrackEntity>>

    @Query("""
        SELECT t.* FROM tracks t
        INNER JOIN playlist_tracks pt ON t.id = pt.trackId
        WHERE pt.playlistId = :playlistId
        ORDER BY pt.position ASC
    """)
    suspend fun getTracksForPlaylist(playlistId: String): List<TrackEntity>

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY position ASC")
    suspend fun getPlaylistTrackEntries(playlistId: String): List<PlaylistTrackEntity>

    @Query("SELECT COALESCE(MAX(position), -1) FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun getMaxPosition(playlistId: String): Int

    @Upsert
    suspend fun insertPlaylist(playlist: PlaylistEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTracksIgnore(tracks: List<TrackEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylistTracks(entries: List<PlaylistTrackEntity>)

    @Query("UPDATE playlists SET name = :name, description = :description, updatedDate = :updatedDate WHERE id = :id")
    suspend fun updatePlaylistDetails(id: String, name: String, description: String, updatedDate: Long)

    @Query("UPDATE playlists SET artworkPath = :artworkPath, updatedDate = :updatedDate WHERE id = :id")
    suspend fun updatePlaylistArtwork(id: String, artworkPath: String?, updatedDate: Long)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun clearPlaylistTracks(playlistId: String)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylist(id: String)

    @Transaction
    suspend fun replacePlaylistTracks(playlistId: String, trackIds: List<String>, now: Long) {
        clearPlaylistTracks(playlistId)
        val entries = trackIds.mapIndexed { index, trackId ->
            PlaylistTrackEntity(playlistId = playlistId, trackId = trackId, position = index)
        }
        if (entries.isNotEmpty()) {
            insertPlaylistTracks(entries)
        }
        val existing = getPlaylistById(playlistId)
        if (existing != null) {
            updatePlaylistDetails(playlistId, existing.name, existing.description, now)
        }
    }

    @Transaction
    suspend fun createPlaylistWithTracks(
        playlist: PlaylistEntity,
        missingTracks: List<TrackEntity>,
        entries: List<PlaylistTrackEntity>
    ) {
        if (missingTracks.isNotEmpty()) {
            insertTracksIgnore(missingTracks)
        }
        insertPlaylist(playlist)
        if (entries.isNotEmpty()) {
            insertPlaylistTracks(entries)
        }
    }

    @Transaction
    suspend fun addTrackToPlaylistAtomic(
        playlistId: String,
        trackEntity: TrackEntity,
        artworkPath: String?,
        now: Long
    ) {
        insertTracksIgnore(listOf(trackEntity))
        val existing = getPlaylistTrackEntries(playlistId)
        if (existing.any { it.trackId == trackEntity.id }) return
        val nextPos = (existing.maxOfOrNull { it.position } ?: -1) + 1
        insertPlaylistTracks(
            listOf(PlaylistTrackEntity(playlistId = playlistId, trackId = trackEntity.id, position = nextPos))
        )
        val playlist = getPlaylistById(playlistId) ?: return
        if (playlist.artworkPath == null && artworkPath != null) {
            updatePlaylistArtwork(playlistId, artworkPath, now)
        } else {
            updatePlaylistDetails(playlistId, playlist.name, playlist.description, now)
        }
    }

    @Transaction
    suspend fun removeTrackFromPlaylistAtomic(playlistId: String, trackId: String, now: Long) {
        removeTrackFromPlaylist(playlistId, trackId)
        val remaining = getPlaylistTrackEntries(playlistId).map { it.trackId }
        replacePlaylistTracks(playlistId, remaining, now)
    }

    @Transaction
    suspend fun moveTrackInPlaylistAtomic(playlistId: String, fromIndex: Int, toIndex: Int, now: Long) {
        val current = getPlaylistTrackEntries(playlistId).map { it.trackId }.toMutableList()
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) return
        val moved = current.removeAt(fromIndex)
        current.add(toIndex, moved)
        replacePlaylistTracks(playlistId, current, now)
    }
}
