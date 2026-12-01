package com.spoopify.music.data.prefs

import com.spoopify.music.domain.model.AudioQualityProfile
import com.spoopify.music.domain.model.AutoplaySource
import com.spoopify.music.domain.model.RepeatMode
import com.spoopify.music.ui.theme.CustomThemeConfig
import com.spoopify.music.ui.theme.SpoopifyThemePreset

data class UserSettings(
    val darkMode: Boolean = true,
    val themePreset: SpoopifyThemePreset = SpoopifyThemePreset.DEFAULT,
    val customTheme: CustomThemeConfig = CustomThemeConfig(),
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val autoplayEnabled: Boolean = true,
    val autoplaySource: AutoplaySource = AutoplaySource.LIBRARY,
    val playbackSpeed: Float = 1.0f,
    val crossfadeSeconds: Int = 0,
    val gaplessPlayback: Boolean = true,
    val volumeNormalization: Boolean = false,
    val equalizerEnabled: Boolean = false,
    val equalizerPresetIndex: Int = 0,
    val equalizerBandLevels: List<Int> = emptyList(),
    val bassBoostStrength: Int = 0,
    val restoreQueueOnStart: Boolean = true,
    val lastQueueIndex: Int = 0,
    val lastQueuePositionMs: Long = 0L,
    val audioQuality: AudioQualityProfile = AudioQualityProfile.ORIGINAL,
    val dataSaverEnabled: Boolean = false,
    val autoDataSaverOnMobile: Boolean = true,
    val wifiOnlyArtwork: Boolean = false,
    val shareListeningActivity: Boolean = true,
    val youtubeApiKey: String = "",
    val spotifyClientId: String = "",
    val spotifyClientSecret: String = "",
    val soundCloudClientId: String = "",
    val jamendoClientId: String = ""
)
