package com.spoopify.music.data.db.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.spoopify.music.domain.model.DownloadStatus
import com.spoopify.music.domain.model.Track

@Entity(
    tableName = "tracks",
    indices = [
        Index(value = ["title"]),
        Index(value = ["artist"]),
        Index(value = ["album"]),
        Index(value = ["fileHash"]),
        Index(value = ["dateAdded"]),
        Index(value = ["lastPlayed"])
    ]
)
data class TrackEntity(
    @PrimaryKey val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val genre: String,
    val trackNumber: Int,
    val durationMs: Long,
    val filePath: String,
    val artworkPath: String?,
    val fileSize: Long,
    val fileHash: String,
    val mimeType: String,
    val sourceUrl: String?,
    val isFavorite: Boolean,
    val dateAdded: Long,
    val lastPlayed: Long,
    val playCount: Int,
    val replayGainDb: Float?,
    val downloadStatus: String = DownloadStatus.COMPLETED.name
) {
    fun toDomain(): Track = Track(
        id = id,
        title = title,
        artist = artist,
        album = album,
        albumArtist = albumArtist,
        genre = genre,
        trackNumber = trackNumber,
        durationMs = durationMs,
        filePath = filePath,
        artworkPath = artworkPath,
        fileSize = fileSize,
        fileHash = fileHash,
        mimeType = mimeType,
        sourceUrl = sourceUrl,
        isFavorite = isFavorite,
        dateAdded = dateAdded,
        lastPlayed = lastPlayed,
        playCount = playCount,
        replayGainDb = replayGainDb,
        downloadStatus = runCatching { DownloadStatus.valueOf(downloadStatus) }.getOrDefault(DownloadStatus.COMPLETED)
    )

    companion object {
        fun fromDomain(track: Track): TrackEntity = TrackEntity(
            id = track.id,
            title = track.title,
            artist = track.artist,
            album = track.album,
            albumArtist = track.albumArtist,
            genre = track.genre,
            trackNumber = track.trackNumber,
            durationMs = track.durationMs,
            filePath = track.filePath,
            artworkPath = track.artworkPath,
            fileSize = track.fileSize,
            fileHash = track.fileHash,
            mimeType = track.mimeType,
            sourceUrl = track.sourceUrl,
            isFavorite = track.isFavorite,
            dateAdded = track.dateAdded,
            lastPlayed = track.lastPlayed,
            playCount = track.playCount,
            replayGainDb = track.replayGainDb,
            downloadStatus = track.downloadStatus.name
        )
    }
}
