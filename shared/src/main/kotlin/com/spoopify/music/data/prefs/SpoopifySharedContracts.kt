package com.spoopify.music.data.prefs

import com.spoopify.music.domain.model.RecentJamEntry
import com.spoopify.music.domain.model.SupabaseSession
import com.spoopify.music.domain.model.Track
import kotlinx.coroutines.flow.Flow

interface SupabaseSessionStore {
    suspend fun getSupabaseSession(): SupabaseSession?
    suspend fun saveSupabaseSession(session: SupabaseSession?)
    suspend fun saveUsername(username: String)
}

interface RecentJamStore {
    val recentJamsFlow: Flow<List<RecentJamEntry>>
    suspend fun recordRecentJam(entry: RecentJamEntry)
    suspend fun removeRecentJam(roomCode: String)
}

interface ShareBindingStore {
    fun getBindingRaw(storageKey: String): String?
    fun saveBindingRaw(storageKey: String, value: String)
}

interface LocalTrackCatalog {
    val allTracksFlow: Flow<List<Track>>
}
