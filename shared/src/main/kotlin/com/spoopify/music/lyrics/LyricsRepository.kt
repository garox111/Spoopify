package com.spoopify.music.lyrics

import com.spoopify.music.domain.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates track-aware lyrics loading, persistent offline caching, in-flight request
 * deduplication, obsolete request cancellation on rapid track switching, and timing offsets.
 */
class LyricsRepository(
    private val cacheStore: LyricsCacheStore,
    private val providers: List<LyricsProvider>,
    private val isOnline: () -> Boolean = { true },
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val stateMutex = Mutex()
    private val inFlight = LinkedHashMap<String, Deferred<LyricsUiState>>()

    private val _uiState = MutableStateFlow<LyricsUiState>(LyricsUiState.Empty)
    val uiState: StateFlow<LyricsUiState> = _uiState.asStateFlow()

    @Volatile
    private var currentTrack: Track? = null
    @Volatile
    private var currentQuery: LyricsQuery? = null
    @Volatile
    private var lyricsScreenVisible: Boolean = false
    @Volatile
    private var activeLoadJob: Job? = null

    fun setLyricsScreenVisible(visible: Boolean) {
        if (lyricsScreenVisible == visible) return
        lyricsScreenVisible = visible
        if (visible) {
            val track = currentTrack ?: return
            val query = currentQuery ?: return
            val state = _uiState.value
            val needsLoad = state is LyricsUiState.Empty ||
                (state is LyricsUiState.Error && state.cacheKey == query.cacheKeyIdentity && isOnline()) ||
                (state is LyricsUiState.Unavailable && state.cacheKey == query.cacheKeyIdentity &&
                    !state.isInstrumental && cacheStore.get(query.cacheKeyIdentity, isOnline()) is LyricsCacheStore.LookupResult.Miss)
            if (needsLoad || state !is LyricsUiState.Ready || state.cacheKey != query.cacheKeyIdentity) {
                triggerLoadForQuery(track, query, allowRemote = true, forceRefresh = false)
            }
        }
    }

    fun onActiveTrackChanged(track: Track?) {
        if (track == null) {
            activeLoadJob?.cancel()
            activeLoadJob = null
            cancelAllOtherInFlight(keepKey = null)
            currentTrack = null
            currentQuery = null
            _uiState.value = LyricsUiState.Empty
            return
        }

        val query = LyricsQuery.fromTrack(track)
        val sameIdentity = currentQuery?.cacheKeyIdentity == query.cacheKeyIdentity
        currentTrack = track

        if (sameIdentity) {
            val state = _uiState.value
            val alreadySettled = (state is LyricsUiState.Ready && state.cacheKey == query.cacheKeyIdentity) ||
                (state is LyricsUiState.Unavailable && state.cacheKey == query.cacheKeyIdentity) ||
                (activeLoadJob?.isActive == true)
            if (alreadySettled) {
                return
            }
        } else {
            currentQuery = query
            activeLoadJob?.cancel()
            activeLoadJob = null
            cancelAllOtherInFlight(keepKey = query.cacheKeyIdentity)
        }

        triggerLoadForQuery(
            track = track,
            query = query,
            allowRemote = lyricsScreenVisible,
            forceRefresh = false
        )
    }

    fun retryCurrentTrack() {
        val track = currentTrack ?: return
        val query = LyricsQuery.fromTrack(track)
        currentQuery = query
        activeLoadJob?.cancel()
        triggerLoadForQuery(
            track = track,
            query = query,
            allowRemote = true,
            forceRefresh = true
        )
    }

    fun adjustTimingOffset(deltaMs: Long) {
        val state = _uiState.value
        if (state !is LyricsUiState.Ready) return
        val nextOffset = (state.userOffsetMs + deltaMs).coerceIn(-10_000L, 10_000L)
        _uiState.value = state.copy(userOffsetMs = nextOffset)
        scope.launch {
            cacheStore.updateUserOffset(state.cacheKey, nextOffset)
        }
    }

    fun resetTimingOffset() {
        val state = _uiState.value
        if (state !is LyricsUiState.Ready) return
        _uiState.value = state.copy(userOffsetMs = 0L)
        scope.launch {
            cacheStore.updateUserOffset(state.cacheKey, 0L)
        }
    }

    /**
     * Direct suspend retrieval with deduplication & caching; suitable for tests or explicit callers.
     */
    suspend fun loadLyrics(
        track: Track,
        allowRemote: Boolean = true,
        forceRefresh: Boolean = false
    ): LyricsUiState {
        val query = LyricsQuery.fromTrack(track)
        return resolveForQuery(query, allowRemote = allowRemote, forceRefresh = forceRefresh)
    }

    private fun triggerLoadForQuery(
        track: Track,
        query: LyricsQuery,
        allowRemote: Boolean,
        forceRefresh: Boolean
    ) {
        // Check cache synchronously first so already-cached tracks never flash a loading state
        if (!forceRefresh) {
            val fastCache = cacheStore.get(query.cacheKeyIdentity, isOnline = isOnline())
            when (fastCache) {
                is LyricsCacheStore.LookupResult.Found -> {
                    _uiState.value = LyricsUiState.Ready(
                        cacheKey = query.cacheKeyIdentity,
                        document = fastCache.document,
                        fromCache = true,
                        userOffsetMs = fastCache.userOffsetMs
                    )
                    if (!fastCache.needsBackgroundRefresh || !allowRemote || !isOnline()) {
                        return
                    }
                }
                is LyricsCacheStore.LookupResult.Unavailable -> {
                    _uiState.value = LyricsUiState.Unavailable(
                        cacheKey = query.cacheKeyIdentity,
                        trackTitle = fastCache.trackTitle.ifBlank { track.title },
                        trackArtist = fastCache.trackArtist.ifBlank { track.artist },
                        isInstrumental = fastCache.isInstrumental
                    )
                    return
                }
                LyricsCacheStore.LookupResult.Miss -> {
                    if (allowRemote) {
                        _uiState.value = LyricsUiState.Loading(
                            cacheKey = query.cacheKeyIdentity,
                            trackTitle = query.cleanTitle.ifBlank { track.title },
                            trackArtist = query.cleanArtist.ifBlank { track.artist }
                        )
                    }
                }
            }
        } else {
            _uiState.value = LyricsUiState.Loading(
                cacheKey = query.cacheKeyIdentity,
                trackTitle = query.cleanTitle.ifBlank { track.title },
                trackArtist = query.cleanArtist.ifBlank { track.artist }
            )
        }

        val targetKey = query.cacheKeyIdentity
        activeLoadJob = scope.launch {
            try {
                val result = resolveForQuery(query, allowRemote = allowRemote, forceRefresh = forceRefresh)
                if (currentQuery?.cacheKeyIdentity == targetKey) {
                    _uiState.value = result
                }
            } catch (_: CancellationException) {
                // Song changed or request superseded
            }
        }
    }

    private suspend fun resolveForQuery(
        query: LyricsQuery,
        allowRemote: Boolean,
        forceRefresh: Boolean
    ): LyricsUiState {
        val onlineNow = isOnline()
        val existingOffset: Long = if (!forceRefresh) {
            when (val hit = cacheStore.get(query.cacheKeyIdentity, isOnline = onlineNow)) {
                is LyricsCacheStore.LookupResult.Found -> {
                    if (!hit.needsBackgroundRefresh) {
                        return LyricsUiState.Ready(
                            cacheKey = query.cacheKeyIdentity,
                            document = hit.document,
                            fromCache = true,
                            userOffsetMs = hit.userOffsetMs
                        )
                    }
                    hit.userOffsetMs
                }
                is LyricsCacheStore.LookupResult.Unavailable -> {
                    return LyricsUiState.Unavailable(
                        cacheKey = query.cacheKeyIdentity,
                        trackTitle = hit.trackTitle.ifBlank { query.rawTitle },
                        trackArtist = hit.trackArtist.ifBlank { query.rawArtist },
                        isInstrumental = hit.isInstrumental
                    )
                }
                LyricsCacheStore.LookupResult.Miss -> 0L
            }
        } else {
            cacheStore.invalidate(query.cacheKeyIdentity)
            0L
        }

        // Local providers (sidecar `.lrc` files) run offline even before checking connectivity
        for (provider in providers) {
            if (provider.isRemote) continue
            when (val local = provider.fetch(query)) {
                is ProviderOutcome.Found -> {
                    cacheStore.saveDocument(local.document)
                    return LyricsUiState.Ready(
                        cacheKey = query.cacheKeyIdentity,
                        document = local.document,
                        fromCache = false,
                        userOffsetMs = existingOffset
                    )
                }
                else -> Unit
            }
        }

        if (!allowRemote) {
            return LyricsUiState.Unavailable(
                cacheKey = query.cacheKeyIdentity,
                trackTitle = query.cleanTitle.ifBlank { query.rawTitle },
                trackArtist = query.cleanArtist.ifBlank { query.rawArtist },
                isInstrumental = false,
                reason = "Open lyrics to fetch from provider"
            )
        }

        val deferred = stateMutex.withLock {
            val active = inFlight[query.cacheKeyIdentity]
            if (active != null && active.isActive) {
                active
            } else {
                val created = scope.async {
                    fetchFromRemoteProviders(query, existingOffset)
                }
                inFlight[query.cacheKeyIdentity] = created
                created.invokeOnCompletion {
                    inFlight.remove(query.cacheKeyIdentity, created)
                }
                created
            }
        }

        return deferred.await()
    }

    private suspend fun fetchFromRemoteProviders(
        query: LyricsQuery,
        existingOffset: Long
    ): LyricsUiState {
        if (query.cleanTitle.isBlank()) {
            return LyricsUiState.Unavailable(
                cacheKey = query.cacheKeyIdentity,
                trackTitle = query.rawTitle.ifBlank { "Unknown Song" },
                trackArtist = query.rawArtist,
                isInstrumental = false,
                reason = "Song title missing — edit metadata to match lyrics"
            )
        }

        if (!isOnline()) {
            // If we had a stale cache entry, fall back cleanly instead of throwing an offline error
            val fallback = cacheStore.get(query.cacheKeyIdentity, isOnline = false)
            if (fallback is LyricsCacheStore.LookupResult.Found) {
                return LyricsUiState.Ready(
                    cacheKey = query.cacheKeyIdentity,
                    document = fallback.document,
                    fromCache = true,
                    userOffsetMs = fallback.userOffsetMs
                )
            }
            return LyricsUiState.Error(
                cacheKey = query.cacheKeyIdentity,
                trackTitle = query.cleanTitle.ifBlank { query.rawTitle },
                trackArtist = query.cleanArtist.ifBlank { query.rawArtist },
                isOffline = true,
                userMessage = "You're offline. Connect to the internet to load lyrics."
            )
        }

        var instrumentalHit: ProviderOutcome.Instrumental? = null
        var lastNetworkError: ProviderOutcome.NetworkError? = null

        for (provider in providers) {
            if (!provider.isRemote) continue
            when (val outcome = provider.fetch(query)) {
                is ProviderOutcome.Found -> {
                    cacheStore.saveDocument(outcome.document)
                    return LyricsUiState.Ready(
                        cacheKey = query.cacheKeyIdentity,
                        document = outcome.document,
                        fromCache = false,
                        userOffsetMs = existingOffset
                    )
                }
                is ProviderOutcome.Instrumental -> {
                    if (instrumentalHit == null) instrumentalHit = outcome
                }
                is ProviderOutcome.NetworkError -> {
                    lastNetworkError = outcome
                }
                ProviderOutcome.NotFound -> Unit
            }
        }

        if (instrumentalHit != null) {
            cacheStore.saveUnavailable(query, isInstrumental = true)
            return LyricsUiState.Unavailable(
                cacheKey = query.cacheKeyIdentity,
                trackTitle = instrumentalHit.trackTitle,
                trackArtist = instrumentalHit.trackArtist,
                isInstrumental = true
            )
        }

        if (lastNetworkError != null) {
            return LyricsUiState.Error(
                cacheKey = query.cacheKeyIdentity,
                trackTitle = query.cleanTitle.ifBlank { query.rawTitle },
                trackArtist = query.cleanArtist.ifBlank { query.rawArtist },
                isOffline = lastNetworkError.isOffline,
                userMessage = lastNetworkError.userMessage
            )
        }

        cacheStore.saveUnavailable(query, isInstrumental = false)
        return LyricsUiState.Unavailable(
            cacheKey = query.cacheKeyIdentity,
            trackTitle = query.cleanTitle.ifBlank { query.rawTitle },
            trackArtist = query.cleanArtist.ifBlank { query.rawArtist },
            isInstrumental = false
        )
    }

    private fun cancelAllOtherInFlight(keepKey: String?) {
        scope.launch {
            stateMutex.withLock {
                val keysToCancel = inFlight.keys.filter { it != keepKey }
                for (key in keysToCancel) {
                    inFlight.remove(key)?.cancel()
                }
            }
        }
    }

    fun clearCache(): Long = cacheStore.clearAll()

    fun release() {
        activeLoadJob?.cancel()
        scope.cancel()
    }
}
