package com.spoopify.music.lyrics

import com.spoopify.music.domain.model.Track
import java.security.MessageDigest
import java.util.Locale

data class LyricsLine(
    val timeMs: Long,
    val text: String
)

enum class LyricsMode {
    SYNCED,
    PLAIN
}

data class LyricsDocument(
    val cacheKey: String,
    val trackTitle: String,
    val trackArtist: String,
    val albumName: String = "",
    val durationSec: Int = 0,
    val mode: LyricsMode,
    val syncedLines: List<LyricsLine> = emptyList(),
    val plainLines: List<String> = emptyList(),
    val sourceProvider: String = "",
    val isInstrumental: Boolean = false,
    val lrcOffsetMs: Long = 0L,
    val fetchedAtMs: Long = System.currentTimeMillis()
) {
    val isSynced: Boolean
        get() = mode == LyricsMode.SYNCED && syncedLines.isNotEmpty()
}

data class LyricsQuery(
    val cacheKeyIdentity: String,
    val trackId: String,
    val rawTitle: String,
    val cleanTitle: String,
    val rawArtist: String,
    val cleanArtist: String,
    val rawAlbum: String,
    val cleanAlbum: String,
    val durationMs: Long,
    val durationSec: Int,
    val requestedVariants: Set<String> = emptySet(),
    val filePath: String? = null,
    val sourceUrl: String? = null,
    val fileHash: String? = null
) {
    companion object {
        fun fromTrack(track: Track): LyricsQuery {
            val cleaned = LyricsMatcher.cleanTrackMetadata(
                rawTitle = track.title,
                rawArtist = track.artist,
                rawAlbum = track.album
            )
            val durationSec = if (track.durationMs > 0L) (track.durationMs / 1000.0).toInt().coerceAtLeast(0) else 0
            val identity = buildCacheIdentity(
                trackId = track.id,
                cleanTitle = cleaned.title,
                cleanArtist = cleaned.artist,
                cleanAlbum = cleaned.album,
                durationSec = durationSec,
                sourceUrl = track.sourceUrl,
                fileHash = track.fileHash
            )
            return LyricsQuery(
                cacheKeyIdentity = identity,
                trackId = track.id,
                rawTitle = track.title,
                cleanTitle = cleaned.title,
                rawArtist = track.artist,
                cleanArtist = cleaned.artist,
                rawAlbum = track.album,
                cleanAlbum = cleaned.album,
                durationMs = track.durationMs.coerceAtLeast(0L),
                durationSec = durationSec,
                requestedVariants = cleaned.variants,
                filePath = track.filePath.takeIf { it.isNotBlank() },
                sourceUrl = track.sourceUrl?.takeIf { it.isNotBlank() },
                fileHash = track.fileHash.takeIf { it.isNotBlank() }
            )
        }

        fun buildCacheIdentity(
            trackId: String,
            cleanTitle: String,
            cleanArtist: String,
            cleanAlbum: String,
            durationSec: Int,
            sourceUrl: String? = null,
            fileHash: String? = null
        ): String {
            val normTitle = LyricsMatcher.normalizeStrict(cleanTitle)
            val normArtist = LyricsMatcher.normalizeStrict(cleanArtist)
            val normAlbum = LyricsMatcher.normalizeStrict(cleanAlbum)
            val durBucket = if (durationSec > 0) (durationSec / 2) else 0
            val rawIdentity = if (normArtist.isNotBlank() && normTitle.isNotBlank()) {
                "meta|$normTitle|$normArtist|$normAlbum|$durBucket"
            } else {
                val disambiguator = fileHash?.takeIf { it.isNotBlank() }
                    ?: sourceUrl?.substringBefore('?')?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }
                    ?: trackId
                "partial|$normTitle|$normArtist|$normAlbum|$durBucket|$disambiguator"
            }
            return sha256Hex(rawIdentity)
        }

        private fun sha256Hex(value: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                sb.append(Character.forDigit((b.toInt() shr 4) and 0xF, 16))
                sb.append(Character.forDigit(b.toInt() and 0xF, 16))
            }
            return sb.toString()
        }
    }
}

sealed interface LyricsUiState {
    data object Empty : LyricsUiState

    data class Loading(
        val cacheKey: String,
        val trackTitle: String,
        val trackArtist: String
    ) : LyricsUiState

    data class Ready(
        val cacheKey: String,
        val document: LyricsDocument,
        val fromCache: Boolean,
        val userOffsetMs: Long = 0L
    ) : LyricsUiState {
        val effectiveOffsetMs: Long
            get() = document.lrcOffsetMs + userOffsetMs
    }

    data class Unavailable(
        val cacheKey: String,
        val trackTitle: String,
        val trackArtist: String,
        val isInstrumental: Boolean = false,
        val reason: String = if (isInstrumental) {
            "This track appears to be instrumental"
        } else {
            "Lyrics aren't available for this song yet"
        }
    ) : LyricsUiState

    data class Error(
        val cacheKey: String,
        val trackTitle: String,
        val trackArtist: String,
        val isOffline: Boolean,
        val userMessage: String
    ) : LyricsUiState
}
