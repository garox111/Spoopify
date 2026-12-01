package com.spoopify.music.desktop.data

import com.spoopify.music.domain.model.DownloadStatus
import com.spoopify.music.domain.model.ImportJob
import com.spoopify.music.domain.model.ImportSourceType
import com.spoopify.music.domain.model.ImportStatus
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.Types

/**
 * Native SQLite persistence layer for Spoopify Desktop (`sqlite-jdbc`), mirroring
 * Android's Room schema (`tracks`, `playlists`, `playlist_tracks`, `queue_items`,
 * `search_history`, `import_jobs`) and reactive Flow semantics.
 */
class DesktopDatabase(paths: DesktopPaths) {

    private val dbLock = Any()
    private val connection: Connection = DriverManager.getConnection("jdbc:sqlite:${paths.dbFile.absolutePath}").apply {
        createStatement().use { st ->
            st.execute("PRAGMA foreign_keys = ON;")
            st.execute("PRAGMA journal_mode = WAL;")
        }
        initSchema(this)
    }

    private val tracksRev = MutableStateFlow(0L)
    private val playlistsRev = MutableStateFlow(0L)
    private val historyRev = MutableStateFlow(0L)
    private val importRev = MutableStateFlow(0L)

    fun observeAllTracks(): Flow<List<Track>> = tracksRev.map { getAllTracks() }
    fun observeFavoriteTracks(): Flow<List<Track>> = tracksRev.map { getFavoriteTracks() }
    fun observeRecentlyPlayed(limit: Int = 12): Flow<List<Track>> = tracksRev.map { getRecentlyPlayed(limit) }
    fun observeRecentlyAdded(limit: Int = 12): Flow<List<Track>> = tracksRev.map { getRecentlyAdded(limit) }
    fun observePlaylists(): Flow<List<Playlist>> = playlistsRev.combineRevision(tracksRev) { getPlaylistsWithStats() }
    fun observeTracksForPlaylist(playlistId: String): Flow<List<Track>> =
        playlistsRev.combineRevision(tracksRev) { getTracksForPlaylist(playlistId) }
    fun observeSearchHistory(limit: Int = 12): Flow<List<String>> = historyRev.map { getSearchHistory(limit) }
    fun observeImportJobs(): Flow<List<ImportJob>> = importRev.map { getImportJobs() }

    private fun <T> MutableStateFlow<Long>.combineRevision(other: MutableStateFlow<Long>, loader: suspend () -> T): Flow<T> =
        kotlinx.coroutines.flow.combine(this, other) { _, _ -> loader() }

    suspend fun getAllTracks(): List<Track> = queryTracks("SELECT * FROM tracks ORDER BY dateAdded DESC")
    suspend fun getFavoriteTracks(): List<Track> = queryTracks("SELECT * FROM tracks WHERE isFavorite = 1 ORDER BY title COLLATE NOCASE ASC")
    suspend fun getRecentlyPlayed(limit: Int): List<Track> =
        queryTracks("SELECT * FROM tracks WHERE lastPlayed > 0 ORDER BY lastPlayed DESC LIMIT ?", listOf(limit))
    suspend fun getRecentlyAdded(limit: Int): List<Track> =
        queryTracks("SELECT * FROM tracks ORDER BY dateAdded DESC LIMIT ?", listOf(limit))

    suspend fun getTrackById(id: String): Track? =
        queryTracks("SELECT * FROM tracks WHERE id = ? LIMIT 1", listOf(id)).firstOrNull()

    suspend fun findByFileHash(hash: String): Track? =
        if (hash.isBlank()) null else queryTracks("SELECT * FROM tracks WHERE fileHash = ? AND fileHash != '' LIMIT 1", listOf(hash)).firstOrNull()

    suspend fun findByFilePath(filePath: String): Track? =
        if (filePath.isBlank()) null else queryTracks("SELECT * FROM tracks WHERE filePath = ? LIMIT 1", listOf(filePath)).firstOrNull()

    suspend fun findBySourceUrl(sourceUrl: String): Track? =
        if (sourceUrl.isBlank()) null else queryTracks("SELECT * FROM tracks WHERE sourceUrl = ? AND sourceUrl != '' LIMIT 1", listOf(sourceUrl)).firstOrNull()

    suspend fun findPotentialDuplicate(title: String, artist: String, durationMs: Long): Track? =
        queryTracks(
            "SELECT * FROM tracks WHERE title = ? AND artist = ? AND ABS(durationMs - ?) < 2000 LIMIT 1",
            listOf(title, artist, durationMs)
        ).firstOrNull()

    suspend fun upsertTrack(track: Track) = withDb {
        connection.prepareStatement(
            """
            INSERT INTO tracks (
                id, title, artist, album, albumArtist, genre, trackNumber, durationMs,
                filePath, artworkPath, fileSize, fileHash, mimeType, sourceUrl, isFavorite,
                dateAdded, lastPlayed, playCount, replayGainDb, downloadStatus
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                title = excluded.title,
                artist = excluded.artist,
                album = excluded.album,
                albumArtist = excluded.albumArtist,
                genre = excluded.genre,
                trackNumber = excluded.trackNumber,
                durationMs = excluded.durationMs,
                filePath = excluded.filePath,
                artworkPath = excluded.artworkPath,
                fileSize = excluded.fileSize,
                fileHash = excluded.fileHash,
                mimeType = excluded.mimeType,
                sourceUrl = excluded.sourceUrl,
                isFavorite = excluded.isFavorite,
                dateAdded = excluded.dateAdded,
                lastPlayed = excluded.lastPlayed,
                playCount = excluded.playCount,
                replayGainDb = excluded.replayGainDb,
                downloadStatus = excluded.downloadStatus
            """.trimIndent()
        ).use { ps ->
            bindTrackParams(ps, track)
            ps.executeUpdate()
        }
        tracksRev.value++
    }

    suspend fun insertTrackIgnore(track: Track) = withDb {
        insertTrackIgnoreLocked(track)
        tracksRev.value++
    }

    suspend fun setFavorite(id: String, favorite: Boolean) = withDb {
        connection.prepareStatement("UPDATE tracks SET isFavorite = ? WHERE id = ?").use { ps ->
            ps.setInt(1, if (favorite) 1 else 0)
            ps.setString(2, id)
            ps.executeUpdate()
        }
        tracksRev.value++
    }

    suspend fun recordPlayed(id: String, timestamp: Long) = withDb {
        connection.prepareStatement("UPDATE tracks SET lastPlayed = ?, playCount = playCount + 1 WHERE id = ?").use { ps ->
            ps.setLong(1, timestamp)
            ps.setString(2, id)
            ps.executeUpdate()
        }
        tracksRev.value++
    }

    suspend fun updateMetadata(
        id: String,
        title: String,
        artist: String,
        album: String,
        genre: String,
        trackNumber: Int
    ) = withDb {
        connection.prepareStatement(
            "UPDATE tracks SET title = ?, artist = ?, album = ?, genre = ?, trackNumber = ? WHERE id = ?"
        ).use { ps ->
            ps.setString(1, title)
            ps.setString(2, artist)
            ps.setString(3, album)
            ps.setString(4, genre)
            ps.setInt(5, trackNumber)
            ps.setString(6, id)
            ps.executeUpdate()
        }
        tracksRev.value++
    }

    suspend fun deleteTrackById(id: String) = withDb {
        connection.prepareStatement("DELETE FROM tracks WHERE id = ?").use { ps ->
            ps.setString(1, id)
            ps.executeUpdate()
        }
        tracksRev.value++
        playlistsRev.value++
    }

    suspend fun deleteTracksByIds(ids: List<String>) = withDb {
        if (ids.isEmpty()) return@withDb
        inTransaction {
            connection.prepareStatement("DELETE FROM tracks WHERE id = ?").use { ps ->
                for (id in ids) {
                    ps.setString(1, id)
                    ps.addBatch()
                }
                ps.executeBatch()
            }
        }
        tracksRev.value++
        playlistsRev.value++
    }

    // --- Playlists ---
    suspend fun getPlaylistsWithStats(): List<Playlist> = withDb {
        val list = mutableListOf<Playlist>()
        connection.prepareStatement(
            """
            SELECT p.id, p.name, p.description, p.artworkPath, p.createdDate, p.updatedDate,
                   COUNT(pt.trackId) AS trackCount,
                   COALESCE(SUM(t.durationMs), 0) AS totalDurationMs
            FROM playlists p
            LEFT JOIN playlist_tracks pt ON p.id = pt.playlistId
            LEFT JOIN tracks t ON pt.trackId = t.id
            GROUP BY p.id
            ORDER BY p.updatedDate DESC
            """.trimIndent()
        ).use { ps ->
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    list.add(
                        Playlist(
                            id = rs.getString("id"),
                            name = rs.getString("name"),
                            description = rs.getString("description"),
                            artworkPath = rs.getString("artworkPath"),
                            trackCount = rs.getInt("trackCount"),
                            totalDurationMs = rs.getLong("totalDurationMs"),
                            createdDate = rs.getLong("createdDate"),
                            updatedDate = rs.getLong("updatedDate")
                        )
                    )
                }
            }
        }
        list
    }

    suspend fun getPlaylistById(id: String): Playlist? = withDb {
        getPlaylistsWithStatsLocked().firstOrNull { it.id == id }
    }

    private fun getPlaylistsWithStatsLocked(): List<Playlist> {
        val list = mutableListOf<Playlist>()
        connection.prepareStatement(
            """
            SELECT p.id, p.name, p.description, p.artworkPath, p.createdDate, p.updatedDate,
                   COUNT(pt.trackId) AS trackCount,
                   COALESCE(SUM(t.durationMs), 0) AS totalDurationMs
            FROM playlists p
            LEFT JOIN playlist_tracks pt ON p.id = pt.playlistId
            LEFT JOIN tracks t ON pt.trackId = t.id
            GROUP BY p.id
            ORDER BY p.updatedDate DESC
            """.trimIndent()
        ).use { ps ->
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    list.add(
                        Playlist(
                            id = rs.getString("id"),
                            name = rs.getString("name"),
                            description = rs.getString("description"),
                            artworkPath = rs.getString("artworkPath"),
                            trackCount = rs.getInt("trackCount"),
                            totalDurationMs = rs.getLong("totalDurationMs"),
                            createdDate = rs.getLong("createdDate"),
                            updatedDate = rs.getLong("updatedDate")
                        )
                    )
                }
            }
        }
        return list
    }

    suspend fun getTracksForPlaylist(playlistId: String): List<Track> =
        queryTracks(
            """
            SELECT t.* FROM tracks t
            INNER JOIN playlist_tracks pt ON t.id = pt.trackId
            WHERE pt.playlistId = ?
            ORDER BY pt.position ASC
            """.trimIndent(),
            listOf(playlistId)
        )

    suspend fun createPlaylistWithTracks(playlist: Playlist, tracks: List<Track>) = withDb {
        inTransaction {
            for (t in tracks) {
                insertTrackIgnoreLocked(t)
            }
            connection.prepareStatement(
                "INSERT OR REPLACE INTO playlists (id, name, description, artworkPath, createdDate, updatedDate) VALUES (?, ?, ?, ?, ?, ?)"
            ).use { ps ->
                ps.setString(1, playlist.id)
                ps.setString(2, playlist.name)
                ps.setString(3, playlist.description)
                ps.setString(4, playlist.artworkPath)
                ps.setLong(5, playlist.createdDate)
                ps.setLong(6, playlist.updatedDate)
                ps.executeUpdate()
            }
            connection.prepareStatement(
                "INSERT INTO playlist_tracks (playlistId, trackId, position) VALUES (?, ?, ?)"
            ).use { ps ->
                tracks.forEachIndexed { idx, t ->
                    ps.setString(1, playlist.id)
                    ps.setString(2, t.id)
                    ps.setInt(3, idx)
                    ps.addBatch()
                }
                ps.executeBatch()
            }
        }
        tracksRev.value++
        playlistsRev.value++
    }

    suspend fun renamePlaylist(playlistId: String, name: String, description: String, now: Long) = withDb {
        connection.prepareStatement("UPDATE playlists SET name = ?, description = ?, updatedDate = ? WHERE id = ?").use { ps ->
            ps.setString(1, name)
            ps.setString(2, description)
            ps.setLong(3, now)
            ps.setString(4, playlistId)
            ps.executeUpdate()
        }
        playlistsRev.value++
    }

    suspend fun deletePlaylist(playlistId: String) = withDb {
        connection.prepareStatement("DELETE FROM playlists WHERE id = ?").use { ps ->
            ps.setString(1, playlistId)
            ps.executeUpdate()
        }
        playlistsRev.value++
    }

    suspend fun addTrackToPlaylist(playlistId: String, track: Track, now: Long) = withDb {
        inTransaction {
            insertTrackIgnoreLocked(track)
            val existingIds = getPlaylistTrackIdsLocked(playlistId)
            if (existingIds.contains(track.id)) return@inTransaction
            val nextPos = existingIds.size
            connection.prepareStatement(
                "INSERT INTO playlist_tracks (playlistId, trackId, position) VALUES (?, ?, ?)"
            ).use { ps ->
                ps.setString(1, playlistId)
                ps.setString(2, track.id)
                ps.setInt(3, nextPos)
                ps.executeUpdate()
            }
            val currentArt = connection.prepareStatement("SELECT artworkPath FROM playlists WHERE id = ?").use { ps ->
                ps.setString(1, playlistId)
                ps.executeQuery().use { rs -> if (rs.next()) rs.getString("artworkPath") else null }
            }
            if (currentArt == null && track.artworkPath != null) {
                connection.prepareStatement("UPDATE playlists SET artworkPath = ?, updatedDate = ? WHERE id = ?").use { ps ->
                    ps.setString(1, track.artworkPath)
                    ps.setLong(2, now)
                    ps.setString(3, playlistId)
                    ps.executeUpdate()
                }
            } else {
                connection.prepareStatement("UPDATE playlists SET updatedDate = ? WHERE id = ?").use { ps ->
                    ps.setLong(1, now)
                    ps.setString(2, playlistId)
                    ps.executeUpdate()
                }
            }
        }
        tracksRev.value++
        playlistsRev.value++
    }

    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String, now: Long) = withDb {
        inTransaction {
            connection.prepareStatement("DELETE FROM playlist_tracks WHERE playlistId = ? AND trackId = ?").use { ps ->
                ps.setString(1, playlistId)
                ps.setString(2, trackId)
                ps.executeUpdate()
            }
            val remaining = getPlaylistTrackIdsLocked(playlistId)
            replacePlaylistTracksLocked(playlistId, remaining, now)
        }
        playlistsRev.value++
    }

    suspend fun moveTrackInPlaylist(playlistId: String, fromIndex: Int, toIndex: Int, now: Long) = withDb {
        inTransaction {
            val current = getPlaylistTrackIdsLocked(playlistId).toMutableList()
            if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) return@inTransaction
            val moved = current.removeAt(fromIndex)
            current.add(toIndex, moved)
            replacePlaylistTracksLocked(playlistId, current, now)
        }
        playlistsRev.value++
    }

    // --- Queue ---
    suspend fun getQueueTracks(): List<Track> = queryTracks(
        "SELECT t.* FROM tracks t INNER JOIN queue_items q ON t.id = q.trackId ORDER BY q.position ASC"
    )

    suspend fun replaceQueue(trackIds: List<String>) = withDb {
        inTransaction {
            connection.createStatement().use { it.execute("DELETE FROM queue_items") }
            val now = System.currentTimeMillis()
            connection.prepareStatement("INSERT INTO queue_items (position, trackId, addedAt) VALUES (?, ?, ?)").use { ps ->
                trackIds.forEachIndexed { idx, id ->
                    ps.setInt(1, idx)
                    ps.setString(2, id)
                    ps.setLong(3, now)
                    ps.addBatch()
                }
                ps.executeBatch()
            }
        }
    }

    // --- Search History ---
    suspend fun getSearchHistory(limit: Int): List<String> = withDb {
        val out = mutableListOf<String>()
        connection.prepareStatement("SELECT query FROM search_history ORDER BY timestamp DESC LIMIT ?").use { ps ->
            ps.setInt(1, limit)
            ps.executeQuery().use { rs ->
                while (rs.next()) out.add(rs.getString("query"))
            }
        }
        out
    }

    suspend fun upsertSearchHistory(query: String, timestamp: Long) = withDb {
        connection.prepareStatement("INSERT OR REPLACE INTO search_history (query, timestamp) VALUES (?, ?)").use { ps ->
            ps.setString(1, query)
            ps.setLong(2, timestamp)
            ps.executeUpdate()
        }
        historyRev.value++
    }

    suspend fun deleteSearchHistory(query: String) = withDb {
        connection.prepareStatement("DELETE FROM search_history WHERE query = ?").use { ps ->
            ps.setString(1, query)
            ps.executeUpdate()
        }
        historyRev.value++
    }

    suspend fun clearSearchHistory() = withDb {
        connection.createStatement().use { it.execute("DELETE FROM search_history") }
        historyRev.value++
    }

    // --- Import Jobs ---
    suspend fun getImportJobs(): List<ImportJob> = withDb {
        val list = mutableListOf<ImportJob>()
        connection.prepareStatement("SELECT * FROM import_jobs ORDER BY createdAt DESC LIMIT 50").use { ps ->
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    list.add(
                        ImportJob(
                            id = rs.getString("id"),
                            sourceType = runCatching { ImportSourceType.valueOf(rs.getString("sourceType")) }
                                .getOrDefault(ImportSourceType.DIRECT_URL),
                            sourceUri = rs.getString("sourceUri"),
                            title = rs.getString("title"),
                            status = runCatching { ImportStatus.valueOf(rs.getString("status")) }
                                .getOrDefault(ImportStatus.PENDING),
                            progress = rs.getFloat("progress"),
                            statusMessage = rs.getString("statusMessage"),
                            errorMessage = rs.getString("errorMessage"),
                            trackId = rs.getString("trackId"),
                            createdAt = rs.getLong("createdAt"),
                            completedAt = rs.getObject("completedAt")?.let { (it as Number).toLong() }
                        )
                    )
                }
            }
        }
        list
    }

    suspend fun getImportJobById(id: String): ImportJob? =
        getImportJobs().firstOrNull { it.id == id }

    suspend fun upsertImportJob(job: ImportJob) = withDb {
        connection.prepareStatement(
            """
            INSERT OR REPLACE INTO import_jobs
            (id, sourceType, sourceUri, title, status, progress, statusMessage, errorMessage, trackId, createdAt, completedAt)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent()
        ).use { ps ->
            ps.setString(1, job.id)
            ps.setString(2, job.sourceType.name)
            ps.setString(3, job.sourceUri)
            ps.setString(4, job.title)
            ps.setString(5, job.status.name)
            ps.setFloat(6, job.progress)
            ps.setString(7, job.statusMessage)
            if (job.errorMessage != null) ps.setString(8, job.errorMessage) else ps.setNull(8, Types.VARCHAR)
            if (job.trackId != null) ps.setString(9, job.trackId) else ps.setNull(9, Types.VARCHAR)
            ps.setLong(10, job.createdAt)
            if (job.completedAt != null) ps.setLong(11, job.completedAt!!) else ps.setNull(11, Types.BIGINT)
            ps.executeUpdate()
        }
        importRev.value++
    }

    suspend fun deleteImportJobById(id: String) = withDb {
        connection.prepareStatement("DELETE FROM import_jobs WHERE id = ?").use { ps ->
            ps.setString(1, id)
            ps.executeUpdate()
        }
        importRev.value++
    }

    suspend fun clearFinishedImportJobs() = withDb {
        connection.createStatement().use {
            it.execute("DELETE FROM import_jobs WHERE status IN ('COMPLETED', 'FAILED', 'CANCELLED')")
        }
        importRev.value++
    }

    // --- Internals ---
    private suspend fun queryTracks(sql: String, args: List<Any> = emptyList()): List<Track> = withDb {
        val out = mutableListOf<Track>()
        connection.prepareStatement(sql).use { ps ->
            args.forEachIndexed { idx, arg ->
                when (arg) {
                    is Int -> ps.setInt(idx + 1, arg)
                    is Long -> ps.setLong(idx + 1, arg)
                    else -> ps.setString(idx + 1, arg.toString())
                }
            }
            ps.executeQuery().use { rs ->
                while (rs.next()) out.add(mapTrack(rs))
            }
        }
        out
    }

    private fun insertTrackIgnoreLocked(track: Track) {
        connection.prepareStatement(
            """
            INSERT OR IGNORE INTO tracks (
                id, title, artist, album, albumArtist, genre, trackNumber, durationMs,
                filePath, artworkPath, fileSize, fileHash, mimeType, sourceUrl, isFavorite,
                dateAdded, lastPlayed, playCount, replayGainDb, downloadStatus
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent()
        ).use { ps ->
            bindTrackParams(ps, track)
            ps.executeUpdate()
        }
    }

    private fun bindTrackParams(ps: java.sql.PreparedStatement, t: Track) {
        ps.setString(1, t.id)
        ps.setString(2, t.title)
        ps.setString(3, t.artist)
        ps.setString(4, t.album)
        ps.setString(5, t.albumArtist)
        ps.setString(6, t.genre)
        ps.setInt(7, t.trackNumber)
        ps.setLong(8, t.durationMs)
        ps.setString(9, t.filePath)
        if (t.artworkPath != null) ps.setString(10, t.artworkPath) else ps.setNull(10, Types.VARCHAR)
        ps.setLong(11, t.fileSize)
        ps.setString(12, t.fileHash)
        ps.setString(13, t.mimeType)
        if (t.sourceUrl != null) ps.setString(14, t.sourceUrl) else ps.setNull(14, Types.VARCHAR)
        ps.setInt(15, if (t.isFavorite) 1 else 0)
        ps.setLong(16, t.dateAdded)
        ps.setLong(17, t.lastPlayed)
        ps.setInt(18, t.playCount)
        if (t.replayGainDb != null) ps.setFloat(19, t.replayGainDb!!) else ps.setNull(19, Types.REAL)
        ps.setString(20, t.downloadStatus.name)
    }

    private fun mapTrack(rs: ResultSet): Track = Track(
        id = rs.getString("id"),
        title = rs.getString("title"),
        artist = rs.getString("artist"),
        album = rs.getString("album"),
        albumArtist = rs.getString("albumArtist"),
        genre = rs.getString("genre"),
        trackNumber = rs.getInt("trackNumber"),
        durationMs = rs.getLong("durationMs"),
        filePath = rs.getString("filePath"),
        artworkPath = rs.getString("artworkPath"),
        fileSize = rs.getLong("fileSize"),
        fileHash = rs.getString("fileHash"),
        mimeType = rs.getString("mimeType"),
        sourceUrl = rs.getString("sourceUrl"),
        isFavorite = rs.getInt("isFavorite") != 0,
        dateAdded = rs.getLong("dateAdded"),
        lastPlayed = rs.getLong("lastPlayed"),
        playCount = rs.getInt("playCount"),
        replayGainDb = rs.getObject("replayGainDb")?.let { (it as Number).toFloat() },
        downloadStatus = runCatching { DownloadStatus.valueOf(rs.getString("downloadStatus")) }
            .getOrDefault(DownloadStatus.COMPLETED)
    )

    private fun getPlaylistTrackIdsLocked(playlistId: String): List<String> {
        val out = mutableListOf<String>()
        connection.prepareStatement("SELECT trackId FROM playlist_tracks WHERE playlistId = ? ORDER BY position ASC").use { ps ->
            ps.setString(1, playlistId)
            ps.executeQuery().use { rs ->
                while (rs.next()) out.add(rs.getString("trackId"))
            }
        }
        return out
    }

    private fun replacePlaylistTracksLocked(playlistId: String, trackIds: List<String>, now: Long) {
        connection.prepareStatement("DELETE FROM playlist_tracks WHERE playlistId = ?").use { ps ->
            ps.setString(1, playlistId)
            ps.executeUpdate()
        }
        connection.prepareStatement("INSERT INTO playlist_tracks (playlistId, trackId, position) VALUES (?, ?, ?)").use { ps ->
            trackIds.forEachIndexed { idx, id ->
                ps.setString(1, playlistId)
                ps.setString(2, id)
                ps.setInt(3, idx)
                ps.addBatch()
            }
            ps.executeBatch()
        }
        connection.prepareStatement("UPDATE playlists SET updatedDate = ? WHERE id = ?").use { ps ->
            ps.setLong(1, now)
            ps.setString(2, playlistId)
            ps.executeUpdate()
        }
    }

    private inline fun inTransaction(block: () -> Unit) {
        val prevAuto = connection.autoCommit
        connection.autoCommit = false
        try {
            block()
            connection.commit()
        } catch (t: Throwable) {
            runCatching { connection.rollback() }
            throw t
        } finally {
            connection.autoCommit = prevAuto
        }
    }

    fun close() {
        synchronized(dbLock) {
            runCatching { connection.close() }
        }
    }

    private suspend fun <T> withDb(block: () -> T): T = withContext(Dispatchers.IO) {
        synchronized(dbLock) { block() }
    }

    private fun initSchema(conn: Connection) {
        conn.createStatement().use { st ->
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS tracks (
                    id TEXT PRIMARY KEY NOT NULL,
                    title TEXT NOT NULL,
                    artist TEXT NOT NULL,
                    album TEXT NOT NULL,
                    albumArtist TEXT NOT NULL,
                    genre TEXT NOT NULL,
                    trackNumber INTEGER NOT NULL,
                    durationMs INTEGER NOT NULL,
                    filePath TEXT NOT NULL,
                    artworkPath TEXT,
                    fileSize INTEGER NOT NULL,
                    fileHash TEXT NOT NULL,
                    mimeType TEXT NOT NULL,
                    sourceUrl TEXT,
                    isFavorite INTEGER NOT NULL,
                    dateAdded INTEGER NOT NULL,
                    lastPlayed INTEGER NOT NULL,
                    playCount INTEGER NOT NULL,
                    replayGainDb REAL,
                    downloadStatus TEXT NOT NULL DEFAULT 'COMPLETED'
                );
                """.trimIndent()
            )
            st.execute("CREATE INDEX IF NOT EXISTS idx_tracks_title ON tracks(title);")
            st.execute("CREATE INDEX IF NOT EXISTS idx_tracks_artist ON tracks(artist);")
            st.execute("CREATE INDEX IF NOT EXISTS idx_tracks_album ON tracks(album);")
            st.execute("CREATE INDEX IF NOT EXISTS idx_tracks_fileHash ON tracks(fileHash);")
            st.execute("CREATE INDEX IF NOT EXISTS idx_tracks_dateAdded ON tracks(dateAdded);")
            st.execute("CREATE INDEX IF NOT EXISTS idx_tracks_lastPlayed ON tracks(lastPlayed);")

            st.execute(
                """
                CREATE TABLE IF NOT EXISTS playlists (
                    id TEXT PRIMARY KEY NOT NULL,
                    name TEXT NOT NULL,
                    description TEXT NOT NULL,
                    artworkPath TEXT,
                    createdDate INTEGER NOT NULL,
                    updatedDate INTEGER NOT NULL
                );
                """.trimIndent()
            )
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS playlist_tracks (
                    rowId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    playlistId TEXT NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
                    trackId TEXT NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
                    position INTEGER NOT NULL
                );
                """.trimIndent()
            )
            st.execute("CREATE INDEX IF NOT EXISTS idx_pt_playlist ON playlist_tracks(playlistId);")
            st.execute("CREATE INDEX IF NOT EXISTS idx_pt_track ON playlist_tracks(trackId);")

            st.execute(
                """
                CREATE TABLE IF NOT EXISTS queue_items (
                    position INTEGER PRIMARY KEY NOT NULL,
                    trackId TEXT NOT NULL,
                    addedAt INTEGER NOT NULL
                );
                """.trimIndent()
            )
            st.execute("CREATE INDEX IF NOT EXISTS idx_queue_track ON queue_items(trackId);")

            st.execute(
                """
                CREATE TABLE IF NOT EXISTS search_history (
                    query TEXT PRIMARY KEY NOT NULL,
                    timestamp INTEGER NOT NULL
                );
                """.trimIndent()
            )
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS import_jobs (
                    id TEXT PRIMARY KEY NOT NULL,
                    sourceType TEXT NOT NULL,
                    sourceUri TEXT NOT NULL,
                    title TEXT NOT NULL,
                    status TEXT NOT NULL,
                    progress REAL NOT NULL,
                    statusMessage TEXT NOT NULL,
                    errorMessage TEXT,
                    trackId TEXT,
                    createdAt INTEGER NOT NULL,
                    completedAt INTEGER
                );
                """.trimIndent()
            )
        }
    }
}
