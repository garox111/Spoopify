package com.spoopify.music.ui.screens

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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.Track
import com.spoopify.music.sharing.SharedContentUiState
import com.spoopify.music.sharing.SharedPlaylistPayload
import com.spoopify.music.sharing.SharedPlaylistTrackItem
import com.spoopify.music.sharing.SharedSongPayload
import com.spoopify.music.sharing.SpoopifyLinkCodec
import com.spoopify.music.ui.components.ArtworkImage
import com.spoopify.music.ui.components.NowPlayingEqualizerBars
import com.spoopify.music.ui.components.OnlineAddToPlaylistSheet
import com.spoopify.music.ui.components.SongActionRow
import com.spoopify.music.ui.components.SongActionSheetHeader
import com.spoopify.music.ui.theme.LocalSpoopifyPalette

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharedSongDialog(
    state: SharedContentUiState,
    allTracks: List<Track> = emptyList(),
    playlists: List<Playlist> = emptyList(),
    onPlay: (SharedSongPayload) -> Unit,
    onPlayNext: (SharedSongPayload) -> Unit = {},
    onQueue: (SharedSongPayload) -> Unit,
    onToggleFavorite: (SharedSongPayload) -> Unit = {},
    onAddToPlaylist: (SharedSongPayload, Playlist) -> Unit = { _, _ -> },
    onCreatePlaylistAndAdd: (String, SharedSongPayload) -> Unit = { _, _ -> },
    onDownload: (SharedSongPayload) -> Unit,
    onShare: (SharedSongPayload) -> Unit = {},
    onShareToFriends: ((SharedSongPayload) -> Unit)? = null,
    onRetry: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val showForSong = when (state) {
        is SharedContentUiState.Loading -> state.kind == "song"
        is SharedContentUiState.SongReady -> true
        is SharedContentUiState.Error -> state.kind == "song"
        else -> false
    }
    if (!showForSong) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showPlaylistSheet by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.bgSecondary
    ) {
        when (state) {
            is SharedContentUiState.Loading -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(palette.accent.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            color = palette.accent,
                            modifier = Modifier.size(34.dp),
                            strokeWidth = 3.dp
                        )
                    }
                    Spacer(modifier = Modifier.height(18.dp))
                    Text(
                        text = "Loading shared song...",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = palette.textPrimary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Fetching track details & audio source from Spoopify",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(20.dp))
                    TextButton(onClick = onDismiss) {
                        Text("Cancel", color = palette.textSecondary)
                    }
                }
            }

            is SharedContentUiState.Error -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(palette.danger.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = palette.danger,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "Song Unavailable",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = palette.textPrimary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(22.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            shape = CircleShape,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Close")
                        }
                        if (!state.shareId.isNullOrBlank()) {
                            Button(
                                onClick = onRetry,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = palette.accent,
                                    contentColor = palette.onAccent
                                ),
                                shape = CircleShape,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Try Again", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            is SharedContentUiState.SongReady -> {
                val song = state.song
                val matchedLocal = remember(allTracks, song) {
                    SpoopifyLinkCodec.findMatchingLibraryTrack(allTracks, song.title, song.artist, song.sourceUrl)
                }
                val isFavorite = matchedLocal?.isFavorite == true
                val isDownloaded = matchedLocal?.isLocalAudioReady(false) == true
                val cleanAlbum = song.album.trim().takeIf {
                    it.isNotEmpty() && !it.equals("Shared on Spoopify", ignoreCase = true)
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 26.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        palette.accent.copy(alpha = 0.22f),
                                        palette.bgSecondary
                                    )
                                )
                            )
                            .padding(horizontal = 20.dp, vertical = 10.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    color = palette.accent.copy(alpha = 0.16f),
                                    shape = RoundedCornerShape(100.dp)
                                ) {
                                    Text(
                                        text = if (isDownloaded) "IN YOUR LIBRARY" else "SHARED SONG",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = palette.accent,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.weight(1f))
                                IconButton(
                                    onClick = { onShare(song) },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Share,
                                        contentDescription = "Share song link",
                                        tint = palette.textPrimary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                IconButton(
                                    onClick = onDismiss,
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Close",
                                        tint = palette.textSecondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                shadowElevation = 10.dp,
                                border = BorderStroke(1.dp, palette.divider),
                                color = palette.bgElevated
                            ) {
                                ArtworkImage(
                                    artworkPath = matchedLocal?.artworkPath ?: song.artworkUrl,
                                    contentDescription = song.title,
                                    modifier = Modifier.size(190.dp),
                                    shape = RoundedCornerShape(14.dp),
                                    iconSize = 62.dp
                                )
                            }

                            Spacer(modifier = Modifier.height(18.dp))

                            Text(
                                text = song.title,
                                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                                color = palette.textPrimary,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = song.artist,
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.textSecondary,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )

                            val metaLine = buildString {
                                if (cleanAlbum != null) {
                                    append(cleanAlbum)
                                }
                                if (song.durationMs > 0L) {
                                    if (isNotEmpty()) append(" • ")
                                    append(Track.formatTimeMs(song.durationMs))
                                }
                            }
                            if (metaLine.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    if (cleanAlbum != null) {
                                        Icon(
                                            imageVector = Icons.Rounded.Album,
                                            contentDescription = null,
                                            tint = palette.textMuted,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(5.dp))
                                    }
                                    Text(
                                        text = metaLine,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = palette.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(20.dp))

                            Button(
                                onClick = {
                                    onPlay(song)
                                    onDismiss()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = palette.accent,
                                    contentColor = palette.onAccent
                                ),
                                shape = CircleShape,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(24.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Play Now",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SharedQuickActionTile(
                                    icon = Icons.Rounded.SkipNext,
                                    label = "Play Next",
                                    highlighted = false,
                                    onClick = {
                                        onPlayNext(song)
                                        onDismiss()
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                SharedQuickActionTile(
                                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                                    label = "Queue",
                                    highlighted = false,
                                    onClick = {
                                        onQueue(song)
                                        onDismiss()
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                SharedQuickActionTile(
                                    icon = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                    label = if (isFavorite) "Favorited" else "Favorite",
                                    highlighted = isFavorite,
                                    onClick = { onToggleFavorite(song) },
                                    modifier = Modifier.weight(1f)
                                )
                                SharedQuickActionTile(
                                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                    label = "Playlist",
                                    highlighted = false,
                                    onClick = { showPlaylistSheet = true },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = palette.divider, modifier = Modifier.padding(vertical = 4.dp))

                    SongActionRow(
                        icon = if (isDownloaded) Icons.Rounded.CheckCircle else Icons.Rounded.Download,
                        label = if (isDownloaded) "Downloaded in Library" else "Download for Offline Listening",
                        subtitle = if (isDownloaded) "Ready to play offline" else "Saves audio & artwork to your Spoopify library",
                        iconTint = if (isDownloaded) palette.accent else palette.textPrimary,
                        enabled = !isDownloaded,
                        onClick = {
                            onDownload(song)
                            onDismiss()
                        }
                    )
                    if (onShareToFriends != null) {
                        SongActionRow(
                            icon = Icons.Rounded.People,
                            label = "Share to Friends",
                            subtitle = "Send in latest friend chats",
                            iconTint = palette.accent,
                            onClick = { onShareToFriends(song) }
                        )
                    }
                    SongActionRow(
                        icon = Icons.Rounded.Share,
                        label = "Share Spoopify Link",
                        subtitle = SpoopifyLinkCodec.buildSongShareUrl(song.shareId),
                        iconTint = palette.textPrimary,
                        onClick = { onShare(song) }
                    )
                }

                if (showPlaylistSheet) {
                    OnlineAddToPlaylistSheet(
                        title = song.title,
                        subtitle = song.artist,
                        playlists = playlists,
                        onDismiss = { showPlaylistSheet = false },
                        onSelectPlaylist = { pl ->
                            onAddToPlaylist(song, pl)
                            showPlaylistSheet = false
                            onDismiss()
                        },
                        onCreatePlaylistAndAdd = { name ->
                            onCreatePlaylistAndAdd(name, song)
                            showPlaylistSheet = false
                            onDismiss()
                        }
                    )
                }
            }

            else -> Unit
        }
    }
}

@Composable
private fun SharedQuickActionTile(
    icon: ImageVector,
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalSpoopifyPalette.current
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        color = if (highlighted) palette.accent.copy(alpha = 0.16f) else palette.bgElevated,
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (highlighted) palette.accent else palette.textPrimary,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = if (highlighted) FontWeight.Bold else FontWeight.Medium
                ),
                color = if (highlighted) palette.accent else palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharedPlaylistScreen(
    state: SharedContentUiState,
    currentTrackTitle: String?,
    allTracks: List<Track> = emptyList(),
    playlists: List<Playlist> = emptyList(),
    onBack: () -> Unit,
    onPlayTrack: (SharedPlaylistPayload, Int) -> Unit,
    onPlayAll: (SharedPlaylistPayload, Boolean) -> Unit,
    onPlayNextTrack: (SharedPlaylistPayload, SharedPlaylistTrackItem) -> Unit = { _, _ -> },
    onQueueTrack: (SharedPlaylistPayload, SharedPlaylistTrackItem) -> Unit = { _, _ -> },
    onToggleFavoriteTrack: (SharedPlaylistPayload, SharedPlaylistTrackItem) -> Unit = { _, _ -> },
    onDownloadTrack: (SharedPlaylistPayload, SharedPlaylistTrackItem) -> Unit = { _, _ -> },
    onAddTrackToPlaylist: (SharedPlaylistPayload, SharedPlaylistTrackItem, Playlist) -> Unit = { _, _, _ -> },
    onCreatePlaylistAndAddTrack: (String, SharedPlaylistPayload, SharedPlaylistTrackItem) -> Unit = { _, _, _ -> },
    onSavePlaylist: (SharedPlaylistPayload) -> Unit,
    onSharePlaylist: (SharedPlaylistPayload) -> Unit = {},
    onSharePlaylistToFriends: ((SharedPlaylistPayload) -> Unit)? = null,
    onRetry: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val palette = LocalSpoopifyPalette.current
    var trackActionTarget by remember { mutableStateOf<Pair<Int, SharedPlaylistTrackItem>?>(null) }
    var trackPlaylistTarget by remember { mutableStateOf<SharedPlaylistTrackItem?>(null) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.bgMain)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = palette.textPrimary)
            }
            Text(
                text = "Shared Playlist",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = palette.textPrimary,
                modifier = Modifier.weight(1f)
            )
            if (state is SharedContentUiState.PlaylistReady) {
                if (onSharePlaylistToFriends != null) {
                    IconButton(onClick = { onSharePlaylistToFriends(state.playlist) }) {
                        Icon(Icons.Rounded.People, contentDescription = "Share to Friends", tint = palette.textPrimary)
                    }
                }
                IconButton(onClick = { onSharePlaylist(state.playlist) }) {
                    Icon(Icons.Rounded.Share, contentDescription = "Share Playlist", tint = palette.textPrimary)
                }
                IconButton(onClick = { onSavePlaylist(state.playlist) }) {
                    Icon(Icons.Rounded.BookmarkAdd, contentDescription = "Save Playlist", tint = palette.accent)
                }
            }
        }

        when (state) {
            is SharedContentUiState.Loading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = palette.accent)
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            "Loading shared playlist...",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            "Fetching tracks from Spoopify",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary
                        )
                    }
                }
            }

            is SharedContentUiState.Error -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(32.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(68.dp)
                                .clip(CircleShape)
                                .background(palette.danger.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = palette.danger,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            "Playlist Unavailable",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = palette.textPrimary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(onClick = onBack, shape = CircleShape) {
                                Text("Go Back")
                            }
                            if (!state.shareId.isNullOrBlank()) {
                                Button(
                                    onClick = onRetry,
                                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                                    shape = CircleShape
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Try Again", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }

            is SharedContentUiState.PlaylistReady -> {
                val pl = state.playlist
                val totalDur = Track.formatTimeMs(pl.totalDurationMs)
                val heroArt = pl.artworkUrl ?: pl.tracks.firstNotNullOfOrNull { it.artworkUrl }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 110.dp)
                ) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(palette.accent.copy(alpha = 0.18f), palette.bgElevated, palette.bgMain)
                                    )
                                )
                                .padding(horizontal = 20.dp, vertical = 18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Surface(
                                color = palette.accent.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(100.dp)
                            ) {
                                Text(
                                    text = "SHARED PLAYLIST",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = palette.accent,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                shadowElevation = 10.dp,
                                border = BorderStroke(1.dp, palette.divider),
                                color = palette.bgElevated
                            ) {
                                ArtworkImage(
                                    artworkPath = heroArt,
                                    contentDescription = pl.name,
                                    modifier = Modifier.size(176.dp),
                                    shape = RoundedCornerShape(14.dp),
                                    iconSize = 56.dp
                                )
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = pl.name,
                                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                                color = palette.textPrimary,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (pl.description.isNotBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = pl.description,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary,
                                    textAlign = TextAlign.Center
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            val songLabel = if (pl.tracks.size == 1) "1 song" else "${pl.tracks.size} songs"
                            Text(
                                text = if (pl.totalDurationMs > 0L) "$songLabel • $totalDur" else songLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.textMuted
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            if (pl.tracks.isNotEmpty()) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Button(
                                        onClick = { onPlayAll(pl, false) },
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
                                        onClick = { onPlayAll(pl, true) },
                                        shape = CircleShape
                                    ) {
                                        Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Shuffle")
                                    }
                                    OutlinedButton(
                                        onClick = { onSavePlaylist(pl) },
                                        shape = CircleShape
                                    ) {
                                        Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Save")
                                    }
                                }
                            }
                        }
                    }

                    if (pl.tracks.isEmpty()) {
                        item {
                            Text(
                                text = "This shared playlist has no tracks.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(32.dp)
                            )
                        }
                    } else {
                        itemsIndexed(pl.tracks, key = { idx, item -> "spl_${item.position}_$idx" }) { idx, item ->
                            val isCurrent = currentTrackTitle != null &&
                                currentTrackTitle.equals(item.title, ignoreCase = true)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onPlayTrack(pl, idx) }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${idx + 1}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (isCurrent) palette.accent else palette.textMuted,
                                    modifier = Modifier.width(26.dp)
                                )
                                ArtworkImage(
                                    artworkPath = item.artworkUrl ?: heroArt,
                                    contentDescription = item.title,
                                    modifier = Modifier.size(46.dp),
                                    shape = RoundedCornerShape(6.dp),
                                    iconSize = 20.dp
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (isCurrent) {
                                            NowPlayingEqualizerBars(
                                                isPlaying = true,
                                                color = palette.accent,
                                                modifier = Modifier.padding(end = 6.dp)
                                            )
                                        }
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium
                                            ),
                                            color = if (isCurrent) palette.accent else palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    val sub = buildString {
                                        append(item.artist)
                                        if (item.album.isNotBlank()) {
                                            append(" • ")
                                            append(item.album)
                                        }
                                        if (item.durationMs > 0L) {
                                            append(" • ")
                                            append(Track.formatTimeMs(item.durationMs))
                                        }
                                    }
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = palette.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = { trackActionTarget = idx to item },
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.MoreVert,
                                        contentDescription = "Track options for ${item.title}",
                                        tint = palette.textSecondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                trackActionTarget?.let { (idx, item) ->
                    val matchedLocal = SpoopifyLinkCodec.findMatchingLibraryTrack(allTracks, item.title, item.artist, item.sourceUrl)
                    val isFav = matchedLocal?.isFavorite == true
                    val isDownloaded = matchedLocal?.isLocalAudioReady(false) == true
                    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

                    ModalBottomSheet(
                        onDismissRequest = { trackActionTarget = null },
                        sheetState = sheetState,
                        containerColor = palette.bgSecondary
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(bottom = 24.dp)
                        ) {
                            SongActionSheetHeader(
                                title = item.title,
                                subtitle = "${item.artist} • ${Track.formatTimeMs(item.durationMs)}",
                                artworkPath = item.artworkUrl ?: heroArt,
                                badgeText = pl.name
                            )
                            HorizontalDivider(color = palette.divider, modifier = Modifier.padding(vertical = 4.dp))
                            SongActionRow(
                                icon = Icons.Rounded.PlayArrow,
                                label = "Play",
                                iconTint = palette.accent,
                                onClick = {
                                    trackActionTarget = null
                                    onPlayTrack(pl, idx)
                                }
                            )
                            SongActionRow(
                                icon = Icons.Rounded.SkipNext,
                                label = "Play Next",
                                iconTint = palette.textPrimary,
                                onClick = {
                                    trackActionTarget = null
                                    onPlayNextTrack(pl, item)
                                }
                            )
                            SongActionRow(
                                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                                label = "Add to Queue",
                                iconTint = palette.textPrimary,
                                onClick = {
                                    trackActionTarget = null
                                    onQueueTrack(pl, item)
                                }
                            )
                            SongActionRow(
                                icon = if (isFav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                label = if (isFav) "Remove from Favorites" else "Add to Favorites",
                                iconTint = if (isFav) palette.accent else palette.textPrimary,
                                onClick = {
                                    trackActionTarget = null
                                    onToggleFavoriteTrack(pl, item)
                                }
                            )
                            SongActionRow(
                                icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                label = "Add to Playlist",
                                iconTint = palette.textPrimary,
                                onClick = {
                                    trackActionTarget = null
                                    trackPlaylistTarget = item
                                }
                            )
                            SongActionRow(
                                icon = if (isDownloaded) Icons.Rounded.CheckCircle else Icons.Rounded.Download,
                                label = if (isDownloaded) "Downloaded in Library" else "Download",
                                iconTint = if (isDownloaded) palette.accent else palette.textPrimary,
                                enabled = !isDownloaded,
                                onClick = {
                                    trackActionTarget = null
                                    onDownloadTrack(pl, item)
                                }
                            )
                        }
                    }
                }

                trackPlaylistTarget?.let { item ->
                    OnlineAddToPlaylistSheet(
                        title = item.title,
                        subtitle = item.artist,
                        playlists = playlists,
                        onDismiss = { trackPlaylistTarget = null },
                        onSelectPlaylist = { targetPl ->
                            onAddTrackToPlaylist(pl, item, targetPl)
                            trackPlaylistTarget = null
                        },
                        onCreatePlaylistAndAdd = { name ->
                            onCreatePlaylistAndAddTrack(name, pl, item)
                            trackPlaylistTarget = null
                        }
                    )
                }
            }

            else -> Unit
        }
    }
}
