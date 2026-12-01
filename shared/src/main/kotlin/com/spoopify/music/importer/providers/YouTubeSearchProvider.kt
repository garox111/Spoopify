package com.spoopify.music.importer.providers

import com.google.gson.JsonParser
import com.spoopify.music.domain.model.OnlineSearchEngine
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.PlaybackMethod
import com.spoopify.music.domain.model.StreamKind
import com.spoopify.music.importer.TrackMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Official YouTube Data API v3 search & YouTube oEmbed lookup.
 * Uses only documented Google APIs and marks playable videos for the official
 * HTML5 YouTube IFrame Player (never yt-dlp or unauthorized audio ripping).
 */
class YouTubeSearchProvider(
    private val httpClient: OkHttpClient
) : MusicSearchProvider {

    override val engine: OnlineSearchEngine = OnlineSearchEngine.YOUTUBE_MUSIC

    override suspend fun search(
        query: String,
        limit: Int,
        credentials: ProviderCredentials
    ): List<OnlineSearchResult> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext emptyList()

        extractYouTubeVideoId(clean)?.let { vid ->
            val single = resolveVideoByUrlOrId(vid, credentials.youtubeApiKey)
            return@withContext listOfNotNull(single)
        }

        val apiKey = credentials.youtubeApiKey.trim()
        if (apiKey.isEmpty()) {
            return@withContext emptyList()
        }

        // Query 1: music category + embeddable official search
        val primaryIds = searchVideoIds(clean, limit.coerceIn(1, 15), musicCategoryOnly = true, apiKey = apiKey)
        // Query 2 fallback: broad video search without videoCategoryId=10 if primary returned nothing
        val allIds = if (primaryIds.isNotEmpty()) {
            primaryIds
        } else {
            searchVideoIds(clean, limit.coerceIn(1, 15), musicCategoryOnly = false, apiKey = apiKey)
        }
        if (allIds.isEmpty()) return@withContext emptyList()

        fetchVideoDetails(allIds, apiKey)
    }

    /**
     * Exact Jukebox+ YtDlpDownloader searchMusic(SPOTIFY) strategy:
     * Try "<query> official audio" first; if no results found, retry with "<query>".
     */
    suspend fun searchWithOfficialAudioFallback(
        query: String,
        limit: Int,
        credentials: ProviderCredentials
    ): Pair<String, List<OnlineSearchResult>> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext "" to emptyList()
        val apiKey = credentials.youtubeApiKey.trim()
        if (apiKey.isEmpty()) return@withContext "" to emptyList()

        val officialQuery = TrackMatcher.buildSpotifyTextOfficialQuery(clean)
        val firstIds = searchVideoIds(officialQuery, limit.coerceIn(1, 15), musicCategoryOnly = false, apiKey = apiKey)
        if (firstIds.isNotEmpty()) {
            return@withContext "ytsearch$limit:$officialQuery" to fetchVideoDetails(firstIds, apiKey)
        }

        val fallbackIds = searchVideoIds(clean, limit.coerceIn(1, 15), musicCategoryOnly = false, apiKey = apiKey)
        val results = if (fallbackIds.isNotEmpty()) fetchVideoDetails(fallbackIds, apiKey) else emptyList()
        "ytsearch$limit:$clean" to results
    }

    /**
     * Exact Jukebox+ SoundCloud fallback ("ytsearch<limit>:<query>").
     */
    suspend fun searchPlainFallback(
        query: String,
        limit: Int,
        credentials: ProviderCredentials
    ): List<OnlineSearchResult> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        val apiKey = credentials.youtubeApiKey.trim()
        if (clean.isEmpty() || apiKey.isEmpty()) return@withContext emptyList()
        val ids = searchVideoIds(clean, limit.coerceIn(1, 15), musicCategoryOnly = false, apiKey = apiKey)
        if (ids.isEmpty()) emptyList() else fetchVideoDetails(ids, apiKey)
    }

    suspend fun searchOfficialAndFallback(
        artist: String,
        title: String,
        limit: Int,
        credentials: ProviderCredentials
    ): List<OnlineSearchResult> = withContext(Dispatchers.IO) {
        val apiKey = credentials.youtubeApiKey.trim()
        if (apiKey.isEmpty()) return@withContext emptyList()

        val officialQuery = TrackMatcher.buildOfficialAudioQuery(artist, title)
        val fallbackQuery = TrackMatcher.buildSearchQuery(artist, title).ifBlank { title }

        val firstIds = if (officialQuery.isNotBlank()) {
            searchVideoIds(officialQuery, limit.coerceIn(1, 12), musicCategoryOnly = true, apiKey = apiKey)
        } else {
            emptyList()
        }

        val extraIds = if (firstIds.size < 4 && fallbackQuery != officialQuery) {
            searchVideoIds(fallbackQuery, limit.coerceIn(1, 10), musicCategoryOnly = false, apiKey = apiKey)
        } else {
            emptyList()
        }

        val mergedIds = (firstIds + extraIds).distinct().take(limit.coerceIn(1, 18))
        if (mergedIds.isEmpty()) return@withContext emptyList()
        fetchVideoDetails(mergedIds, apiKey)
    }

    private fun resolveVideoByUrlOrId(videoId: String, apiKey: String): OnlineSearchResult? {
        if (apiKey.isNotBlank()) {
            val fromApi = runCatching { fetchVideoDetails(listOf(videoId), apiKey) }.getOrNull()?.firstOrNull()
            if (fromApi != null) return fromApi
        }
        // Keyless fallback via YouTube official public oEmbed
        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        val encoded = URLEncoder.encode(watchUrl, StandardCharsets.UTF_8.name())
        val req = Request.Builder()
            .url("https://www.youtube.com/oembed?url=$encoded&format=json")
            .header("User-Agent", "SpoopifyAndroid/1.0")
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val obj = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                val title = decodeHtmlEntities(obj.get("title")?.asString.orEmpty())
                val author = decodeHtmlEntities(obj.get("author_name")?.asString.orEmpty())
                val thumb = obj.get("thumbnail_url")?.asString
                val (parsedArt, cleanTitle) = TrackMatcher.parseArtistAndTitle(title, author)
                OnlineSearchResult(
                    id = "yt_$videoId",
                    title = cleanTitle.ifBlank { title },
                    artist = parsedArt.ifBlank { author.ifBlank { "YouTube" } },
                    album = "YouTube",
                    durationMs = 0L,
                    streamUrl = watchUrl,
                    artworkUrl = thumb ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                    sourceEngine = if (author.endsWith("- Topic", ignoreCase = true)) {
                        OnlineSearchEngine.YOUTUBE_MUSIC
                    } else {
                        OnlineSearchEngine.YOUTUBE
                    },
                    streamKind = StreamKind.EMBEDDED_FULL_PLAYER,
                    matchedSourceLabel = "YouTube Official Player",
                    sourcePageUrl = watchUrl,
                    playbackMethod = PlaybackMethod.YOUTUBE_IFRAME,
                    externalTrackId = videoId,
                    channelName = author,
                    isOfficialUpload = author.endsWith("- Topic", ignoreCase = true) || author.endsWith("VEVO", ignoreCase = true)
                )
            }
        }.getOrNull()
    }

    private fun searchVideoIds(
        query: String,
        maxResults: Int,
        musicCategoryOnly: Boolean,
        apiKey: String
    ): List<String> {
        val encodedQ = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val encodedKey = URLEncoder.encode(apiKey, StandardCharsets.UTF_8.name())
        val catParam = if (musicCategoryOnly) "&videoCategoryId=10" else ""
        val url = "https://www.googleapis.com/youtube/v3/search" +
            "?part=snippet&type=video&videoEmbeddable=true&maxResults=$maxResults$catParam&q=$encodedQ&key=$encodedKey"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "SpoopifyAndroid/1.0")
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use emptyList()
            parseYouTubeSearchVideoIds(resp.body?.string().orEmpty())
        }
    }

    private fun fetchVideoDetails(videoIds: List<String>, apiKey: String): List<OnlineSearchResult> {
        val encodedIds = URLEncoder.encode(videoIds.joinToString(","), StandardCharsets.UTF_8.name())
        val encodedKey = URLEncoder.encode(apiKey, StandardCharsets.UTF_8.name())
        val url = "https://www.googleapis.com/youtube/v3/videos" +
            "?part=snippet,contentDetails,status&id=$encodedIds&key=$encodedKey"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "SpoopifyAndroid/1.0")
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use emptyList()
            parseYouTubeVideosJson(resp.body?.string().orEmpty())
        }
    }

    companion object {
        fun isYouTubeUrl(url: String): Boolean = extractYouTubeVideoId(url) != null

        fun extractYouTubeVideoId(url: String): String? {
            val trimmed = url.trim()
            val vMatch = Regex("""(?:youtube\.com|music\.youtube\.com)/watch\?[^#\s]*\bv=([A-Za-z0-9_-]{11})""", RegexOption.IGNORE_CASE)
                .find(trimmed)
            if (vMatch != null) return vMatch.groupValues[1]

            val shortMatch = Regex("""youtu\.be/([A-Za-z0-9_-]{11})""", RegexOption.IGNORE_CASE).find(trimmed)
            if (shortMatch != null) return shortMatch.groupValues[1]

            val embedMatch = Regex("""youtube\.com/embed/([A-Za-z0-9_-]{11})""", RegexOption.IGNORE_CASE).find(trimmed)
            return embedMatch?.groupValues?.getOrNull(1)
        }

        fun parseYouTubeSearchVideoIds(jsonText: String): List<String> {
            val root = runCatching { JsonParser.parseString(jsonText).asJsonObject }.getOrNull() ?: return emptyList()
            val items = root.getAsJsonArray("items") ?: return emptyList()
            val out = mutableListOf<String>()
            for (el in items) {
                val id = el.asJsonObject.getAsJsonObject("id")?.get("videoId")?.asString
                if (!id.isNullOrBlank()) out.add(id)
            }
            return out
        }

        fun parseYouTubeVideosJson(jsonText: String): List<OnlineSearchResult> {
            val root = runCatching { JsonParser.parseString(jsonText).asJsonObject }.getOrNull() ?: return emptyList()
            val items = root.getAsJsonArray("items") ?: return emptyList()
            val out = mutableListOf<OnlineSearchResult>()
            for (el in items) {
                val obj = el.asJsonObject
                val videoId = obj.get("id")?.asString ?: continue
                val snippet = obj.getAsJsonObject("snippet") ?: continue
                val content = obj.getAsJsonObject("contentDetails")
                val status = obj.getAsJsonObject("status")

                val rawTitle = decodeHtmlEntities(snippet.get("title")?.asString.orEmpty())
                if (rawTitle.isBlank()) continue
                val channel = decodeHtmlEntities(snippet.get("channelTitle")?.asString.orEmpty())
                val embeddable = status?.get("embeddable")?.takeIf { !it.isJsonNull }?.asBoolean ?: true
                val durationMs = parseIsoDurationMs(content?.get("duration")?.takeIf { !it.isJsonNull }?.asString)

                val thumbs = snippet.getAsJsonObject("thumbnails")
                val artUrl = thumbs?.getAsJsonObject("high")?.get("url")?.asString
                    ?: thumbs?.getAsJsonObject("medium")?.get("url")?.asString
                    ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

                val (parsedArtist, cleanTitle) = TrackMatcher.parseArtistAndTitle(rawTitle, channel)
                val isTopic = channel.endsWith("- Topic", ignoreCase = true)
                val isVevo = channel.endsWith("VEVO", ignoreCase = true)
                val (versionTag, _) = TrackMatcher.detectVersionTag(rawTitle, channel)
                val watchUrl = "https://www.youtube.com/watch?v=$videoId"

                val engine = if (isTopic) OnlineSearchEngine.YOUTUBE_MUSIC else OnlineSearchEngine.YOUTUBE
                val streamKind = if (embeddable) StreamKind.EMBEDDED_FULL_PLAYER else StreamKind.METADATA_ONLY
                val playbackMethod = if (embeddable) PlaybackMethod.YOUTUBE_IFRAME else PlaybackMethod.NONE
                val badgeLabel = when {
                    !embeddable -> "YouTube (Watch on YouTube only)"
                    isTopic -> "YouTube Music • Full Player"
                    else -> "YouTube • Full Player"
                }

                out.add(
                    OnlineSearchResult(
                        id = "yt_$videoId",
                        title = cleanTitle.ifBlank { rawTitle },
                        artist = parsedArtist.ifBlank { channel.ifBlank { "YouTube" } },
                        album = if (isTopic) "YouTube Music" else "YouTube",
                        durationMs = durationMs,
                        streamUrl = watchUrl,
                        artworkUrl = artUrl,
                        sourceEngine = engine,
                        streamKind = streamKind,
                        matchedSourceLabel = badgeLabel,
                        sourcePageUrl = watchUrl,
                        playbackMethod = playbackMethod,
                        externalTrackId = videoId,
                        channelName = channel,
                        isOfficialUpload = isTopic || isVevo,
                        versionTag = versionTag
                    )
                )
            }
            return out
        }

        fun parseIsoDurationMs(iso: String?): Long {
            if (iso.isNullOrBlank()) return 0L
            val match = Regex("""^PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?$""").find(iso.trim()) ?: return 0L
            val h = match.groupValues[1].toLongOrNull() ?: 0L
            val m = match.groupValues[2].toLongOrNull() ?: 0L
            val s = match.groupValues[3].toLongOrNull() ?: 0L
            return ((h * 3600L) + (m * 60L) + s) * 1000L
        }

        fun decodeHtmlEntities(input: String): String {
            return input
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .trim()
        }
    }
}
