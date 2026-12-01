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
 * Independent SoundCloud search & oEmbed / Widget integration.
 * - SoundCloud URLs resolve directly via official soundcloud.com/oembed and play via the SoundCloud Widget.
 * - Keyword search uses the official SoundCloud API when a SoundCloud Client ID or OAuth token is provided.
 *   Never strips/bypasses previews or fakes SoundCloud results with iTunes 30s clips.
 */
class SoundCloudSearchProvider(
    private val httpClient: OkHttpClient
) : MusicSearchProvider {

    override val engine: OnlineSearchEngine = OnlineSearchEngine.SOUNDCLOUD

    override suspend fun search(
        query: String,
        limit: Int,
        credentials: ProviderCredentials
    ): List<OnlineSearchResult> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext emptyList()

        if (isSoundCloudUrl(clean)) {
            val resolved = resolveSoundCloudOEmbed(clean)
            return@withContext listOfNotNull(resolved)
        }

        val tokenOrClientId = credentials.soundCloudClientId.trim()
        if (tokenOrClientId.isEmpty()) {
            return@withContext emptyList()
        }

        val encoded = URLEncoder.encode(clean, StandardCharsets.UTF_8.name())
        val reqBuilder = Request.Builder()
            .header("User-Agent", "SpoopifyAndroid/1.0")

        if (tokenOrClientId.length > 48 || tokenOrClientId.startsWith("OAuth ", ignoreCase = true)) {
            val headerVal = if (tokenOrClientId.startsWith("OAuth ", ignoreCase = true)) {
                tokenOrClientId
            } else {
                "OAuth $tokenOrClientId"
            }
            reqBuilder
                .url("https://api.soundcloud.com/tracks?q=$encoded&access=playable,preview&limit=$limit")
                .header("Authorization", headerVal)
        } else {
            val encodedId = URLEncoder.encode(tokenOrClientId, StandardCharsets.UTF_8.name())
            reqBuilder.url("https://api.soundcloud.com/tracks?q=$encoded&access=playable,preview&limit=$limit&client_id=$encodedId")
        }

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("SoundCloud API search failed (HTTP ${resp.code})")
            }
            val raw = parseSoundCloudTracksJson(resp.body?.string().orEmpty(), limit)
            TrackMatcher.deduplicateAndRank(
                candidates = raw,
                targetTitle = clean,
                targetArtist = "",
                rawQuery = clean
            )
        }
    }

    private fun resolveSoundCloudOEmbed(url: String): OnlineSearchResult? {
        val normalizedUrl = if (url.startsWith("http", ignoreCase = true)) url else "https://$url"
        val encoded = URLEncoder.encode(normalizedUrl, StandardCharsets.UTF_8.name())
        val req = Request.Builder()
            .url("https://soundcloud.com/oembed?format=json&url=$encoded")
            .header("User-Agent", "SpoopifyAndroid/1.0")
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val obj = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                val title = obj.get("title")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val author = obj.get("author_name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                    .ifBlank { "SoundCloud" }
                val thumb = obj.get("thumbnail_url")?.takeIf { !it.isJsonNull }?.asString?.trim()
                val (parsedArtist, cleanTitle) = TrackMatcher.parseArtistAndTitle(title, author)
                OnlineSearchResult(
                    id = "sc_url_${normalizedUrl.hashCode()}",
                    title = cleanTitle.ifBlank { title.ifBlank { "SoundCloud Track" } },
                    artist = parsedArtist.ifBlank { author },
                    album = "SoundCloud",
                    durationMs = 0L,
                    streamUrl = normalizedUrl,
                    artworkUrl = thumb,
                    sourceEngine = OnlineSearchEngine.SOUNDCLOUD,
                    streamKind = StreamKind.EMBEDDED_FULL_PLAYER,
                    matchedSourceLabel = "SoundCloud Widget",
                    sourcePageUrl = normalizedUrl,
                    playbackMethod = PlaybackMethod.SOUNDCLOUD_WIDGET,
                    externalTrackId = normalizedUrl,
                    channelName = author,
                    isOfficialUpload = true
                )
            }
        }.getOrNull()
    }

    companion object {
        fun isSoundCloudUrl(url: String): Boolean {
            val lower = url.trim().lowercase()
            return lower.contains("soundcloud.com/") || lower.contains("on.soundcloud.com/")
        }

        fun parseSoundCloudTracksJson(jsonText: String, limit: Int): List<OnlineSearchResult> {
            val arr = runCatching { JsonParser.parseString(jsonText).asJsonArray }.getOrNull() ?: return emptyList()
            val out = mutableListOf<OnlineSearchResult>()
            for (el in arr) {
                if (out.size >= limit) break
                val obj = el.asJsonObject
                val id = obj.get("id")?.takeIf { !it.isJsonNull }?.asLong ?: continue
                val title = obj.get("title")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                if (title.isBlank()) continue
                val access = obj.get("access")?.takeIf { !it.isJsonNull }?.asString?.lowercase() ?: "playable"
                if (access == "blocked") continue

                val userObj = obj.getAsJsonObject("user")
                val uploader = userObj?.get("username")?.takeIf { !it.isJsonNull }?.asString?.trim()
                    ?: "SoundCloud Artist"
                val durationMs = obj.get("duration")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
                val permalink = obj.get("permalink_url")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                val artwork = obj.get("artwork_url")?.takeIf { !it.isJsonNull }?.asString
                    ?.replace("-large.", "-t500x500.")
                val kind = if (access == "preview") StreamKind.PREVIEW_30S else StreamKind.EMBEDDED_FULL_PLAYER
                val badge = if (kind == StreamKind.PREVIEW_30S) "SoundCloud Preview" else "SoundCloud • Full Player"

                out.add(
                    OnlineSearchResult(
                        id = "sc_$id",
                        title = title,
                        artist = uploader,
                        album = "SoundCloud",
                        durationMs = durationMs,
                        streamUrl = permalink,
                        artworkUrl = artwork,
                        sourceEngine = OnlineSearchEngine.SOUNDCLOUD,
                        streamKind = kind,
                        matchedSourceLabel = badge,
                        sourcePageUrl = permalink.ifBlank { null },
                        playbackMethod = if (permalink.isNotBlank()) PlaybackMethod.SOUNDCLOUD_WIDGET else PlaybackMethod.NONE,
                        externalTrackId = permalink.ifBlank { id.toString() },
                        channelName = uploader
                    )
                )
            }
            return out
        }
    }
}
