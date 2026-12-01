package com.spoopify.music.desktop.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.spoopify.music.data.network.NetworkStatus
import com.spoopify.music.data.network.NetworkUsageSnapshot
import com.spoopify.music.data.prefs.UserSettings
import com.spoopify.music.desktop.ui.components.DesktopThemeSettingsSection
import com.spoopify.music.desktop.ui.components.formatBytesHuman
import com.spoopify.music.desktop.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.domain.model.AudioQualityProfile
import com.spoopify.music.domain.model.AuthUiState
import com.spoopify.music.domain.model.AutoplaySource
import com.spoopify.music.domain.model.EqualizerState
import com.spoopify.music.domain.model.SocialUiState
import com.spoopify.music.desktop.importer.YtDlpRuntimeInfo
import com.spoopify.music.domain.model.UsernameValidator
import com.spoopify.music.ui.theme.CustomThemeConfig
import com.spoopify.music.ui.theme.SpoopifyThemePreset
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DesktopSettingsScreen(
    settings: UserSettings,
    equalizerState: EqualizerState,
    authState: AuthUiState,
    socialState: SocialUiState,
    networkStatus: NetworkStatus,
    networkUsage: NetworkUsageSnapshot,
    ytDlpRuntimeInfo: YtDlpRuntimeInfo,
    ytDlpUpdateStatus: String?,
    tracksCount: Int,
    tracksStorageBytes: Long,
    artworkCacheBytes: Long,
    onSelectThemePreset: (SpoopifyThemePreset) -> Unit,
    onUpdateCustomTheme: (CustomThemeConfig, Boolean) -> Unit,
    onResetCustomTheme: () -> Unit,
    onSetShareListeningActivity: (Boolean) -> Unit,
    onClaimUsername: (String) -> Unit,
    onSignOut: () -> Unit,
    onGoToAccountLogin: () -> Unit,
    onSetAudioQuality: (AudioQualityProfile) -> Unit,
    onSetPlaybackSpeed: (Float) -> Unit,
    onSetAutoplayEnabled: (Boolean) -> Unit,
    onSetAutoplaySource: (AutoplaySource) -> Unit,
    onSetCrossfadeSeconds: (Int) -> Unit,
    onSetGaplessPlayback: (Boolean) -> Unit,
    onSetVolumeNormalization: (Boolean) -> Unit,
    onSetRestoreQueueOnStart: (Boolean) -> Unit,
    onSetEqualizerEnabled: (Boolean) -> Unit,
    onSelectEqPreset: (Int) -> Unit,
    onSetEqBand: (Int, Int) -> Unit,
    onSetBassBoost: (Int) -> Unit,
    onSetDataSaverEnabled: (Boolean) -> Unit,
    onSetWifiOnlyArtwork: (Boolean) -> Unit,
    onResetNetworkUsage: () -> Unit,
    onClearHttpCache: () -> Unit,
    onSaveApiKeys: (String, String, String, String, String) -> Unit,
    onUpdateYtDlp: () -> Unit,
    onOpenImportManager: () -> Unit,
    onScanMusicFolders: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var showChangeUsername by remember { mutableStateOf(false) }
    var newUsername by remember { mutableStateOf(socialState.myUsername.orEmpty()) }
    var showSignOutConfirm by remember { mutableStateOf(false) }
    var showApiKeysDialog by remember { mutableStateOf(false) }
    var cacheClearedBanner by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(palette.bgMain),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        item {
            Text("Settings", style = MaterialTheme.typography.headlineLarge, color = palette.textPrimary)
        }

        // Account
        item {
            SettingsCard("Account") {
                when (authState) {
                    is AuthUiState.SignedIn -> {
                        val handle = socialState.myUsername ?: authState.session.user.resolvedUsernameOrNull
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(handle?.let { "@$it" } ?: "Spoopify User", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                                Text(authState.session.user.email, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    newUsername = handle.orEmpty()
                                    showChangeUsername = true
                                }) {
                                    Icon(Icons.Default.Edit, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Change Username")
                                }
                                Button(
                                    onClick = { showSignOutConfirm = true },
                                    colors = ButtonDefaults.buttonColors(containerColor = palette.danger, contentColor = palette.onDanger)
                                ) {
                                    Icon(Icons.Default.Logout, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Sign Out")
                                }
                            }
                        }
                        Divider(color = palette.divider, modifier = Modifier.padding(vertical = 8.dp))
                        SettingSwitchRow(
                            title = "Share Listening Activity with Friends",
                            subtitle = "Displays what song you're listening to under your name in Friends & Chat",
                            checked = settings.shareListeningActivity,
                            onCheckedChange = onSetShareListeningActivity
                        )
                    }
                    else -> {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Sign in with your Spoopify account to sync Friends, Chat, and Jams across Android & Desktop.", modifier = Modifier.weight(1f), color = palette.textSecondary)
                            Spacer(Modifier.width(12.dp))
                            Button(onClick = onGoToAccountLogin) { Text("Sign In") }
                        }
                    }
                }
            }
        }

        // Appearance & Theme
        item {
            SettingsCard("Appearance & Themes") {
                DesktopThemeSettingsSection(
                    activePreset = settings.themePreset,
                    customTheme = settings.customTheme,
                    onSelectPreset = onSelectThemePreset,
                    onUpdateCustomTheme = onUpdateCustomTheme,
                    onResetCustomTheme = onResetCustomTheme
                )
            }
        }

        // Playback & Quality
        item {
            SettingsCard("Playback & Audio Quality") {
                Text("Streaming / Download Quality Profile", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AudioQualityProfile.entries.forEach { q ->
                        FilterChip(
                            selected = settings.audioQuality == q,
                            onClick = { onSetAudioQuality(q) },
                            label = { Text(q.displayName) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = palette.accent, selectedLabelColor = palette.onAccent)
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("Default Playback Speed: ${String.format(Locale.US, "%.2fx", settings.playbackSpeed)}", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { spd ->
                        FilterChip(
                            selected = kotlin.math.abs(settings.playbackSpeed - spd) < 0.02f,
                            onClick = { onSetPlaybackSpeed(spd) },
                            label = { Text("${spd}x") },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = palette.accent, selectedLabelColor = palette.onAccent)
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("Crossfade: ${if (settings.crossfadeSeconds == 0) "Off" else "${settings.crossfadeSeconds}s"}", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                Slider(
                    value = settings.crossfadeSeconds.toFloat(),
                    onValueChange = { onSetCrossfadeSeconds(it.toInt()) },
                    valueRange = 0f..10f,
                    steps = 9,
                    colors = SliderDefaults.colors(thumbColor = palette.accentBright, activeTrackColor = palette.accentBright)
                )
                SettingSwitchRow("Gapless Playback", "Transition smoothly between queued tracks", settings.gaplessPlayback, onSetGaplessPlayback)
                SettingSwitchRow("Autoplay", "Keep playing similar tracks when your queue ends", settings.autoplayEnabled, onSetAutoplayEnabled)
                if (settings.autoplayEnabled) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AutoplaySource.entries.forEach { src ->
                            FilterChip(
                                selected = settings.autoplaySource == src,
                                onClick = { onSetAutoplaySource(src) },
                                label = { Text(src.displayName) },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = palette.accent, selectedLabelColor = palette.onAccent)
                            )
                        }
                    }
                }
                SettingSwitchRow("Restore Queue on Launch", "Remember your last track and position on startup", settings.restoreQueueOnStart, onSetRestoreQueueOnStart)
            }
        }

        // Desktop Audio Effects (Real Biquad IIR DSP!)
        item {
            SettingsCard("Audio Effects (5-Band DSP Equalizer)") {
                SettingSwitchRow("Volume Normalization", "Apply ReplayGain & loudness leveling across tracks", settings.volumeNormalization, onSetVolumeNormalization)
                SettingSwitchRow("Equalizer", "Real-time 5-band stereo biquad DSP equalizer", settings.equalizerEnabled, onSetEqualizerEnabled)
                if (settings.equalizerEnabled && equalizerState.bandCount > 0) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        equalizerState.presets.forEachIndexed { idx, name ->
                            FilterChip(
                                selected = equalizerState.currentPresetIndex == idx,
                                onClick = { onSelectEqPreset(idx) },
                                label = { Text(name) },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = palette.accent, selectedLabelColor = palette.onAccent)
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    equalizerState.bandCenterFreqHz.forEachIndexed { idx, hz ->
                        val levelMb = equalizerState.bandLevelsMb.getOrElse(idx) { 0 }
                        val freqLabel = if (hz >= 1000) "${hz / 1000} kHz" else "$hz Hz"
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(freqLabel, style = MaterialTheme.typography.labelMedium, color = palette.textSecondary, modifier = Modifier.width(64.dp))
                            Slider(
                                value = levelMb.toFloat(),
                                onValueChange = { onSetEqBand(idx, it.toInt()) },
                                valueRange = equalizerState.minLevelMb.toFloat()..equalizerState.maxLevelMb.toFloat(),
                                modifier = Modifier.weight(1f),
                                colors = SliderDefaults.colors(thumbColor = palette.accentBright, activeTrackColor = palette.accentBright)
                            )
                            Text(String.format(Locale.US, "%+.1f dB", levelMb / 100f), style = MaterialTheme.typography.labelMedium, color = palette.textPrimary, modifier = Modifier.width(68.dp))
                        }
                    }
                }
                Text("Bass Boost (${settings.bassBoostStrength / 10}%)", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                Slider(
                    value = settings.bassBoostStrength.toFloat(),
                    onValueChange = { onSetBassBoost(it.toInt()) },
                    valueRange = 0f..1000f,
                    colors = SliderDefaults.colors(thumbColor = palette.accentBright, activeTrackColor = palette.accentBright)
                )
            }
        }

        // Data Saver & Network
        item {
            SettingsCard("Network & Data Saver") {
                SettingSwitchRow("Data Saver Mode", "Prefer lower bitrate audio (96 kbps) when streaming online", settings.dataSaverEnabled, onSetDataSaverEnabled)
                SettingSwitchRow("Load Artwork Only on Unmetered", "Save bandwidth when tethered", settings.wifiOnlyArtwork, onSetWifiOnlyArtwork)
                Text(
                    "HTTP: ${formatBytesHuman(networkUsage.httpBytesReceived)} • Audio: ${formatBytesHuman(networkUsage.mediaBytesDownloaded)} • Cache Hits: ${networkUsage.cacheHitsCount} (${formatBytesHuman(networkUsage.estimatedBytesSaved)} saved)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
                cacheClearedBanner?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = palette.success) }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onResetNetworkUsage) { Text("Reset Stats") }
                    OutlinedButton(onClick = {
                        onClearHttpCache()
                        cacheClearedBanner = "Cleared HTTP & artwork caches."
                    }) { Text("Clear Caches") }
                }
            }
        }

        // Audio Engine, API Keys & Storage
        item {
            SettingsCard("Audio Engine & Library Storage") {
                Text(
                    "Tracks: $tracksCount (${formatBytesHuman(tracksStorageBytes)}) • Artwork Cache: ${formatBytesHuman(artworkCacheBytes)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
                Text(
                    "Engine Status: ${ytDlpRuntimeInfo.status.name} • FFmpeg: ${if (ytDlpRuntimeInfo.ffmpegAvailable) "Ready" else "Pending"} ${ytDlpRuntimeInfo.ytDlpVersion?.let { ver -> "• yt-dlp $ver" }.orEmpty()}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
                ytDlpUpdateStatus?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = palette.accentBright) }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onOpenImportManager) {
                        Icon(Icons.Default.Download, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import Manager")
                    }
                    OutlinedButton(onClick = onScanMusicFolders) {
                        Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Scan Folders")
                    }
                    OutlinedButton(onClick = onUpdateYtDlp) {
                        Icon(Icons.Default.Refresh, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Update Engine")
                    }
                    OutlinedButton(onClick = { showApiKeysDialog = true }) {
                        Icon(Icons.Default.Key, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("API Keys")
                    }
                }
            }
        }

        // Desktop Keyboard Shortcuts & About
        item {
            SettingsCard("Keyboard Shortcuts & About") {
                Text("Ctrl + Space — Play / Pause    •    Ctrl + Left / Right — Seek -/+ 5s", color = palette.textSecondary, style = MaterialTheme.typography.bodyMedium)
                Text("Ctrl + N / P — Next / Previous Track    •    Ctrl + F — Search", color = palette.textSecondary, style = MaterialTheme.typography.bodyMedium)
                Text("Ctrl + L — Toggle Synced Lyrics    •    Ctrl + Q — Toggle Queue", color = palette.textSecondary, style = MaterialTheme.typography.bodyMedium)
                Text("Ctrl + 1..6 — Switch Sidebar Sections    •    Esc — Close Overlay", color = palette.textSecondary, style = MaterialTheme.typography.bodyMedium)
                Divider(color = palette.divider, modifier = Modifier.padding(vertical = 6.dp))
                Text("Spoopify Desktop (Compose Multiplatform Native JVM + FFmpeg Audio Engine) • Shared Supabase Ecosystem", color = palette.textMuted, style = MaterialTheme.typography.labelMedium)
            }
        }
    }

    if (showChangeUsername) {
        AlertDialog(
            onDismissRequest = { showChangeUsername = false },
            title = { Text("Change @username") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newUsername,
                        onValueChange = { newUsername = it.lowercase().filter { ch -> ch.isLetterOrDigit() || ch == '_' } },
                        prefix = { Text("@") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    UsernameValidator.validationError(newUsername)?.let {
                        Text(it, color = palette.warning, style = MaterialTheme.typography.labelSmall)
                    }
                }
            },
            confirmButton = {
                Button(enabled = UsernameValidator.isValid(newUsername), onClick = {
                    onClaimUsername(newUsername)
                    showChangeUsername = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showChangeUsername = false }) { Text("Cancel") } }
        )
    }

    if (showSignOutConfirm) {
        AlertDialog(
            onDismissRequest = { showSignOutConfirm = false },
            title = { Text("Sign out of Spoopify?") },
            text = { Text("You will leave any active Jam and pause friend messaging until you sign back in.") },
            confirmButton = {
                Button(
                    onClick = { showSignOutConfirm = false; onSignOut() },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.danger, contentColor = palette.onDanger)
                ) { Text("Sign Out") }
            },
            dismissButton = { TextButton(onClick = { showSignOutConfirm = false }) { Text("Cancel") } }
        )
    }

    if (showApiKeysDialog) {
        var yt by remember { mutableStateOf(settings.youtubeApiKey) }
        var spId by remember { mutableStateOf(settings.spotifyClientId) }
        var spSec by remember { mutableStateOf(settings.spotifyClientSecret) }
        var sc by remember { mutableStateOf(settings.soundCloudClientId) }
        var jm by remember { mutableStateOf(settings.jamendoClientId) }
        AlertDialog(
            onDismissRequest = { showApiKeysDialog = false },
            title = { Text("Optional Provider API Keys") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(yt, { yt = it }, label = { Text("YouTube Data API v3 Key") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(spId, { spId = it }, label = { Text("Spotify Client ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(spSec, { spSec = it }, label = { Text("Spotify Client Secret") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(sc, { sc = it }, label = { Text("SoundCloud Client ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(jm, { jm = it }, label = { Text("Jamendo Client ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = { onSaveApiKeys(yt, spId, spSec, sc, jm); showApiKeysDialog = false }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showApiKeysDialog = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Surface(shape = RoundedCornerShape(14.dp), color = palette.cardBg, border = BorderStroke(1.dp, palette.border)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
            content()
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
