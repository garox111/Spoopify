package com.spoopify.music.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.spoopify.music.data.db.entities.ImportJobEntity
import com.spoopify.music.data.db.entities.QueueItemEntity
import com.spoopify.music.data.db.entities.SearchHistoryEntity
import com.spoopify.music.data.db.entities.TrackEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface QueueDao {
    @Query("""
        SELECT t.* FROM tracks t
        INNER JOIN queue_items q ON t.id = q.trackId
        ORDER BY q.position ASC
    """)
    suspend fun getQueueTracks(): List<TrackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<QueueItemEntity>)

    @Query("DELETE FROM queue_items")
    suspend fun clear()

    @Transaction
    suspend fun replaceQueue(trackIds: List<String>) {
        clear()
        val now = System.currentTimeMillis()
        val items = trackIds.mapIndexed { idx, id ->
            QueueItemEntity(position = idx, trackId = id, addedAt = now)
        }
        if (items.isNotEmpty()) {
            insertAll(items)
        }
    }
}

@Dao
interface SearchHistoryDao {
    @Query("SELECT * FROM search_history ORDER BY timestamp DESC LIMIT :limit")
    fun observeHistory(limit: Int = 12): Flow<List<SearchHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: SearchHistoryEntity)

    @Query("DELETE FROM search_history WHERE query = :query")
    suspend fun delete(query: String)

    @Query("DELETE FROM search_history")
    suspend fun clearAll()
}

@Dao
interface ImportJobDao {
    @Query("SELECT * FROM import_jobs ORDER BY createdAt DESC LIMIT 50")
    fun observeJobs(): Flow<List<ImportJobEntity>>

    @Query("SELECT * FROM import_jobs WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ImportJobEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(job: ImportJobEntity)

    @Query("DELETE FROM import_jobs WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM import_jobs WHERE status IN ('COMPLETED', 'FAILED', 'CANCELLED')")
    suspend fun clearFinished()
}
