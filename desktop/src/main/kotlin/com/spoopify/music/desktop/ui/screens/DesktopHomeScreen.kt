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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.spoopify.music.desktop.ui.components.ArtworkImage
import com.spoopify.music.desktop.ui.components.DesktopTrackRow
import com.spoopify.music.desktop.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.domain.SmartMix
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.Track
import java.util.Calendar

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DesktopHomeScreen(
    allTracks: List<Track>,
    favoriteTracks: List<Track>,
    recentlyPlayed: List<Track>,
    recentlyAdded: List<Track>,
    playlists: List<Playlist>,
    dailyMixes: List<SmartMix>,
    currentTrackId: String?,
    isPlaying: Boolean,
    onPlayTrack: (Track, List<Track>?, String) -> Unit,
    onPlayAll: (List<Track>, Boolean, String) -> Unit,
    onPlayMix: (SmartMix) -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onTrackMoreClick: (Track) -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenImport: () -> Unit,
    onCreatePlaylist: () -> Unit,
    onOpenDeepLink: (String) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val greeting = remember {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        when {
            hour < 12 -> "Good morning"
            hour < 18 -> "Good afternoon"
            else -> "Good evening"
        }
    }
    var linkInput by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(palette.headerGlow.copy(alpha = 0.55f), palette.bgMain, palette.bgMain)
                )
            ),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(greeting, style = MaterialTheme.typography.headlineLarge, color = palette.textPrimary)
                    Text(
                        "${allTracks.size} songs in library • ${playlists.size} playlists",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                }
                if (allTracks.isNotEmpty()) {
                    OutlinedButton(onClick = { onPlayAll(allTracks, true, "Shuffle Library") }) {
                        Icon(Icons.Default.Shuffle, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Shuffle All")
                    }
                }
            }
        }

        // Open Spoopify / Jam / Playlist Link directly on desktop
        item {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = palette.cardBg.copy(alpha = 0.85f),
                border = BorderStroke(1.dp, palette.border)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.Link, null, tint = palette.accentBright)
                    OutlinedTextField(
                        value = linkInput,
                        onValueChange = { linkInput = it },
                        placeholder = { Text("Open a Spoopify song, playlist, or Jam link (https://spoopify.pages.dev/... or spoopify://)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        enabled = linkInput.isNotBlank(),
                        onClick = {
                            onOpenDeepLink(linkInput.trim())
                            linkInput = ""
                        }
                    ) {
                        Text("Open")
                    }
                }
            }
        }

        // Quick-access 2x3 or adaptive grid (Liked Songs + Top Playlists)
        item {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = palette.cardBg,
                    modifier = Modifier
                        .width(240.dp)
                        .height(64.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onOpenFavorites() }
                        .pointerHoverIcon(PointerIcon.Hand)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .background(Brush.linearGradient(listOf(palette.likedTileStart, palette.likedTileEnd))),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Favorite, null, tint = palette.onLikedTile, modifier = Modifier.size(26.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Liked Songs", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                            Text("${favoriteTracks.size} tracks", style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
                        }
                    }
                }

                playlists.take(5).forEach { pl ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = palette.cardBg,
                        modifier = Modifier
                            .width(240.dp)
                            .height(64.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onOpenPlaylist(pl) }
                            .pointerHoverIcon(PointerIcon.Hand)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ArtworkImage(pl.artworkPath, size = 64.dp, cornerRadius = 0.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(pl.name, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${pl.trackCount} songs", style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
                            }
                        }
                    }
                }
            }
        }

        if (allTracks.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = palette.bgSecondary,
                    border = BorderStroke(1.dp, palette.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("Your Desktop Library is Empty", style = MaterialTheme.typography.headlineMedium, color = palette.textPrimary)
                        Text(
                            "Search online to stream instantly, import local audio files, or join a cross-platform Jam.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.textSecondary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = onOpenSearch) {
                                Icon(Icons.Default.Search, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Search Music")
                            }
                            OutlinedButton(onClick = onOpenImport) {
                                Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Import Local Files")
                            }
                        }
                    }
                }
            }
        }

        if (dailyMixes.isNotEmpty()) {
            item {
                Text("Made for You", style = MaterialTheme.typography.headlineMedium, color = palette.textPrimary)
                Spacer(Modifier.height(10.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(dailyMixes, key = { it.id }) { mix ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = palette.cardBg,
                            border = BorderStroke(1.dp, palette.border),
                            modifier = Modifier
                                .width(190.dp)
                                .clickable { onPlayMix(mix) }
                                .pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Box {
                                    ArtworkImage(mix.tracks.firstOrNull()?.artworkPath, size = 162.dp, cornerRadius = 10.dp)
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(8.dp)
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .background(palette.accent),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Default.PlayArrow, null, tint = palette.onAccent)
                                    }
                                }
                                Spacer(Modifier.height(10.dp))
                                Text(mix.title, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(mix.subtitle, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }

        if (recentlyPlayed.isNotEmpty()) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Jump Back In", style = MaterialTheme.typography.headlineMedium, color = palette.textPrimary, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
            }
            items(recentlyPlayed.take(6), key = { "rp_${it.id}" }) { tr ->
                DesktopTrackRow(
                    track = tr,
                    isCurrentTrack = tr.id == currentTrackId,
                    isPlaying = isPlaying && tr.id == currentTrackId,
                    onClick = { onPlayTrack(tr, recentlyPlayed, "Recently Played") },
                    onToggleFavorite = { onToggleFavorite(tr) },
                    onMoreClick = { onTrackMoreClick(tr) }
                )
            }
        }

        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Playlists", style = MaterialTheme.typography.headlineMedium, color = palette.textPrimary, modifier = Modifier.weight(1f))
                TextButton(onClick = onCreatePlaylist) {
                    Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New Playlist")
                }
            }
            Spacer(Modifier.height(8.dp))
            if (playlists.isEmpty()) {
                Text("Create a playlist to organize songs or start a Playlist Jam.", style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(playlists, key = { "hpl_${it.id}" }) { pl ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = palette.cardBg,
                            border = BorderStroke(1.dp, palette.border),
                            modifier = Modifier
                                .width(172.dp)
                                .clickable { onOpenPlaylist(pl) }
                                .pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                ArtworkImage(pl.artworkPath, size = 148.dp, cornerRadius = 8.dp)
                                Spacer(Modifier.height(8.dp))
                                Text(pl.name, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${pl.trackCount} tracks", style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
                            }
                        }
                    }
                }
            }
        }

        if (recentlyAdded.isNotEmpty()) {
            item {
                Text("Recently Added", style = MaterialTheme.typography.headlineMedium, color = palette.textPrimary)
                Spacer(Modifier.height(8.dp))
            }
            items(recentlyAdded.take(6), key = { "ra_${it.id}" }) { tr ->
                DesktopTrackRow(
                    track = tr,
                    isCurrentTrack = tr.id == currentTrackId,
                    isPlaying = isPlaying && tr.id == currentTrackId,
                    onClick = { onPlayTrack(tr, recentlyAdded, "Recently Added") },
                    onToggleFavorite = { onToggleFavorite(tr) },
                    onMoreClick = { onTrackMoreClick(tr) }
                )
            }
        }
    }
}
