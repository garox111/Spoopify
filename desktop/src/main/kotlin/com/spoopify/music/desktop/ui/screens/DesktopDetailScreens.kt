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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.spoopify.music.desktop.ui.components.ArtworkImage
import com.spoopify.music.desktop.ui.components.DesktopTrackRow
import com.spoopify.music.desktop.ui.components.formatTimeMs
import com.spoopify.music.desktop.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.Track

@Composable
fun DesktopPlaylistDetailScreen(
    playlist: Playlist,
    tracks: List<Track>,
    currentTrackId: String?,
    isPlaying: Boolean,
    isJamActive: Boolean,
    onBack: () -> Unit,
    onPlayAll: (Boolean, Int) -> Unit,
    onAddToQueue: () -> Unit,
    onAddToJamQueue: () -> Unit,
    onStartJamWithPlaylist: () -> Unit,
    onShare: () -> Unit,
    onShareToFriends: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onMoveTrack: (Int, Int) -> Unit,
    onRemoveTrack: (String) -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onTrackMoreClick: (Track) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var menuOpen by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(palette.headerGlow.copy(alpha = 0.65f), palette.bgMain, palette.bgMain))),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back", tint = palette.textPrimary) }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                ArtworkImage(playlist.artworkPath ?: tracks.firstOrNull()?.artworkPath, size = 160.dp, cornerRadius = 12.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("PLAYLIST", style = MaterialTheme.typography.labelMedium, color = palette.accentBright)
                    Text(playlist.name, style = MaterialTheme.typography.headlineLarge, color = palette.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (playlist.description.isNotBlank()) {
                        Text(playlist.description, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
                    }
                    Text("${tracks.size} songs • ${formatTimeMs(tracks.sumOf { it.durationMs })}", style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(enabled = tracks.isNotEmpty(), onClick = { onPlayAll(false, 0) }) {
                            Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Play")
                        }
                        OutlinedButton(enabled = tracks.isNotEmpty(), onClick = { onPlayAll(true, 0) }) {
                            Icon(Icons.Default.Shuffle, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Shuffle")
                        }
                        OutlinedButton(enabled = tracks.isNotEmpty(), onClick = onStartJamWithPlaylist) {
                            Icon(Icons.Default.Group, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Start a Jam")
                        }
                        Box {
                            IconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.MoreVert, "More", tint = palette.textPrimary) }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(text = { Text("Add Playlist to Queue") }, leadingIcon = { Icon(Icons.Default.QueueMusic, null) }, onClick = { menuOpen = false; onAddToQueue() })
                                if (isJamActive) {
                                    DropdownMenuItem(text = { Text("Add Playlist to Jam Queue") }, leadingIcon = { Icon(Icons.Default.Group, null) }, onClick = { menuOpen = false; onAddToJamQueue() })
                                }
                                DropdownMenuItem(text = { Text("Share Playlist Link") }, leadingIcon = { Icon(Icons.Default.Share, null) }, onClick = { menuOpen = false; onShare() })
                                DropdownMenuItem(text = { Text("Share to Friends") }, leadingIcon = { Icon(Icons.Default.Send, null) }, onClick = { menuOpen = false; onShareToFriends() })
                                DropdownMenuItem(text = { Text("Rename Playlist") }, onClick = { menuOpen = false; onRename() })
                                DropdownMenuItem(text = { Text("Duplicate Playlist") }, onClick = { menuOpen = false; onDuplicate() })
                                DropdownMenuItem(text = { Text("Delete Playlist", color = palette.danger) }, leadingIcon = { Icon(Icons.Default.Delete, null, tint = palette.danger) }, onClick = { menuOpen = false; onDelete() })
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        if (tracks.isEmpty()) {
            item {
                Text("This playlist has no songs yet. Use a song's 3-dot menu to add tracks here.", color = palette.textSecondary)
            }
        } else {
            itemsIndexed(tracks, key = { idx, tr -> "${tr.id}_$idx" }) { idx, tr ->
                DesktopTrackRow(
                    track = tr,
                    indexNumber = idx + 1,
                    isCurrentTrack = tr.id == currentTrackId,
                    isPlaying = isPlaying && tr.id == currentTrackId,
                    onClick = { onPlayAll(false, idx) },
                    onToggleFavorite = { onToggleFavorite(tr) },
                    onMoreClick = { onTrackMoreClick(tr) },
                    trailingExtra = {
                        Row {
                            if (idx > 0) {
                                IconButton(onClick = { onMoveTrack(idx, idx - 1) }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Default.ArrowUpward, "Move up", tint = palette.textMuted, modifier = Modifier.size(16.dp))
                                }
                            }
                            if (idx < tracks.lastIndex) {
                                IconButton(onClick = { onMoveTrack(idx, idx + 1) }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Default.ArrowDownward, "Move down", tint = palette.textMuted, modifier = Modifier.size(16.dp))
                                }
                            }
                            IconButton(onClick = { onRemoveTrack(tr.id) }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Default.RemoveCircleOutline, "Remove from playlist", tint = palette.textMuted, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                )
            }
        }
    }
}

@Composable
fun DesktopAlbumDetailScreen(
    albumName: String,
    tracks: List<Track>,
    currentTrackId: String?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onPlayTrack: (Track, List<Track>, String) -> Unit,
    onPlayAll: (List<Track>, Boolean, String) -> Unit,
    onAddAllToQueue: (List<Track>) -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onTrackMoreClick: (Track) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    LazyColumn(
        modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(palette.headerGlow.copy(alpha = 0.55f), palette.bgMain))),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back", tint = palette.textPrimary) }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                ArtworkImage(tracks.firstNotNullOfOrNull { it.artworkPath }, size = 152.dp, cornerRadius = 12.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("ALBUM", style = MaterialTheme.typography.labelMedium, color = palette.accentBright)
                    Text(albumName, style = MaterialTheme.typography.headlineLarge, color = palette.textPrimary)
                    Text(
                        "${tracks.firstOrNull()?.displayAlbumArtist ?: "Various"} • ${tracks.size} songs • ${formatTimeMs(tracks.sumOf { it.durationMs })}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(enabled = tracks.isNotEmpty(), onClick = { onPlayAll(tracks, false, albumName) }) {
                            Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Play")
                        }
                        OutlinedButton(enabled = tracks.isNotEmpty(), onClick = { onPlayAll(tracks, true, albumName) }) {
                            Icon(Icons.Default.Shuffle, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Shuffle")
                        }
                        OutlinedButton(enabled = tracks.isNotEmpty(), onClick = { onAddAllToQueue(tracks) }) {
                            Text("Add to Queue")
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }
        itemsIndexed(tracks, key = { _, t -> t.id }) { idx, tr ->
            DesktopTrackRow(
                track = tr,
                indexNumber = idx + 1,
                isCurrentTrack = tr.id == currentTrackId,
                isPlaying = isPlaying && tr.id == currentTrackId,
                onClick = { onPlayTrack(tr, tracks, albumName) },
                onToggleFavorite = { onToggleFavorite(tr) },
                onMoreClick = { onTrackMoreClick(tr) }
            )
        }
    }
}

@Composable
fun DesktopArtistDetailScreen(
    artistName: String,
    tracks: List<Track>,
    currentTrackId: String?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onPlayTrack: (Track, List<Track>, String) -> Unit,
    onPlayAll: (List<Track>, Boolean, String) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onTrackMoreClick: (Track) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val artistAlbums = remember(tracks) { tracks.groupBy { it.album.ifBlank { "Single" } } }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(palette.headerGlow.copy(alpha = 0.55f), palette.bgMain))),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back", tint = palette.textPrimary) }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                ArtworkImage(tracks.firstNotNullOfOrNull { it.artworkPath }, size = 148.dp, cornerRadius = 74.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("ARTIST", style = MaterialTheme.typography.labelMedium, color = palette.accentBright)
                    Text(artistName, style = MaterialTheme.typography.headlineLarge, color = palette.textPrimary)
                    Text("${artistAlbums.size} albums • ${tracks.size} songs", style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(enabled = tracks.isNotEmpty(), onClick = { onPlayAll(tracks, false, artistName) }) {
                            Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Play All")
                        }
                        OutlinedButton(enabled = tracks.isNotEmpty(), onClick = { onPlayAll(tracks, true, artistName) }) {
                            Icon(Icons.Default.Shuffle, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Shuffle")
                        }
                    }
                }
            }
        }
        if (artistAlbums.isNotEmpty()) {
            item {
                Text("Albums", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(artistAlbums.entries.toList(), key = { it.key }) { (albName, albTracks) ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = palette.cardBg,
                            border = BorderStroke(1.dp, palette.border),
                            modifier = Modifier.width(156.dp).clickable { onOpenAlbum(albName) }
                        ) {
                            Column(Modifier.padding(10.dp)) {
                                ArtworkImage(albTracks.firstNotNullOfOrNull { it.artworkPath }, size = 136.dp, cornerRadius = 8.dp)
                                Spacer(Modifier.height(6.dp))
                                Text(albName, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${albTracks.size} songs", style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("Songs", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
            }
        }
        itemsIndexed(tracks, key = { _, t -> t.id }) { idx, tr ->
            DesktopTrackRow(
                track = tr,
                indexNumber = idx + 1,
                isCurrentTrack = tr.id == currentTrackId,
                isPlaying = isPlaying && tr.id == currentTrackId,
                onClick = { onPlayTrack(tr, tracks, artistName) },
                onToggleFavorite = { onToggleFavorite(tr) },
                onMoreClick = { onTrackMoreClick(tr) }
            )
        }
    }
}
