package com.spoopify.music.ui.components

import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.Track
import com.spoopify.music.ui.theme.LocalSpoopifyPalette

@Composable
fun SongActionSheetHeader(
    title: String,
    subtitle: String,
    artworkPath: String?,
    badgeText: String? = null
) {
    val palette = LocalSpoopifyPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ArtworkImage(
            artworkPath = artworkPath,
            contentDescription = title,
            modifier = Modifier.size(56.dp),
            shape = RoundedCornerShape(8.dp),
            iconSize = 26.dp
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = palette.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!badgeText.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    color = palette.accent.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun SongActionRow(
    icon: ImageVector,
    label: String,
    subtitle: String? = null,
    iconTint: Color = LocalSpoopifyPalette.current.textSecondary,
    labelColor: Color = LocalSpoopifyPalette.current.textPrimary,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.42f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                color = labelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnlineResultActionsBottomSheet(
    result: OnlineSearchResult,
    isCurrent: Boolean,
    isFavorite: Boolean,
    isSaved: Boolean,
    isDownloading: Boolean,
    downloadProgress: Float? = null,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onToggleFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onDownload: () -> Unit,
    onShare: () -> Unit,
    onShareToFriends: (() -> Unit)? = null
) {
    val palette = LocalSpoopifyPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val subtitle = buildString {
        append(result.artist)
        if (result.album.isNotBlank() && !result.album.equals(result.sourceEngine.displayName, ignoreCase = true)) {
            append(" • ")
            append(result.album)
        }
        if (result.durationMs > 0L) {
            append(" • ")
            append(result.formattedDuration)
        }
    }
    val pct = ((downloadProgress ?: 0f) * 100f).toInt().coerceIn(0, 99)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
                title = result.title,
                subtitle = subtitle,
                artworkPath = result.artworkUrl,
                badgeText = "${result.matchedSourceLabel} • ${result.streamKind.badgeLabel}"
            )
            HorizontalDivider(color = palette.divider, modifier = Modifier.padding(vertical = 4.dp))

            SongActionRow(
                icon = Icons.Rounded.PlayArrow,
                label = if (isCurrent) "Play Again" else "Play",
                subtitle = if (!result.isPlayable) "Playback unavailable for this item" else null,
                iconTint = if (result.isPlayable) palette.accent else palette.textMuted,
                enabled = result.isPlayable,
                onClick = {
                    onDismiss()
                    onPlay()
                }
            )
            SongActionRow(
                icon = Icons.Rounded.SkipNext,
                label = "Play Next",
                iconTint = palette.textPrimary,
                enabled = result.isPlayable,
                onClick = {
                    onDismiss()
                    onPlayNext()
                }
            )
            SongActionRow(
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                label = "Add to Queue",
                iconTint = palette.textPrimary,
                enabled = result.isPlayable,
                onClick = {
                    onDismiss()
                    onAddToQueue()
                }
            )
            SongActionRow(
                icon = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                label = if (isFavorite) "Remove from Favorites" else "Add to Favorites",
                iconTint = if (isFavorite) palette.accent else palette.textPrimary,
                onClick = {
                    onDismiss()
                    onToggleFavorite()
                }
            )
            SongActionRow(
                icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                label = "Add to Playlist",
                subtitle = if (!result.isFullDownloadable && !isSaved) "Full download unavailable for this result" else null,
                iconTint = palette.textPrimary,
                enabled = result.isFullDownloadable || isSaved,
                onClick = {
                    onDismiss()
                    onAddToPlaylist()
                }
            )
            SongActionRow(
                icon = if (isSaved) Icons.Rounded.CheckCircle else Icons.Rounded.Download,
                label = when {
                    isSaved -> "Downloaded in Library"
                    isDownloading -> if (pct > 0) "Downloading ($pct%)" else "Downloading..."
                    result.isFullDownloadable -> "Download"
                    else -> "Download Unavailable"
                },
                iconTint = if (isSaved || isDownloading) palette.accent else palette.textPrimary,
                enabled = result.isFullDownloadable && !isSaved && !isDownloading,
                onClick = {
                    onDismiss()
                    onDownload()
                }
            )
            if (onShareToFriends != null) {
                SongActionRow(
                    icon = Icons.Rounded.People,
                    label = "Share to Friends",
                    subtitle = "Send in latest friend chats",
                    iconTint = palette.accent,
                    onClick = {
                        onDismiss()
                        onShareToFriends()
                    }
                )
            }
            SongActionRow(
                icon = Icons.Rounded.Share,
                label = "Share Song",
                subtitle = "Create Spoopify link",
                iconTint = palette.textPrimary,
                onClick = {
                    onDismiss()
                    onShare()
                }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackActionsBottomSheet(
    track: Track,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onToggleFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onShare: (() -> Unit)? = null,
    onShareToFriends: (() -> Unit)? = null,
    onStartRadio: (() -> Unit)? = null,
    onEditMetadata: (() -> Unit)? = null,
    onShowInfo: (() -> Unit)? = null,
    onCompress: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    deleteLabel: String = "Remove from Library"
) {
    val palette = LocalSpoopifyPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val subtitle = buildString {
        append(track.artist)
        if (track.album.isNotBlank()) {
            append(" • ")
            append(track.album)
        }
        if (track.durationMs > 0L) {
            append(" • ")
            append(track.formattedDuration)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
                title = track.title,
                subtitle = subtitle,
                artworkPath = track.artworkPath,
                badgeText = if (track.isLocalAudioReady(false)) "In Library" else null
            )
            HorizontalDivider(color = palette.divider, modifier = Modifier.padding(vertical = 4.dp))

            SongActionRow(
                icon = Icons.Rounded.PlayArrow,
                label = "Play",
                iconTint = palette.accent,
                onClick = {
                    onDismiss()
                    onPlay()
                }
            )
            SongActionRow(
                icon = Icons.Rounded.SkipNext,
                label = "Play Next",
                iconTint = palette.textPrimary,
                onClick = {
                    onDismiss()
                    onPlayNext()
                }
            )
            SongActionRow(
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                label = "Add to Queue",
                iconTint = palette.textPrimary,
                onClick = {
                    onDismiss()
                    onAddToQueue()
                }
            )
            SongActionRow(
                icon = if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                label = if (track.isFavorite) "Remove from Favorites" else "Add to Favorites",
                iconTint = if (track.isFavorite) palette.accent else palette.textPrimary,
                onClick = {
                    onDismiss()
                    onToggleFavorite()
                }
            )
            SongActionRow(
                icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                label = "Add to Playlist",
                iconTint = palette.textPrimary,
                onClick = {
                    onDismiss()
                    onAddToPlaylist()
                }
            )
            if (onStartRadio != null) {
                SongActionRow(
                    icon = Icons.Rounded.Radio,
                    label = "Go to Song Radio",
                    subtitle = "Play similar songs & mixes",
                    iconTint = palette.accent,
                    onClick = {
                        onDismiss()
                        onStartRadio()
                    }
                )
            }
            if (onShareToFriends != null) {
                SongActionRow(
                    icon = Icons.Rounded.People,
                    label = "Share to Friends",
                    subtitle = "Send in latest friend chats",
                    iconTint = palette.accent,
                    onClick = {
                        onDismiss()
                        onShareToFriends()
                    }
                )
            }
            if (onShare != null) {
                SongActionRow(
                    icon = Icons.Rounded.Share,
                    label = "Share Song",
                    iconTint = palette.textPrimary,
                    onClick = {
                        onDismiss()
                        onShare()
                    }
                )
            }
            if (onEditMetadata != null || onShowInfo != null || onCompress != null || onDelete != null) {
                HorizontalDivider(color = palette.divider, modifier = Modifier.padding(vertical = 4.dp))
            }
            if (onEditMetadata != null) {
                SongActionRow(
                    icon = Icons.Rounded.Edit,
                    label = "Edit Metadata",
                    iconTint = palette.textSecondary,
                    onClick = {
                        onDismiss()
                        onEditMetadata()
                    }
                )
            }
            if (onShowInfo != null) {
                SongActionRow(
                    icon = Icons.Rounded.Info,
                    label = "Song Details",
                    iconTint = palette.textSecondary,
                    onClick = {
                        onDismiss()
                        onShowInfo()
                    }
                )
            }
            if (onCompress != null) {
                SongActionRow(
                    icon = Icons.Rounded.Compress,
                    label = "Compress (8–24 kbps)",
                    iconTint = palette.textSecondary,
                    onClick = {
                        onDismiss()
                        onCompress()
                    }
                )
            }
            if (onDelete != null) {
                SongActionRow(
                    icon = Icons.Rounded.Delete,
                    label = deleteLabel,
                    iconTint = palette.danger,
                    labelColor = palette.danger,
                    onClick = {
                        onDismiss()
                        onDelete()
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnlineAddToPlaylistSheet(
    title: String,
    subtitle: String,
    playlists: List<Playlist>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (Playlist) -> Unit,
    onCreatePlaylistAndAdd: ((String) -> Unit)? = null
) {
    val palette = LocalSpoopifyPalette.current
    var showCreate by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = palette.bgSecondary) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text(
                text = "Save & Add to Playlist",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            )
            Text(
                text = "$title • $subtitle",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)
            )
            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = palette.divider)

            if (onCreatePlaylistAndAdd != null) {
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
            }

            if (playlists.isEmpty()) {
                Text(
                    text = if (onCreatePlaylistAndAdd != null) {
                        "No playlists yet. Tap New Playlist to create one."
                    } else {
                        "Create a playlist in Library first."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textMuted,
                    modifier = Modifier.padding(20.dp)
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
                                Text(pl.name, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                                Text("${pl.trackCount} songs", style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreate && onCreatePlaylistAndAdd != null) {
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
