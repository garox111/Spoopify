package com.spoopify.music.sharing

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.spoopify.music.data.prefs.ShareBindingStore
import com.spoopify.music.data.supabase.SupabaseAuthClient
import com.spoopify.music.data.supabase.SupabaseConfig
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Publishes and resolves cross-device Spoopify share links (`https://open.spoopify/song/<id>`
 * and `https://open.spoopify/playlist/<id>`) via Supabase PostgREST RPC functions.
 */
class ShareRepository(
    private val bindingStore: ShareBindingStore,
    private val authClient: SupabaseAuthClient,
    private val config: SupabaseConfig,
    private val httpClient: OkHttpClient
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val localSongCache = ConcurrentHashMap<String, SharedSongPayload>()
    private val localPlaylistCache = ConcurrentHashMap<String, SharedPlaylistPayload>()
    private val random = SecureRandom()

    suspend fun publishSongShare(track: Track): SharePublishResult = withContext(Dispatchers.IO) {
        val key = "song:${track.sourceUrl?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: track.id}"
        var binding = getOrCreateBinding(key)
        val resolveQuery = SpoopifyLinkCodec.buildResolveQuery(track.title, track.artist)
        val artworkUrl = SpoopifyLinkCodec.resolvePublicArtworkUrl(track.artworkPath, track.sourceUrl)
        val publicSourceUrl = SpoopifyLinkCodec.resolvePublicSourceUrl(track.sourceUrl)

        val localSnapshot = SharedSongPayload(
            shareId = binding.shareId,
            title = track.title.ifBlank { "Untitled Track" },
            artist = track.artist.ifBlank { "Unknown Artist" },
            album = track.album,
            durationMs = track.durationMs.coerceAtLeast(0L),
            artworkUrl = artworkUrl,
            resolveQuery = resolveQuery,
            sourceUrl = publicSourceUrl,
            mimeHint = track.mimeType.ifBlank { "audio/mpeg" },
            isFromLocalCache = true
        )
        localSongCache[binding.shareId] = localSnapshot

        var syncRes = callPublishSongRpc(binding, localSnapshot)
        if (syncRes.isFailure && syncRes.exceptionOrNull()?.message?.contains("ownership mismatch", ignoreCase = true) == true) {
            localSongCache.remove(binding.shareId)
            binding = resetBinding(key)
            val updated = localSnapshot.copy(shareId = binding.shareId)
            localSongCache[binding.shareId] = updated
            syncRes = callPublishSongRpc(binding, updated)
        }

        val finalId = binding.shareId
        SharePublishResult(
            shareId = finalId,
            shareUrl = SpoopifyLinkCodec.buildSongShareUrl(finalId),
            shareTitle = "${track.title} - ${track.artist}",
            shareMessage = SpoopifyLinkCodec.buildSongShareMessage(track.title, track.artist, finalId),
            syncedRemotely = syncRes.isSuccess,
            warningMessage = syncRes.exceptionOrNull()?.let(::friendlyPublishWarning)
        )
    }

    suspend fun publishOnlineResultShare(result: OnlineSearchResult): SharePublishResult = withContext(Dispatchers.IO) {
        val sourceUrl = result.sourcePageUrl?.takeIf { it.isNotBlank() } ?: result.streamUrl
        val syntheticTrack = Track(
            id = result.id,
            title = result.title,
            artist = result.artist,
            album = result.album.ifBlank { "Shared on Spoopify" },
            durationMs = result.durationMs,
            filePath = "",
            artworkPath = result.artworkUrl,
            mimeType = result.mimeHint.orEmpty(),
            sourceUrl = sourceUrl
        )
        publishSongShare(syntheticTrack)
    }

    suspend fun publishPlaylistShare(
        playlist: Playlist,
        orderedTracks: List<Track>
    ): SharePublishResult = withContext(Dispatchers.IO) {
        val key = "playlist:${playlist.id}"
        var binding = getOrCreateBinding(key)
        val firstPublicArt = orderedTracks.firstNotNullOfOrNull {
            SpoopifyLinkCodec.resolvePublicArtworkUrl(it.artworkPath, it.sourceUrl)
        }
        val playlistArt = SpoopifyLinkCodec.resolvePublicArtworkUrl(playlist.artworkPath, null) ?: firstPublicArt

        val limitedTracks = orderedTracks.take(250).mapIndexed { index, track ->
            SharedPlaylistTrackItem(
                position = index,
                title = track.title.ifBlank { "Untitled Track" },
                artist = track.artist.ifBlank { "Unknown Artist" },
                album = track.album,
                durationMs = track.durationMs.coerceAtLeast(0L),
                artworkUrl = SpoopifyLinkCodec.resolvePublicArtworkUrl(track.artworkPath, track.sourceUrl),
                resolveQuery = SpoopifyLinkCodec.buildResolveQuery(track.title, track.artist),
                sourceUrl = SpoopifyLinkCodec.resolvePublicSourceUrl(track.sourceUrl)
            )
        }

        val localSnapshot = SharedPlaylistPayload(
            shareId = binding.shareId,
            name = playlist.name.ifBlank { "Spoopify Playlist" },
            description = playlist.description,
            artworkUrl = playlistArt,
            tracks = limitedTracks,
            trackCount = limitedTracks.size,
            totalDurationMs = limitedTracks.sumOf { it.durationMs },
            isFromLocalCache = true
        )
        localPlaylistCache[binding.shareId] = localSnapshot

        var syncRes = callPublishPlaylistRpc(binding, localSnapshot)
        if (syncRes.isFailure && syncRes.exceptionOrNull()?.message?.contains("ownership mismatch", ignoreCase = true) == true) {
            localPlaylistCache.remove(binding.shareId)
            binding = resetBinding(key)
            val updated = localSnapshot.copy(shareId = binding.shareId)
            localPlaylistCache[binding.shareId] = updated
            syncRes = callPublishPlaylistRpc(binding, updated)
        }

        val finalId = binding.shareId
        SharePublishResult(
            shareId = finalId,
            shareUrl = SpoopifyLinkCodec.buildPlaylistShareUrl(finalId),
            shareTitle = playlist.name,
            shareMessage = SpoopifyLinkCodec.buildPlaylistShareMessage(playlist.name, limitedTracks.size, finalId),
            syncedRemotely = syncRes.isSuccess,
            warningMessage = syncRes.exceptionOrNull()?.let(::friendlyPublishWarning)
        )
    }

    suspend fun fetchSharedSong(shareId: String): Result<SharedSongPayload> = withContext(Dispatchers.IO) {
        val cleanId = SpoopifyLinkCodec.sanitizeShareId(shareId)
        if (!VALID_SHARE_ID_REGEX.matches(cleanId)) {
            return@withContext Result.failure(IllegalArgumentException("Invalid Spoopify song link."))
        }

        val params = JsonObject().apply {
            addProperty("p_share_id", cleanId)
        }
        val rpcRes = executeSupabaseRequest(
            method = "POST",
            path = "/rpc/get_shared_song",
            body = params.toString()
        )

        rpcRes.fold(
            onSuccess = { raw ->
                val parsed = parseSharedSongPayload(raw, cleanId)
                if (parsed != null) {
                    localSongCache[cleanId] = parsed
                    Result.success(parsed)
                } else {
                    localSongCache[cleanId]?.let { return@withContext Result.success(it) }
                    Result.failure(IllegalStateException("This shared song could not be found or was removed."))
                }
            },
            onFailure = { err ->
                localSongCache[cleanId]?.let { return@withContext Result.success(it) }
                Result.failure(IllegalStateException(friendlyFetchError(err, "song")))
            }
        )
    }

    suspend fun fetchSharedPlaylist(shareId: String): Result<SharedPlaylistPayload> = withContext(Dispatchers.IO) {
        val cleanId = SpoopifyLinkCodec.sanitizeShareId(shareId)
        if (!VALID_SHARE_ID_REGEX.matches(cleanId)) {
            return@withContext Result.failure(IllegalArgumentException("Invalid Spoopify playlist link."))
        }

        val params = JsonObject().apply {
            addProperty("p_share_id", cleanId)
        }
        val rpcRes = executeSupabaseRequest(
            method = "POST",
            path = "/rpc/get_shared_playlist",
            body = params.toString()
        )

        rpcRes.fold(
            onSuccess = { raw ->
                val parsed = parseSharedPlaylistPayload(raw, cleanId)
                if (parsed != null) {
                    localPlaylistCache[cleanId] = parsed
                    Result.success(parsed)
                } else {
                    localPlaylistCache[cleanId]?.let { return@withContext Result.success(it) }
                    Result.failure(IllegalStateException("This shared playlist could not be found or was removed."))
                }
            },
            onFailure = { err ->
                localPlaylistCache[cleanId]?.let { return@withContext Result.success(it) }
                Result.failure(IllegalStateException(friendlyFetchError(err, "playlist")))
            }
        )
    }

    private fun callPublishSongRpc(binding: ShareBinding, snapshot: SharedSongPayload): Result<String> {
        val params = JsonObject().apply {
            addProperty("p_share_id", binding.shareId)
            addProperty("p_owner_secret", binding.ownerSecret)
            addProperty("p_title", snapshot.title)
            addProperty("p_artist", snapshot.artist)
            addProperty("p_album", snapshot.album)
            addProperty("p_duration_ms", snapshot.durationMs)
            if (snapshot.artworkUrl != null) addProperty("p_artwork_url", snapshot.artworkUrl) else add("p_artwork_url", null)
            addProperty("p_resolve_query", snapshot.resolveQuery)
            if (snapshot.sourceUrl != null) addProperty("p_source_url", snapshot.sourceUrl) else add("p_source_url", null)
            addProperty("p_mime_hint", snapshot.mimeHint)
        }
        return executeSupabaseRequest("POST", "/rpc/publish_shared_song", params.toString())
    }

    private fun callPublishPlaylistRpc(binding: ShareBinding, snapshot: SharedPlaylistPayload): Result<String> {
        val tracksJson = JsonArray().apply {
            snapshot.tracks.forEach { t ->
                add(
                    JsonObject().apply {
                        addProperty("position", t.position)
                        addProperty("title", t.title)
                        addProperty("artist", t.artist)
                        addProperty("album", t.album)
                        addProperty("durationMs", t.durationMs)
                        if (t.artworkUrl != null) addProperty("artworkUrl", t.artworkUrl)
                        addProperty("resolveQuery", t.resolveQuery)
                        if (t.sourceUrl != null) addProperty("sourceUrl", t.sourceUrl)
                    }
                )
            }
        }
        val params = JsonObject().apply {
            addProperty("p_share_id", binding.shareId)
            addProperty("p_owner_secret", binding.ownerSecret)
            addProperty("p_name", snapshot.name)
            addProperty("p_description", snapshot.description)
            if (snapshot.artworkUrl != null) addProperty("p_artwork_url", snapshot.artworkUrl) else add("p_artwork_url", null)
            add("p_tracks", tracksJson)
            addProperty("p_total_duration_ms", snapshot.totalDurationMs)
        }
        return executeSupabaseRequest("POST", "/rpc/publish_shared_playlist", params.toString())
    }

    private fun executeSupabaseRequest(
        method: String,
        path: String,
        body: String?,
        allowUserJwt: Boolean = true
    ): Result<String> {
        val userJwt = if (allowUserJwt) {
            authClient.currentSessionOrNull()?.takeIf { !it.isExpiredOrExpiring() }?.accessToken
        } else {
            null
        }
        val reqBuilder = Request.Builder()
            .url("${config.restBaseUrl}$path")
            .addHeader("apikey", config.publishableKey)
            .addHeader("Accept", "application/json")

        // New `sb_publishable_...` keys are non-JWT API keys sent solely via `apikey`;
        // only send `Authorization: Bearer ...` for real JWT user tokens or legacy JWT anon keys.
        if (!userJwt.isNullOrBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer $userJwt")
        } else if (config.publishableKey.startsWith("eyJ")) {
            reqBuilder.addHeader("Authorization", "Bearer ${config.publishableKey}")
        }

        when (method) {
            "GET" -> reqBuilder.get()
            "POST" -> reqBuilder
                .addHeader("Content-Type", "application/json")
                .post((body ?: "{}").toRequestBody(jsonMedia))
            else -> error("Unsupported method $method")
        }

        var unauthorizedWithUserJwt = false
        val callResult = runCatching {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.code == 401 && !userJwt.isNullOrBlank()) {
                    unauthorizedWithUserJwt = true
                    throw IllegalStateException("Session token unauthorized")
                }
                if (!resp.isSuccessful) {
                    throw IllegalStateException(parsePostgrestMessage(text, "HTTP ${resp.code}"))
                }
                text
            }
        }
        if (unauthorizedWithUserJwt) {
            return executeSupabaseRequest(method = method, path = path, body = body, allowUserJwt = false)
        }
        return callResult
    }

    private fun parsePostgrestMessage(body: String, fallback: String): String {
        if (body.isBlank()) return fallback
        return runCatching {
            val obj = JsonParser.parseString(body).asJsonObject
            val code = obj.get("code")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
            val msg = obj.get("message")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
            if (code.isNotBlank() && msg.isNotBlank()) "$code: $msg"
            else msg.ifBlank { fallback }
        }.getOrDefault(fallback)
    }

    private fun friendlyPublishWarning(err: Throwable): String {
        val msg = err.message.orEmpty()
        return if (msg.contains("PGRST", ignoreCase = true) || msg.contains("Could not find", ignoreCase = true)) {
            "Spoopify link created locally; apply the Supabase shared-links migration so other devices can resolve it."
        } else {
            "Spoopify link created locally; cloud sync unavailable ($msg)."
        }
    }

    private fun friendlyFetchError(err: Throwable, kind: String): String {
        val msg = err.message.orEmpty()
        return when {
            msg.contains("PGRST", ignoreCase = true) || msg.contains("Could not find", ignoreCase = true) ->
                "Shared ${kind}s require the Supabase shared-links migration to be deployed first."
            else -> "Could not load shared $kind ($msg)."
        }
    }

    private data class ShareBinding(val shareId: String, val ownerSecret: String)

    private fun getOrCreateBinding(storageKey: String): ShareBinding {
        val raw = bindingStore.getBindingRaw(storageKey)
        if (!raw.isNullOrBlank() && raw.contains(':')) {
            val id = raw.substringBefore(':')
            val sec = raw.substringAfter(':')
            if (id.length >= 8 && sec.length >= 12) return ShareBinding(id, sec)
        }
        return resetBinding(storageKey)
    }

    private fun resetBinding(storageKey: String): ShareBinding {
        val binding = ShareBinding(shareId = randomBase62(12), ownerSecret = randomBase62(24))
        bindingStore.saveBindingRaw(storageKey, "${binding.shareId}:${binding.ownerSecret}")
        return binding
    }

    private fun randomBase62(len: Int): String {
        val chars = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
        return buildString(len) {
            repeat(len) { append(chars[random.nextInt(chars.length)]) }
        }
    }

    companion object {
        private const val PREFS_NAME = "spoopify_share_links"
        private val VALID_SHARE_ID_REGEX = Regex("^[A-Za-z0-9_-]{8,40}$")

        internal fun parseSharedSongPayload(raw: String, expectedShareId: String): SharedSongPayload? {
            val parsed = runCatching { JsonParser.parseString(raw) }.getOrNull() ?: return null
            val obj = when {
                parsed.isJsonArray -> parsed.asJsonArray.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
                parsed.isJsonObject -> parsed.asJsonObject
                else -> null
            } ?: return null
            return parseSharedSongObject(obj, expectedShareId)
        }

        internal fun parseSharedSongObject(obj: JsonObject, fallbackShareId: String): SharedSongPayload? {
            val title = obj.str("title").orEmpty().trim()
            if (title.isBlank()) return null
            val shareId = obj.str("share_id") ?: fallbackShareId
            val artist = obj.str("artist")?.ifBlank { "Unknown Artist" } ?: "Unknown Artist"
            return SharedSongPayload(
                shareId = shareId,
                title = title,
                artist = artist,
                album = obj.str("album").orEmpty(),
                durationMs = obj.lng("duration_ms") ?: 0L,
                artworkUrl = obj.str("artwork_url")?.takeIf { it.startsWith("http", ignoreCase = true) },
                resolveQuery = obj.str("resolve_query")?.takeIf { it.isNotBlank() }
                    ?: SpoopifyLinkCodec.buildResolveQuery(title, artist),
                sourceUrl = obj.str("source_url")?.takeIf { it.startsWith("http", ignoreCase = true) },
                mimeHint = obj.str("mime_hint")?.ifBlank { "audio/mpeg" } ?: "audio/mpeg"
            )
        }

        internal fun parseSharedPlaylistPayload(raw: String, expectedShareId: String): SharedPlaylistPayload? {
            val parsed = runCatching { JsonParser.parseString(raw) }.getOrNull() ?: return null
            val obj = when {
                parsed.isJsonArray -> parsed.asJsonArray.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
                parsed.isJsonObject -> parsed.asJsonObject
                else -> null
            } ?: return null
            val name = obj.str("name").orEmpty().trim()
            if (name.isBlank()) return null
            val shareId = obj.str("share_id") ?: expectedShareId
            val tracksEl = obj.get("tracks")?.takeIf { it.isJsonArray }?.asJsonArray
            val parsedTracks = mutableListOf<SharedPlaylistTrackItem>()
            tracksEl?.forEachIndexed { idx, el ->
                if (!el.isJsonObject) return@forEachIndexed
                val tObj = el.asJsonObject
                val title = tObj.str("title").orEmpty().trim()
                if (title.isBlank()) return@forEachIndexed
                val artist = tObj.str("artist")?.ifBlank { "Unknown Artist" } ?: "Unknown Artist"
                val pos = tObj.intVal("position") ?: idx
                parsedTracks.add(
                    SharedPlaylistTrackItem(
                        position = pos,
                        title = title,
                        artist = artist,
                        album = tObj.str("album").orEmpty(),
                        durationMs = tObj.lng("durationMs") ?: tObj.lng("duration_ms") ?: 0L,
                        artworkUrl = (tObj.str("artworkUrl") ?: tObj.str("artwork_url"))
                            ?.takeIf { it.startsWith("http", ignoreCase = true) },
                        resolveQuery = (tObj.str("resolveQuery") ?: tObj.str("resolve_query"))
                            ?.takeIf { it.isNotBlank() }
                            ?: SpoopifyLinkCodec.buildResolveQuery(title, artist),
                        sourceUrl = (tObj.str("sourceUrl") ?: tObj.str("source_url"))
                            ?.takeIf { it.startsWith("http", ignoreCase = true) }
                    )
                )
            }
            val orderedTracks = parsedTracks.sortedBy { it.position }
            return SharedPlaylistPayload(
                shareId = shareId,
                name = name,
                description = obj.str("description").orEmpty(),
                artworkUrl = obj.str("artwork_url")?.takeIf { it.startsWith("http", ignoreCase = true) },
                tracks = orderedTracks,
                trackCount = obj.intVal("track_count") ?: orderedTracks.size,
                totalDurationMs = obj.lng("total_duration_ms") ?: orderedTracks.sumOf { it.durationMs }
            )
        }

        private fun JsonObject.str(key: String): String? =
            get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString

        private fun JsonObject.lng(key: String): Long? =
            get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.let { runCatching { it.asLong }.getOrNull() }

        private fun JsonObject.intVal(key: String): Int? =
            get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() }
    }
}
