package com.spoopify.music.desktop.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.spoopify.music.desktop.DesktopLibraryFilterTab
import com.spoopify.music.desktop.ui.components.ArtworkImage
import com.spoopify.music.desktop.ui.components.DesktopTrackRow
import com.spoopify.music.desktop.ui.components.formatTimeMs
import com.spoopify.music.desktop.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.domain.model.AlbumSummary
import com.spoopify.music.domain.model.ArtistSummary
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.SortOption
import com.spoopify.music.domain.model.Track

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DesktopLibraryScreen(
    selectedTab: DesktopLibraryFilterTab,
    filterQuery: String,
    sortOption: SortOption,
    sortAscending: Boolean,
    tracks: List<Track>,
    playlists: List<Playlist>,
    albums: List<AlbumSummary>,
    artists: List<ArtistSummary>,
    duplicateGroupsCount: Int,
    currentTrackId: String?,
    isPlaying: Boolean,
    isJamActive: Boolean,
    onSelectTab: (DesktopLibraryFilterTab) -> Unit,
    onFilterQueryChange: (String) -> Unit,
    onSelectSort: (SortOption) -> Unit,
    onToggleSortDirection: () -> Unit,
    onPlayTrack: (Track, List<Track>, String) -> Unit,
    onPlayTracks: (List<Track>, Boolean, String) -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onTrackMoreClick: (Track) -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onCreatePlaylist: () -> Unit,
    onRenamePlaylist: (Playlist) -> Unit,
    onDuplicatePlaylist: (Playlist) -> Unit,
    onDeletePlaylist: (Playlist) -> Unit,
    onAddPlaylistToQueue: (Playlist) -> Unit,
    onAddPlaylistToJam: (Playlist) -> Unit,
    onStartPlaylistJam: (Playlist) -> Unit,
    onSharePlaylist: (Playlist) -> Unit,
    onSharePlaylistToFriends: (Playlist) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenDuplicates: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var sortMenuOpen by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize().background(palette.bgMain).padding(24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Your Library", style = MaterialTheme.typography.headlineLarge, color = palette.textPrimary, modifier = Modifier.weight(1f))
            if (duplicateGroupsCount > 0) {
                OutlinedButton(onClick = onOpenDuplicates) {
                    Icon(Icons.Default.FindReplace, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Duplicates ($duplicateGroupsCount)")
                }
                Spacer(Modifier.width(8.dp))
            }
            Button(onClick = onCreatePlaylist) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("New Playlist")
            }
        }

        Spacer(Modifier.height(14.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DesktopLibraryFilterTab.entries.forEach { tab ->
                FilterChip(
                    selected = selectedTab == tab,
                    onClick = { onSelectTab(tab) },
                    label = { Text(tab.label) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = palette.accent,
                        selectedLabelColor = palette.onAccent
                    )
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = filterQuery,
                onValueChange = onFilterQueryChange,
                placeholder = { Text("Filter in ${selectedTab.label}...") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            if (selectedTab == DesktopLibraryFilterTab.SONGS || selectedTab == DesktopLibraryFilterTab.FAVORITES) {
                Box {
                    OutlinedButton(onClick = { sortMenuOpen = true }) {
                        Text("Sort: ${sortOption.displayName}")
                    }
                    DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                        SortOption.entries.forEach { opt ->
                            DropdownMenuItem(text = { Text(opt.displayName) }, onClick = { onSelectSort(opt); sortMenuOpen = false })
                        }
                    }
                }
                IconButton(onClick = onToggleSortDirection) {
                    Icon(
                        if (sortAscending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                        "Sort direction",
                        tint = palette.textPrimary
                    )
                }
                if (tracks.isNotEmpty()) {
                    Button(onClick = { onPlayTracks(tracks, false, selectedTab.label) }) {
                        Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Play All")
                    }
                    OutlinedButton(onClick = { onPlayTracks(tracks, true, selectedTab.label) }) {
                        Icon(Icons.Default.Shuffle, null, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        when (selectedTab) {
            DesktopLibraryFilterTab.SONGS, DesktopLibraryFilterTab.FAVORITES -> {
                if (tracks.isEmpty()) {
                    EmptyLibraryPlaceholder(if (selectedTab == DesktopLibraryFilterTab.FAVORITES) "No favorite tracks yet." else "No tracks match your filter.")
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        itemsIndexed(tracks, key = { _, t -> t.id }) { idx, tr ->
                            DesktopTrackRow(
                                track = tr,
                                indexNumber = idx + 1,
                                isCurrentTrack = tr.id == currentTrackId,
                                isPlaying = isPlaying && tr.id == currentTrackId,
                                onClick = { onPlayTrack(tr, tracks, selectedTab.label) },
                                onToggleFavorite = { onToggleFavorite(tr) },
                                onMoreClick = { onTrackMoreClick(tr) }
                            )
                        }
                    }
                }
            }

            DesktopLibraryFilterTab.PLAYLISTS -> {
                val filteredPlaylists = playlists.filter {
                    filterQuery.isBlank() || it.name.contains(filterQuery, true)
                }
                if (filteredPlaylists.isEmpty()) {
                    EmptyLibraryPlaceholder("No playlists yet. Click \"New Playlist\" to create one.")
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(filteredPlaylists.size, key = { filteredPlaylists[it].id }) { idx ->
                            val pl = filteredPlaylists[idx]
                            var menuOpen by remember { mutableStateOf(false) }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = palette.cardBg,
                                border = BorderStroke(1.dp, palette.border),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenPlaylist(pl) }
                                    .pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    ArtworkImage(pl.artworkPath, size = 56.dp, cornerRadius = 8.dp)
                                    Spacer(Modifier.width(14.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(pl.name, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                                        Text("${pl.trackCount} songs • ${formatTimeMs(pl.totalDurationMs)}", style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
                                    }
                                    Box {
                                        IconButton(onClick = { menuOpen = true }) {
                                            Icon(Icons.Default.MoreVert, "Playlist actions", tint = palette.textSecondary)
                                        }
                                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                            DropdownMenuItem(text = { Text("Start a Jam with Playlist") }, leadingIcon = { Icon(Icons.Default.Group, null) }, onClick = { menuOpen = false; onStartPlaylistJam(pl) })
                                            DropdownMenuItem(text = { Text("Add to Queue") }, leadingIcon = { Icon(Icons.Default.QueueMusic, null) }, onClick = { menuOpen = false; onAddPlaylistToQueue(pl) })
                                            if (isJamActive) {
                                                DropdownMenuItem(text = { Text("Add Playlist to Jam Queue") }, leadingIcon = { Icon(Icons.Default.Group, null) }, onClick = { menuOpen = false; onAddPlaylistToJam(pl) })
                                            }
                                            DropdownMenuItem(text = { Text("Share Playlist Link") }, leadingIcon = { Icon(Icons.Default.Share, null) }, onClick = { menuOpen = false; onSharePlaylist(pl) })
                                            DropdownMenuItem(text = { Text("Share to Friends") }, leadingIcon = { Icon(Icons.Default.Send, null) }, onClick = { menuOpen = false; onSharePlaylistToFriends(pl) })
                                            DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Default.Edit, null) }, onClick = { menuOpen = false; onRenamePlaylist(pl) })
                                            DropdownMenuItem(text = { Text("Duplicate") }, leadingIcon = { Icon(Icons.Default.ContentCopy, null) }, onClick = { menuOpen = false; onDuplicatePlaylist(pl) })
                                            DropdownMenuItem(text = { Text("Delete", color = palette.danger) }, leadingIcon = { Icon(Icons.Default.Delete, null, tint = palette.danger) }, onClick = { menuOpen = false; onDeletePlaylist(pl) })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            DesktopLibraryFilterTab.ALBUMS -> {
                val filtered = albums.filter { filterQuery.isBlank() || it.name.contains(filterQuery, true) || it.artist.contains(filterQuery, true) }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filtered.size, key = { filtered[it].name }) { idx ->
                        val alb = filtered[idx]
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = palette.cardBg,
                            border = BorderStroke(1.dp, palette.border),
                            modifier = Modifier.fillMaxWidth().clickable { onOpenAlbum(alb.name) }.pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                ArtworkImage(alb.artworkPath, size = 54.dp, cornerRadius = 8.dp)
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(alb.name, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${alb.artist} • ${alb.trackCount} songs • ${formatTimeMs(alb.totalDurationMs)}", style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
                                }
                            }
                        }
                    }
                }
            }

            DesktopLibraryFilterTab.ARTISTS -> {
                val filtered = artists.filter { filterQuery.isBlank() || it.name.contains(filterQuery, true) }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filtered.size, key = { filtered[it].name }) { idx ->
                        val art = filtered[idx]
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = palette.cardBg,
                            border = BorderStroke(1.dp, palette.border),
                            modifier = Modifier.fillMaxWidth().clickable { onOpenArtist(art.name) }.pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                ArtworkImage(art.artworkPath, size = 54.dp, cornerRadius = 27.dp)
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(art.name, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${art.albumCount} albums • ${art.trackCount} songs", style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyLibraryPlaceholder(message: String) {
    val palette = LocalSpoopifyPalette.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(message, style = MaterialTheme.typography.bodyLarge, color = palette.textSecondary)
    }
}
