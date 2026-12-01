package com.spoopify.music.importer

import com.google.gson.JsonParser
import com.spoopify.music.domain.model.OnlineSearchEngine
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.PlaybackMethod
import com.spoopify.music.domain.model.StreamKind
import com.spoopify.music.importer.providers.ArchiveOrgSearchProvider
import com.spoopify.music.importer.providers.AudiusSearchProvider
import com.spoopify.music.importer.providers.JamendoSearchProvider
import com.spoopify.music.importer.providers.ProviderCredentials
import com.spoopify.music.importer.providers.SoundCloudSearchProvider
import com.spoopify.music.importer.providers.SpotifyMetadataProvider
import com.spoopify.music.importer.providers.YouTubeSearchProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Search orchestrator faithfully reproducing Jukebox+'s YtDlpDownloader.searchMusic workflow:
 *
 * 1. Spotify Engine (Default):
 *    - Text search: tries `ytsearch<limit>:<query> official audio` first; if empty, retries `ytsearch<limit>:<query>`.
 *    - Spotify URL: resolves (title, artist) via Spotify oEmbed + embed page (or Spotify Web API),
 *      constructs `<artist> - <title> Official Audio`, searches YouTube, and ranks original artist first.
 * 2. SoundCloud Engine:
 *    - Text search: searches SoundCloud (`scsearch<limit>:<query>`); if empty, falls back to
 *      `ytsearch<limit>:<query>` while preserving `OnlineSearchEngine.SOUNDCLOUD` and source labels.
 * 3. Direct URLs: routes Spotify, SoundCloud, and YouTube URLs directly to their official resolvers.
 */
class OnlineMusicSearchService(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
    private val externalMetadataResolver: ExternalMetadataResolver = ExternalMetadataResolver(httpClient),
    private val ytDlpDownloader: YtDlpDownloader = YtDlpDownloader(httpClient = httpClient)
) {

    suspend fun search(
        query: String,
        engine: OnlineSearchEngine = OnlineSearchEngine.SPOTIFY,
        limit: Int = 10,
        @Suppress("UNUSED_PARAMETER") credentials: ProviderCredentials = ProviderCredentials()
    ): Result<List<OnlineSearchResult>> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext Result.success(emptyList())

        runCatching {
            ytDlpDownloader.searchMusic(
                query = clean,
                limit = limit,
                engine = engine
            )
        }
    }

    suspend fun resolveSpotifyTrackTarget(
        spotifyResult: OnlineSearchResult,
        limit: Int = 10,
        @Suppress("UNUSED_PARAMETER") credentials: ProviderCredentials = ProviderCredentials()
    ): Result<OnlineSearchResult?> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanArtist = if (spotifyResult.artist.equals("Spotify", ignoreCase = true)) {
                ""
            } else {
                spotifyResult.artist
            }
            val query = TrackMatcher.buildOfficialAudioQuery(cleanArtist, spotifyResult.title)
                .ifBlank { spotifyResult.title }
            val results = ytDlpDownloader.searchMusic(query, limit, OnlineSearchEngine.SPOTIFY)
            val best = results.firstOrNull() ?: return@runCatching null
            best.copy(artworkUrl = spotifyResult.artworkUrl ?: best.artworkUrl)
        }
    }

    internal fun resolveAudiusDiscoveryHost(): String = AudiusSearchProvider(httpClient).resolveHost()

    internal fun searchCatalog(query: String, limit: Int): List<OnlineSearchResult> {
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val url = "https://itunes.apple.com/search?term=$encoded&media=music&entity=song&limit=$limit"
        val req = Request.Builder().url(url).header("User-Agent", "SpoopifyAndroid/1.0").build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Catalog search failed (HTTP ${resp.code})")
            return parseItunesSearchJson(resp.body?.string().orEmpty(), limit)
        }
    }

    companion object {
        data class ArchiveItemStub(
            val identifier: String,
            val title: String,
            val creator: String
        )

        /**
         * Parses `%(title)s###%(uploader)s###%(duration_string)s###%(webpage_url)s` lines
         * matching YtDlpDownloader.executeSearchQuery() format cleanly into OnlineSearchResult.
         */
        fun parseJukeboxDelimitedLine(
            line: String,
            sourceEngine: OnlineSearchEngine
        ): OnlineSearchResult? {
            if (!line.contains("###")) return null
            val parts = line.split("###")
            if (parts.size < 4) return null

            val title = parts[0].trim()
            if (title.isEmpty()) return null

            val rawArtist = parts[1].trim()
            val artist = if (rawArtist.isNotBlank() && !rawArtist.equals("NA", ignoreCase = true)) {
                rawArtist
            } else {
                sourceEngine.displayName
            }
            val rawDur = parts[2].trim()
            val durationMs = if (rawDur.isNotBlank() && !rawDur.equals("NA", ignoreCase = true)) {
                parseArchiveDurationMs(rawDur)
            } else {
                0L
            }
            val url = parts[3].trim()
            if (url.isEmpty() || url.equals("NA", ignoreCase = true)) return null

            val ytId = YouTubeSearchProvider.extractYouTubeVideoId(url)
            val isSoundCloud = SoundCloudSearchProvider.isSoundCloudUrl(url)
            val playbackMethod = when {
                ytId != null -> PlaybackMethod.YOUTUBE_IFRAME
                isSoundCloud -> PlaybackMethod.SOUNDCLOUD_WIDGET
                else -> PlaybackMethod.EXOPLAYER_STREAM
            }
            val streamKind = if (playbackMethod == PlaybackMethod.EXOPLAYER_STREAM) {
                StreamKind.FULL_OPEN_STREAM
            } else {
                StreamKind.EMBEDDED_FULL_PLAYER
            }
            return OnlineSearchResult(
                id = "${sourceEngine.name.lowercase()}_${url.hashCode()}",
                title = title,
                artist = artist,
                album = sourceEngine.displayName,
                durationMs = durationMs,
                streamUrl = if (playbackMethod == PlaybackMethod.EXOPLAYER_STREAM) url else "",
                sourceEngine = sourceEngine,
                streamKind = streamKind,
                matchedSourceLabel = if (sourceEngine == OnlineSearchEngine.SOUNDCLOUD && ytId != null) {
                    "SoundCloud (YouTube Fallback • Full Player)"
                } else {
                    "${sourceEngine.displayName} • Full Player"
                },
                sourcePageUrl = url,
                playbackMethod = playbackMethod,
                externalTrackId = ytId ?: url,
                channelName = artist
            )
        }

        fun parseItunesSearchJson(jsonText: String, limit: Int): List<OnlineSearchResult> {
            val root = JsonParser.parseString(jsonText).asJsonObject
            val results = root.getAsJsonArray("results") ?: return emptyList()
            val out = mutableListOf<OnlineSearchResult>()
            for (el in results) {
                if (out.size >= limit) break
                val obj = el.asJsonObject
                val trackId = obj.get("trackId")?.takeIf { !it.isJsonNull }?.asLong ?: continue
                val title = obj.get("trackName")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                if (title.isBlank()) continue
                val artist = obj.get("artistName")?.takeIf { !it.isJsonNull }?.asString?.trim()
                    ?.takeIf { it.isNotBlank() } ?: "Unknown Artist"
                val album = obj.get("collectionName")?.takeIf { !it.isJsonNull }?.asString?.trim()
                    ?.takeIf { it.isNotBlank() } ?: "Single"
                val durationMs = obj.get("trackTimeMillis")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
                val previewUrl = obj.get("previewUrl")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val art100 = obj.get("artworkUrl100")?.takeIf { !it.isJsonNull }?.asString?.trim()
                val highResArt = art100?.replace("100x100bb", "600x600bb")
                val trackUrl = obj.get("trackViewUrl")?.takeIf { !it.isJsonNull }?.asString?.trim()

                val streamKind = if (previewUrl.isNotBlank()) StreamKind.PREVIEW_30S else StreamKind.METADATA_ONLY
                out.add(
                    OnlineSearchResult(
                        id = "catalog_$trackId",
                        title = title,
                        artist = artist,
                        album = album,
                        durationMs = durationMs,
                        streamUrl = previewUrl,
                        artworkUrl = highResArt,
                        sourceEngine = OnlineSearchEngine.CATALOG,
                        streamKind = streamKind,
                        matchedSourceLabel = if (streamKind == StreamKind.PREVIEW_30S) "iTunes 30s Preview" else "Metadata Only",
                        sourcePageUrl = trackUrl,
                        mimeHint = if (previewUrl.isNotBlank()) "audio/mp4" else null,
                        playbackMethod = if (previewUrl.isNotBlank()) PlaybackMethod.EXOPLAYER_STREAM else PlaybackMethod.NONE
                    )
                )
            }
            return out
        }

        fun parseAudiusSearchJson(jsonText: String, host: String, limit: Int): List<OnlineSearchResult> {
            val root = JsonParser.parseString(jsonText).asJsonObject
            val data = root.getAsJsonArray("data") ?: return emptyList()
            val out = mutableListOf<OnlineSearchResult>()
            for (el in data) {
                if (out.size >= limit) break
                val obj = el.asJsonObject
                val id = obj.get("id")?.takeIf { !it.isJsonNull }?.asString ?: continue
                val title = obj.get("title")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                if (title.isBlank()) continue
                val isStreamable = obj.get("is_streamable")?.takeIf { !it.isJsonNull }?.asBoolean ?: true
                if (!isStreamable) continue

                val userObj = obj.getAsJsonObject("user")
                val artist = userObj?.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim()
                    ?.takeIf { it.isNotBlank() } ?: "Audius Artist"
                val durationSec = obj.get("duration")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
                val artObj = obj.getAsJsonObject("artwork")
                val artworkUrl = artObj?.get("480x480")?.takeIf { !it.isJsonNull }?.asString
                    ?: artObj?.get("150x150")?.takeIf { !it.isJsonNull }?.asString
                val permalink = obj.get("permalink")?.takeIf { !it.isJsonNull }?.asString

                out.add(
                    OnlineSearchResult(
                        id = "audius_$id",
                        title = title,
                        artist = artist,
                        album = "Audius",
                        durationMs = durationSec * 1000L,
                        streamUrl = "${host.trimEnd('/')}/v1/tracks/$id/stream?app_name=Spoopify",
                        artworkUrl = artworkUrl,
                        sourceEngine = OnlineSearchEngine.AUDIUS,
                        streamKind = StreamKind.FULL_OPEN_STREAM,
                        matchedSourceLabel = "Audius • Full Audio",
                        sourcePageUrl = permalink?.let { "https://audius.co$it" },
                        mimeHint = "audio/mpeg",
                        playbackMethod = PlaybackMethod.EXOPLAYER_STREAM,
                        externalTrackId = id,
                        channelName = artist
                    )
                )
            }
            return out
        }

        fun parseArchiveAdvancedSearchJson(jsonText: String): List<ArchiveItemStub> {
            val root = JsonParser.parseString(jsonText).asJsonObject
            val docs = root.getAsJsonObject("response")?.getAsJsonArray("docs") ?: return emptyList()
            val out = mutableListOf<ArchiveItemStub>()
            for (el in docs) {
                val obj = el.asJsonObject
                val id = obj.get("identifier")?.takeIf { !it.isJsonNull }?.asString ?: continue
                val title = obj.get("title")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                    .ifBlank { id }
                val creatorEl = obj.get("creator")
                val creator = when {
                    creatorEl == null || creatorEl.isJsonNull -> "Internet Archive"
                    creatorEl.isJsonArray -> creatorEl.asJsonArray.firstOrNull()?.asString ?: "Internet Archive"
                    else -> creatorEl.asString
                }.trim().ifBlank { "Internet Archive" }
                out.add(ArchiveItemStub(id, title, creator))
            }
            return out
        }

        fun parseArchiveMetadataJson(stub: ArchiveItemStub, jsonText: String): OnlineSearchResult? {
            val root = JsonParser.parseString(jsonText).asJsonObject
            val files = root.getAsJsonArray("files") ?: return null
            val preferredExts = listOf(".mp3", ".ogg", ".flac", ".m4a", ".wav")
            var chosenName: String? = null
            var chosenDurationMs = 0L

            for (ext in preferredExts) {
                for (el in files) {
                    val fObj = el.asJsonObject
                    val name = fObj.get("name")?.takeIf { !it.isJsonNull }?.asString ?: continue
                    if (name.lowercase().endsWith(ext)) {
                        chosenName = name
                        val lenStr = fObj.get("length")?.takeIf { !it.isJsonNull }?.asString
                        chosenDurationMs = parseArchiveDurationMs(lenStr)
                        break
                    }
                }
                if (chosenName != null) break
            }

            val fileName = chosenName ?: return null
            val encodedId = URLEncoder.encode(stub.identifier, StandardCharsets.UTF_8.name())
            val encodedFile = URLEncoder.encode(fileName, StandardCharsets.UTF_8.name()).replace("+", "%20")
            return OnlineSearchResult(
                id = "archive_${stub.identifier}",
                title = stub.title,
                artist = stub.creator,
                album = "Internet Archive",
                durationMs = chosenDurationMs,
                streamUrl = "https://archive.org/download/$encodedId/$encodedFile",
                artworkUrl = "https://archive.org/services/img/$encodedId",
                sourceEngine = OnlineSearchEngine.INTERNET_ARCHIVE,
                streamKind = StreamKind.FULL_OPEN_STREAM,
                matchedSourceLabel = "Archive.org • Full Audio",
                sourcePageUrl = "https://archive.org/details/$encodedId",
                playbackMethod = PlaybackMethod.EXOPLAYER_STREAM,
                externalTrackId = stub.identifier,
                channelName = stub.creator
            )
        }

        fun parseArchiveDurationMs(raw: String?): Long {
            if (raw.isNullOrBlank()) return 0L
            val trimmed = raw.trim()
            if (trimmed.contains(":")) {
                val parts = trimmed.split(":")
                return when (parts.size) {
                    2 -> {
                        val m = parts[0].toLongOrNull() ?: 0L
                        val s = parts[1].toDoubleOrNull() ?: 0.0
                        ((m * 60L) + s.toLong()) * 1000L
                    }
                    3 -> {
                        val h = parts[0].toLongOrNull() ?: 0L
                        val m = parts[1].toLongOrNull() ?: 0L
                        val s = parts[2].toDoubleOrNull() ?: 0.0
                        ((h * 3600L) + (m * 60L) + s.toLong()) * 1000L
                    }
                    else -> 0L
                }
            }
            val secs = trimmed.toDoubleOrNull() ?: return 0L
            return (secs * 1000.0).toLong().coerceAtLeast(0L)
        }
    }
}
