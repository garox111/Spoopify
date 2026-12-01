package com.spoopify.music.importer

import com.google.gson.JsonParser
import com.spoopify.music.importer.providers.YouTubeSearchProvider
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Resolves direct playable YouTube audio stream URLs via YouTube InnerTube `/youtubei/v1/player`
 * over pooled OkHttp connections (~200-500ms vs 10-20s spawning Python yt-dlp subprocesses).
 *
 * Also manages an expiration-respecting [StreamSpecCache] so recently resolved URLs
 * reuse cleanly without redundant resolution requests.
 */
class FastYouTubeAudioResolver(
    httpClient: OkHttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL
) {
    private val playerClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .build()

    private val visitorLock = Any()
    @Volatile
    private var cachedVisitorData: String? = null
    @Volatile
    private var cachedVisitorDataAtMs: Long = 0L

    fun resolveDirectAudio(
        targetUrl: String,
        lowData: Boolean,
        cancelToken: AtomicBoolean
    ): YtDlpDownloader.ExtractedStreamSpec? {
        if (cancelToken.get()) return null
        val videoId = YouTubeSearchProvider.extractYouTubeVideoId(targetUrl) ?: return null

        // VISIONOS provides un-PO-tokened full-range HTTPS audio (0% -> 100%) once visitorData is attached.
        val existingVisitor = getCachedVisitorDataOrNull()
        val firstVisionOs = requestClientPlayerSpec(
            videoId = videoId,
            clientName = "VISIONOS",
            clientVersion = "1.02",
            clientNameId = "101",
            userAgent = VISIONOS_USER_AGENT,
            extraContextJson = VISIONOS_CONTEXT_JSON,
            visitorData = existingVisitor,
            lowData = lowData,
            cancelToken = cancelToken
        )
        if (firstVisionOs != null) return firstVisionOs
        if (cancelToken.get()) return null

        val freshVisitor = fetchAndCacheVisitorData(videoId, cancelToken)
        if (!freshVisitor.isNullOrBlank() && freshVisitor != existingVisitor) {
            val retryVisionOs = requestClientPlayerSpec(
                videoId = videoId,
                clientName = "VISIONOS",
                clientVersion = "1.02",
                clientNameId = "101",
                userAgent = VISIONOS_USER_AGENT,
                extraContextJson = VISIONOS_CONTEXT_JSON,
                visitorData = freshVisitor,
                lowData = lowData,
                cancelToken = cancelToken
            )
            if (retryVisionOs != null) return retryVisionOs
            if (cancelToken.get()) return null
        }

        val activeVisitor = freshVisitor ?: existingVisitor
        val vrSpec = requestClientPlayerSpec(
            videoId = videoId,
            clientName = "ANDROID_VR",
            clientVersion = "1.60.19",
            clientNameId = "28",
            userAgent = ANDROID_VR_USER_AGENT,
            extraContextJson = """"androidSdkVersion":32,"osName":"Android","osVersion":"12"""",
            visitorData = activeVisitor,
            lowData = lowData,
            cancelToken = cancelToken
        )
        if (vrSpec != null) return vrSpec
        if (cancelToken.get()) return null

        return requestClientPlayerSpec(
            videoId = videoId,
            clientName = "IOS",
            clientVersion = "20.10.4",
            clientNameId = "5",
            userAgent = IOS_USER_AGENT,
            extraContextJson = """"deviceMake":"Apple","deviceModel":"iPhone16,2","osName":"iPhone","osVersion":"18.3.2.22D82"""",
            visitorData = activeVisitor,
            lowData = lowData,
            cancelToken = cancelToken
        )
    }

    private fun getCachedVisitorDataOrNull(): String? {
        val v = cachedVisitorData ?: return null
        return if (System.currentTimeMillis() - cachedVisitorDataAtMs <= VISITOR_DATA_TTL_MS) v else null
    }

    private fun fetchAndCacheVisitorData(videoId: String, cancelToken: AtomicBoolean): String? {
        if (cancelToken.get()) return null
        synchronized(visitorLock) {
            getCachedVisitorDataOrNull()?.let { return it }
            val fromApi = runCatching {
                val body = """{"context":{"client":{"clientName":"VISIONOS","clientVersion":"1.02","hl":"en","gl":"US"}}}"""
                val req = Request.Builder()
                    .url("$baseUrl/youtubei/v1/visitor_id?prettyPrint=false")
                    .header("User-Agent", VISIONOS_USER_AGENT)
                    .header("Content-Type", "application/json")
                    .header("Origin", "https://www.youtube.com")
                    .header("X-YouTube-Client-Name", "101")
                    .header("X-YouTube-Client-Version", "1.02")
                    .post(body.toRequestBody(JSON_MEDIA))
                    .build()
                playerClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val raw = resp.body?.string().orEmpty()
                    if (!raw.trimStart().startsWith("{")) return@use null
                    JsonParser.parseString(raw).asJsonObject
                        .getAsJsonObject("responseContext")
                        ?.get("visitorData")
                        ?.takeIf { !it.isJsonNull }
                        ?.asString
                        ?.takeIf { it.isNotBlank() }
                }
            }.getOrNull()

            val resolved = fromApi ?: runCatching {
                if (cancelToken.get()) return@runCatching null
                val req = Request.Builder()
                    .url("$baseUrl/embed/$videoId")
                    .header("User-Agent", VISIONOS_USER_AGENT)
                    .build()
                playerClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val html = resp.body?.string().orEmpty()
                    VISITOR_DATA_REGEX.find(html)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
                }
            }.getOrNull()

            if (!resolved.isNullOrBlank()) {
                cachedVisitorData = resolved
                cachedVisitorDataAtMs = System.currentTimeMillis()
            }
            return resolved
        }
    }

    private fun requestClientPlayerSpec(
        videoId: String,
        clientName: String,
        clientVersion: String,
        clientNameId: String,
        userAgent: String,
        extraContextJson: String,
        visitorData: String?,
        lowData: Boolean,
        cancelToken: AtomicBoolean
    ): YtDlpDownloader.ExtractedStreamSpec? {
        if (cancelToken.get()) return null
        val visitorField = if (!visitorData.isNullOrBlank()) {
            ""","visitorData":"$visitorData""""
        } else {
            ""
        }
        val payload = """
            {"context":{"client":{"clientName":"$clientName","clientVersion":"$clientVersion","hl":"en","gl":"US",$extraContextJson$visitorField}},"videoId":"$videoId","contentCheckOk":true,"racyCheckOk":true}
        """.trimIndent()
        val reqBuilder = Request.Builder()
            .url("$baseUrl/youtubei/v1/player?prettyPrint=false")
            .header("User-Agent", userAgent)
            .header("Content-Type", "application/json")
            .header("Origin", "https://www.youtube.com")
            .header("X-YouTube-Client-Name", clientNameId)
            .header("X-YouTube-Client-Version", clientVersion)
        if (!visitorData.isNullOrBlank()) {
            reqBuilder.header("X-Goog-Visitor-Id", visitorData)
        }
        val req = reqBuilder.post(payload.toRequestBody(JSON_MEDIA)).build()

        val call = playerClient.newCall(req)
        return runCatching {
            if (cancelToken.get()) {
                call.cancel()
                return@runCatching null
            }
            call.execute().use { resp ->
                if (!resp.isSuccessful || cancelToken.get()) return@use null
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) return@use null
                parsePlayerResponseJson(
                    jsonText = body,
                    lowData = lowData,
                    clientUserAgent = userAgent,
                    sourceLabel = "InnerTube $clientName"
                )
            }
        }.getOrNull()
    }

    class StreamSpecCache(
        private val maxEntries: Int = 64,
        private val clockMs: () -> Long = { System.currentTimeMillis() }
    ) {
        data class CachedItem(
            val spec: YtDlpDownloader.ExtractedStreamSpec,
            val sourceLabel: String,
            val expiresAtMs: Long
        )

        private val entries = object : LinkedHashMap<String, CachedItem>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedItem>?): Boolean {
                return size > maxEntries
            }
        }

        private fun buildKey(target: String, lowData: Boolean): String = "${target.trim()}|$lowData"

        fun getIfValid(target: String, lowData: Boolean): Pair<YtDlpDownloader.ExtractedStreamSpec, String>? {
            val now = clockMs()
            val key = buildKey(target, lowData)
            synchronized(entries) {
                val hit = entries[key] ?: return null
                if (now >= hit.expiresAtMs) {
                    entries.remove(key)
                    return null
                }
                return hit.spec to hit.sourceLabel
            }
        }

        fun put(target: String, lowData: Boolean, spec: YtDlpDownloader.ExtractedStreamSpec, sourceLabel: String) {
            val now = clockMs()
            val expiryMs = computeSafeExpirationMs(spec.url, now)
            if (expiryMs <= now) return
            val key = buildKey(target, lowData)
            synchronized(entries) {
                entries[key] = CachedItem(spec, sourceLabel, expiryMs)
            }
        }

        fun invalidateTarget(target: String) {
            val prefix = "${target.trim()}|"
            synchronized(entries) {
                val toRemove = entries.keys.filter { it.startsWith(prefix) }
                toRemove.forEach { entries.remove(it) }
            }
        }

        fun clear() {
            synchronized(entries) { entries.clear() }
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://www.youtube.com"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val VISIONOS_USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
        private const val VISIONOS_CONTEXT_JSON =
            """"deviceMake":"Apple","deviceModel":"RealityDevice17,1","userAgent":"Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15","osName":"visionOS","osVersion":"26.5.23O471""""
        private const val ANDROID_VR_USER_AGENT =
            "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12; en_US) gzip"
        private const val IOS_USER_AGENT =
            "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X; en_US)"
        private val EXPIRE_PARAM_REGEX = Regex("""[?&]expire=(\d+)""")
        private val VISITOR_DATA_REGEX = Regex(""""visitorData"\s*:\s*"([^"]+)"""")
        private const val VISITOR_DATA_TTL_MS = 15L * 60L * 1000L
        private const val DEFAULT_CACHE_TTL_MS = 20L * 60L * 1000L
        private const val EXPIRY_SAFETY_MARGIN_MS = 120_000L

        fun computeSafeExpirationMs(url: String, nowMs: Long = System.currentTimeMillis()): Long {
            val urlExpireSec = EXPIRE_PARAM_REGEX.find(url)?.groupValues?.getOrNull(1)?.toLongOrNull()
            return if (urlExpireSec != null && urlExpireSec > 0L) {
                val urlExpireMs = (urlExpireSec * 1000L) - EXPIRY_SAFETY_MARGIN_MS
                minOf(urlExpireMs, nowMs + 60L * 60L * 1000L)
            } else {
                nowMs + DEFAULT_CACHE_TTL_MS
            }
        }

        fun parsePlayerResponseJson(
            jsonText: String,
            lowData: Boolean,
            clientUserAgent: String = ANDROID_VR_USER_AGENT,
            sourceLabel: String = "InnerTube Direct"
        ): YtDlpDownloader.ExtractedStreamSpec? {
            val root = runCatching { JsonParser.parseString(jsonText).asJsonObject }.getOrNull() ?: return null
            val status = root.getAsJsonObject("playabilityStatus")
                ?.get("status")
                ?.takeIf { !it.isJsonNull }
                ?.asString
                .orEmpty()
            if (status.isNotBlank() && !status.equals("OK", ignoreCase = true)) {
                return null
            }

            val streamingData = root.getAsJsonObject("streamingData") ?: return null
            val adaptiveFormats = streamingData.getAsJsonArray("adaptiveFormats") ?: return null

            val details = root.getAsJsonObject("videoDetails")
            val title = details?.get("title")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
            val author = details?.get("author")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
            val durMs = details?.get("lengthSeconds")?.takeIf { !it.isJsonNull }?.asString?.toLongOrNull()
                ?.let { it * 1000L } ?: 0L

            data class CandidateFmt(
                val url: String,
                val ext: String,
                val codec: String,
                val bitrateKbps: Int,
                val contentLen: Long,
                val isWebmOpus: Boolean
            )

            val candidates = mutableListOf<CandidateFmt>()
            for (el in adaptiveFormats) {
                if (!el.isJsonObject) continue
                val fmt = el.asJsonObject
                val mime = fmt.get("mimeType")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                if (!mime.startsWith("audio/", ignoreCase = true)) continue

                // Skip ciphered entries safely so caller can fall back to yt-dlp QuickJS deciphering
                if (fmt.has("signatureCipher") || fmt.has("cipher")) continue
                val url = fmt.get("url")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                if (url.isBlank() || !url.startsWith("http", ignoreCase = true)) continue

                val isWebm = mime.contains("webm", ignoreCase = true)
                val ext = when {
                    isWebm -> "webm"
                    mime.contains("mp4", ignoreCase = true) -> "m4a"
                    mime.contains("mpeg", ignoreCase = true) -> "mp3"
                    else -> "m4a"
                }
                val codec = mime.substringAfter("codecs=\"", "").substringBefore('"').ifBlank {
                    if (isWebm) "opus" else "aac"
                }
                val bps = fmt.get("averageBitrate")?.takeIf { !it.isJsonNull }?.asLong
                    ?: fmt.get("bitrate")?.takeIf { !it.isJsonNull }?.asLong
                    ?: 128_000L
                val kbps = (bps / 1000L).toInt().coerceIn(8, 320)
                val contentLen = fmt.get("contentLength")?.takeIf { !it.isJsonNull }?.asString?.toLongOrNull() ?: -1L

                candidates.add(
                    CandidateFmt(
                        url = url,
                        ext = ext,
                        codec = codec,
                        bitrateKbps = kbps,
                        contentLen = contentLen,
                        isWebmOpus = isWebm
                    )
                )
            }

            if (candidates.isEmpty()) return null

            val chosen = if (lowData) {
                val under96 = candidates.filter { it.bitrateKbps <= 96 }
                val pool = under96.ifEmpty { candidates.filter { it.bitrateKbps <= 128 } }.ifEmpty { candidates }
                pool.sortedWith(
                    compareByDescending<CandidateFmt> { it.isWebmOpus }
                        .thenBy { it.bitrateKbps }
                ).first()
            } else {
                // Prefer WebM/Opus (header at byte 0 -> fastest FFmpeg probe) with best bitrate
                candidates.sortedWith(
                    compareByDescending<CandidateFmt> { it.isWebmOpus }
                        .thenByDescending { it.bitrateKbps }
                ).first()
            }

            return YtDlpDownloader.ExtractedStreamSpec(
                url = chosen.url,
                headers = mapOf("User-Agent" to clientUserAgent),
                ext = chosen.ext,
                codec = chosen.codec,
                protocol = "https",
                contentLength = chosen.contentLen,
                bitrateKbps = chosen.bitrateKbps,
                title = title,
                artist = author,
                durationMs = durMs
            )
        }
    }
}
