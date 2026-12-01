package com.spoopify.music.domain.model

/**
 * Primary two-engine search switcher modeled after Jukebox+ ImportView:
 * - Spotify (default): resolves Spotify / catalog metadata -> prioritizes full-length studio audio
 * - SoundCloud: searches & plays SoundCloud independently
 */
enum class OnlineSearchEngine(val displayName: String) {
    SPOTIFY("Spotify"),
    SOUNDCLOUD("SoundCloud"),
    YOUTUBE_MUSIC("YouTube Music"),
    YOUTUBE("YouTube"),
    AUDIUS("Audius"),
    INTERNET_ARCHIVE("Archive.org"),
    JAMENDO("Jamendo"),
    CATALOG("Catalog Metadata"),
    ALL("All Sources");

    companion object {
        val primarySelectorEngines: List<OnlineSearchEngine> = listOf(SPOTIFY, SOUNDCLOUD)
    }
}

enum class StreamKind(val badgeLabel: String) {
    FULL_OPEN_STREAM("Full Audio"),
    EMBEDDED_FULL_PLAYER("Full Player"),
    PREVIEW_30S("30s Preview"),
    METADATA_ONLY("Metadata Only")
}

enum class PlaybackMethod {
    EXOPLAYER_STREAM,
    YOUTUBE_IFRAME,
    SOUNDCLOUD_WIDGET,
    NONE
}

data class OnlineSearchResult(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val streamUrl: String = "",
    val artworkUrl: String? = null,
    val sourceEngine: OnlineSearchEngine,
    val streamKind: StreamKind = StreamKind.FULL_OPEN_STREAM,
    val matchedSourceLabel: String = sourceEngine.displayName,
    val sourcePageUrl: String? = null,
    val mimeHint: String? = null,
    val playbackMethod: PlaybackMethod = PlaybackMethod.EXOPLAYER_STREAM,
    val externalTrackId: String? = null,
    val channelName: String? = null,
    val isOfficialUpload: Boolean = false,
    val versionTag: String? = null,
    val matchScore: Double = 0.0
) {
    val isDeferredSpotifyResolution: Boolean
        get() = sourceEngine == OnlineSearchEngine.SPOTIFY &&
            playbackMethod == PlaybackMethod.NONE &&
            !sourcePageUrl.isNullOrBlank() &&
            sourcePageUrl.contains("spotify.com", ignoreCase = true)

    val isPlayable: Boolean
        get() = when (streamKind) {
            StreamKind.METADATA_ONLY -> isDeferredSpotifyResolution
            StreamKind.EMBEDDED_FULL_PLAYER -> !externalTrackId.isNullOrBlank() || !sourcePageUrl.isNullOrBlank()
            StreamKind.FULL_OPEN_STREAM,
            StreamKind.PREVIEW_30S -> streamUrl.isNotBlank()
        }

    val isFullLength: Boolean
        get() = streamKind == StreamKind.FULL_OPEN_STREAM || streamKind == StreamKind.EMBEDDED_FULL_PLAYER

    val isPreviewOnly: Boolean
        get() = streamKind == StreamKind.PREVIEW_30S

    val isFullDownloadable: Boolean
        get() = streamUrl.isNotBlank() && streamKind == StreamKind.FULL_OPEN_STREAM && playbackMethod == PlaybackMethod.EXOPLAYER_STREAM

    val formattedDuration: String
        get() = if (durationMs > 0L) Track.formatTimeMs(durationMs) else "--:--"
}

data class EmbeddedPlayerState(
    val result: OnlineSearchResult,
    val isPlaying: Boolean = true,
    val positionMs: Long = 0L,
    val durationMs: Long = result.durationMs,
    val errorMessage: String? = null
)
