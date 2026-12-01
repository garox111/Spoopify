package com.spoopify.music.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.Track
import com.spoopify.music.ui.components.AddToPlaylistSheet
import com.spoopify.music.ui.components.ArtworkImage
import com.spoopify.music.ui.components.CreatePlaylistDialog
import com.spoopify.music.ui.components.EditTrackDialog
import com.spoopify.music.ui.components.TrackInfoDialog
import com.spoopify.music.ui.components.TrackRow
import com.spoopify.music.ui.theme.LocalSpoopifyPalette

@Composable
fun PlaylistDetailScreen(
    playlist: Playlist,
    tracks: List<Track>,
    allPlaylists: List<Playlist>,
    currentTrackId: String?,
    onBack: () -> Unit,
    onPlayAll: (Boolean, Int) -> Unit,
    onRenamePlaylist: (String, String) -> Unit,
    onMoveTrack: (Int, Int) -> Unit,
    onRemoveTrack: (Track) -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddTrackToPlaylist: (Playlist, Track) -> Unit,
    onCreatePlaylistAndAdd: (String, Track) -> Unit,
    onUpdateMetadata: (String, String, String, String, String, Int) -> Unit,
    onSharePlaylist: () -> Unit = {},
    onSharePlaylistToFriends: (() -> Unit)? = null,
    onAddPlaylistToQueue: (() -> Unit)? = null,
    onAddPlaylistToJamQueue: (() -> Unit)? = null,
    onStartJamFromPlaylist: (() -> Unit)? = null,
    onShareTrack: (Track) -> Unit = {},
    onShareTrackToFriends: ((Track) -> Unit)? = null,
    onStartTrackRadio: ((Track) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val palette = LocalSpoopifyPalette.current
    var showEditPlaylist by remember { mutableStateOf(false) }
    var playlistMenuOpen by remember { mutableStateOf(false) }
    var reorderMode by remember { mutableStateOf(false) }
    var playlistTarget by remember { mutableStateOf<Track?>(null) }
    var editTarget by remember { mutableStateOf<Track?>(null) }
    var infoTarget by remember { mutableStateOf<Track?>(null) }

    val totalDuration = Track.formatTimeMs(tracks.sumOf { it.durationMs })

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(palette.bgMain),
        contentPadding = PaddingValues(bottom = 110.dp)
    ) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(palette.bgElevated, palette.bgMain)
                        )
                    )
                    .padding(bottom = 16.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = palette.textPrimary)
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        if (tracks.size > 1) {
                            OutlinedButton(onClick = { reorderMode = !reorderMode }) {
                                Text(if (reorderMode) "Done" else "Reorder")
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        IconButton(onClick = onSharePlaylist) {
                            Icon(Icons.Rounded.Share, contentDescription = "Share playlist", tint = palette.textPrimary)
                        }
                        IconButton(onClick = { showEditPlaylist = true }) {
                            Icon(Icons.Rounded.Edit, contentDescription = "Edit playlist", tint = palette.textPrimary)
                        }
                        Box {
                            IconButton(onClick = { playlistMenuOpen = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "Playlist menu", tint = palette.textPrimary)
                            }
                            DropdownMenu(
                                expanded = playlistMenuOpen,
                                onDismissRequest = { playlistMenuOpen = false }
                            ) {
                                if (onStartJamFromPlaylist != null) {
                                    DropdownMenuItem(
                                        text = { Text("Start a Jam") },
                                        leadingIcon = { Icon(Icons.Rounded.Groups, contentDescription = null) },
                                        onClick = {
                                            playlistMenuOpen = false
                                            onStartJamFromPlaylist()
                                        }
                                    )
                                }
                                if (onAddPlaylistToJamQueue != null) {
                                    DropdownMenuItem(
                                        text = { Text("Add to Jam queue") },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null) },
                                        onClick = {
                                            playlistMenuOpen = false
                                            onAddPlaylistToJamQueue()
                                        }
                                    )
                                }
                                if (onAddPlaylistToQueue != null) {
                                    DropdownMenuItem(
                                        text = { Text("Add to queue") },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null) },
                                        onClick = {
                                            playlistMenuOpen = false
                                            onAddPlaylistToQueue()
                                        }
                                    )
                                }
                                if (onSharePlaylistToFriends != null) {
                                    DropdownMenuItem(
                                        text = { Text("Share to Friends") },
                                        leadingIcon = { Icon(Icons.Rounded.People, contentDescription = null) },
                                        onClick = {
                                            playlistMenuOpen = false
                                            onSharePlaylistToFriends()
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Share playlist") },
                                    leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) },
                                    onClick = {
                                        playlistMenuOpen = false
                                        onSharePlaylist()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Edit details") },
                                    leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                                    onClick = {
                                        playlistMenuOpen = false
                                        showEditPlaylist = true
                                    }
                                )
                            }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        ArtworkImage(
                            artworkPath = playlist.artworkPath ?: tracks.firstNotNullOfOrNull { it.artworkPath },
                            contentDescription = playlist.name,
                            modifier = Modifier.size(168.dp),
                            shape = RoundedCornerShape(10.dp),
                            iconSize = 54.dp
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = playlist.name,
                            style = MaterialTheme.typography.headlineMedium,
                            color = palette.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (playlist.description.isNotBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = playlist.description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "${tracks.size} songs • $totalDuration",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textMuted
                        )
                        Spacer(modifier = Modifier.height(16.dp))

                        if (tracks.isNotEmpty()) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = { onPlayAll(false, 0) },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = palette.accent,
                                        contentColor = palette.onAccent
                                    ),
                                    shape = CircleShape
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Play", fontWeight = FontWeight.Bold)
                                }
                                OutlinedButton(
                                    onClick = { onPlayAll(true, 0) },
                                    shape = CircleShape
                                ) {
                                    Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Shuffle")
                                }
                            }
                        }
                    }
                }
            }
        }

        if (tracks.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("This playlist is empty", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Add songs from your Library or Search using the track menu.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                }
            }
        } else {
            itemsIndexed(tracks, key = { idx, t -> "${t.id}_$idx" }) { index, track ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TrackRow(
                        track = track,
                        isCurrentTrack = track.id == currentTrackId,
                        onClick = { onPlayAll(false, index) },
                        onToggleFavorite = { onToggleFavorite(track) },
                        onPlayNext = { onPlayNext(track) },
                        onAddToQueue = { onAddToQueue(track) },
                        onAddToPlaylist = { playlistTarget = track },
                        onEditMetadata = { editTarget = track },
                        onShowInfo = { infoTarget = track },
                        onShare = { onShareTrack(track) },
                        onShareToFriends = onShareTrackToFriends?.let { cb -> { cb(track) } },
                        onStartRadio = onStartTrackRadio?.let { cb -> { cb(track) } },
                        onDelete = { onRemoveTrack(track) },
                        deleteLabel = "Remove from Playlist",
                        modifier = Modifier.weight(1f)
                    )
                    if (reorderMode) {
                        IconButton(
                            enabled = index > 0,
                            onClick = { onMoveTrack(index, index - 1) },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.Rounded.ArrowUpward, contentDescription = "Move up", tint = palette.textSecondary)
                        }
                        IconButton(
                            enabled = index < tracks.lastIndex,
                            onClick = { onMoveTrack(index, index + 1) },
                            modifier = Modifier
                                .padding(end = 8.dp)
                                .size(34.dp)
                        ) {
                            Icon(Icons.Rounded.ArrowDownward, contentDescription = "Move down", tint = palette.textSecondary)
                        }
                    }
                }
            }
        }
    }

    if (showEditPlaylist) {
        CreatePlaylistDialog(
            initialName = playlist.name,
            initialDescription = playlist.description,
            titleText = "Edit Playlist",
            confirmLabel = "Save",
            onDismiss = { showEditPlaylist = false },
            onConfirm = { name, desc ->
                onRenamePlaylist(name, desc)
                showEditPlaylist = false
            }
        )
    }

    playlistTarget?.let { track ->
        AddToPlaylistSheet(
            track = track,
            playlists = allPlaylists,
            onDismiss = { playlistTarget = null },
            onSelectPlaylist = { pl -> onAddTrackToPlaylist(pl, track) },
            onCreatePlaylistAndAdd = { name -> onCreatePlaylistAndAdd(name, track) }
        )
    }

    editTarget?.let { track ->
        EditTrackDialog(
            track = track,
            onDismiss = { editTarget = null },
            onSave = { t, a, al, g, n -> onUpdateMetadata(track.id, t, a, al, g, n) }
        )
    }

    infoTarget?.let { track ->
        TrackInfoDialog(track = track, onDismiss = { infoTarget = null })
    }
}

@Composable
fun CollectionDetailScreen(
    title: String,
    subtitle: String,
    artworkPath: String?,
    tracks: List<Track>,
    allPlaylists: List<Playlist>,
    currentTrackId: String?,
    onBack: () -> Unit,
    onPlayTrack: (Track, List<Track>, String) -> Unit,
    onPlayAll: (List<Track>, Boolean, String) -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddTrackToPlaylist: (Playlist, Track) -> Unit,
    onCreatePlaylistAndAdd: (String, Track) -> Unit,
    onUpdateMetadata: (String, String, String, String, String, Int) -> Unit,
    onDeleteTrack: (Track) -> Unit,
    onShareTrack: (Track) -> Unit = {},
    onShareTrackToFriends: ((Track) -> Unit)? = null,
    onStartTrackRadio: ((Track) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val palette = LocalSpoopifyPalette.current
    var playlistTarget by remember { mutableStateOf<Track?>(null) }
    var editTarget by remember { mutableStateOf<Track?>(null) }
    var infoTarget by remember { mutableStateOf<Track?>(null) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(palette.bgMain),
        contentPadding = PaddingValues(bottom = 110.dp)
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(palette.bgElevated, palette.bgMain)))
                    .padding(bottom = 16.dp)
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.padding(8.dp)
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = palette.textPrimary)
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    ArtworkImage(
                        artworkPath = artworkPath,
                        contentDescription = title,
                        modifier = Modifier.size(164.dp),
                        shape = RoundedCornerShape(10.dp),
                        iconSize = 52.dp
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineMedium,
                        color = palette.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$subtitle • ${tracks.size} songs",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    if (tracks.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(
                                onClick = { onPlayAll(tracks, false, title) },
                                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                                shape = CircleShape
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Play", fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = { onPlayAll(tracks, true, title) },
                                shape = CircleShape
                            ) {
                                Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Shuffle")
                            }
                        }
                    }
                }
            }
        }

        items(tracks.size, key = { tracks[it].id }) { idx ->
            val track = tracks[idx]
            TrackRow(
                track = track,
                isCurrentTrack = track.id == currentTrackId,
                onClick = { onPlayTrack(track, tracks, title) },
                onToggleFavorite = { onToggleFavorite(track) },
                onPlayNext = { onPlayNext(track) },
                onAddToQueue = { onAddToQueue(track) },
                onAddToPlaylist = { playlistTarget = track },
                onEditMetadata = { editTarget = track },
                onShowInfo = { infoTarget = track },
                onShare = { onShareTrack(track) },
                onShareToFriends = onShareTrackToFriends?.let { cb -> { cb(track) } },
                onStartRadio = onStartTrackRadio?.let { cb -> { cb(track) } },
                onDelete = { onDeleteTrack(track) }
            )
        }
    }

    playlistTarget?.let { track ->
        AddToPlaylistSheet(
            track = track,
            playlists = allPlaylists,
            onDismiss = { playlistTarget = null },
            onSelectPlaylist = { pl -> onAddTrackToPlaylist(pl, track) },
            onCreatePlaylistAndAdd = { name -> onCreatePlaylistAndAdd(name, track) }
        )
    }
    editTarget?.let { track ->
        EditTrackDialog(
            track = track,
            onDismiss = { editTarget = null },
            onSave = { t, a, al, g, n -> onUpdateMetadata(track.id, t, a, al, g, n) }
        )
    }
    infoTarget?.let { track ->
        TrackInfoDialog(track = track, onDismiss = { infoTarget = null })
    }
}
