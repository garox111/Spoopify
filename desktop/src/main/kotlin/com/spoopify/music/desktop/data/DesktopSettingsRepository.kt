package com.spoopify.music.desktop.data

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import com.spoopify.music.data.prefs.RecentJamStore
import com.spoopify.music.data.prefs.ShareBindingStore
import com.spoopify.music.data.prefs.SupabaseSessionStore
import com.spoopify.music.data.prefs.UserSettings
import com.spoopify.music.domain.model.AudioQualityProfile
import com.spoopify.music.domain.model.AutoplaySource
import com.spoopify.music.domain.model.RecentJamEntry
import com.spoopify.music.domain.model.RepeatMode
import com.spoopify.music.domain.model.SupabaseSession
import com.spoopify.music.domain.model.SupabaseUser
import com.spoopify.music.domain.model.UsernameValidator
import com.spoopify.music.ui.theme.CustomThemeConfig
import com.spoopify.music.ui.theme.SpoopifyThemePreset
import com.spoopify.music.ui.theme.ThemeColorMathCore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Persistent JSON-backed preferences, Supabase auth session, recent Jam entries,
 * and share link owner bindings for Spoopify Desktop.
 */
class DesktopSettingsRepository(
    private val paths: DesktopPaths
) : SupabaseSessionStore, RecentJamStore, ShareBindingStore {

    private data class StoredState(
        val settings: UserSettings = UserSettings(),
        val accessToken: String? = null,
        val refreshToken: String? = null,
        val expiresAtEpochSec: Long = 0L,
        val userId: String? = null,
        val userEmail: String? = null,
        val username: String? = null,
        val recentJams: List<RecentJamEntry> = emptyList()
    )

    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private val mutex = Mutex()
    private val bindingsLock = Any()
    private val bindingsType = object : TypeToken<MutableMap<String, String>>() {}.type

    private var state: StoredState = loadInitialState()
    private val shareBindings: MutableMap<String, String> = loadShareBindings()

    private val _settingsFlow = MutableStateFlow(normalizeSettings(state.settings))
    val settingsFlow: Flow<UserSettings> = _settingsFlow.asStateFlow()

    private val _recentJamsFlow = MutableStateFlow(state.recentJams)
    override val recentJamsFlow: Flow<List<RecentJamEntry>> = _recentJamsFlow.asStateFlow()

    fun getSnapshot(): UserSettings = _settingsFlow.value

    suspend fun setDarkMode(enabled: Boolean) = updateSettings { cur ->
        val nextPreset = if (!enabled) {
            SpoopifyThemePreset.LIGHT_CLEAN
        } else if (cur.themePreset == SpoopifyThemePreset.LIGHT_CLEAN) {
            SpoopifyThemePreset.DEFAULT
        } else {
            cur.themePreset
        }
        cur.copy(darkMode = enabled, themePreset = nextPreset)
    }

    suspend fun setThemePreset(preset: SpoopifyThemePreset) = updateSettings { cur ->
        val isDark = when (preset) {
            SpoopifyThemePreset.CUSTOM -> ThemeColorMathCore.relativeLuminance(cur.customTheme.backgroundArgb) < 0.25
            else -> !preset.isLight
        }
        cur.copy(themePreset = preset, darkMode = isDark)
    }

    suspend fun setCustomTheme(config: CustomThemeConfig, selectPreset: Boolean = true) = updateSettings { cur ->
        val sanitized = CustomThemeConfig(
            accentArgb = ThemeColorMathCore.withOpaqueAlpha(config.accentArgb),
            backgroundArgb = ThemeColorMathCore.withOpaqueAlpha(config.backgroundArgb),
            surfaceArgb = ThemeColorMathCore.withOpaqueAlpha(config.surfaceArgb),
            textArgb = ThemeColorMathCore.withOpaqueAlpha(config.textArgb)
        )
        cur.copy(
            customTheme = sanitized,
            themePreset = if (selectPreset) SpoopifyThemePreset.CUSTOM else cur.themePreset,
            darkMode = if (selectPreset) {
                ThemeColorMathCore.relativeLuminance(sanitized.backgroundArgb) < 0.25
            } else {
                cur.darkMode
            }
        )
    }

    suspend fun resetCustomTheme() = setCustomTheme(CustomThemeConfig(), selectPreset = true)
    suspend fun setShareListeningActivity(enabled: Boolean) = updateSettings { it.copy(shareListeningActivity = enabled) }
    suspend fun setShuffleEnabled(enabled: Boolean) = updateSettings { it.copy(shuffleEnabled = enabled) }
    suspend fun setRepeatMode(mode: RepeatMode) = updateSettings { it.copy(repeatMode = mode) }
    suspend fun setAutoplayEnabled(enabled: Boolean) = updateSettings { it.copy(autoplayEnabled = enabled) }
    suspend fun setAutoplaySource(source: AutoplaySource) = updateSettings { it.copy(autoplaySource = source) }
    suspend fun setPlaybackSpeed(speed: Float) = updateSettings { it.copy(playbackSpeed = speed.coerceIn(0.5f, 2.0f)) }
    suspend fun setCrossfadeSeconds(sec: Int) = updateSettings { it.copy(crossfadeSeconds = sec.coerceIn(0, 10)) }
    suspend fun setGaplessPlayback(enabled: Boolean) = updateSettings { it.copy(gaplessPlayback = enabled) }
    suspend fun setVolumeNormalization(enabled: Boolean) = updateSettings { it.copy(volumeNormalization = enabled) }
    suspend fun setEqualizerEnabled(enabled: Boolean) = updateSettings { it.copy(equalizerEnabled = enabled) }
    suspend fun setEqualizerPreset(index: Int, bandLevels: List<Int>) = updateSettings {
        it.copy(equalizerPresetIndex = index, equalizerBandLevels = bandLevels)
    }
    suspend fun setEqualizerBandLevels(bandLevels: List<Int>) = updateSettings {
        it.copy(equalizerPresetIndex = -1, equalizerBandLevels = bandLevels)
    }
    suspend fun setBassBoostStrength(strength: Int) = updateSettings { it.copy(bassBoostStrength = strength.coerceIn(0, 1000)) }
    suspend fun setRestoreQueueOnStart(enabled: Boolean) = updateSettings { it.copy(restoreQueueOnStart = enabled) }
    suspend fun saveQueuePosition(index: Int, positionMs: Long) = updateSettings {
        it.copy(lastQueueIndex = index, lastQueuePositionMs = positionMs.coerceAtLeast(0L))
    }
    suspend fun setAudioQuality(profile: AudioQualityProfile) = updateSettings { it.copy(audioQuality = profile) }
    suspend fun setDataSaverEnabled(enabled: Boolean) = updateSettings { it.copy(dataSaverEnabled = enabled) }
    suspend fun setAutoDataSaverOnMobile(enabled: Boolean) = updateSettings { it.copy(autoDataSaverOnMobile = enabled) }
    suspend fun setWifiOnlyArtwork(enabled: Boolean) = updateSettings { it.copy(wifiOnlyArtwork = enabled) }

    suspend fun saveProviderApiKeys(
        youtubeApiKey: String,
        spotifyClientId: String,
        spotifyClientSecret: String,
        soundCloudClientId: String,
        jamendoClientId: String
    ) = updateSettings {
        it.copy(
            youtubeApiKey = youtubeApiKey.trim(),
            spotifyClientId = spotifyClientId.trim(),
            spotifyClientSecret = spotifyClientSecret.trim(),
            soundCloudClientId = soundCloudClientId.trim(),
            jamendoClientId = jamendoClientId.trim()
        )
    }

    override suspend fun getSupabaseSession(): SupabaseSession? = mutex.withLock {
        val access = state.accessToken
        val refresh = state.refreshToken
        val uid = state.userId
        if (access.isNullOrBlank() || refresh.isNullOrBlank() || uid.isNullOrBlank()) {
            null
        } else {
            val savedUsername = state.username?.trim()?.takeIf { UsernameValidator.isValid(it) }
            SupabaseSession(
                accessToken = access,
                refreshToken = refresh,
                expiresAtEpochSec = state.expiresAtEpochSec,
                user = SupabaseUser(
                    id = uid,
                    email = state.userEmail.orEmpty(),
                    username = savedUsername,
                    displayName = savedUsername.orEmpty()
                )
            )
        }
    }

    override suspend fun saveSupabaseSession(session: SupabaseSession?) = updateState { s ->
        if (session == null) {
            s.copy(
                accessToken = null,
                refreshToken = null,
                expiresAtEpochSec = 0L,
                userId = null,
                userEmail = null,
                username = null
            )
        } else {
            s.copy(
                accessToken = session.accessToken,
                refreshToken = session.refreshToken,
                expiresAtEpochSec = session.expiresAtEpochSec,
                userId = session.user.id,
                userEmail = session.user.email,
                username = session.user.resolvedUsernameOrNull
            )
        }
    }

    override suspend fun saveUsername(username: String) = updateState { s ->
        val norm = UsernameValidator.normalize(username)
        if (norm.isNotEmpty()) s.copy(username = norm) else s
    }

    override suspend fun recordRecentJam(entry: RecentJamEntry) = updateState { s ->
        val updated = (listOf(entry) + s.recentJams.filterNot { it.roomCode.equals(entry.roomCode, ignoreCase = true) })
            .take(8)
        s.copy(recentJams = updated)
    }

    override suspend fun removeRecentJam(roomCode: String) = updateState { s ->
        s.copy(recentJams = s.recentJams.filterNot { it.roomCode.equals(roomCode, ignoreCase = true) })
    }

    override fun getBindingRaw(storageKey: String): String? = synchronized(bindingsLock) {
        shareBindings[storageKey]
    }

    override fun saveBindingRaw(storageKey: String, value: String) {
        synchronized(bindingsLock) {
            shareBindings[storageKey] = value
            runCatching {
                val tmp = File(paths.dataRoot, "share_bindings.json.tmp")
                tmp.writeText(gson.toJson(shareBindings))
                tmp.renameTo(paths.shareBindingsFile)
            }
        }
    }

    private suspend fun updateSettings(transform: (UserSettings) -> UserSettings) = updateState { s ->
        s.copy(settings = normalizeSettings(transform(s.settings)))
    }

    private suspend fun updateState(transform: (StoredState) -> StoredState) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val next = transform(state)
                state = next
                _settingsFlow.value = normalizeSettings(next.settings)
                _recentJamsFlow.value = next.recentJams
                persistStateLocked(next)
            }
        }
    }

    private fun normalizeSettings(raw: UserSettings): UserSettings {
        val effectiveDarkMode = when (raw.themePreset) {
            SpoopifyThemePreset.CUSTOM -> ThemeColorMathCore.relativeLuminance(raw.customTheme.backgroundArgb) < 0.25
            else -> !raw.themePreset.isLight
        }
        return raw.copy(
            darkMode = effectiveDarkMode,
            playbackSpeed = raw.playbackSpeed.coerceIn(0.5f, 2.0f),
            crossfadeSeconds = raw.crossfadeSeconds.coerceIn(0, 10),
            bassBoostStrength = raw.bassBoostStrength.coerceIn(0, 1000)
        )
    }

    private fun loadInitialState(): StoredState {
        val f = paths.settingsFile
        if (!f.exists()) return StoredState()
        return runCatching {
            gson.fromJson(f.readText(), StoredState::class.java) ?: StoredState()
        }.getOrDefault(StoredState())
    }

    private fun persistStateLocked(next: StoredState) {
        runCatching {
            val tmp = File(paths.dataRoot, "settings.json.tmp")
            tmp.writeText(gson.toJson(next))
            if (!tmp.renameTo(paths.settingsFile)) {
                paths.settingsFile.writeText(gson.toJson(next))
                tmp.delete()
            }
        }
    }

    private fun loadShareBindings(): MutableMap<String, String> {
        val f = paths.shareBindingsFile
        if (!f.exists()) return linkedMapOf()
        return runCatching {
            gson.fromJson<MutableMap<String, String>>(f.readText(), bindingsType) ?: linkedMapOf()
        }.getOrDefault(linkedMapOf())
    }
}
