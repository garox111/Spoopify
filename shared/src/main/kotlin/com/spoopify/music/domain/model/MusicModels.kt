package com.spoopify.music.domain.model

import java.io.File
import java.util.Locale

data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String = "",
    val genre: String = "",
    val trackNumber: Int = 0,
    val durationMs: Long = 0L,
    val filePath: String,
    val artworkPath: String? = null,
    val fileSize: Long = 0L,
    val fileHash: String = "",
    val mimeType: String = "",
    val sourceUrl: String? = null,
    val isFavorite: Boolean = false,
    val dateAdded: Long = System.currentTimeMillis(),
    val lastPlayed: Long = 0L,
    val playCount: Int = 0,
    val replayGainDb: Float? = null,
    val downloadStatus: DownloadStatus = DownloadStatus.COMPLETED
) {
    val formattedDuration: String
        get() = formatTimeMs(durationMs)

    val displayAlbumArtist: String
        get() = albumArtist.ifBlank { artist }

    val isStreamable: Boolean
        get() = !sourceUrl.isNullOrBlank()

    fun isLocalAudioReady(isActivelyDownloading: Boolean = false): Boolean {
        if (isActivelyDownloading || downloadStatus == DownloadStatus.STREAMING || downloadStatus == DownloadStatus.DOWNLOADING) {
            return false
        }
        if (filePath.isBlank()) return false
        if (filePath.startsWith("content://")) return true
        if (filePath.startsWith("http://") || filePath.startsWith("https://")) return false
        val f = File(filePath)
        return f.exists() && f.canRead() && f.length() > 5000L
    }

    companion object {
        fun formatTimeMs(ms: Long): String {
            if (ms <= 0L) return "0:00"
            val totalSeconds = ms / 1000L
            val hours = totalSeconds / 3600L
            val minutes = (totalSeconds % 3600L) / 60L
            val seconds = totalSeconds % 60L
            return if (hours > 0) {
                String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format(Locale.US, "%d:%02d", minutes, seconds)
            }
        }
    }
}

data class Playlist(
    val id: String,
    val name: String,
    val description: String = "",
    val artworkPath: String? = null,
    val trackCount: Int = 0,
    val totalDurationMs: Long = 0L,
    val createdDate: Long = System.currentTimeMillis(),
    val updatedDate: Long = System.currentTimeMillis()
)

data class AlbumSummary(
    val name: String,
    val artist: String,
    val trackCount: Int,
    val totalDurationMs: Long,
    val artworkPath: String?
)

data class ArtistSummary(
    val name: String,
    val trackCount: Int,
    val albumCount: Int,
    val artworkPath: String?
)
