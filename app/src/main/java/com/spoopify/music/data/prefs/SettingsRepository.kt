package com.spoopify.music.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.spoopify.music.BuildConfig
import com.spoopify.music.domain.model.AudioQualityProfile
import com.spoopify.music.domain.model.AutoplaySource
import com.spoopify.music.domain.model.RecentJamEntry
import com.spoopify.music.domain.model.RepeatMode
import com.spoopify.music.domain.model.SupabaseSession
import com.spoopify.music.domain.model.SupabaseUser
import com.spoopify.music.ui.theme.CustomThemeConfig
import com.spoopify.music.ui.theme.SpoopifyThemePreset
import com.spoopify.music.ui.theme.ThemeColorMath
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "spoopify_settings")

class SettingsRepository(private val context: Context) : SupabaseSessionStore, RecentJamStore {

    private object Keys {
        val DARK_MODE = booleanPreferencesKey("dark_mode")
        val THEME_PRESET = stringPreferencesKey("theme_preset")
        val CUSTOM_THEME_ACCENT = longPreferencesKey("custom_theme_accent")
        val CUSTOM_THEME_BG = longPreferencesKey("custom_theme_bg")
        val CUSTOM_THEME_SURFACE = longPreferencesKey("custom_theme_surface")
        val CUSTOM_THEME_TEXT = longPreferencesKey("custom_theme_text")
        val SHUFFLE_ENABLED = booleanPreferencesKey("shuffle_enabled")
        val REPEAT_MODE = stringPreferencesKey("repeat_mode")
        val AUTOPLAY_ENABLED = booleanPreferencesKey("autoplay_enabled")
        val AUTOPLAY_SOURCE = stringPreferencesKey("autoplay_source")
        val PLAYBACK_SPEED = floatPreferencesKey("playback_speed")
        val CROSSFADE_SECONDS = intPreferencesKey("crossfade_seconds")
        val GAPLESS_PLAYBACK = booleanPreferencesKey("gapless_playback")
        val VOLUME_NORMALIZATION = booleanPreferencesKey("volume_normalization")
        val EQUALIZER_ENABLED = booleanPreferencesKey("equalizer_enabled")
        val EQUALIZER_PRESET = intPreferencesKey("equalizer_preset")
        val EQUALIZER_BANDS = stringPreferencesKey("equalizer_bands")
        val BASS_BOOST = intPreferencesKey("bass_boost")
        val RESTORE_QUEUE = booleanPreferencesKey("restore_queue")
        val LAST_QUEUE_INDEX = intPreferencesKey("last_queue_index")
        val LAST_QUEUE_POS_MS = longPreferencesKey("last_queue_pos_ms")
        val AUDIO_QUALITY = stringPreferencesKey("audio_quality")
        val DATA_SAVER_ENABLED = booleanPreferencesKey("data_saver_enabled")
        val AUTO_DATA_SAVER_MOBILE = booleanPreferencesKey("auto_data_saver_mobile")
        val WIFI_ONLY_ARTWORK = booleanPreferencesKey("wifi_only_artwork")
        val SHARE_LISTENING_ACTIVITY = booleanPreferencesKey("share_listening_activity")
        val SUPABASE_ACCESS_TOKEN = stringPreferencesKey("supabase_access_token")
        val SUPABASE_REFRESH_TOKEN = stringPreferencesKey("supabase_refresh_token")
        val SUPABASE_EXPIRES_AT = longPreferencesKey("supabase_expires_at")
        val SUPABASE_USER_ID = stringPreferencesKey("supabase_user_id")
        val SUPABASE_USER_EMAIL = stringPreferencesKey("supabase_user_email")
        val SUPABASE_DISPLAY_NAME = stringPreferencesKey("supabase_display_name")
        val RECENT_JAMS_JSON = stringPreferencesKey("recent_jams_json")
        val YOUTUBE_API_KEY = stringPreferencesKey("provider_youtube_api_key")
        val SPOTIFY_CLIENT_ID = stringPreferencesKey("provider_spotify_client_id")
        val SPOTIFY_CLIENT_SECRET = stringPreferencesKey("provider_spotify_client_secret")
        val SOUNDCLOUD_CLIENT_ID = stringPreferencesKey("provider_soundcloud_client_id")
        val JAMENDO_CLIENT_ID = stringPreferencesKey("provider_jamendo_client_id")
    }

    private val gson = Gson()
    private val recentJamsListType = TypeToken.getParameterized(List::class.java, RecentJamEntry::class.java).type

    private fun decodeRecentJams(json: String): List<RecentJamEntry> {
        if (json.isBlank()) return emptyList()
        return runCatching {
            gson.fromJson<List<RecentJamEntry>>(json, recentJamsListType) ?: emptyList()
        }.getOrDefault(emptyList())
    }

    val settingsFlow: Flow<UserSettings> = context.dataStore.data.map { prefs ->
        val repeat = prefs[Keys.REPEAT_MODE]?.let {
            runCatching { RepeatMode.valueOf(it) }.getOrNull()
        } ?: RepeatMode.OFF
        val autoplaySrc = prefs[Keys.AUTOPLAY_SOURCE]?.let {
            runCatching { AutoplaySource.valueOf(it) }.getOrNull()
        } ?: AutoplaySource.LIBRARY
        val bands = prefs[Keys.EQUALIZER_BANDS]
            ?.split(",")
            ?.mapNotNull { it.trim().toIntOrNull() }
            ?: emptyList()
        val quality = prefs[Keys.AUDIO_QUALITY]?.let {
            runCatching { AudioQualityProfile.valueOf(it) }.getOrNull()
        } ?: AudioQualityProfile.ORIGINAL

        val storedDarkMode = prefs[Keys.DARK_MODE] ?: true
        val themePreset = prefs[Keys.THEME_PRESET]?.let {
            SpoopifyThemePreset.fromStorageKey(it)
        } ?: if (!storedDarkMode) {
            SpoopifyThemePreset.LIGHT_CLEAN
        } else {
            SpoopifyThemePreset.DEFAULT
        }
        val customTheme = CustomThemeConfig(
            accentArgb = prefs[Keys.CUSTOM_THEME_ACCENT] ?: CustomThemeConfig.DEFAULT_ACCENT_ARGB,
            backgroundArgb = prefs[Keys.CUSTOM_THEME_BG] ?: CustomThemeConfig.DEFAULT_BACKGROUND_ARGB,
            surfaceArgb = prefs[Keys.CUSTOM_THEME_SURFACE] ?: CustomThemeConfig.DEFAULT_SURFACE_ARGB,
            textArgb = prefs[Keys.CUSTOM_THEME_TEXT] ?: CustomThemeConfig.DEFAULT_TEXT_ARGB
        )
        val effectiveDarkMode = when (themePreset) {
            SpoopifyThemePreset.CUSTOM -> ThemeColorMath.relativeLuminance(customTheme.backgroundArgb) < 0.25
            else -> !themePreset.isLight
        }

        UserSettings(
            darkMode = effectiveDarkMode,
            themePreset = themePreset,
            customTheme = customTheme,
            shuffleEnabled = prefs[Keys.SHUFFLE_ENABLED] ?: false,
            repeatMode = repeat,
            autoplayEnabled = prefs[Keys.AUTOPLAY_ENABLED] ?: true,
            autoplaySource = autoplaySrc,
            playbackSpeed = (prefs[Keys.PLAYBACK_SPEED] ?: 1.0f).coerceIn(0.5f, 2.0f),
            crossfadeSeconds = (prefs[Keys.CROSSFADE_SECONDS] ?: 0).coerceIn(0, 10),
            gaplessPlayback = prefs[Keys.GAPLESS_PLAYBACK] ?: true,
            volumeNormalization = prefs[Keys.VOLUME_NORMALIZATION] ?: false,
            equalizerEnabled = prefs[Keys.EQUALIZER_ENABLED] ?: false,
            equalizerPresetIndex = prefs[Keys.EQUALIZER_PRESET] ?: 0,
            equalizerBandLevels = bands,
            bassBoostStrength = (prefs[Keys.BASS_BOOST] ?: 0).coerceIn(0, 1000),
            restoreQueueOnStart = prefs[Keys.RESTORE_QUEUE] ?: true,
            lastQueueIndex = prefs[Keys.LAST_QUEUE_INDEX] ?: 0,
            lastQueuePositionMs = prefs[Keys.LAST_QUEUE_POS_MS] ?: 0L,
            audioQuality = quality,
            dataSaverEnabled = prefs[Keys.DATA_SAVER_ENABLED] ?: false,
            autoDataSaverOnMobile = prefs[Keys.AUTO_DATA_SAVER_MOBILE] ?: true,
            wifiOnlyArtwork = prefs[Keys.WIFI_ONLY_ARTWORK] ?: false,
            shareListeningActivity = prefs[Keys.SHARE_LISTENING_ACTIVITY] ?: true,
            youtubeApiKey = prefs[Keys.YOUTUBE_API_KEY]?.takeIf { it.isNotBlank() } ?: BuildConfig.YOUTUBE_API_KEY,
            spotifyClientId = prefs[Keys.SPOTIFY_CLIENT_ID]?.takeIf { it.isNotBlank() } ?: BuildConfig.SPOTIFY_CLIENT_ID,
            spotifyClientSecret = prefs[Keys.SPOTIFY_CLIENT_SECRET]?.takeIf { it.isNotBlank() } ?: BuildConfig.SPOTIFY_CLIENT_SECRET,
            soundCloudClientId = prefs[Keys.SOUNDCLOUD_CLIENT_ID]?.takeIf { it.isNotBlank() } ?: BuildConfig.SOUNDCLOUD_CLIENT_ID,
            jamendoClientId = prefs[Keys.JAMENDO_CLIENT_ID]?.takeIf { it.isNotBlank() } ?: BuildConfig.JAMENDO_CLIENT_ID
        )
    }

    suspend fun getSnapshot(): UserSettings = settingsFlow.first()

    suspend fun setDarkMode(enabled: Boolean) = update { prefs ->
        prefs[Keys.DARK_MODE] = enabled
        val currentPreset = prefs[Keys.THEME_PRESET]?.let { SpoopifyThemePreset.fromStorageKey(it) }
        if (!enabled) {
            prefs[Keys.THEME_PRESET] = SpoopifyThemePreset.LIGHT_CLEAN.storageKey
        } else if (currentPreset == null || currentPreset == SpoopifyThemePreset.LIGHT_CLEAN) {
            prefs[Keys.THEME_PRESET] = SpoopifyThemePreset.DEFAULT.storageKey
        }
    }

    suspend fun setThemePreset(preset: SpoopifyThemePreset) = update { prefs ->
        prefs[Keys.THEME_PRESET] = preset.storageKey
        prefs[Keys.DARK_MODE] = when (preset) {
            SpoopifyThemePreset.CUSTOM -> {
                val bg = prefs[Keys.CUSTOM_THEME_BG] ?: CustomThemeConfig.DEFAULT_BACKGROUND_ARGB
                ThemeColorMath.relativeLuminance(bg) < 0.25
            }
            else -> !preset.isLight
        }
    }

    suspend fun setCustomTheme(config: CustomThemeConfig, selectPreset: Boolean = true) = update { prefs ->
        prefs[Keys.CUSTOM_THEME_ACCENT] = ThemeColorMath.withOpaqueAlpha(config.accentArgb)
        prefs[Keys.CUSTOM_THEME_BG] = ThemeColorMath.withOpaqueAlpha(config.backgroundArgb)
        prefs[Keys.CUSTOM_THEME_SURFACE] = ThemeColorMath.withOpaqueAlpha(config.surfaceArgb)
        prefs[Keys.CUSTOM_THEME_TEXT] = ThemeColorMath.withOpaqueAlpha(config.textArgb)
        if (selectPreset) {
            prefs[Keys.THEME_PRESET] = SpoopifyThemePreset.CUSTOM.storageKey
            prefs[Keys.DARK_MODE] = ThemeColorMath.relativeLuminance(config.backgroundArgb) < 0.25
        }
    }

    suspend fun resetCustomTheme() = setCustomTheme(CustomThemeConfig(), selectPreset = true)
    suspend fun setShareListeningActivity(enabled: Boolean) = update { it[Keys.SHARE_LISTENING_ACTIVITY] = enabled }
    suspend fun setShuffleEnabled(enabled: Boolean) = update { it[Keys.SHUFFLE_ENABLED] = enabled }
    suspend fun setRepeatMode(mode: RepeatMode) = update { it[Keys.REPEAT_MODE] = mode.name }
    suspend fun setAutoplayEnabled(enabled: Boolean) = update { it[Keys.AUTOPLAY_ENABLED] = enabled }
    suspend fun setAutoplaySource(source: AutoplaySource) = update { it[Keys.AUTOPLAY_SOURCE] = source.name }
    suspend fun setPlaybackSpeed(speed: Float) = update { it[Keys.PLAYBACK_SPEED] = speed.coerceIn(0.5f, 2.0f) }
    suspend fun setCrossfadeSeconds(sec: Int) = update { it[Keys.CROSSFADE_SECONDS] = sec.coerceIn(0, 10) }
    suspend fun setGaplessPlayback(enabled: Boolean) = update { it[Keys.GAPLESS_PLAYBACK] = enabled }
    suspend fun setVolumeNormalization(enabled: Boolean) = update { it[Keys.VOLUME_NORMALIZATION] = enabled }
    suspend fun setEqualizerEnabled(enabled: Boolean) = update { it[Keys.EQUALIZER_ENABLED] = enabled }
    suspend fun setEqualizerPreset(index: Int, bandLevels: List<Int>) = update {
        it[Keys.EQUALIZER_PRESET] = index
        it[Keys.EQUALIZER_BANDS] = bandLevels.joinToString(",")
    }
    suspend fun setEqualizerBandLevels(bandLevels: List<Int>) = update {
        it[Keys.EQUALIZER_PRESET] = -1
        it[Keys.EQUALIZER_BANDS] = bandLevels.joinToString(",")
    }
    suspend fun setBassBoostStrength(strength: Int) = update { it[Keys.BASS_BOOST] = strength.coerceIn(0, 1000) }
    suspend fun setRestoreQueueOnStart(enabled: Boolean) = update { it[Keys.RESTORE_QUEUE] = enabled }
    suspend fun saveQueuePosition(index: Int, positionMs: Long) = update {
        it[Keys.LAST_QUEUE_INDEX] = index
        it[Keys.LAST_QUEUE_POS_MS] = positionMs.coerceAtLeast(0L)
    }
    suspend fun setAudioQuality(profile: AudioQualityProfile) = update { it[Keys.AUDIO_QUALITY] = profile.name }
    suspend fun setDataSaverEnabled(enabled: Boolean) = update { it[Keys.DATA_SAVER_ENABLED] = enabled }
    suspend fun setAutoDataSaverOnMobile(enabled: Boolean) = update { it[Keys.AUTO_DATA_SAVER_MOBILE] = enabled }
    suspend fun setWifiOnlyArtwork(enabled: Boolean) = update { it[Keys.WIFI_ONLY_ARTWORK] = enabled }

    suspend fun saveProviderApiKeys(
        youtubeApiKey: String,
        spotifyClientId: String,
        spotifyClientSecret: String,
        soundCloudClientId: String,
        jamendoClientId: String
    ) = update { prefs ->
        fun setOrRemove(key: Preferences.Key<String>, value: String) {
            val clean = value.trim()
            if (clean.isEmpty()) prefs.remove(key) else prefs[key] = clean
        }
        setOrRemove(Keys.YOUTUBE_API_KEY, youtubeApiKey)
        setOrRemove(Keys.SPOTIFY_CLIENT_ID, spotifyClientId)
        setOrRemove(Keys.SPOTIFY_CLIENT_SECRET, spotifyClientSecret)
        setOrRemove(Keys.SOUNDCLOUD_CLIENT_ID, soundCloudClientId)
        setOrRemove(Keys.JAMENDO_CLIENT_ID, jamendoClientId)
    }

    val supabaseSessionFlow: Flow<SupabaseSession?> = context.dataStore.data.map { prefs ->
        val access = prefs[Keys.SUPABASE_ACCESS_TOKEN]
        val refresh = prefs[Keys.SUPABASE_REFRESH_TOKEN]
        val userId = prefs[Keys.SUPABASE_USER_ID]
        val email = prefs[Keys.SUPABASE_USER_EMAIL]
        if (access.isNullOrBlank() || refresh.isNullOrBlank() || userId.isNullOrBlank()) {
            null
        } else {
            val savedUsername = prefs[Keys.SUPABASE_DISPLAY_NAME]?.trim()?.takeIf {
                com.spoopify.music.domain.model.UsernameValidator.isValid(it)
            }
            SupabaseSession(
                accessToken = access,
                refreshToken = refresh,
                expiresAtEpochSec = prefs[Keys.SUPABASE_EXPIRES_AT] ?: 0L,
                user = SupabaseUser(
                    id = userId,
                    email = email.orEmpty(),
                    username = savedUsername,
                    displayName = savedUsername.orEmpty()
                )
            )
        }
    }

    override suspend fun getSupabaseSession(): SupabaseSession? = supabaseSessionFlow.first()

    override suspend fun saveSupabaseSession(session: SupabaseSession?) = update { prefs ->
        if (session == null) {
            prefs.remove(Keys.SUPABASE_ACCESS_TOKEN)
            prefs.remove(Keys.SUPABASE_REFRESH_TOKEN)
            prefs.remove(Keys.SUPABASE_EXPIRES_AT)
            prefs.remove(Keys.SUPABASE_USER_ID)
            prefs.remove(Keys.SUPABASE_USER_EMAIL)
            prefs.remove(Keys.SUPABASE_DISPLAY_NAME)
        } else {
            prefs[Keys.SUPABASE_ACCESS_TOKEN] = session.accessToken
            prefs[Keys.SUPABASE_REFRESH_TOKEN] = session.refreshToken
            prefs[Keys.SUPABASE_EXPIRES_AT] = session.expiresAtEpochSec
            prefs[Keys.SUPABASE_USER_ID] = session.user.id
            prefs[Keys.SUPABASE_USER_EMAIL] = session.user.email
            val validUsername = session.user.resolvedUsernameOrNull
            if (validUsername != null) {
                prefs[Keys.SUPABASE_DISPLAY_NAME] = validUsername
            } else {
                prefs.remove(Keys.SUPABASE_DISPLAY_NAME)
            }
        }
    }

    override suspend fun saveUsername(username: String) = update { prefs ->
        val norm = com.spoopify.music.domain.model.UsernameValidator.normalize(username)
        if (norm.isNotEmpty()) {
            prefs[Keys.SUPABASE_DISPLAY_NAME] = norm
        }
    }

    suspend fun saveDisplayName(displayName: String) = saveUsername(displayName)

    override val recentJamsFlow: Flow<List<RecentJamEntry>> = context.dataStore.data.map { prefs ->
        decodeRecentJams(prefs[Keys.RECENT_JAMS_JSON].orEmpty())
    }

    override suspend fun recordRecentJam(entry: RecentJamEntry) = update { prefs ->
        val existing = decodeRecentJams(prefs[Keys.RECENT_JAMS_JSON].orEmpty())
        val updated = (listOf(entry) + existing.filterNot { it.roomCode.equals(entry.roomCode, ignoreCase = true) })
            .take(8)
        prefs[Keys.RECENT_JAMS_JSON] = gson.toJson(updated)
    }

    override suspend fun removeRecentJam(roomCode: String) = update { prefs ->
        val json = prefs[Keys.RECENT_JAMS_JSON].orEmpty()
        if (json.isNotBlank()) {
            val filtered = decodeRecentJams(json).filterNot { it.roomCode.equals(roomCode, ignoreCase = true) }
            prefs[Keys.RECENT_JAMS_JSON] = gson.toJson(filtered)
        }
    }

    private suspend inline fun update(crossinline block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.dataStore.edit { prefs -> block(prefs) }
    }
}
