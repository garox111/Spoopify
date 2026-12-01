package com.spoopify.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.spoopify.music.domain.model.AlbumSummary
import com.spoopify.music.domain.model.ArtistSummary
import com.spoopify.music.domain.model.AudioQualityProfile
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.SortOption
import com.spoopify.music.domain.model.Track
import com.spoopify.music.ui.LibraryFilterTab
import com.spoopify.music.ui.components.AddToPlaylistSheet
import com.spoopify.music.ui.components.ArtworkImage
import com.spoopify.music.ui.components.CompressTrackDialog
import com.spoopify.music.ui.components.CreatePlaylistDialog
import com.spoopify.music.ui.components.EditTrackDialog
import com.spoopify.music.ui.components.TrackInfoDialog
import com.spoopify.music.ui.components.TrackRow
import com.spoopify.music.ui.theme.LocalSpoopifyPalette

@Composable
fun LibraryScreen(
    selectedTab: LibraryFilterTab,
    onSelectTab: (LibraryFilterTab) -> Unit,
    tracks: List<Track>,
    filterQuery: String,
    onFilterQueryChange: (String) -> Unit,
    playlists: List<Playlist>,
    albums: List<AlbumSummary>,
    artists: List<ArtistSummary>,
    duplicateGroups: List<List<Track>>,
    sortOption: SortOption,
    sortAscending: Boolean,
    onCycleSort: () -> Unit,
    onToggleSortDir: () -> Unit,
    currentTrackId: String?,
    onPlayTrack: (Track, List<Track>, String) -> Unit,
    onPlayAll: (List<Track>, Boolean, String) -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddTracksToQueue: (List<Track>) -> Unit,
    onAddTrackToPlaylist: (Playlist, Track) -> Unit,
    onCreatePlaylist: (String, String, List<Track>) -> Unit,
    onRenamePlaylist: (Playlist, String, String) -> Unit,
    onDuplicatePlaylist: (Playlist) -> Unit,
    onDeletePlaylist: (Playlist) -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onOpenAlbum: (AlbumSummary) -> Unit,
    onOpenArtist: (ArtistSummary) -> Unit,
    onUpdateMetadata: (String, String, String, String, String, Int) -> Unit,
    onCompressTrack: (Track, AudioQualityProfile) -> Unit,
    onDeleteTrack: (Track) -> Unit,
    onDeleteTracks: (List<Track>) -> Unit,
    onOpenImport: () -> Unit,
    onShareTrack: (Track) -> Unit = {},
    onSharePlaylist: (Playlist) -> Unit = {},
    onShareTrackToFriends: ((Track) -> Unit)? = null,
    onStartTrackRadio: ((Track) -> Unit)? = null,
    onSharePlaylistToFriends: ((Playlist) -> Unit)? = null,
    onAddPlaylistToQueue: ((Playlist) -> Unit)? = null,
    onAddPlaylistToJamQueue: ((Playlist) -> Unit)? = null,
    onStartJamFromPlaylist: ((Playlist) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val palette = LocalSpoopifyPalette.current

    var showCreatePlaylist by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<Playlist?>(null) }
    var addPlaylistTarget by remember { mutableStateOf<Track?>(null) }
    var editTarget by remember { mutableStateOf<Track?>(null) }
    var infoTarget by remember { mutableStateOf<Track?>(null) }
    var compressTarget by remember { mutableStateOf<Track?>(null) }
    var showDuplicatesDialog by remember { mutableStateOf(false) }

    var selectionMode by remember { mutableStateOf(false) }
    val selectedIds = remember { mutableStateListOf<String>() }
    var showFilterBar by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.bgMain)
    ) {
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Your Library",
                style = MaterialTheme.typography.headlineMedium,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f)
            )
            if (duplicateGroups.isNotEmpty()) {
                TextButton(onClick = { showDuplicatesDialog = true }) {
                    Text("${duplicateGroups.size} dupes", color = palette.accent)
                }
            }
            IconButton(onClick = onOpenImport) {
                Icon(Icons.Rounded.Download, contentDescription = "Import Music", tint = palette.textPrimary)
            }
            IconButton(onClick = { showCreatePlaylist = true }) {
                Icon(Icons.Rounded.Add, contentDescription = "Create Playlist", tint = palette.textPrimary)
            }
        }

        // Filter Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LibraryFilterTab.entries.forEach { tab ->
                val active = tab == selectedTab
                FilterChip(
                    selected = active,
                    onClick = {
                        selectionMode = false
                        selectedIds.clear()
                        onSelectTab(tab)
                    },
                    label = { Text(tab.label) },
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

        Spacer(modifier = Modifier.height(6.dp))

        // Multi-select action bar
        if (selectionMode) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp),
                color = palette.bgElevated
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${selectedIds.size} selected",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.accent,
                        modifier = Modifier.weight(1f)
                    )
                    val picked = tracks.filter { it.id in selectedIds }
                    IconButton(
                        enabled = picked.isNotEmpty(),
                        onClick = {
                            onPlayAll(picked, false, "Selection")
                            selectionMode = false
                            selectedIds.clear()
                        }
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Play selected", tint = palette.textPrimary)
                    }
                    IconButton(
                        enabled = picked.isNotEmpty(),
                        onClick = {
                            onAddTracksToQueue(picked)
                            selectionMode = false
                            selectedIds.clear()
                        }
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = "Queue selected", tint = palette.textPrimary)
                    }
                    IconButton(
                        enabled = picked.isNotEmpty(),
                        onClick = {
                            onDeleteTracks(picked)
                            selectionMode = false
                            selectedIds.clear()
                        }
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = "Delete selected", tint = palette.danger)
                    }
                    IconButton(onClick = {
                        selectionMode = false
                        selectedIds.clear()
                    }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Cancel selection", tint = palette.textSecondary)
                    }
                }
            }
        }

        // Content based on active tab
        when (selectedTab) {
            LibraryFilterTab.SONGS, LibraryFilterTab.FAVORITES -> {
                // Sort + Play/Shuffle bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onCycleSort)
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.SwapVert, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = sortOption.displayName,
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textSecondary
                        )
                    }
                    IconButton(onClick = onToggleSortDir, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = if (sortAscending) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                            contentDescription = "Toggle sort order",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    IconButton(
                        onClick = {
                            if (showFilterBar && filterQuery.isNotEmpty()) onFilterQueryChange("")
                            showFilterBar = !showFilterBar
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = "Filter library",
                            tint = if (showFilterBar || filterQuery.isNotEmpty()) palette.accent else palette.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    if (tracks.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                val label = if (selectedTab == LibraryFilterTab.FAVORITES) "Liked Songs" else "Library"
                                onPlayAll(tracks, true, label)
                            }
                        ) {
                            Icon(Icons.Rounded.Shuffle, contentDescription = "Shuffle play", tint = palette.textPrimary)
                        }
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(palette.accent)
                                .clickable {
                                    val label = if (selectedTab == LibraryFilterTab.FAVORITES) "Liked Songs" else "Library"
                                    onPlayAll(tracks, false, label)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Play all", tint = palette.onAccent)
                        }
                    }
                }

                if (showFilterBar || filterQuery.isNotEmpty()) {
                    TextField(
                        value = filterQuery,
                        onValueChange = onFilterQueryChange,
                        placeholder = { Text("Filter in ${selectedTab.label.lowercase()}...", color = palette.textMuted) },
                        singleLine = true,
                        trailingIcon = {
                            IconButton(onClick = {
                                onFilterQueryChange("")
                                showFilterBar = false
                            }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Close filter", tint = palette.textSecondary)
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = palette.bgElevated,
                            unfocusedContainerColor = palette.bgElevated,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            focusedTextColor = palette.textPrimary,
                            unfocusedTextColor = palette.textPrimary,
                            cursorColor = palette.accent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                }

                if (tracks.isEmpty()) {
                    EmptyTabMessage(
                        title = if (selectedTab == LibraryFilterTab.FAVORITES) "No liked songs yet" else "No songs in library",
                        subtitle = if (selectedTab == LibraryFilterTab.FAVORITES) {
                            "Tap the heart icon on any song to save it here."
                        } else {
                            "Tap the download icon above to import local files or scan your device."
                        },
                        actionLabel = if (selectedTab == LibraryFilterTab.SONGS) "Import Music" else null,
                        onAction = onOpenImport
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 110.dp)
                    ) {
                        items(tracks, key = { it.id }) { track ->
                            val isSelected = track.id in selectedIds
                            TrackRow(
                                track = track,
                                isCurrentTrack = track.id == currentTrackId,
                                selectionMode = selectionMode,
                                isSelected = isSelected,
                                onClick = {
                                    if (selectionMode) {
                                        if (isSelected) selectedIds.remove(track.id) else selectedIds.add(track.id)
                                    } else {
                                        val label = if (selectedTab == LibraryFilterTab.FAVORITES) "Liked Songs" else "Library"
                                        onPlayTrack(track, tracks, label)
                                    }
                                },
                                onLongClick = {
                                    if (!selectionMode) {
                                        selectionMode = true
                                        selectedIds.add(track.id)
                                    }
                                },
                                onToggleFavorite = { onToggleFavorite(track) },
                                onPlayNext = { onPlayNext(track) },
                                onAddToQueue = { onAddToQueue(track) },
                                onAddToPlaylist = { addPlaylistTarget = track },
                                onEditMetadata = { editTarget = track },
                                onShowInfo = { infoTarget = track },
                                onShare = { onShareTrack(track) },
                                onShareToFriends = onShareTrackToFriends?.let { cb -> { cb(track) } },
                                onStartRadio = onStartTrackRadio?.let { cb -> { cb(track) } },
                                onCompress = { compressTarget = track },
                                onDelete = { onDeleteTrack(track) }
                            )
                        }
                    }
                }
            }

            LibraryFilterTab.PLAYLISTS -> {
                if (playlists.isEmpty()) {
                    EmptyTabMessage(
                        title = "No playlists yet",
                        subtitle = "Organize your favorite tracks into custom playlists.",
                        actionLabel = "Create Playlist",
                        onAction = { showCreatePlaylist = true }
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 110.dp)
                    ) {
                        items(playlists, key = { it.id }) { pl ->
                            PlaylistListRow(
                                playlist = pl,
                                onClick = { onOpenPlaylist(pl) },
                                onStartJam = onStartJamFromPlaylist?.let { cb -> { cb(pl) } },
                                onAddToQueue = onAddPlaylistToQueue?.let { cb -> { cb(pl) } },
                                onAddToJamQueue = onAddPlaylistToJamQueue?.let { cb -> { cb(pl) } },
                                onShare = { onSharePlaylist(pl) },
                                onShareToFriends = onSharePlaylistToFriends?.let { cb -> { cb(pl) } },
                                onRename = { renameTarget = pl },
                                onDuplicate = { onDuplicatePlaylist(pl) },
                                onDelete = { onDeletePlaylist(pl) }
                            )
                        }
                    }
                }
            }

            LibraryFilterTab.ALBUMS -> {
                if (albums.isEmpty()) {
                    EmptyTabMessage(
                        title = "No albums yet",
                        subtitle = "Import tracks to automatically browse by album.",
                        actionLabel = "Import Music",
                        onAction = onOpenImport
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 110.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        items(albums, key = { it.name }) { album ->
                            Column(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onOpenAlbum(album) }
                            ) {
                                ArtworkImage(
                                    artworkPath = album.artworkPath,
                                    contentDescription = album.name,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f),
                                    shape = RoundedCornerShape(8.dp),
                                    iconSize = 36.dp
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = album.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${album.artist} • ${album.trackCount} songs",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            LibraryFilterTab.ARTISTS -> {
                if (artists.isEmpty()) {
                    EmptyTabMessage(
                        title = "No artists yet",
                        subtitle = "Import tracks to browse by artist.",
                        actionLabel = "Import Music",
                        onAction = onOpenImport
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 110.dp)
                    ) {
                        items(artists, key = { it.name }) { artist ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenArtist(artist) }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (artist.artworkPath != null) {
                                    ArtworkImage(
                                        artworkPath = artist.artworkPath,
                                        contentDescription = artist.name,
                                        modifier = Modifier.size(50.dp),
                                        shape = CircleShape,
                                        iconSize = 24.dp
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(50.dp)
                                            .clip(CircleShape)
                                            .background(palette.bgElevated),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Rounded.Person, contentDescription = null, tint = palette.textSecondary)
                                    }
                                }
                                Spacer(modifier = Modifier.width(14.dp))
                                Column {
                                    Text(artist.name, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                                    Text(
                                        "${artist.trackCount} songs • ${artist.albumCount} albums",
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
    }

    if (showCreatePlaylist) {
        CreatePlaylistDialog(
            onDismiss = { showCreatePlaylist = false },
            onConfirm = { name, desc ->
                onCreatePlaylist(name, desc, emptyList())
                showCreatePlaylist = false
            }
        )
    }

    renameTarget?.let { pl ->
        CreatePlaylistDialog(
            initialName = pl.name,
            initialDescription = pl.description,
            titleText = "Edit Playlist",
            confirmLabel = "Save",
            onDismiss = { renameTarget = null },
            onConfirm = { name, desc ->
                onRenamePlaylist(pl, name, desc)
                renameTarget = null
            }
        )
    }

    addPlaylistTarget?.let { track ->
        AddToPlaylistSheet(
            track = track,
            playlists = playlists,
            onDismiss = { addPlaylistTarget = null },
            onSelectPlaylist = { pl -> onAddTrackToPlaylist(pl, track) },
            onCreatePlaylistAndAdd = { name ->
                onCreatePlaylist(name, "", listOf(track))
            }
        )
    }

    editTarget?.let { track ->
        EditTrackDialog(
            track = track,
            onDismiss = { editTarget = null },
            onSave = { title, artist, album, genre, trackNumber ->
                onUpdateMetadata(track.id, title, artist, album, genre, trackNumber)
            }
        )
    }

    infoTarget?.let { track ->
        TrackInfoDialog(track = track, onDismiss = { infoTarget = null })
    }

    compressTarget?.let { track ->
        CompressTrackDialog(
            track = track,
            onDismiss = { compressTarget = null },
            onConfirm = { profile -> onCompressTrack(track, profile) }
        )
    }

    if (showDuplicatesDialog) {
        AlertDialog(
            onDismissRequest = { showDuplicatesDialog = false },
            containerColor = palette.bgElevated,
            title = { Text("Duplicate Tracks Found", color = palette.textPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Found ${duplicateGroups.size} group(s) of matching tracks in your library:",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    duplicateGroups.take(5).forEach { group ->
                        val first = group.first()
                        Text(
                            "• ${first.title} — ${first.artist} (${group.size} copies)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textPrimary
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val toRemove = duplicateGroups.flatMap { it.drop(1) }
                        onDeleteTracks(toRemove)
                        showDuplicatesDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent)
                ) {
                    Text("Keep 1 Copy Each")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDuplicatesDialog = false }) { Text("Close") }
            }
        )
    }
}

@Composable
private fun PlaylistListRow(
    playlist: Playlist,
    onClick: () -> Unit,
    onStartJam: (() -> Unit)? = null,
    onAddToQueue: (() -> Unit)? = null,
    onAddToJamQueue: (() -> Unit)? = null,
    onShare: () -> Unit,
    onShareToFriends: (() -> Unit)? = null,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var menuOpen by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ArtworkImage(
            artworkPath = playlist.artworkPath,
            contentDescription = playlist.name,
            modifier = Modifier.size(56.dp),
            iconSize = 24.dp
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = playlist.name,
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "Playlist • ${playlist.trackCount} songs",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Rounded.MoreVert, contentDescription = "Playlist options", tint = palette.textSecondary)
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                if (onStartJam != null) {
                    DropdownMenuItem(
                        text = { Text("Start a Jam") },
                        leadingIcon = { Icon(Icons.Rounded.Groups, contentDescription = null) },
                        onClick = { menuOpen = false; onStartJam() }
                    )
                }
                if (onAddToJamQueue != null) {
                    DropdownMenuItem(
                        text = { Text("Add to Jam queue") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null) },
                        onClick = { menuOpen = false; onAddToJamQueue() }
                    )
                }
                if (onAddToQueue != null) {
                    DropdownMenuItem(
                        text = { Text("Add to queue") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null) },
                        onClick = { menuOpen = false; onAddToQueue() }
                    )
                }
                if (onShareToFriends != null) {
                    DropdownMenuItem(
                        text = { Text("Share to Friends") },
                        leadingIcon = { Icon(Icons.Rounded.People, contentDescription = null) },
                        onClick = { menuOpen = false; onShareToFriends() }
                    )
                }
                DropdownMenuItem(
                    text = { Text("Share playlist") },
                    leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) },
                    onClick = { menuOpen = false; onShare() }
                )
                DropdownMenuItem(
                    text = { Text("Edit details") },
                    onClick = { menuOpen = false; onRename() }
                )
                DropdownMenuItem(
                    text = { Text("Duplicate") },
                    leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
                    onClick = { menuOpen = false; onDuplicate() }
                )
                DropdownMenuItem(
                    text = { Text("Delete playlist", color = palette.danger) },
                    leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null, tint = palette.danger) },
                    onClick = { menuOpen = false; onDelete() }
                )
            }
        }
    }
}

@Composable
private fun EmptyTabMessage(
    title: String,
    subtitle: String,
    actionLabel: String?,
    onAction: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
        Spacer(modifier = Modifier.height(6.dp))
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
        if (actionLabel != null) {
            Spacer(modifier = Modifier.height(16.dp))
            OutlinedButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}
