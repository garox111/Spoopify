package com.spoopify.music.sharing

import com.spoopify.music.domain.model.DownloadStatus
import com.spoopify.music.domain.model.OnlineSearchEngine
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.Track
import com.spoopify.music.importer.providers.YouTubeSearchProvider
import java.util.UUID

sealed interface SpoopifyDeepLink {
    data class SharedSong(val shareId: String) : SpoopifyDeepLink
    data class SharedPlaylist(val shareId: String) : SpoopifyDeepLink
    data class JamInvite(val roomCode: String, val passcode: String? = null) : SpoopifyDeepLink
    data class AuthCallback(val rawUri: String) : SpoopifyDeepLink
}

data class SharedSongPayload(
    val shareId: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val artworkUrl: String? = null,
    val resolveQuery: String,
    val sourceUrl: String? = null,
    val mimeHint: String = "audio/mpeg",
    val isFromLocalCache: Boolean = false
) {
    fun toPlayableTrack(existingLocal: Track? = null): Track {
        if (existingLocal != null && existingLocal.isLocalAudioReady(false)) {
            return existingLocal
        }
        val resolveTarget = sourceUrl?.takeIf { it.startsWith("http", ignoreCase = true) }
            ?: resolveQuery.ifBlank { "$artist - $title Official Audio" }
        return Track(
            id = existingLocal?.id ?: UUID.nameUUIDFromBytes("shared_song:$shareId".toByteArray()).toString(),
            title = title,
            artist = artist,
            album = album.ifBlank { "Shared on Spoopify" },
            durationMs = durationMs.coerceAtLeast(0L),
            filePath = existingLocal?.filePath ?: "",
            artworkPath = existingLocal?.artworkPath ?: artworkUrl,
            mimeType = mimeHint.ifBlank { "audio/mpeg" },
            sourceUrl = resolveTarget,
            downloadStatus = DownloadStatus.NONE
        )
    }

    fun toOnlineSearchResult(): OnlineSearchResult? {
        val src = sourceUrl?.takeIf { it.startsWith("http", ignoreCase = true) } ?: return null
        return OnlineSearchResult(
            id = "shared_$shareId",
            title = title,
            artist = artist,
            album = album.ifBlank { "Shared on Spoopify" },
            durationMs = durationMs,
            streamUrl = src,
            artworkUrl = artworkUrl,
            sourceEngine = OnlineSearchEngine.SPOTIFY,
            matchedSourceLabel = "Spoopify Share",
            sourcePageUrl = src,
            mimeHint = mimeHint
        )
    }
}

data class SharedPlaylistTrackItem(
    val position: Int,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val artworkUrl: String? = null,
    val resolveQuery: String,
    val sourceUrl: String? = null
) {
    fun toPlayableTrack(playlistShareId: String, existingLocal: Track? = null): Track {
        if (existingLocal != null && existingLocal.isLocalAudioReady(false)) {
            return existingLocal
        }
        val resolveTarget = sourceUrl?.takeIf { it.startsWith("http", ignoreCase = true) }
            ?: resolveQuery.ifBlank { "$artist - $title Official Audio" }
        return Track(
            id = existingLocal?.id
                ?: UUID.nameUUIDFromBytes("shared_pl:$playlistShareId:$position:$title:$artist".toByteArray()).toString(),
            title = title,
            artist = artist,
            album = album.ifBlank { "Shared Playlist" },
            trackNumber = position + 1,
            durationMs = durationMs.coerceAtLeast(0L),
            filePath = existingLocal?.filePath ?: "",
            artworkPath = existingLocal?.artworkPath ?: artworkUrl,
            mimeType = "audio/mpeg",
            sourceUrl = resolveTarget,
            downloadStatus = DownloadStatus.NONE
        )
    }
}

data class SharedPlaylistPayload(
    val shareId: String,
    val name: String,
    val description: String = "",
    val artworkUrl: String? = null,
    val tracks: List<SharedPlaylistTrackItem>,
    val trackCount: Int = tracks.size,
    val totalDurationMs: Long = tracks.sumOf { it.durationMs },
    val isFromLocalCache: Boolean = false
)

data class SharePublishResult(
    val shareId: String,
    val shareUrl: String,
    val shareTitle: String,
    val shareMessage: String,
    val syncedRemotely: Boolean,
    val warningMessage: String? = null
)

sealed interface FriendShareTarget {
    val displayTitle: String
    val displaySubtitle: String
    val artworkPath: String?
    val isPlaylist: Boolean

    data class SongTrack(val track: Track) : FriendShareTarget {
        override val displayTitle: String get() = track.title.ifBlank { "Untitled Track" }
        override val displaySubtitle: String get() = track.artist.ifBlank { "Unknown Artist" }
        override val artworkPath: String? get() = track.artworkPath
        override val isPlaylist: Boolean get() = false
    }

    data class OnlineSong(val result: OnlineSearchResult) : FriendShareTarget {
        override val displayTitle: String get() = result.title.ifBlank { "Untitled Track" }
        override val displaySubtitle: String get() = result.artist.ifBlank { "Unknown Artist" }
        override val artworkPath: String? get() = result.artworkUrl
        override val isPlaylist: Boolean get() = false
    }

    data class SharedSong(val song: SharedSongPayload) : FriendShareTarget {
        override val displayTitle: String get() = song.title.ifBlank { "Untitled Track" }
        override val displaySubtitle: String get() = song.artist.ifBlank { "Unknown Artist" }
        override val artworkPath: String? get() = song.artworkUrl
        override val isPlaylist: Boolean get() = false
    }

    data class LocalPlaylist(val playlist: Playlist) : FriendShareTarget {
        override val displayTitle: String get() = playlist.name.ifBlank { "Spoopify Playlist" }
        override val displaySubtitle: String
            get() = "Playlist • ${playlist.trackCount} ${if (playlist.trackCount == 1) "song" else "songs"}"
        override val artworkPath: String? get() = playlist.artworkPath
        override val isPlaylist: Boolean get() = true
    }

    data class SharedPlaylist(val playlist: SharedPlaylistPayload) : FriendShareTarget {
        override val displayTitle: String get() = playlist.name.ifBlank { "Spoopify Playlist" }
        override val displaySubtitle: String
            get() = "Playlist • ${playlist.trackCount} ${if (playlist.trackCount == 1) "song" else "songs"}"
        override val artworkPath: String? get() = playlist.artworkUrl
        override val isPlaylist: Boolean get() = true
    }

    data class JamInvite(
        val room: com.spoopify.music.domain.model.JamRoom,
        val passcode: String? = null
    ) : FriendShareTarget {
        override val displayTitle: String get() = room.roomName.ifBlank { "Spoopify Jam" }
        override val displaySubtitle: String
            get() = buildString {
                append("Jam • ${room.roomCode}")
                if (!passcode.isNullOrBlank() && room.hasPasscode) {
                    append(" • Passcode included")
                }
            }
        override val artworkPath: String? get() = room.currentTrack?.artworkUrl
        override val isPlaylist: Boolean get() = false
    }
}

sealed interface SharedContentUiState {
    data object Idle : SharedContentUiState
    data class Loading(val kind: String, val shareId: String) : SharedContentUiState
    data class SongReady(val song: SharedSongPayload) : SharedContentUiState
    data class PlaylistReady(val playlist: SharedPlaylistPayload) : SharedContentUiState
    data class Error(val kind: String, val message: String, val shareId: String? = null) : SharedContentUiState
}

object SpoopifyLinkCodec {
    const val SHARE_HOST = "spoopify.pages.dev"
    const val SHARE_BASE_URL = "https://$SHARE_HOST"
    const val SONG_BASE_URL = "$SHARE_BASE_URL/song/"
    const val PLAYLIST_BASE_URL = "$SHARE_BASE_URL/playlist/"

    private val AUTH_CALLBACK_REGEX = Regex("""(?:spoopify://auth|https?://spoopify\.pages\.dev/auth)""", RegexOption.IGNORE_CASE)
    private val SONG_LINK_REGEX = Regex(
        """(?:https?://spoopify\.pages\.dev/song/|https?://stbvqjxihectfrtaenyo\.supabase\.co/functions/v1/open-spoopify/song/|https?://open\.spoopify/song/|spoopify://song/)([A-Za-z0-9_-]{4,64})""",
        RegexOption.IGNORE_CASE
    )
    private val PLAYLIST_LINK_REGEX = Regex(
        """(?:https?://spoopify\.pages\.dev/playlist/|https?://stbvqjxihectfrtaenyo\.supabase\.co/functions/v1/open-spoopify/playlist/|https?://open\.spoopify/playlist/|spoopify://playlist/)([A-Za-z0-9_-]{4,64})""",
        RegexOption.IGNORE_CASE
    )

    fun sanitizeShareId(rawId: String): String {
        return rawId.trim().replace(Regex("""[^A-Za-z0-9_-]"""), "")
    }

    fun buildSongShareUrl(shareId: String): String {
        val clean = sanitizeShareId(shareId)
        require(clean.isNotEmpty()) { "Share ID cannot be empty" }
        return "$SONG_BASE_URL$clean"
    }

    fun buildPlaylistShareUrl(shareId: String): String {
        val clean = sanitizeShareId(shareId)
        require(clean.isNotEmpty()) { "Share ID cannot be empty" }
        return "$PLAYLIST_BASE_URL$clean"
    }

    fun buildSongShareMessage(title: String, artist: String, shareId: String): String {
        val url = buildSongShareUrl(shareId)
        return "Listen to \"$title\" by $artist on Spoopify\n$url"
    }

    fun buildPlaylistShareMessage(name: String, trackCount: Int, shareId: String): String {
        val url = buildPlaylistShareUrl(shareId)
        val suffix = if (trackCount == 1) "1 song" else "$trackCount songs"
        return "Check out \"$name\" ($suffix) on Spoopify\n$url"
    }

    /** Formats a direct-chat share message within the 1000-char limit while keeping [shareUrl] intact. */
    fun buildChatShareMessage(
        baseMessage: String,
        shareUrl: String,
        note: String = "",
        maxLength: Int = 1000
    ): String {
        val cleanNote = note.trim()
        val combined = if (cleanNote.isNotEmpty()) "$cleanNote\n$baseMessage" else baseMessage
        if (combined.length <= maxLength) return combined
        val cleanUrl = shareUrl.trim()
        if (cleanUrl.length >= maxLength) return cleanUrl.take(maxLength)
        val headMax = (maxLength - cleanUrl.length - 1).coerceAtLeast(0)
        val prefixWithoutUrl = combined.removeSuffix(cleanUrl).trimEnd('\n', ' ')
        return if (headMax > 0 && prefixWithoutUrl.isNotEmpty()) {
            "${prefixWithoutUrl.take(headMax).trimEnd()}\n$cleanUrl"
        } else {
            cleanUrl
        }
    }

    fun resolvePublicArtworkUrl(artworkPath: String?, sourceUrl: String?): String? {
        val art = artworkPath?.trim()
        if (!art.isNullOrBlank() && (art.startsWith("https://", ignoreCase = true) || art.startsWith("http://", ignoreCase = true))) {
            return art
        }
        val videoId = sourceUrl?.let { YouTubeSearchProvider.extractYouTubeVideoId(it) }
        if (!videoId.isNullOrBlank()) {
            return "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        }
        return null
    }

    fun resolvePublicSourceUrl(sourceUrl: String?): String? {
        val clean = sourceUrl?.trim() ?: return null
        return clean.takeIf { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }
    }

    fun findMatchingLibraryTrack(
        tracks: List<Track>,
        title: String,
        artist: String,
        sourceUrl: String?
    ): Track? {
        if (!sourceUrl.isNullOrBlank()) {
            tracks.firstOrNull { it.sourceUrl.equals(sourceUrl, ignoreCase = true) }?.let { return it }
        }
        return tracks.firstOrNull {
            it.title.equals(title, ignoreCase = true) && it.artist.equals(artist, ignoreCase = true)
        }
    }

    fun buildResolveQuery(title: String, artist: String): String {
        val cleanArtist = artist.trim().takeIf {
            it.isNotEmpty() && !it.equals("Unknown Artist", ignoreCase = true) && !it.equals("Online Audio", ignoreCase = true)
        }
        val cleanTitle = title.trim()
        return if (cleanArtist != null) {
            "$cleanArtist - $cleanTitle Official Audio"
        } else {
            "$cleanTitle Official Audio"
        }
    }

    fun parseDeepLink(rawInput: String?): SpoopifyDeepLink? {
        val raw = rawInput?.trim().orEmpty()
        if (raw.isEmpty()) return null

        if (AUTH_CALLBACK_REGEX.containsMatchIn(raw) ||
            raw.contains("access_token=", ignoreCase = true) ||
            raw.contains("token_hash=", ignoreCase = true) ||
            (raw.contains("localhost", ignoreCase = true) && (raw.contains("#") || raw.contains("error=")))
        ) {
            return SpoopifyDeepLink.AuthCallback(raw)
        }

        SONG_LINK_REGEX.find(raw)?.let { m ->
            val id = sanitizeShareId(m.groupValues[1])
            if (id.isNotEmpty()) return SpoopifyDeepLink.SharedSong(id)
        }

        PLAYLIST_LINK_REGEX.find(raw)?.let { m ->
            val id = sanitizeShareId(m.groupValues[1])
            if (id.isNotEmpty()) return SpoopifyDeepLink.SharedPlaylist(id)
        }

        val jamDetails = com.spoopify.music.jam.JamPlaybackSyncCalculator.extractInviteDetails(raw)
        if (jamDetails != null && jamDetails.roomCode.isNotBlank()) {
            return SpoopifyDeepLink.JamInvite(jamDetails.roomCode, jamDetails.passcode)
        }

        return null
    }
}
