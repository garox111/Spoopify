package com.spoopify.music.desktop.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.spoopify.music.desktop.ui.theme.DesktopThemeColorMath
import com.spoopify.music.desktop.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.desktop.ui.theme.resolveSpoopifyPalette
import com.spoopify.music.domain.model.AudioQualityProfile
import com.spoopify.music.domain.model.FriendSummary
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.Track
import com.spoopify.music.sharing.FriendShareTarget
import com.spoopify.music.ui.theme.CustomColorRole
import com.spoopify.music.ui.theme.CustomThemeConfig
import com.spoopify.music.ui.theme.SpoopifyThemePreset
import java.util.Locale

@Composable
fun DesktopSongActionsDialog(
    track: Track,
    playlists: List<Playlist>,
    isJamActive: Boolean,
    onDismiss: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onSendToJam: () -> Unit,
    onToggleFavorite: () -> Unit,
    onAddToPlaylist: (String) -> Unit,
    onCreatePlaylistAndAdd: (String) -> Unit,
    onStartRadio: () -> Unit,
    onGoToAlbum: () -> Unit,
    onGoToArtist: () -> Unit,
    onShare: () -> Unit,
    onShareToFriends: () -> Unit,
    onCompress: (AudioQualityProfile) -> Unit,
    onEditMetadata: () -> Unit,
    onDelete: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var showPlaylistPicker by remember { mutableStateOf(false) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var showCompressPicker by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.widthIn(min = 380.dp, max = 460.dp),
            shape = RoundedCornerShape(16.dp),
            color = palette.bgElevated,
            border = BorderStroke(1.dp, palette.border)
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ArtworkImage(track.artworkPath, size = 54.dp, cornerRadius = 8.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(track.title, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${track.artist} • ${track.album}", style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, null, tint = palette.textSecondary) }
                }
                Spacer(Modifier.height(12.dp))
                Divider(color = palette.divider)
                Spacer(Modifier.height(6.dp))

                ActionDialogRow(Icons.Default.QueueMusic, "Play Next") { onPlayNext(); onDismiss() }
                ActionDialogRow(Icons.Default.PlaylistAdd, "Add to Queue") { onAddToQueue(); onDismiss() }
                if (isJamActive) {
                    ActionDialogRow(Icons.Default.Group, "Add to Active Jam Queue") { onSendToJam(); onDismiss() }
                }
                ActionDialogRow(
                    if (track.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    if (track.isFavorite) "Remove from Favorites" else "Add to Favorites"
                ) { onToggleFavorite(); onDismiss() }
                ActionDialogRow(Icons.Default.PlaylistAdd, "Add to Playlist...") { showPlaylistPicker = true }
                ActionDialogRow(Icons.Default.Radio, "Start Song Radio") { onStartRadio(); onDismiss() }
                ActionDialogRow(Icons.Default.Album, "Go to Album (${track.album})") { onGoToAlbum(); onDismiss() }
                ActionDialogRow(Icons.Default.Person, "Go to Artist (${track.artist})") { onGoToArtist(); onDismiss() }
                ActionDialogRow(Icons.Default.Share, "Share Spoopify Link") { onShare(); onDismiss() }
                ActionDialogRow(Icons.Default.Send, "Share to Friends") { onShareToFriends(); onDismiss() }
                if (track.isLocalAudioReady(false)) {
                    ActionDialogRow(Icons.Default.AudioFile, "Compress to Low Bitrate...") { showCompressPicker = true }
                    ActionDialogRow(Icons.Default.Edit, "Edit Metadata") { onDismiss(); onEditMetadata() }
                }
                ActionDialogRow(Icons.Default.Delete, "Delete Track", tint = palette.danger) { onDismiss(); onDelete() }
            }
        }
    }

    if (showPlaylistPicker) {
        DesktopAddToPlaylistDialog(
            playlists = playlists,
            onDismiss = { showPlaylistPicker = false },
            onSelectPlaylist = { pid -> onAddToPlaylist(pid); showPlaylistPicker = false; onDismiss() },
            onCreateNew = { showPlaylistPicker = false; showCreatePlaylist = true }
        )
    }

    if (showCreatePlaylist) {
        DesktopCreatePlaylistDialog(
            onDismiss = { showCreatePlaylist = false },
            onCreate = { name, _ -> onCreatePlaylistAndAdd(name); showCreatePlaylist = false; onDismiss() }
        )
    }

    if (showCompressPicker) {
        AlertDialog(
            onDismissRequest = { showCompressPicker = false },
            title = { Text("Compress Audio") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AudioQualityProfile.entries.filter { it.isLowBitrate }.forEach { profile ->
                        OutlinedButton(
                            onClick = { onCompress(profile); showCompressPicker = false; onDismiss() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("${profile.displayName} — ${profile.description}")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showCompressPicker = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
fun DesktopOnlineSongActionsDialog(
    result: OnlineSearchResult,
    playlists: List<Playlist>,
    isFavorite: Boolean,
    isJamActive: Boolean,
    onDismiss: () -> Unit,
    onPlayNow: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onAddToJam: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDownload: (AudioQualityProfile?) -> Unit,
    onAddToPlaylist: (String) -> Unit,
    onCreatePlaylistAndAdd: (String) -> Unit,
    onShare: () -> Unit,
    onShareToFriends: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var showPlaylistPicker by remember { mutableStateOf(false) }
    var showCreatePlaylist by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.widthIn(min = 380.dp, max = 460.dp),
            shape = RoundedCornerShape(16.dp),
            color = palette.bgElevated,
            border = BorderStroke(1.dp, palette.border)
        ) {
            Column(modifier = Modifier.padding(18.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ArtworkImage(result.artworkUrl, size = 54.dp, cornerRadius = 8.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(result.title, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${result.artist} • ${result.sourceEngine.displayName}", style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, null, tint = palette.textSecondary) }
                }
                Spacer(Modifier.height(10.dp))
                Divider(color = palette.divider)
                Spacer(Modifier.height(6.dp))

                ActionDialogRow(Icons.Default.PlayArrow, "Play Now") { onPlayNow(); onDismiss() }
                ActionDialogRow(Icons.Default.QueueMusic, "Play Next") { onPlayNext(); onDismiss() }
                ActionDialogRow(Icons.Default.PlaylistAdd, "Add to Queue") { onAddToQueue(); onDismiss() }
                if (isJamActive) {
                    ActionDialogRow(Icons.Default.Group, "Add to Active Jam Queue") { onAddToJam(); onDismiss() }
                }
                ActionDialogRow(
                    if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    if (isFavorite) "Remove from Favorites" else "Add to Favorites"
                ) { onToggleFavorite(); onDismiss() }
                ActionDialogRow(Icons.Default.Download, "Download to Library") { onDownload(null); onDismiss() }
                ActionDialogRow(Icons.Default.AudioFile, "Download 16 kbps Compact") { onDownload(AudioQualityProfile.KBPS_16); onDismiss() }
                ActionDialogRow(Icons.Default.PlaylistAdd, "Download & Add to Playlist...") { showPlaylistPicker = true }
                ActionDialogRow(Icons.Default.Share, "Share Spoopify Link") { onShare(); onDismiss() }
                ActionDialogRow(Icons.Default.Send, "Share to Friends") { onShareToFriends(); onDismiss() }
            }
        }
    }

    if (showPlaylistPicker) {
        DesktopAddToPlaylistDialog(
            playlists = playlists,
            onDismiss = { showPlaylistPicker = false },
            onSelectPlaylist = { pid -> onAddToPlaylist(pid); showPlaylistPicker = false; onDismiss() },
            onCreateNew = { showPlaylistPicker = false; showCreatePlaylist = true }
        )
    }
    if (showCreatePlaylist) {
        DesktopCreatePlaylistDialog(
            onDismiss = { showCreatePlaylist = false },
            onCreate = { name, _ -> onCreatePlaylistAndAdd(name); showCreatePlaylist = false; onDismiss() }
        )
    }
}

@Composable
fun ActionDialogRow(
    icon: ImageVector,
    label: String,
    tint: Color = LocalSpoopifyPalette.current.textPrimary,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun DesktopAddToPlaylistDialog(
    playlists: List<Playlist>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (String) -> Unit,
    onCreateNew: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to Playlist") },
        text = {
            Column(modifier = Modifier.heightIn(max = 360.dp)) {
                ActionDialogRow(Icons.Default.Add, "Create New Playlist", tint = palette.accentBright, onClick = onCreateNew)
                Divider(color = palette.divider, modifier = Modifier.padding(vertical = 6.dp))
                if (playlists.isEmpty()) {
                    Text("No playlists yet.", style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary, modifier = Modifier.padding(12.dp))
                } else {
                    LazyColumn {
                        items(playlists, key = { it.id }) { pl ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onSelectPlaylist(pl.id) }
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ArtworkImage(pl.artworkPath, size = 36.dp, cornerRadius = 6.dp)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(pl.name, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                                    Text("${pl.trackCount} songs", style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
fun DesktopCreatePlaylistDialog(
    onDismiss: () -> Unit,
    onCreate: (String, String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Playlist Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Description (optional)") }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(enabled = name.isNotBlank(), onClick = { onCreate(name.trim(), desc.trim()) }) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun DesktopRenamePlaylistDialog(
    playlist: Playlist,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var name by remember(playlist.id) { mutableStateOf(playlist.name) }
    var desc by remember(playlist.id) { mutableStateOf(playlist.description) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename Playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Playlist Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(enabled = name.isNotBlank(), onClick = { onSave(name.trim(), desc.trim()) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun DesktopEditMetadataDialog(
    track: Track,
    onDismiss: () -> Unit,
    onSave: (title: String, artist: String, album: String, genre: String, trackNumber: Int) -> Unit
) {
    var title by remember(track.id) { mutableStateOf(track.title) }
    var artist by remember(track.id) { mutableStateOf(track.artist) }
    var album by remember(track.id) { mutableStateOf(track.album) }
    var genre by remember(track.id) { mutableStateOf(track.genre) }
    var trackNum by remember(track.id) { mutableStateOf(if (track.trackNumber > 0) track.trackNumber.toString() else "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit Metadata") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(artist, { artist = it }, label = { Text("Artist") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(album, { album = it }, label = { Text("Album") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(genre, { genre = it }, label = { Text("Genre") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(trackNum, { trackNum = it.filter(Char::isDigit) }, label = { Text("Track #") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(enabled = title.isNotBlank(), onClick = { onSave(title, artist, album, genre, trackNum.toIntOrNull() ?: 0); onDismiss() }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun DesktopDuplicateTracksDialog(
    groups: List<List<Track>>,
    onDismiss: () -> Unit,
    onDeleteTrack: (Track) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Duplicate Tracks (${groups.size} groups)") },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(groups) { grp ->
                    Surface(shape = RoundedCornerShape(10.dp), color = palette.bgSecondary) {
                        Column(Modifier.padding(10.dp)) {
                            grp.forEachIndexed { idx, t ->
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                    Column(Modifier.weight(1f)) {
                                        Text("${t.title} (${formatTimeMs(t.durationMs)})", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${t.artist} • ${formatBytesHuman(t.fileSize)}", style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
                                    }
                                    if (idx > 0) {
                                        TextButton(onClick = { onDeleteTrack(t) }) { Text("Remove", color = palette.danger) }
                                    } else {
                                        Text("Keep", style = MaterialTheme.typography.labelSmall, color = palette.accentBright)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
fun DesktopShareToFriendsDialog(
    target: FriendShareTarget,
    friends: List<FriendSummary>,
    sendingFriendId: String?,
    onDismiss: () -> Unit,
    onSendToFriend: (FriendSummary, String) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var query by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    val filtered = remember(friends, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) friends else friends.filter { it.username.lowercase().contains(q) }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.widthIn(min = 400.dp, max = 480.dp),
            shape = RoundedCornerShape(16.dp),
            color = palette.bgElevated,
            border = BorderStroke(1.dp, palette.border)
        ) {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Share to Friends", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, null, tint = palette.textSecondary) }
                }
                Text(target.displayTitle, style = MaterialTheme.typography.bodyMedium, color = palette.accentBright, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("Add message (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Filter friends...") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(10.dp))
                LazyColumn(modifier = Modifier.heightIn(max = 280.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (filtered.isEmpty()) {
                        item {
                            Text("No friends found. Add friends in the Friends tab first.", style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary, modifier = Modifier.padding(12.dp))
                        }
                    } else {
                        items(filtered, key = { it.friendUserId }) { f ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(palette.bgSecondary)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier.size(10.dp).clip(CircleShape).background(if (f.isOnline) palette.success else palette.textMuted)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("@${f.username}", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                                    f.listeningStatusText?.let {
                                        Text(it, style = MaterialTheme.typography.labelMedium, color = palette.accentBright, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                Button(
                                    enabled = sendingFriendId == null,
                                    onClick = { onSendToFriend(f, note) }
                                ) {
                                    if (sendingFriendId == f.friendUserId) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = palette.onAccent)
                                    } else {
                                        Text("Send")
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DesktopThemeSettingsSection(
    activePreset: SpoopifyThemePreset,
    customTheme: CustomThemeConfig,
    onSelectPreset: (SpoopifyThemePreset) -> Unit,
    onUpdateCustomTheme: (CustomThemeConfig, Boolean) -> Unit,
    onResetCustomTheme: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var showStudio by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SpoopifyThemePreset.entries.forEach { preset ->
                val p = resolveSpoopifyPalette(preset, customTheme)
                val selected = activePreset == preset
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = p.bgSecondary,
                    border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) palette.accentBright else p.border),
                    modifier = Modifier
                        .width(172.dp)
                        .clickable {
                            onSelectPreset(preset)
                            if (preset == SpoopifyThemePreset.CUSTOM) showStudio = true
                        }
                        .pointerHoverIcon(PointerIcon.Hand)
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(16.dp).clip(CircleShape).background(p.accent))
                            Spacer(Modifier.width(6.dp))
                            Box(Modifier.size(16.dp).clip(CircleShape).background(p.bgMain).border(1.dp, p.border, CircleShape))
                            Spacer(Modifier.width(6.dp))
                            Box(Modifier.size(16.dp).clip(CircleShape).background(p.miniPlayerBg))
                            Spacer(Modifier.weight(1f))
                            if (selected) {
                                Icon(Icons.Default.Check, null, tint = palette.accentBright, modifier = Modifier.size(16.dp))
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(preset.displayName, style = MaterialTheme.typography.titleMedium, color = p.textPrimary, maxLines = 1)
                        Text(preset.subtitle, style = MaterialTheme.typography.labelSmall, color = p.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { showStudio = !showStudio }) {
                Icon(Icons.Default.Palette, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (showStudio) "Hide Custom Theme Studio" else "Open Custom Theme Studio")
            }
            if (activePreset == SpoopifyThemePreset.CUSTOM) {
                TextButton(onClick = onResetCustomTheme) {
                    Icon(Icons.Default.RestartAlt, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Reset Custom Theme")
                }
            }
        }

        if (showStudio) {
            CustomThemeStudioCard(
                customTheme = customTheme,
                onChange = { cfg -> onUpdateCustomTheme(cfg, true) }
            )
        }
    }
}

@Composable
private fun CustomThemeStudioCard(
    customTheme: CustomThemeConfig,
    onChange: (CustomThemeConfig) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var activeRole by remember { mutableStateOf(CustomColorRole.ACCENT) }
    val selectedArgb = when (activeRole) {
        CustomColorRole.ACCENT -> customTheme.accentArgb
        CustomColorRole.BACKGROUND -> customTheme.backgroundArgb
        CustomColorRole.SURFACE -> customTheme.surfaceArgb
        CustomColorRole.TEXT -> customTheme.textArgb
    }
    val hsl = remember(selectedArgb) { DesktopThemeColorMath.argbToHsl(selectedArgb) }
    val contrast = remember(customTheme) {
        DesktopThemeColorMath.contrastRatio(customTheme.textArgb, customTheme.backgroundArgb)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.bgSecondary,
        border = BorderStroke(1.dp, palette.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Custom Theme Studio", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary, modifier = Modifier.weight(1f))
                Text(
                    String.format(Locale.US, "Text Contrast %.1f:1", contrast),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (contrast >= 4.5) palette.success else palette.warning
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CustomColorRole.entries.forEach { role ->
                    val argb = when (role) {
                        CustomColorRole.ACCENT -> customTheme.accentArgb
                        CustomColorRole.BACKGROUND -> customTheme.backgroundArgb
                        CustomColorRole.SURFACE -> customTheme.surfaceArgb
                        CustomColorRole.TEXT -> customTheme.textArgb
                    }
                    OutlinedButton(
                        onClick = { activeRole = role },
                        border = BorderStroke(if (activeRole == role) 2.dp else 1.dp, if (activeRole == role) palette.accentBright else palette.border),
                        colors = ButtonDefaults.outlinedButtonColors(containerColor = if (activeRole == role) palette.accentSubtle else Color.Transparent)
                    ) {
                        Box(Modifier.size(14.dp).clip(CircleShape).background(Color(argb)))
                        Spacer(Modifier.width(6.dp))
                        Text(role.label, fontSize = 12.sp)
                    }
                }
            }

            fun updateRole(newArgb: Long) {
                onChange(
                    when (activeRole) {
                        CustomColorRole.ACCENT -> customTheme.copy(accentArgb = newArgb)
                        CustomColorRole.BACKGROUND -> customTheme.copy(backgroundArgb = newArgb)
                        CustomColorRole.SURFACE -> customTheme.copy(surfaceArgb = newArgb)
                        CustomColorRole.TEXT -> customTheme.copy(textArgb = newArgb)
                    }
                )
            }

            Text("Hue (${hsl[0].toInt()}°) • Hex ${DesktopThemeColorMath.formatHex(selectedArgb)}", style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
            Slider(
                value = hsl[0],
                onValueChange = { h -> updateRole(DesktopThemeColorMath.hslToArgb(h, hsl[1], hsl[2])) },
                valueRange = 0f..360f,
                colors = SliderDefaults.colors(thumbColor = palette.accentBright, activeTrackColor = palette.accentBright)
            )
            Text("Saturation (${(hsl[1] * 100).toInt()}%)", style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
            Slider(
                value = hsl[1],
                onValueChange = { s -> updateRole(DesktopThemeColorMath.hslToArgb(hsl[0], s, hsl[2])) },
                valueRange = 0f..1f,
                colors = SliderDefaults.colors(thumbColor = palette.accentBright, activeTrackColor = palette.accentBright)
            )
            Text("Lightness (${(hsl[2] * 100).toInt()}%)", style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
            Slider(
                value = hsl[2],
                onValueChange = { l -> updateRole(DesktopThemeColorMath.hslToArgb(hsl[0], hsl[1], l)) },
                valueRange = 0.03f..0.97f,
                colors = SliderDefaults.colors(thumbColor = palette.accentBright, activeTrackColor = palette.accentBright)
            )
        }
    }
}
