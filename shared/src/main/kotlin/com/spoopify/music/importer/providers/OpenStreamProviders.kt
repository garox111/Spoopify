package com.spoopify.music.importer.providers

import com.google.gson.JsonParser
import com.spoopify.music.domain.model.OnlineSearchEngine
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.PlaybackMethod
import com.spoopify.music.domain.model.StreamKind
import com.spoopify.music.importer.OnlineMusicSearchService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Permitted full-length open stream providers playable natively through Media3 ExoPlayer:
 * - Audius public API
 * - Internet Archive audio collection
 * - Jamendo REST API (when user configures a free Jamendo client_id)
 */
class AudiusSearchProvider(private val httpClient: OkHttpClient) : MusicSearchProvider {
    override val engine: OnlineSearchEngine = OnlineSearchEngine.AUDIUS
    @Volatile private var cachedHost: String? = null

    override suspend fun search(query: String, limit: Int, credentials: ProviderCredentials): List<OnlineSearchResult> =
        withContext(Dispatchers.IO) {
            val host = resolveHost()
            val encoded = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name())
            val req = Request.Builder()
                .url("$host/v1/tracks/search?query=$encoded&app_name=Spoopify")
                .header("User-Agent", "SpoopifyAndroid/1.0")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Audius search failed (HTTP ${resp.code})")
                OnlineMusicSearchService.parseAudiusSearchJson(resp.body?.string().orEmpty(), host, limit)
            }
        }

    fun resolveHost(): String {
        cachedHost?.let { return it }
        val req = Request.Builder()
            .url("https://api.audius.co")
            .header("User-Agent", "SpoopifyAndroid/1.0")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Audius discovery unavailable (HTTP ${resp.code})")
            val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
            val host = root.getAsJsonArray("data")?.firstOrNull()?.asString?.trimEnd('/')
                ?: error("No Audius discovery host returned")
            cachedHost = host
            return host
        }
    }
}

class ArchiveOrgSearchProvider(private val httpClient: OkHttpClient) : MusicSearchProvider {
    override val engine: OnlineSearchEngine = OnlineSearchEngine.INTERNET_ARCHIVE

    override suspend fun search(query: String, limit: Int, credentials: ProviderCredentials): List<OnlineSearchResult> =
        withContext(Dispatchers.IO) {
            coroutineScope {
                val encoded = URLEncoder.encode("(${query.trim()}) AND mediatype:(audio)", StandardCharsets.UTF_8.name())
                val url = "https://archive.org/advancedsearch.php?q=$encoded" +
                    "&fl[]=identifier,title,creator&sort[]=downloads+desc&rows=$limit&page=1&output=json"
                val req = Request.Builder().url(url).header("User-Agent", "SpoopifyAndroid/1.0").build()
                val stubs = httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("Archive.org search failed (HTTP ${resp.code})")
                    OnlineMusicSearchService.parseArchiveAdvancedSearchJson(resp.body?.string().orEmpty())
                }
                stubs.take(limit).map { item ->
                    async {
                        val metaUrl = "https://archive.org/metadata/${URLEncoder.encode(item.identifier, StandardCharsets.UTF_8.name())}"
                        val mReq = Request.Builder().url(metaUrl).header("User-Agent", "SpoopifyAndroid/1.0").build()
                        runCatching {
                            httpClient.newCall(mReq).execute().use { r ->
                                if (!r.isSuccessful) null
                                else OnlineMusicSearchService.parseArchiveMetadataJson(item, r.body?.string().orEmpty())
                            }
                        }.getOrNull()
                    }
                }.awaitAll().filterNotNull()
            }
        }
}

class JamendoSearchProvider(private val httpClient: OkHttpClient) : MusicSearchProvider {
    override val engine: OnlineSearchEngine = OnlineSearchEngine.JAMENDO

    override suspend fun search(query: String, limit: Int, credentials: ProviderCredentials): List<OnlineSearchResult> =
        withContext(Dispatchers.IO) {
            val clientId = credentials.jamendoClientId.trim()
            if (clientId.isEmpty()) return@withContext emptyList()
            val encodedQ = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name())
            val encodedId = URLEncoder.encode(clientId, StandardCharsets.UTF_8.name())
            val url = "https://api.jamendo.com/v3.0/tracks/?client_id=$encodedId&format=json&limit=$limit&audioformat=mp32&search=$encodedQ"
            val req = Request.Builder().url(url).header("User-Agent", "SpoopifyAndroid/1.0").build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                parseJamendoJson(resp.body?.string().orEmpty(), limit)
            }
        }

    companion object {
        fun parseJamendoJson(jsonText: String, limit: Int): List<OnlineSearchResult> {
            val root = runCatching { JsonParser.parseString(jsonText).asJsonObject }.getOrNull() ?: return emptyList()
            val results = root.getAsJsonArray("results") ?: return emptyList()
            val out = mutableListOf<OnlineSearchResult>()
            for (el in results) {
                if (out.size >= limit) break
                val obj = el.asJsonObject
                val id = obj.get("id")?.asString ?: continue
                val title = obj.get("name")?.asString?.trim().orEmpty()
                val audio = obj.get("audio")?.asString?.trim().orEmpty()
                if (title.isBlank() || audio.isBlank()) continue
                val artist = obj.get("artist_name")?.asString?.trim().orEmpty().ifBlank { "Jamendo Artist" }
                val album = obj.get("album_name")?.asString?.trim().orEmpty().ifBlank { "Jamendo" }
                val durationSec = obj.get("duration")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
                val image = obj.get("album_image")?.takeIf { !it.isJsonNull }?.asString
                val share = obj.get("shareurl")?.takeIf { !it.isJsonNull }?.asString

                out.add(
                    OnlineSearchResult(
                        id = "jamendo_$id",
                        title = title,
                        artist = artist,
                        album = album,
                        durationMs = durationSec * 1000L,
                        streamUrl = audio,
                        artworkUrl = image,
                        sourceEngine = OnlineSearchEngine.JAMENDO,
                        streamKind = StreamKind.FULL_OPEN_STREAM,
                        matchedSourceLabel = "Jamendo Full Audio",
                        sourcePageUrl = share,
                        mimeHint = "audio/mpeg",
                        playbackMethod = PlaybackMethod.EXOPLAYER_STREAM,
                        externalTrackId = id
                    )
                )
            }
            return out
        }
    }
}
