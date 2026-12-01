package com.spoopify.music.desktop.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.spoopify.music.desktop.ui.components.ActionDialogRow
import com.spoopify.music.desktop.ui.components.ArtworkImage
import com.spoopify.music.desktop.ui.components.DesktopAddToPlaylistDialog
import com.spoopify.music.desktop.ui.components.DesktopCreatePlaylistDialog
import com.spoopify.music.desktop.ui.components.formatTimeMs
import com.spoopify.music.desktop.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.sharing.SharedContentUiState
import com.spoopify.music.sharing.SharedPlaylistPayload
import com.spoopify.music.sharing.SharedPlaylistTrackItem
import com.spoopify.music.sharing.SharedSongPayload

@Composable
fun DesktopSharedContentOverlay(
    state: SharedContentUiState,
    playlists: List<Playlist>,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onPlaySong: (SharedSongPayload) -> Unit,
    onPlayNextSong: (SharedSongPayload) -> Unit,
    onQueueSong: (SharedSongPayload) -> Unit,
    onToggleFavoriteSong: (SharedSongPayload) -> Unit,
    onDownloadSong: (SharedSongPayload) -> Unit,
    onAddSongToPlaylist: (SharedSongPayload, String) -> Unit,
    onCreatePlaylistAndAddSong: (String, SharedSongPayload) -> Unit,
    onShareSong: (SharedSongPayload) -> Unit,
    onShareSongToFriends: (SharedSongPayload) -> Unit,
    onPlayPlaylist: (SharedPlaylistPayload, Boolean, Int) -> Unit,
    onSavePlaylistToLibrary: (SharedPlaylistPayload) -> Unit,
    onSharePlaylist: (SharedPlaylistPayload) -> Unit,
    onSharePlaylistToFriends: (SharedPlaylistPayload) -> Unit,
    onPlayNextPlaylistTrack: (SharedPlaylistPayload, SharedPlaylistTrackItem) -> Unit,
    onQueuePlaylistTrack: (SharedPlaylistPayload, SharedPlaylistTrackItem) -> Unit,
    onDownloadPlaylistTrack: (SharedPlaylistPayload, SharedPlaylistTrackItem) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var showPlPicker by remember { mutableStateOf(false) }
    var showCreatePl by remember { mutableStateOf(false) }

    when (state) {
        SharedContentUiState.Idle -> Unit
        is SharedContentUiState.Loading -> {
            Dialog(onDismissRequest = onDismiss) {
                Surface(shape = RoundedCornerShape(16.dp), color = palette.bgElevated) {
                    Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        CircularProgressIndicator(color = palette.accentBright)
                        Text("Loading shared ${state.kind}...", color = palette.textPrimary)
                    }
                }
            }
        }
        is SharedContentUiState.Error -> {
            Dialog(onDismissRequest = onDismiss) {
                Surface(shape = RoundedCornerShape(16.dp), color = palette.bgElevated, border = BorderStroke(1.dp, palette.border)) {
                    Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Unable to Open Shared Link", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                        Text(state.message, color = palette.danger)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onClick = onRetry) { Text("Retry") }
                            OutlinedButton(onClick = onDismiss) { Text("Close") }
                        }
                    }
                }
            }
        }
        is SharedContentUiState.SongReady -> {
            val song = state.song
            Dialog(onDismissRequest = onDismiss) {
                Surface(shape = RoundedCornerShape(16.dp), color = palette.bgElevated, border = BorderStroke(1.dp, palette.border), modifier = Modifier.widthIn(min = 380.dp, max = 460.dp)) {
                    Column(Modifier.padding(20.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ArtworkImage(song.artworkUrl, size = 60.dp, cornerRadius = 8.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("SHARED SONG", style = MaterialTheme.typography.labelSmall, color = palette.accentBright)
                                Text(song.title, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                                Text("${song.artist} • ${formatTimeMs(song.durationMs)}", style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
                            }
                            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, null, tint = palette.textSecondary) }
                        }
                        Spacer(Modifier.height(14.dp))
                        ActionDialogRow(Icons.Default.PlayArrow, "Play Song") { onPlaySong(song); onDismiss() }
                        ActionDialogRow(Icons.Default.QueueMusic, "Play Next") { onPlayNextSong(song); onDismiss() }
                        ActionDialogRow(Icons.Default.PlaylistAdd, "Add to Queue") { onQueueSong(song); onDismiss() }
                        ActionDialogRow(Icons.Default.Favorite, "Toggle Favorite") { onToggleFavoriteSong(song); onDismiss() }
                        ActionDialogRow(Icons.Default.Download, "Download to Library") { onDownloadSong(song); onDismiss() }
                        ActionDialogRow(Icons.Default.PlaylistAdd, "Add to Playlist...") { showPlPicker = true }
                        ActionDialogRow(Icons.Default.Share, "Copy Share Link") { onShareSong(song); onDismiss() }
                        ActionDialogRow(Icons.Default.Send, "Share to Friends") { onShareSongToFriends(song); onDismiss() }
                    }
                }
            }
            if (showPlPicker) {
                DesktopAddToPlaylistDialog(
                    playlists = playlists,
                    onDismiss = { showPlPicker = false },
                    onSelectPlaylist = { pid -> onAddSongToPlaylist(song, pid); showPlPicker = false; onDismiss() },
                    onCreateNew = { showPlPicker = false; showCreatePl = true }
                )
            }
            if (showCreatePl) {
                DesktopCreatePlaylistDialog(
                    onDismiss = { showCreatePl = false },
                    onCreate = { name, _ -> onCreatePlaylistAndAddSong(name, song); showCreatePl = false; onDismiss() }
                )
            }
        }
        is SharedContentUiState.PlaylistReady -> {
            val pl = state.playlist
            Dialog(onDismissRequest = onDismiss) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = palette.bgMain,
                    border = BorderStroke(1.dp, palette.border),
                    modifier = Modifier.widthIn(min = 520.dp, max = 680.dp).height(560.dp)
                ) {
                    LazyColumn(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = onDismiss) { Icon(Icons.Default.ArrowBack, null, tint = palette.textPrimary) }
                                Text("Shared Playlist", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary, modifier = Modifier.weight(1f))
                                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, null, tint = palette.textSecondary) }
                            }
                            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                ArtworkImage(pl.artworkUrl ?: pl.tracks.firstNotNullOfOrNull { it.artworkUrl }, size = 110.dp, cornerRadius = 10.dp)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(pl.name, style = MaterialTheme.typography.headlineMedium, color = palette.textPrimary)
                                    Text("${pl.tracks.size} songs • ${formatTimeMs(pl.totalDurationMs)}", color = palette.textSecondary)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = { onPlayPlaylist(pl, false, 0) }) {
                                            Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Play All")
                                        }
                                        OutlinedButton(onClick = { onPlayPlaylist(pl, true, 0) }) {
                                            Icon(Icons.Default.Shuffle, null, modifier = Modifier.size(16.dp))
                                        }
                                        OutlinedButton(onClick = { onSavePlaylistToLibrary(pl) }) {
                                            Text("Save Copy")
                                        }
                                        IconButton(onClick = { onSharePlaylist(pl) }) { Icon(Icons.Default.Share, null) }
                                        IconButton(onClick = { onSharePlaylistToFriends(pl) }) { Icon(Icons.Default.Send, null) }
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                        itemsIndexed(pl.tracks, key = { idx, item -> "${pl.shareId}_${item.position}_$idx" }) { idx, item ->
                            var itemMenu by remember { mutableStateOf(false) }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = palette.cardBg,
                                modifier = Modifier.fillMaxWidth().clickable { onPlayPlaylist(pl, false, idx) }
                            ) {
                                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("${idx + 1}", style = MaterialTheme.typography.labelMedium, color = palette.textMuted, modifier = Modifier.width(26.dp))
                                    ArtworkImage(item.artworkUrl, size = 40.dp, cornerRadius = 6.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(item.title, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                                        Text(item.artist, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
                                    }
                                    Text(formatTimeMs(item.durationMs), style = MaterialTheme.typography.labelMedium, color = palette.textMuted)
                                    Box {
                                        IconButton(onClick = { itemMenu = true }) { Icon(Icons.Default.MoreVert, null, tint = palette.textSecondary) }
                                        DropdownMenu(expanded = itemMenu, onDismissRequest = { itemMenu = false }) {
                                            DropdownMenuItem(text = { Text("Play Next") }, onClick = { itemMenu = false; onPlayNextPlaylistTrack(pl, item) })
                                            DropdownMenuItem(text = { Text("Add to Queue") }, onClick = { itemMenu = false; onQueuePlaylistTrack(pl, item) })
                                            DropdownMenuItem(text = { Text("Download Track") }, onClick = { itemMenu = false; onDownloadPlaylistTrack(pl, item) })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
