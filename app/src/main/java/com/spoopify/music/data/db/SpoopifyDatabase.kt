package com.spoopify.music.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.spoopify.music.data.db.dao.ImportJobDao
import com.spoopify.music.data.db.dao.PlaylistDao
import com.spoopify.music.data.db.dao.QueueDao
import com.spoopify.music.data.db.dao.SearchHistoryDao
import com.spoopify.music.data.db.dao.TrackDao
import com.spoopify.music.data.db.entities.ImportJobEntity
import com.spoopify.music.data.db.entities.PlaylistEntity
import com.spoopify.music.data.db.entities.PlaylistTrackEntity
import com.spoopify.music.data.db.entities.QueueItemEntity
import com.spoopify.music.data.db.entities.SearchHistoryEntity
import com.spoopify.music.data.db.entities.TrackEntity

@Database(
    entities = [
        TrackEntity::class,
        PlaylistEntity::class,
        PlaylistTrackEntity::class,
        QueueItemEntity::class,
        SearchHistoryEntity::class,
        ImportJobEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class SpoopifyDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun queueDao(): QueueDao
    abstract fun searchHistoryDao(): SearchHistoryDao
    abstract fun importJobDao(): ImportJobDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN downloadStatus TEXT NOT NULL DEFAULT 'COMPLETED'")
            }
        }

        fun build(context: Context): SpoopifyDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                SpoopifyDatabase::class.java,
                "spoopify.db"
            )
                .addMigrations(MIGRATION_1_2)
                .fallbackToDestructiveMigration()
                .build()
        }
    }
}
