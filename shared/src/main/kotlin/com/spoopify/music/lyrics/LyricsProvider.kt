package com.spoopify.music.lyrics

/**
 * Abstraction for pluggable lyrics sources (local `.lrc` sidecars, LRCLIB, or future providers).
 */
interface LyricsProvider {
    val name: String
    val isRemote: Boolean
    suspend fun fetch(query: LyricsQuery): ProviderOutcome
}

sealed interface ProviderOutcome {
    data class Found(val document: LyricsDocument) : ProviderOutcome
    data class Instrumental(val trackTitle: String, val trackArtist: String, val providerName: String) : ProviderOutcome
    data object NotFound : ProviderOutcome
    data class NetworkError(
        val isOffline: Boolean,
        val userMessage: String
    ) : ProviderOutcome
}
