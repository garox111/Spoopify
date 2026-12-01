package com.spoopify.music.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.spoopify.music.data.network.NetworkStatus
import com.spoopify.music.data.network.NetworkUsageSnapshot
import com.spoopify.music.data.prefs.UserSettings
import com.spoopify.music.domain.model.AudioQualityProfile
import com.spoopify.music.domain.model.AuthUiState
import com.spoopify.music.domain.model.AutoplaySource
import com.spoopify.music.domain.model.EqualizerState
import com.spoopify.music.domain.model.UsernameValidator
import com.spoopify.music.importer.YtDlpRuntimeInfo
import com.spoopify.music.importer.YtDlpRuntimeStatus
import com.spoopify.music.ui.components.ThemeSettingsSection
import com.spoopify.music.ui.theme.CustomThemeConfig
import com.spoopify.music.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.ui.theme.SpoopifyThemePreset
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    settings: UserSettings,
    equalizerState: EqualizerState,
    storageTracksBytes: Long,
    storageArtworkBytes: Long,
    authState: AuthUiState = AuthUiState.SignedOut,
    accountUsername: String? = null,
    isAccountBusy: Boolean = false,
    onOpenSignIn: () -> Unit = {},
    onChangeUsername: (String) -> Unit = {},
    onSignOut: () -> Unit = {},
    onSetShareListeningActivity: (Boolean) -> Unit = {},
    onBack: () -> Unit,
    onOpenImport: () -> Unit,
    onSetDarkMode: (Boolean) -> Unit,
    onSelectThemePreset: (SpoopifyThemePreset) -> Unit = {},
    onUpdateCustomTheme: (CustomThemeConfig, Boolean) -> Unit = { _, _ -> },
    onResetCustomTheme: () -> Unit = {},
    onSetAutoplayEnabled: (Boolean) -> Unit,
    onSetAutoplaySource: (AutoplaySource) -> Unit,
    onSetCrossfadeSeconds: (Int) -> Unit,
    onSetGaplessPlayback: (Boolean) -> Unit,
    onSetVolumeNormalization: (Boolean) -> Unit,
    onSetPlaybackSpeed: (Float) -> Unit,
    onSetAudioQuality: (AudioQualityProfile) -> Unit,
    onSetRestoreQueueOnStart: (Boolean) -> Unit,
    onSetEqualizerEnabled: (Boolean) -> Unit,
    onSelectEqPreset: (Int) -> Unit,
    onSetEqBand: (Int, Int) -> Unit,
    onSetBassBoost: (Int) -> Unit,
    ytDlpRuntimeInfo: YtDlpRuntimeInfo = YtDlpRuntimeInfo(),
    ytDlpUpdateStatus: String? = null,
    onUpdateYtDlp: () -> Unit = {},
    networkStatus: NetworkStatus = NetworkStatus(),
    networkUsage: NetworkUsageSnapshot = NetworkUsageSnapshot(),
    onSetDataSaverEnabled: (Boolean) -> Unit = {},
    onSetAutoDataSaverOnMobile: (Boolean) -> Unit = {},
    onSetWifiOnlyArtwork: (Boolean) -> Unit = {},
    onResetNetworkStats: () -> Unit = {},
    onClearHttpCache: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val palette = LocalSpoopifyPalette.current
    val tracksMb = storageTracksBytes / (1024f * 1024f)
    val artMb = storageArtworkBytes / (1024f * 1024f)
    var showChangeUsernameDialog by remember { mutableStateOf(false) }
    var showSignOutConfirm by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(palette.bgMain),
        contentPadding = PaddingValues(bottom = 110.dp)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = palette.textPrimary)
                }
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            }
        }

        // Account
        item {
            SettingsSectionHeader("Account")
            SettingsAccountCard(
                authState = authState,
                accountUsername = accountUsername,
                isBusy = isAccountBusy,
                onOpenSignIn = onOpenSignIn,
                onOpenChangeUsername = { showChangeUsernameDialog = true },
                onRequestSignOut = { showSignOutConfirm = true }
            )
            if (authState is AuthUiState.SignedIn) {
                SettingsSwitchRow(
                    title = "Share listening activity",
                    subtitle = "Let friends see what you are currently playing",
                    checked = settings.shareListeningActivity,
                    onCheckedChange = onSetShareListeningActivity
                )
            }
        }

        // Appearance & Color Theme
        item {
            SettingsSectionHeader("Appearance & Theme")
            ThemeSettingsSection(
                activePreset = settings.themePreset,
                customTheme = settings.customTheme,
                onSelectPreset = onSelectThemePreset,
                onUpdateCustomTheme = onUpdateCustomTheme,
                onResetCustomTheme = onResetCustomTheme
            )
            Spacer(modifier = Modifier.height(6.dp))
            SettingsSwitchRow(
                title = "Dark interface",
                subtitle = "Toggle quickly between Default dark and Clean Daylight",
                checked = settings.darkMode,
                onCheckedChange = onSetDarkMode
            )
        }

        // Playback
        item {
            SettingsSectionHeader("Playback")
            SettingsSwitchRow(
                title = "Autoplay",
                subtitle = "Keep playing similar tracks when your queue ends",
                checked = settings.autoplayEnabled,
                onCheckedChange = onSetAutoplayEnabled
            )
            if (settings.autoplayEnabled) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSetAutoplaySource(settings.autoplaySource.next()) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Autoplay source", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                        Text(settings.autoplaySource.displayName, style = MaterialTheme.typography.bodyMedium, color = palette.accent)
                    }
                    Text("Change", style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
                }
            }

            SettingsSwitchRow(
                title = "Gapless playback",
                subtitle = "Seamless transitions between consecutive tracks",
                checked = settings.gaplessPlayback,
                onCheckedChange = onSetGaplessPlayback
            )

            SettingsSwitchRow(
                title = "Volume normalization",
                subtitle = "Level loudness differences across tracks (ReplayGain / LoudnessEnhancer)",
                checked = settings.volumeNormalization,
                onCheckedChange = onSetVolumeNormalization
            )

            SettingsSwitchRow(
                title = "Restore queue on launch",
                subtitle = "Remember your queue and position between app restarts",
                checked = settings.restoreQueueOnStart,
                onCheckedChange = onSetRestoreQueueOnStart
            )

            // Crossfade
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Crossfade", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                    Text(
                        text = if (settings.crossfadeSeconds == 0) "Off" else "${settings.crossfadeSeconds}s",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.accent
                    )
                }
                Slider(
                    value = settings.crossfadeSeconds.toFloat(),
                    onValueChange = { onSetCrossfadeSeconds(it.roundToInt()) },
                    valueRange = 0f..10f,
                    steps = 9,
                    colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent)
                )
            }

            // Playback Speed
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Playback speed", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                    Text(
                        text = String.format("%.2fx", settings.playbackSpeed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.accent
                    )
                }
                Slider(
                    value = settings.playbackSpeed,
                    onValueChange = { onSetPlaybackSpeed((it * 20).roundToInt() / 20f) },
                    valueRange = 0.5f..2.0f,
                    colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent)
                )
            }

            // Download & Streaming Bitrate Quality (Original or 8-24 kbps)
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Download & Stream Quality", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                Text(
                    text = settings.audioQuality.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AudioQualityProfile.entries.forEach { profile ->
                        val selected = profile == settings.audioQuality
                        FilterChip(
                            selected = selected,
                            onClick = { onSetAudioQuality(profile) },
                            label = { Text(profile.displayName) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = palette.accent,
                                selectedLabelColor = palette.onAccent,
                                containerColor = palette.bgElevated,
                                labelColor = palette.textPrimary
                            ),
                            border = null
                        )
                    }
                }
            }
        }

        // Data Saver & Internet Optimization
        item {
            SettingsSectionHeader("Data Saver & Network")
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                shape = RoundedCornerShape(10.dp),
                color = palette.bgSecondary
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Connection",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary
                        )
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (networkStatus.isWifiOrUnmetered) {
                                palette.accent.copy(alpha = 0.18f)
                            } else {
                                palette.bgElevated
                            }
                        ) {
                            Text(
                                text = networkStatus.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (networkStatus.isWifiOrUnmetered) palette.accent else palette.textSecondary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                    Text(
                        text = "Session usage: ${NetworkUsageSnapshot.formatBytes(networkUsage.totalNetworkBytes)}  •  Cache hits: ${networkUsage.cacheHitsCount} (${NetworkUsageSnapshot.formatBytes(networkUsage.estimatedBytesSaved)} saved)",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onClearHttpCache,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text("Clear Cache", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = onResetNetworkStats,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text("Reset Stats", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            SettingsSwitchRow(
                title = "Data Saver mode",
                subtitle = "Stream 96 kbps audio, fetch 5 results per search & compact covers",
                checked = settings.dataSaverEnabled,
                onCheckedChange = onSetDataSaverEnabled
            )
            SettingsSwitchRow(
                title = "Auto Data Saver on Mobile Data",
                subtitle = "Reduce streaming bitrate automatically on metered cellular connections",
                checked = settings.autoDataSaverOnMobile,
                onCheckedChange = onSetAutoDataSaverOnMobile
            )
            SettingsSwitchRow(
                title = "Load remote covers on Wi-Fi only",
                subtitle = "Use cached artwork on mobile data without fetching new cover images",
                checked = settings.wifiOnlyArtwork,
                onCheckedChange = onSetWifiOnlyArtwork
            )
        }

        // Audio Effects (only real device-supported Equalizer / BassBoost)
        item {
            SettingsSectionHeader("Audio Effects")
            if (!equalizerState.isAvailable && !equalizerState.bassBoostAvailable) {
                Text(
                    text = "Start playing a track to initialize the device audio equalizer.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            } else {
                if (equalizerState.isAvailable) {
                    SettingsSwitchRow(
                        title = "Equalizer",
                        subtitle = "Hardware/DSP multi-band frequency tuning",
                        checked = settings.equalizerEnabled,
                        onCheckedChange = onSetEqualizerEnabled
                    )
                    if (settings.equalizerEnabled) {
                        if (equalizerState.presets.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                equalizerState.presets.forEachIndexed { idx, name ->
                                    val selected = idx == settings.equalizerPresetIndex
                                    FilterChip(
                                        selected = selected,
                                        onClick = { onSelectEqPreset(idx) },
                                        label = { Text(name) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = palette.accent,
                                            selectedLabelColor = palette.onAccent,
                                            containerColor = palette.bgElevated,
                                            labelColor = palette.textPrimary
                                        ),
                                        border = null
                                    )
                                }
                            }
                        }

                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                            for (b in 0 until equalizerState.bandCount) {
                                val freqHz = equalizerState.bandCenterFreqHz.getOrElse(b) { 0 }
                                val freqLabel = if (freqHz >= 1000) "${freqHz / 1000} kHz" else "$freqHz Hz"
                                val levelMb = equalizerState.bandLevelsMb.getOrElse(b) { 0 }
                                val dbLabel = String.format("%+.1f dB", levelMb / 100f)

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = freqLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = palette.textSecondary,
                                        modifier = Modifier.width(64.dp)
                                    )
                                    Slider(
                                        value = levelMb.toFloat(),
                                        onValueChange = { onSetEqBand(b, it.roundToInt()) },
                                        valueRange = equalizerState.minLevelMb.toFloat()..equalizerState.maxLevelMb.toFloat(),
                                        colors = SliderDefaults.colors(
                                            thumbColor = palette.accent,
                                            activeTrackColor = palette.accent
                                        ),
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = dbLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.textMuted,
                                        modifier = Modifier.width(56.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                if (equalizerState.bassBoostAvailable) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Bass boost", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                            Text(
                                text = "${settings.bassBoostStrength / 10}%",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.accent
                            )
                        }
                        Slider(
                            value = settings.bassBoostStrength.toFloat(),
                            onValueChange = { onSetBassBoost(it.roundToInt()) },
                            valueRange = 0f..1000f,
                            colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent)
                        )
                    }
                }
            }
        }

        // Storage & Import
        item {
            SettingsSectionHeader("Library & Storage")
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                shape = RoundedCornerShape(10.dp),
                color = palette.bgSecondary
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = String.format("Imported audio: %.1f MB  •  Artwork cache: %.1f MB", tracksMb, artMb),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    OutlinedButton(onClick = onOpenImport, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.Download, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Open Import & Downloads Manager")
                    }
                }
            }
        }

        // Audio Engine updates
        item {
            SettingsSectionHeader("Audio Engine")
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                shape = RoundedCornerShape(10.dp),
                color = palette.bgSecondary
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val statusLabel = when (ytDlpRuntimeInfo.status) {
                        YtDlpRuntimeStatus.READY -> "Ready"
                        YtDlpRuntimeStatus.INITIALIZING -> "Preparing..."
                        YtDlpRuntimeStatus.UNAVAILABLE -> "Unavailable on this device"
                        YtDlpRuntimeStatus.ERROR -> "Error"
                        YtDlpRuntimeStatus.NOT_INITIALIZED -> "Idle"
                    }
                    Text(
                        text = "Status: $statusLabel",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary
                    )
                    ytDlpRuntimeInfo.errorMessage?.let { err ->
                        Text(text = err, style = MaterialTheme.typography.bodySmall, color = palette.danger)
                    }
                    ytDlpUpdateStatus?.let { msg ->
                        Text(text = msg, style = MaterialTheme.typography.bodySmall, color = palette.accent)
                    }
                    Button(
                        onClick = onUpdateYtDlp,
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Check for Engine Updates", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // About
        item {
            SettingsSectionHeader("About")
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Spoopify Music Player v1.0.0", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), color = palette.textPrimary)
                Text(
                    "Native Android music player built with Kotlin, Jetpack Compose, Material 3, Room, DataStore, and AndroidX Media3.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
            }
        }
    }

    if (showChangeUsernameDialog) {
        val currentHandle = accountUsername
            ?: (authState as? AuthUiState.SignedIn)?.session?.user?.resolvedUsernameOrNull
            ?: ""
        var draftHandle by remember(currentHandle) { mutableStateOf(currentHandle) }
        val normalized = UsernameValidator.normalize(draftHandle)
        val validationError = if (draftHandle.isBlank()) null else UsernameValidator.validationError(normalized)

        AlertDialog(
            onDismissRequest = { showChangeUsernameDialog = false },
            containerColor = palette.bgElevated,
            title = { Text("Change Username", color = palette.textPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = draftHandle,
                        onValueChange = { draftHandle = it.take(24) },
                        label = { Text("Username") },
                        prefix = { Text("@", color = palette.accent) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = palette.accent,
                            unfocusedBorderColor = palette.divider,
                            focusedTextColor = palette.textPrimary,
                            unfocusedTextColor = palette.textPrimary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (validationError != null) {
                        Text(validationError, style = MaterialTheme.typography.bodySmall, color = palette.danger)
                    } else {
                        Text(
                            "3–24 lowercase letters, numbers, or underscores.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onChangeUsername(normalized)
                        showChangeUsernameDialog = false
                    },
                    enabled = !isAccountBusy && UsernameValidator.isValid(normalized),
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent)
                ) {
                    Text("Save", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showChangeUsernameDialog = false }) {
                    Text("Cancel", color = palette.textSecondary)
                }
            }
        )
    }

    if (showSignOutConfirm) {
        val label = accountUsername?.takeIf { it.isNotBlank() }?.let { "@$it" }
            ?: (authState as? AuthUiState.SignedIn)?.session?.user?.email
            ?: "this account"
        AlertDialog(
            onDismissRequest = { showSignOutConfirm = false },
            containerColor = palette.bgElevated,
            title = { Text("Sign Out", color = palette.textPrimary) },
            text = {
                Text(
                    "Sign out of $label? You can sign back in anytime.",
                    color = palette.textSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSignOutConfirm = false
                        onSignOut()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.danger, contentColor = Color.White)
                ) {
                    Text("Sign Out", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSignOutConfirm = false }) {
                    Text("Cancel", color = palette.textSecondary)
                }
            }
        )
    }
}

@Composable
private fun SettingsAccountCard(
    authState: AuthUiState,
    accountUsername: String?,
    isBusy: Boolean,
    onOpenSignIn: () -> Unit,
    onOpenChangeUsername: () -> Unit,
    onRequestSignOut: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(14.dp),
        color = palette.bgElevated
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (authState) {
                is AuthUiState.SignedIn -> {
                    val user = authState.session.user
                    val handle = accountUsername?.takeIf { it.isNotBlank() } ?: user.resolvedUsernameOrNull
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(palette.accent.copy(alpha = 0.18f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = (handle ?: user.email).firstOrNull()?.uppercase() ?: "?",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = palette.accent
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (!handle.isNullOrBlank()) "@$handle" else "Username not set",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary
                            )
                            Text(
                                text = user.email,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onOpenChangeUsername,
                            enabled = !isBusy,
                            modifier = Modifier
                                .weight(1f)
                                .height(38.dp),
                            shape = RoundedCornerShape(20.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = if (handle.isNullOrBlank()) "Set Username" else "Change Username",
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        OutlinedButton(
                            onClick = onRequestSignOut,
                            enabled = !isBusy,
                            border = BorderStroke(1.dp, palette.danger.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .weight(0.85f)
                                .height(38.dp),
                            shape = RoundedCornerShape(20.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Logout,
                                contentDescription = null,
                                tint = palette.danger,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Sign Out",
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.danger,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                is AuthUiState.AwaitingEmailConfirmation -> {
                    Text(
                        text = "Email verification pending",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                    Text(
                        text = authState.email,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onOpenSignIn,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.accent,
                                contentColor = palette.onAccent
                            ),
                            shape = RoundedCornerShape(22.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Verify Email", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = onRequestSignOut,
                            border = BorderStroke(1.dp, palette.danger.copy(alpha = 0.55f)),
                            shape = RoundedCornerShape(22.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Cancel", color = palette.danger, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                AuthUiState.SignedOut,
                AuthUiState.Loading -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(palette.bgSecondary),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Person, contentDescription = null, tint = palette.textMuted)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Not signed in",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary
                            )
                            Text(
                                text = "Sign in to sync Friends, Jams, and chat.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary
                            )
                        }
                    }
                    Button(
                        onClick = onOpenSignIn,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.accent,
                            contentColor = palette.onAccent
                        ),
                        shape = RoundedCornerShape(22.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Sign In / Create Account", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionHeader(title: String) {
    val palette = LocalSpoopifyPalette.current
    Spacer(modifier = Modifier.height(10.dp))
    HorizontalDivider(color = palette.divider)
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color = palette.accent,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
    )
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.switchCheckedThumb,
                checkedTrackColor = palette.accent
            )
        )
    }
}
