package com.spoopify.music.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.spoopify.music.domain.model.AudioQualityProfile
import com.spoopify.music.domain.model.DownloadDiagnosticsSnapshot
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.Track
import com.spoopify.music.ui.theme.LocalSpoopifyPalette

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(
    track: Track,
    playlists: List<Playlist>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (Playlist) -> Unit,
    onCreatePlaylistAndAdd: (String) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var showCreate by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = palette.bgSecondary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = "Add to playlist",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            )
            Text(
                text = "${track.title} • ${track.artist}",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)
            )

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = palette.divider)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showCreate = true }
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(26.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = "New Playlist",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.accent
                )
            }

            if (playlists.isEmpty()) {
                Text(
                    text = "No playlists yet. Tap New Playlist to create one.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textMuted,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    items(playlists, key = { it.id }) { pl ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectPlaylist(pl)
                                    onDismiss()
                                }
                                .padding(horizontal = 20.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ArtworkImage(
                                artworkPath = pl.artworkPath,
                                contentDescription = pl.name,
                                modifier = Modifier.size(44.dp),
                                iconSize = 20.dp
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = pl.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = palette.textPrimary
                                )
                                Text(
                                    text = "${pl.trackCount} songs",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreate) {
        CreatePlaylistDialog(
            onDismiss = { showCreate = false },
            onConfirm = { name, _ ->
                showCreate = false
                onCreatePlaylistAndAdd(name)
                onDismiss()
            }
        )
    }
}

@Composable
fun CreatePlaylistDialog(
    initialName: String = "",
    initialDescription: String = "",
    titleText: String = "New Playlist",
    confirmLabel: String = "Create",
    onDismiss: () -> Unit,
    onConfirm: (name: String, description: String) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var name by remember { mutableStateOf(initialName) }
    var description by remember { mutableStateOf(initialDescription) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.bgElevated,
        title = { Text(titleText, color = palette.textPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Playlist name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description (optional)") },
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name.trim().ifBlank { "My Playlist" }, description.trim()) },
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent)
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun EditTrackDialog(
    track: Track,
    onDismiss: () -> Unit,
    onSave: (title: String, artist: String, album: String, genre: String, trackNumber: Int) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var title by remember(track.id) { mutableStateOf(track.title) }
    var artist by remember(track.id) { mutableStateOf(track.artist) }
    var album by remember(track.id) { mutableStateOf(track.album) }
    var genre by remember(track.id) { mutableStateOf(track.genre) }
    var trackNum by remember(track.id) { mutableStateOf(if (track.trackNumber > 0) track.trackNumber.toString() else "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.bgElevated,
        title = { Text("Edit Metadata", color = palette.textPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = artist,
                    onValueChange = { artist = it },
                    label = { Text("Artist") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = album,
                    onValueChange = { album = it },
                    label = { Text("Album") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = genre,
                        onValueChange = { genre = it },
                        label = { Text("Genre") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = trackNum,
                        onValueChange = { trackNum = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Track #") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(88.dp)
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(title, artist, album, genre, trackNum.toIntOrNull() ?: 0)
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent)
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun TrackInfoDialog(
    track: Track,
    diagnostics: DownloadDiagnosticsSnapshot? = null,
    onDismiss: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val sizeMb = if (track.fileSize > 0) String.format("%.2f MB", track.fileSize / (1024f * 1024f)) else "Unknown"

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        return when {
            bytes >= 1024L * 1024L -> String.format("%.2f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> String.format("%.1f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.bgElevated,
        title = { Text("Song Details", color = palette.textPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                InfoLine("Title", track.title)
                InfoLine("Artist", track.artist)
                InfoLine("Album", track.album)
                if (track.genre.isNotBlank()) InfoLine("Genre", track.genre)
                if (track.trackNumber > 0) InfoLine("Track #", track.trackNumber.toString())
                InfoLine("Duration", track.formattedDuration)
                InfoLine("Format", track.mimeType.ifBlank { "Audio" })
                InfoLine("Size", sizeMb)
                InfoLine("Plays", track.playCount.toString())
                track.sourceUrl?.let { InfoLine("Source URL", it) }
                if (diagnostics != null && (diagnostics.networkBytesDownloaded > 0L ||
                        diagnostics.bytesWrittenToSource > 0L ||
                        diagnostics.resolutionSource.isNotBlank())
                ) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = palette.divider)
                    if (diagnostics.resolutionSource.isNotBlank()) {
                        InfoLine("Resolver", diagnostics.resolutionSource)
                    }
                    if (diagnostics.formatLabel.isNotBlank()) {
                        InfoLine("Stream Pipeline", diagnostics.formatLabel)
                    }
                    val remoteStr = if (diagnostics.totalRemoteBytes > 0L) {
                        "${formatBytes(diagnostics.networkBytesDownloaded)} / ${formatBytes(diagnostics.totalRemoteBytes)}"
                    } else {
                        formatBytes(diagnostics.networkBytesDownloaded)
                    }
                    InfoLine("Network Data", remoteStr)
                    if (diagnostics.downloadThroughputBps > 0L) {
                        InfoLine("Throughput", "${formatBytes(diagnostics.downloadThroughputBps)}/s")
                    }
                    if (diagnostics.ffmpegInputBytes > 0L || diagnostics.ffmpegOutputBytes > 0L) {
                        InfoLine("FFmpeg Pipe", "In ${formatBytes(diagnostics.ffmpegInputBytes)} -> Out ${formatBytes(diagnostics.ffmpegOutputBytes)}")
                    }
                    InfoLine("Written Source", formatBytes(diagnostics.bytesWrittenToSource))
                    diagnostics.resolutionDurationMs?.let { ms ->
                        InfoLine("Resolve Stage", "${ms} ms")
                    }
                    diagnostics.connectionDurationMs?.let { ms ->
                        InfoLine("Connect Stage", "${ms} ms")
                    }
                    diagnostics.networkToFirstFrameDurationMs?.let { ms ->
                        InfoLine("First Frame Stage", "${ms} ms")
                    }
                    diagnostics.timeToFirstAudioMs?.let { ttfa ->
                        InfoLine("First Audio", "${ttfa} ms")
                    }
                    InfoLine("Stall Time", "${diagnostics.totalStallMs} ms")
                    if (diagnostics.retryCount > 0) {
                        InfoLine("Retries", "${diagnostics.retryCount} (${diagnostics.lastRetryReason ?: "network"})")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
fun CompressTrackDialog(
    track: Track,
    onDismiss: () -> Unit,
    onConfirm: (AudioQualityProfile) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val lowProfiles = AudioQualityProfile.entries.filter { it.isLowBitrate }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.bgElevated,
        title = { Text("Compress Audio (8–24 kbps)", color = palette.textPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Re-encode \"${track.title}\" to mono ultra-low-bitrate audio (Opus / AAC / AMR-WB):",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
                lowProfiles.forEach { profile ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onConfirm(profile)
                                onDismiss()
                            }
                            .padding(vertical = 8.dp, horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(profile.displayName, style = MaterialTheme.typography.titleMedium, color = palette.accent)
                            Text(profile.description, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun InfoLine(label: String, value: String) {
    val palette = LocalSpoopifyPalette.current
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "$label: ",
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = palette.textSecondary
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textPrimary
        )
    }
}
