package com.spoopify.music.importer.providers

import com.spoopify.music.domain.model.OnlineSearchEngine
import com.spoopify.music.domain.model.OnlineSearchResult

data class ProviderCredentials(
    val youtubeApiKey: String = "",
    val spotifyClientId: String = "",
    val spotifyClientSecret: String = "",
    val soundCloudClientId: String = "",
    val jamendoClientId: String = ""
)

interface MusicSearchProvider {
    val engine: OnlineSearchEngine
    suspend fun search(query: String, limit: Int, credentials: ProviderCredentials): List<OnlineSearchResult>
}
