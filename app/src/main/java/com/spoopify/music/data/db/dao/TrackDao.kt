package com.spoopify.music.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import com.spoopify.music.data.db.entities.TrackEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackDao {
    @Query("SELECT * FROM tracks ORDER BY dateAdded DESC")
    fun observeAllTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY dateAdded DESC")
    suspend fun getAllTracks(): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE isFavorite = 1 ORDER BY title COLLATE NOCASE ASC")
    fun observeFavoriteTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE lastPlayed > 0 ORDER BY lastPlayed DESC LIMIT :limit")
    fun observeRecentlyPlayed(limit: Int): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY dateAdded DESC LIMIT :limit")
    fun observeRecentlyAdded(limit: Int): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE id = :id LIMIT 1")
    suspend fun getTrackById(id: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE fileHash = :hash AND fileHash != '' LIMIT 1")
    suspend fun findByFileHash(hash: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE filePath = :filePath LIMIT 1")
    suspend fun findByFilePath(filePath: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE sourceUrl = :sourceUrl AND sourceUrl != '' LIMIT 1")
    suspend fun findBySourceUrl(sourceUrl: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE title = :title AND artist = :artist AND ABS(durationMs - :durationMs) < 2000 LIMIT 1")
    suspend fun findPotentialDuplicate(title: String, artist: String, durationMs: Long): TrackEntity?

    @Upsert
    suspend fun insert(track: TrackEntity)

    @Upsert
    suspend fun insertAll(tracks: List<TrackEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(tracks: List<TrackEntity>)

    @Update
    suspend fun update(track: TrackEntity)

    @Query("UPDATE tracks SET isFavorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: String, favorite: Boolean)

    @Query("UPDATE tracks SET lastPlayed = :timestamp, playCount = playCount + 1 WHERE id = :id")
    suspend fun recordPlayed(id: String, timestamp: Long)

    @Query("UPDATE tracks SET title = :title, artist = :artist, album = :album, genre = :genre, trackNumber = :trackNumber WHERE id = :id")
    suspend fun updateMetadata(id: String, title: String, artist: String, album: String, genre: String, trackNumber: Int)

    @Query("DELETE FROM tracks WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM tracks WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)
}
