package com.spoopify.music.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.DataSaverOn
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spoopify.music.domain.SmartMix
import com.spoopify.music.domain.model.AlbumSummary
import com.spoopify.music.domain.model.PlaybackUiState
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.Track
import com.spoopify.music.ui.components.ArtworkImage
import com.spoopify.music.ui.components.NowPlayingEqualizerBars
import com.spoopify.music.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.ui.theme.rememberDynamicArtworkColor
import java.util.Calendar

private enum class HomeFilterChip(val label: String) {
    ALL("All"),
    MUSIC("Music"),
    FAVORITES("Favorites"),
    ALBUMS("Albums")
}

@Composable
fun HomeScreen(
    allTracks: List<Track>,
    favoriteTracks: List<Track>,
    recentlyPlayed: List<Track>,
    recentlyAdded: List<Track>,
    playlists: List<Playlist>,
    albums: List<AlbumSummary>,
    dailyMixes: List<SmartMix> = emptyList(),
    playbackState: PlaybackUiState,
    onPlayTrack: (Track, List<Track>, String) -> Unit,
    onPlayMix: (SmartMix) -> Unit = {},
    onTogglePlayPause: () -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onOpenAlbum: (AlbumSummary) -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenImport: () -> Unit,
    onOpenSettings: () -> Unit,
    onScanDevice: () -> Unit,
    onOpenFullPlayer: () -> Unit,
    onShuffleAll: () -> Unit = {},
    onOpenJams: () -> Unit = {},
    isDataSaverActive: Boolean = false,
    modifier: Modifier = Modifier
) {
    val palette = LocalSpoopifyPalette.current
    var selectedFilter by rememberSaveable { mutableStateOf(HomeFilterChip.ALL) }
    val greeting = remember {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        when (hour) {
            in 5..11 -> "Good morning"
            in 12..17 -> "Good afternoon"
            else -> "Good evening"
        }
    }

    val heroArtworkPath = playbackState.currentTrack?.artworkPath
        ?: recentlyPlayed.firstOrNull()?.artworkPath
        ?: recentlyAdded.firstOrNull()?.artworkPath
    val rawTopTint = rememberDynamicArtworkColor(heroArtworkPath, palette.headerGlow)
    val topHeaderTint by animateColorAsState(
        targetValue = if (palette.isDark) rawTopTint.copy(alpha = 0.78f) else palette.headerGlow.copy(alpha = 0.85f),
        animationSpec = tween(550),
        label = "home_header_tint"
    )

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(palette.bgMain),
        contentPadding = PaddingValues(bottom = 110.dp)
    ) {
        // Header with Spotify-style dynamic top wash & category chips
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(topHeaderTint, palette.bgMain)
                        )
                    )
                    .padding(bottom = 8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = greeting,
                        style = MaterialTheme.typography.headlineMedium,
                        color = palette.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    if (isDataSaverActive) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = palette.accent.copy(alpha = 0.16f),
                            modifier = Modifier
                                .padding(end = 6.dp)
                                .clickable(onClick = onOpenSettings)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DataSaverOn,
                                    contentDescription = "Data Saver On",
                                    tint = palette.accent,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "Saver",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.accent,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    IconButton(onClick = onOpenImport) {
                        Icon(
                            imageVector = Icons.Rounded.AddCircleOutline,
                            contentDescription = "Import music",
                            tint = palette.textPrimary
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "Settings",
                            tint = palette.textPrimary
                        )
                    }
                }

                // Spotify-style filter pills row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HomeFilterChip.entries.forEach { chip ->
                        val isSelected = selectedFilter == chip
                        FilterChip(
                            selected = isSelected,
                            onClick = { selectedFilter = chip },
                            label = {
                                Text(
                                    text = chip.label,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                )
                            },
                            shape = RoundedCornerShape(20.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = palette.accent,
                                selectedLabelColor = palette.onAccent,
                                containerColor = palette.bgElevated,
                                labelColor = palette.textPrimary
                            ),
                            border = if (isSelected) {
                                null
                            } else {
                                FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = false,
                                    borderColor = palette.border.copy(alpha = 0.65f)
                                )
                            }
                        )
                    }
                    FilterChip(
                        selected = false,
                        onClick = onOpenJams,
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Groups,
                                contentDescription = null,
                                tint = palette.accent,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = { Text("Jam Live") },
                        shape = RoundedCornerShape(20.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = palette.bgElevated,
                            labelColor = palette.textPrimary
                        ),
                        border = null
                    )
                }
            }
        }

        if (allTracks.isEmpty()) {
            item {
                EmptyLibraryHomeCard(
                    onOpenImport = onOpenImport,
                    onScanDevice = onScanDevice
                )
            }
            return@LazyColumn
        }

        // Quick-access 2-column grid (Liked Songs + top playlists)
        if (selectedFilter == HomeFilterChip.ALL || selectedFilter == HomeFilterChip.MUSIC) {
            item {
                QuickAccessGrid(
                    favoriteCount = favoriteTracks.size,
                    playlists = playlists.take(5),
                    onOpenFavorites = onOpenFavorites,
                    onOpenPlaylist = onOpenPlaylist
                )
            }
        }

        // Quick Shuffle Mix Pill Action
        if (allTracks.size >= 2 && (selectedFilter == HomeFilterChip.ALL || selectedFilter == HomeFilterChip.MUSIC)) {
            item {
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = onShuffleAll,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.accent,
                            contentColor = palette.onAccent
                        ),
                        shape = RoundedCornerShape(24.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Shuffle All (${allTracks.size})", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = onOpenJams,
                        shape = RoundedCornerShape(24.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Rounded.Groups, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Start Jam", color = palette.textPrimary, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // Continue Listening card if a track is loaded
        playbackState.currentTrack?.let { current ->
            item {
                Spacer(modifier = Modifier.height(20.dp))
                SectionTitle("Continue listening")
                ContinueListeningCard(
                    track = current,
                    isPlaying = playbackState.isPlaying,
                    onCardClick = onOpenFullPlayer,
                    onTogglePlayPause = onTogglePlayPause
                )
            }
        }

        // Recently Played
        if (recentlyPlayed.isNotEmpty() && (selectedFilter == HomeFilterChip.ALL || selectedFilter == HomeFilterChip.MUSIC)) {
            item {
                Spacer(modifier = Modifier.height(22.dp))
                SectionTitle("Recently played")
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(recentlyPlayed, key = { it.id }) { track ->
                        TrackCarouselCard(
                            track = track,
                            isCurrent = playbackState.currentTrack?.id == track.id,
                            onClick = { onPlayTrack(track, recentlyPlayed, "Recently Played") }
                        )
                    }
                }
            }
        }

        // Made for you — Personalized Daily Mixes, On Repeat & Discover Mix
        if (dailyMixes.isNotEmpty() && (selectedFilter == HomeFilterChip.ALL || selectedFilter == HomeFilterChip.MUSIC)) {
            item {
                Spacer(modifier = Modifier.height(22.dp))
                SectionTitle("Made for you")
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(dailyMixes, key = { it.id }) { mix ->
                        SmartMixCard(
                            mix = mix,
                            onClick = { onPlayMix(mix) }
                        )
                    }
                }
            }
        }

        // Recently Added
        if (recentlyAdded.isNotEmpty() && (selectedFilter == HomeFilterChip.ALL || selectedFilter == HomeFilterChip.MUSIC)) {
            item {
                Spacer(modifier = Modifier.height(22.dp))
                SectionTitle("Recently added")
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(recentlyAdded, key = { it.id }) { track ->
                        TrackCarouselCard(
                            track = track,
                            isCurrent = playbackState.currentTrack?.id == track.id,
                            onClick = { onPlayTrack(track, recentlyAdded, "Recently Added") }
                        )
                    }
                }
            }
        }

        // Albums
        if (albums.isNotEmpty() && (selectedFilter == HomeFilterChip.ALL || selectedFilter == HomeFilterChip.ALBUMS)) {
            item {
                Spacer(modifier = Modifier.height(22.dp))
                SectionTitle("Your albums")
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(albums.take(12), key = { it.name }) { album ->
                        AlbumCarouselCard(
                            album = album,
                            onClick = { onOpenAlbum(album) }
                        )
                    }
                }
            }
        }

        // Favorite Songs preview
        if (favoriteTracks.isNotEmpty() && (selectedFilter == HomeFilterChip.ALL || selectedFilter == HomeFilterChip.FAVORITES)) {
            item {
                Spacer(modifier = Modifier.height(22.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Liked songs",
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "See all",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textSecondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable(onClick = onOpenFavorites)
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
            }
            items(favoriteTracks.take(5), key = { "fav_${it.id}" }) { track ->
                CompactHomeTrackRow(
                    track = track,
                    isCurrent = playbackState.currentTrack?.id == track.id,
                    onClick = { onPlayTrack(track, favoriteTracks, "Liked Songs") }
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    val palette = LocalSpoopifyPalette.current
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = palette.textPrimary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

@Composable
private fun QuickAccessGrid(
    favoriteCount: Int,
    playlists: List<Playlist>,
    onOpenFavorites: () -> Unit,
    onOpenPlaylist: (Playlist) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val itemsList = buildList<Pair<String, () -> Unit>> {
        add("Liked Songs ($favoriteCount)" to onOpenFavorites)
        playlists.forEach { pl -> add(pl.name to { onOpenPlaylist(pl) }) }
    }.take(6)

    val rows = itemsList.chunked(2)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        rows.forEachIndexed { rowIdx, pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                pair.forEachIndexed { colIdx, (label, action) ->
                    val isLikedTile = rowIdx == 0 && colIdx == 0
                    val matchingPl = if (!isLikedTile) playlists.getOrNull(rowIdx * 2 + colIdx - 1) else null
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = action),
                        color = palette.bgElevated
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isLikedTile) {
                                Box(
                                    modifier = Modifier
                                        .size(54.dp)
                                        .background(
                                            Brush.linearGradient(
                                                listOf(palette.likedTileStart, palette.likedTileEnd)
                                            )
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Favorite,
                                        contentDescription = null,
                                        tint = palette.onLikedTile,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            } else {
                                ArtworkImage(
                                    artworkPath = matchingPl?.artworkPath,
                                    contentDescription = label,
                                    modifier = Modifier.size(54.dp),
                                    shape = RoundedCornerShape(0.dp),
                                    iconSize = 20.dp
                                )
                            }
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp)
                            )
                        }
                    }
                }
                if (pair.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ContinueListeningCard(
    track: Track,
    isPlaying: Boolean,
    onCardClick: () -> Unit,
    onTogglePlayPause: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onCardClick),
        color = palette.bgElevated
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ArtworkImage(
                artworkPath = track.artworkPath,
                contentDescription = track.title,
                modifier = Modifier.size(56.dp),
                iconSize = 24.dp
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${track.artist} • ${track.album}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(palette.accent)
                    .clickable(onClick = onTogglePlayPause),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = palette.onAccent,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
private fun TrackCarouselCard(
    track: Track,
    isCurrent: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Column(
        modifier = Modifier
            .width(136.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
    ) {
        ArtworkImage(
            artworkPath = track.artworkPath,
            contentDescription = track.title,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            shape = RoundedCornerShape(8.dp),
            iconSize = 36.dp,
            fallbackTint = if (isCurrent) palette.accent else palette.textMuted
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = track.title,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
            color = if (isCurrent) palette.accent else palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = track.artist,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SmartMixCard(
    mix: SmartMix,
    onClick: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Column(
        modifier = Modifier
            .width(142.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
        ) {
            ArtworkImage(
                artworkPath = mix.artworkPath,
                contentDescription = mix.title,
                modifier = Modifier.fillMaxSize(),
                shape = RoundedCornerShape(8.dp),
                iconSize = 36.dp
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f))
                        ),
                        shape = RoundedCornerShape(8.dp)
                    )
            )
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = palette.accent,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
            ) {
                Text(
                    text = mix.badgeLabel,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        letterSpacing = 0.6.sp
                    ),
                    color = palette.bgMain,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Text(
                text = "${mix.tracks.size} songs",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.9f),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = mix.title,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
            color = palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = mix.subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun AlbumCarouselCard(
    album: AlbumSummary,
    onClick: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Column(
        modifier = Modifier
            .width(136.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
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
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = album.name,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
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

@Composable
private fun CompactHomeTrackRow(
    track: Track,
    isCurrent: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ArtworkImage(
            artworkPath = track.artworkPath,
            contentDescription = track.title,
            modifier = Modifier.size(44.dp),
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
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isCurrent) palette.accent else palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
            Text(
                text = track.artist,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = track.formattedDuration,
            style = MaterialTheme.typography.labelMedium,
            color = palette.textMuted
        )
    }
}

@Composable
private fun EmptyLibraryHomeCard(
    onOpenImport: () -> Unit,
    onScanDevice: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 24.dp),
        shape = RoundedCornerShape(14.dp),
        color = palette.bgSecondary
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(palette.bgElevated),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.LibraryMusic,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(32.dp)
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Your library is empty",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Import audio files from your device, scan your music folders, or add a direct audio link.",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary
            )
            Spacer(modifier = Modifier.height(20.dp))
            Button(
                onClick = onScanDevice,
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accent,
                    contentColor = palette.onAccent
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Scan Device Music", fontWeight = FontWeight.Bold)
            }
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedButton(
                onClick = onOpenImport,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Import Files or Audio URL")
            }
        }
    }
}
