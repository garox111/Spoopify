package com.spoopify.music.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.spoopify.music.data.prefs.UserSettings
import com.spoopify.music.domain.model.AudioQualityProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.Source
import okio.buffer
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Centralizes HTTP connection pooling, HTTP response disk caching (25 MB),
 * ConnectivityManager metered/unmetered detection, Data Saver policy decisions,
 * and live session bandwidth counters.
 */
class NetworkOptimizer(context: Context) {

    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val httpBytes = AtomicLong(0L)
    private val mediaBytes = AtomicLong(0L)
    private val cacheHits = AtomicLong(0L)
    private val savedBytes = AtomicLong(0L)

    private val _networkStatus = MutableStateFlow(readCurrentNetworkStatus())
    val networkStatus: StateFlow<NetworkStatus> = _networkStatus.asStateFlow()

    private val _usageStats = MutableStateFlow(NetworkUsageSnapshot())
    val usageStats: StateFlow<NetworkUsageSnapshot> = _usageStats.asStateFlow()

    val httpCacheDir = File(appContext.cacheDir, "spoopify_http_cache")

    val sharedOkHttpClient: OkHttpClient by lazy {
        val countingInterceptor = Interceptor { chain ->
            val response = chain.proceed(chain.request())
            if (response.networkResponse == null && response.cacheResponse != null) {
                val cachedLen = response.body?.contentLength()?.coerceAtLeast(0L) ?: 0L
                recordCacheHit(cachedLen)
                return@Interceptor response
            }
            val body = response.body ?: return@Interceptor response
            response.newBuilder()
                .body(CountingResponseBody(body) { delta -> recordHttpBytes(delta) })
                .build()
        }

        OkHttpClient.Builder()
            .cache(Cache(httpCacheDir, 25L * 1024L * 1024L))
            .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .retryOnConnectionFailure(true)
            .addNetworkInterceptor(countingInterceptor)
            .addInterceptor { chain ->
                val resp = chain.proceed(chain.request())
                if (resp.networkResponse == null && resp.cacheResponse != null) {
                    val cachedLen = resp.body?.contentLength()?.coerceAtLeast(0L) ?: 0L
                    recordCacheHit(cachedLen)
                }
                resp
            }
            .build()
    }

    init {
        registerNetworkCallback()
    }

    private fun registerNetworkCallback() {
        val cm = connectivityManager ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    _networkStatus.value = readCurrentNetworkStatus()
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    _networkStatus.value = evaluateCapabilities(networkCapabilities)
                }

                override fun onLost(network: Network) {
                    _networkStatus.value = readCurrentNetworkStatus()
                }
            })
        }
    }

    private fun readCurrentNetworkStatus(): NetworkStatus {
        val cm = connectivityManager ?: return NetworkStatus()
        val active = cm.activeNetwork ?: return NetworkStatus(isConnected = false, isMetered = false, isWifiOrUnmetered = false)
        val caps = cm.getNetworkCapabilities(active)
            ?: return NetworkStatus(isConnected = false, isMetered = false, isWifiOrUnmetered = false)
        return evaluateCapabilities(caps)
    }

    private fun evaluateCapabilities(caps: NetworkCapabilities): NetworkStatus {
        val connected = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val unmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        return NetworkStatus(
            isConnected = connected,
            isMetered = connected && !unmetered,
            isWifiOrUnmetered = connected && unmetered
        )
    }

    fun isDataSaverActive(settings: UserSettings): Boolean {
        if (settings.dataSaverEnabled) return true
        return settings.autoDataSaverOnMobile && _networkStatus.value.isMetered
    }

    fun shouldFetchRemoteArtwork(settings: UserSettings): Boolean {
        if (!settings.wifiOnlyArtwork) return true
        return !_networkStatus.value.isMetered
    }

    fun effectiveSearchLimit(settings: UserSettings): Int {
        return if (isDataSaverActive(settings)) 5 else 8
    }

    fun effectiveStreamBitrateKbps(settings: UserSettings): Int {
        if (settings.audioQuality.isLowBitrate) {
            return (settings.audioQuality.bitrateBps / 1000).coerceIn(8, 192)
        }
        return if (isDataSaverActive(settings)) 96 else 192
    }

    fun recordHttpBytes(bytes: Long) {
        if (bytes <= 0L) return
        httpBytes.addAndGet(bytes)
        publishUsage()
    }

    fun recordMediaBytes(bytes: Long) {
        if (bytes <= 0L) return
        mediaBytes.addAndGet(bytes)
        publishUsage()
    }

    fun recordCacheHit(bytesSaved: Long = 0L) {
        cacheHits.incrementAndGet()
        if (bytesSaved > 0L) savedBytes.addAndGet(bytesSaved)
        publishUsage()
    }

    fun recordBandwidthSaved(bytesSaved: Long) {
        if (bytesSaved <= 0L) return
        savedBytes.addAndGet(bytesSaved)
        publishUsage()
    }

    fun resetUsageStats() {
        httpBytes.set(0L)
        mediaBytes.set(0L)
        cacheHits.set(0L)
        savedBytes.set(0L)
        publishUsage()
    }

    fun clearHttpCache(): Long {
        val dirSize = httpCacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        runCatching { sharedOkHttpClient.cache?.evictAll() }
        return dirSize
    }

    private fun publishUsage() {
        _usageStats.value = NetworkUsageSnapshot(
            httpBytesReceived = httpBytes.get(),
            mediaBytesDownloaded = mediaBytes.get(),
            cacheHitsCount = cacheHits.get(),
            estimatedBytesSaved = savedBytes.get()
        )
    }

    private class CountingResponseBody(
        private val delegate: ResponseBody,
        private val onBytesRead: (Long) -> Unit
    ) : ResponseBody() {
        private var bufferedSource: BufferedSource? = null

        override fun contentType() = delegate.contentType()
        override fun contentLength() = delegate.contentLength()

        override fun source(): BufferedSource {
            if (bufferedSource == null) {
                bufferedSource = wrapSource(delegate.source()).buffer()
            }
            return bufferedSource!!
        }

        private fun wrapSource(source: Source): Source {
            return object : ForwardingSource(source) {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    val read = super.read(sink, byteCount)
                    if (read > 0L) onBytesRead(read)
                    return read
                }
            }
        }
    }
}
