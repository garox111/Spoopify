package com.spoopify.music.ui.screens

import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.spoopify.music.domain.model.PlaybackUiState
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.RepeatMode
import com.spoopify.music.domain.model.Track
import com.spoopify.music.ui.components.AddToPlaylistSheet
import com.spoopify.music.ui.components.ArtworkImage
import com.spoopify.music.ui.components.EditTrackDialog
import com.spoopify.music.ui.components.TrackInfoDialog
import com.spoopify.music.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.ui.theme.rememberDynamicArtworkColor

@Composable
fun FullPlayerOverlay(
    state: PlaybackUiState,
    playlists: List<Playlist>,
    hasReadyLyrics: Boolean = false,
    onOpenLyrics: () -> Unit = {},
    onCollapse: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onOpenQueue: () -> Unit,
    onOpenEffectsSettings: () -> Unit,
    onSetSpeed: (Float) -> Unit,
    onSetSleepTimer: (Int?) -> Unit,
    onAddTrackToPlaylist: (Playlist, Track) -> Unit,
    onCreatePlaylistAndAdd: (String, Track) -> Unit,
    onUpdateMetadata: (String, String, String, String, String, Int) -> Unit,
    onShareTrack: (Track) -> Unit = {},
    onShareToFriends: ((Track) -> Unit)? = null,
    onStartSongRadio: ((Track) -> Unit)? = null,
    onStartOrOpenJam: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val track = state.currentTrack ?: return
    val palette = LocalSpoopifyPalette.current
    val context = LocalContext.current

    val rawDynamicColor = rememberDynamicArtworkColor(track.artworkPath, palette.bgElevated)
    val animatedTopColor by animateColorAsState(
        targetValue = if (palette.isDark) rawDynamicColor else palette.bgElevated,
        animationSpec = tween(550),
        label = "player_bg_tint"
    )

    var isDragging by remember(track.id) { mutableStateOf(false) }
    var dragFraction by remember(track.id) { mutableFloatStateOf(0f) }
    var optimisticSeekFraction by remember(track.id) { mutableStateOf<Float?>(null) }
    var optionsOpen by remember { mutableStateOf(false) }
    var showSpeedDialog by remember { mutableStateOf(false) }
    var showSleepDialog by remember { mutableStateOf(false) }
    var showAddPlaylist by remember { mutableStateOf(false) }
    var showEditDialog by remember { mutableStateOf(false) }
    var showInfoDialog by remember { mutableStateOf(false) }

    val duration = state.durationMs.coerceAtLeast(1L)
    LaunchedEffect(optimisticSeekFraction, state.positionMs, duration) {
        val targetFrac = optimisticSeekFraction ?: return@LaunchedEffect
        val targetMs = (targetFrac * duration).toLong()
        if (kotlin.math.abs(state.positionMs - targetMs) <= 1_200L) {
            optimisticSeekFraction = null
        } else {
            kotlinx.coroutines.delay(1_200L)
            optimisticSeekFraction = null
        }
    }
    val maxSeekFraction = state.playableLimitMs?.let { limit ->
        if (state.durationMs > 0L) (limit.toFloat() / duration.toFloat()).coerceIn(0f, 1f) else 1f
    } ?: 1f
    val currentPos = when {
        isDragging -> (dragFraction * duration).toLong()
        optimisticSeekFraction != null -> (optimisticSeekFraction!! * duration).toLong()
        else -> state.positionMs
    }
    val sliderValue = when {
        isDragging -> dragFraction
        optimisticSeekFraction != null -> optimisticSeekFraction!!
        else -> (state.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        animatedTopColor,
                        palette.bgMain.copy(alpha = 0.96f),
                        palette.bgMain
                    )
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onCollapse) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "Minimize player",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(30.dp)
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "PLAYING FROM",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary
                    )
                    Text(
                        text = state.sourceLabel,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box {
                    IconButton(onClick = { optionsOpen = true }) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = "More options", tint = palette.textPrimary)
                    }
                    DropdownMenu(expanded = optionsOpen, onDismissRequest = { optionsOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Lyrics") },
                            leadingIcon = { Icon(Icons.Rounded.Lyrics, null) },
                            onClick = {
                                optionsOpen = false
                                onOpenLyrics()
                            }
                        )
                        if (onStartSongRadio != null) {
                            DropdownMenuItem(
                                text = { Text("Go to song radio") },
                                leadingIcon = { Icon(Icons.Rounded.Radio, null, tint = palette.accent) },
                                onClick = {
                                    optionsOpen = false
                                    onStartSongRadio(track)
                                }
                            )
                        }
                        if (onShareToFriends != null) {
                            DropdownMenuItem(
                                text = { Text("Share to Friends") },
                                leadingIcon = { Icon(Icons.Rounded.People, null) },
                                onClick = {
                                    optionsOpen = false
                                    onShareToFriends(track)
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Share song") },
                            leadingIcon = { Icon(Icons.Rounded.Share, null) },
                            onClick = {
                                optionsOpen = false
                                onShareTrack(track)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Listen in a Jam") },
                            leadingIcon = { Icon(Icons.Rounded.Groups, null) },
                            onClick = {
                                optionsOpen = false
                                onCollapse()
                                onStartOrOpenJam()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Add to playlist") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null) },
                            onClick = { optionsOpen = false; showAddPlaylist = true }
                        )
                        DropdownMenuItem(
                            text = { Text("Edit metadata") },
                            onClick = { optionsOpen = false; showEditDialog = true }
                        )
                        DropdownMenuItem(
                            text = { Text("Song info") },
                            leadingIcon = { Icon(Icons.Rounded.Info, null) },
                            onClick = { optionsOpen = false; showInfoDialog = true }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.weight(0.5f))

            // Hero Album Artwork
            AnimatedContent(targetState = track.artworkPath, label = "player_artwork") { artPath ->
                ArtworkImage(
                    artworkPath = artPath,
                    contentDescription = track.title,
                    modifier = Modifier
                        .fillMaxWidth(0.86f)
                        .aspectRatio(1f),
                    shape = RoundedCornerShape(12.dp),
                    iconSize = 84.dp
                )
            }

            Spacer(modifier = Modifier.weight(0.6f))

            // Track Title, Artist & Favorite
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.headlineMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = track.artist,
                        style = MaterialTheme.typography.bodyLarge,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { onToggleFavorite(track) }) {
                    Icon(
                        imageVector = if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = "Favorite",
                        tint = if (track.isFavorite) palette.accent else palette.textSecondary,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Seekbar & Timestamps (responsive during buffering/loading whenever track duration is known)
            val canSeek = state.durationMs > 0L
            Slider(
                value = sliderValue,
                onValueChange = {
                    if (canSeek) {
                        isDragging = true
                        dragFraction = it.coerceIn(0f, 1f)
                    }
                },
                onValueChangeFinished = {
                    val safeDur = state.durationMs
                    val clampedFrac = dragFraction.coerceIn(0f, 1f)
                    val targetMs = if (safeDur > 0L) (clampedFrac * safeDur).toLong() else 0L
                    optimisticSeekFraction = if (safeDur > 0L) clampedFrac else null
                    isDragging = false
                    if (safeDur > 0L) {
                        onSeekTo(targetMs)
                    }
                },
                enabled = canSeek,
                colors = SliderDefaults.colors(
                    thumbColor = palette.textPrimary,
                    activeTrackColor = palette.accent,
                    inactiveTrackColor = palette.progressTrack
                ),
                modifier = Modifier.fillMaxWidth()
            )
            if (state.playableLimitMs != null && maxSeekFraction < 0.999f) {
                LinearProgressIndicator(
                    progress = { maxSeekFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .padding(horizontal = 6.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = palette.progressBuffer,
                    trackColor = palette.progressTrack
                )
                Spacer(modifier = Modifier.height(4.dp))
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = Track.formatTimeMs(currentPos),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary
                )
                val statusHint = state.streamStatusMessage?.takeIf { it.isNotBlank() }
                    ?: if (state.isBuffering) "Buffering..." else null
                if (statusHint != null) {
                    Text(
                        text = statusHint,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }
                Text(
                    text = Track.formatTimeMs(state.durationMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Primary Transport Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onToggleShuffle) {
                    Icon(
                        imageVector = Icons.Rounded.Shuffle,
                        contentDescription = "Shuffle",
                        tint = if (state.shuffleEnabled) palette.accent else palette.textSecondary,
                        modifier = Modifier.size(26.dp)
                    )
                }

                IconButton(onClick = onPrevious, modifier = Modifier.size(52.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = "Previous",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(38.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .background(palette.playButtonBg)
                        .clickable(onClick = onTogglePlayPause),
                    contentAlignment = Alignment.Center
                ) {
                    if (state.isBuffering && !state.isPlaying) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(30.dp),
                            strokeWidth = 3.dp,
                            color = palette.onPlayButton
                        )
                    } else {
                        AnimatedContent(targetState = state.isPlaying, label = "full_play_pause") { playing ->
                            Icon(
                                imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (playing) "Pause" else "Play",
                                tint = palette.onPlayButton,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }
                }

                IconButton(onClick = onNext, modifier = Modifier.size(52.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Next",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(38.dp)
                    )
                }

                IconButton(onClick = onCycleRepeat) {
                    val repeatIcon = if (state.repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat
                    val repeatTint = if (state.repeatMode == RepeatMode.OFF) palette.textSecondary else palette.accent
                    Icon(
                        imageVector = repeatIcon,
                        contentDescription = "Repeat: ${state.repeatMode.displayName}",
                        tint = repeatTint,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Secondary Audio Tools Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onOpenLyrics) {
                    Icon(
                        Icons.Rounded.Lyrics,
                        contentDescription = "Lyrics",
                        tint = if (hasReadyLyrics) palette.accent else palette.textSecondary,
                        modifier = Modifier.size(22.dp)
                    )
                }

                IconButton(onClick = { showSpeedDialog = true }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.Speed,
                            contentDescription = "Playback speed",
                            tint = if (state.playbackSpeed != 1.0f) palette.accent else palette.textSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                IconButton(onClick = { showSleepDialog = true }) {
                    Icon(
                        Icons.Rounded.Timer,
                        contentDescription = "Sleep timer",
                        tint = if (state.sleepTimerRemainingMs != null) palette.accent else palette.textSecondary,
                        modifier = Modifier.size(22.dp)
                    )
                }

                IconButton(onClick = {
                    onCollapse()
                    onStartOrOpenJam()
                }) {
                    Icon(
                        Icons.Rounded.Groups,
                        contentDescription = "Start or open Jam",
                        tint = palette.accent,
                        modifier = Modifier.size(22.dp)
                    )
                }

                IconButton(onClick = onOpenEffectsSettings) {
                    Icon(
                        Icons.Rounded.Equalizer,
                        contentDescription = "Equalizer & effects",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(22.dp)
                    )
                }

                IconButton(onClick = onOpenQueue) {
                    Icon(
                        Icons.AutoMirrored.Rounded.QueueMusic,
                        contentDescription = "Queue",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            state.sleepTimerRemainingMs?.let { rem ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Sleep timer: ${Track.formatTimeMs(rem)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.accent
                )
            }
        }
    }

    if (showSpeedDialog) {
        val speeds = listOf(0.75f, 1.0f, 1.15f, 1.25f, 1.5f, 2.0f)
        AlertDialog(
            onDismissRequest = { showSpeedDialog = false },
            containerColor = palette.bgElevated,
            title = { Text("Playback Speed", color = palette.textPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    speeds.forEach { spd ->
                        val active = kotlin.math.abs(state.playbackSpeed - spd) < 0.02f
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    onSetSpeed(spd)
                                    showSpeedDialog = false
                                },
                            color = if (active) palette.accent.copy(alpha = 0.2f) else Color.Transparent
                        ) {
                            Text(
                                text = "${spd}x" + if (spd == 1.0f) " (Normal)" else "",
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (active) palette.accent else palette.textPrimary,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSpeedDialog = false }) { Text("Close") }
            }
        )
    }

    if (showSleepDialog) {
        val options = listOf<Int?>(null, 10, 15, 30, 45, 60)
        AlertDialog(
            onDismissRequest = { showSleepDialog = false },
            containerColor = palette.bgElevated,
            title = { Text("Sleep Timer", color = palette.textPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    options.forEach { mins ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    onSetSleepTimer(mins)
                                    showSleepDialog = false
                                },
                            color = Color.Transparent
                        ) {
                            Text(
                                text = if (mins == null) "Turn off timer" else "$mins minutes",
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (mins == null) palette.danger else palette.textPrimary,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSleepDialog = false }) { Text("Close") }
            }
        )
    }

    if (showAddPlaylist) {
        AddToPlaylistSheet(
            track = track,
            playlists = playlists,
            onDismiss = { showAddPlaylist = false },
            onSelectPlaylist = { pl -> onAddTrackToPlaylist(pl, track) },
            onCreatePlaylistAndAdd = { name -> onCreatePlaylistAndAdd(name, track) }
        )
    }

    if (showEditDialog) {
        EditTrackDialog(
            track = track,
            onDismiss = { showEditDialog = false },
            onSave = { t, a, al, g, n -> onUpdateMetadata(track.id, t, a, al, g, n) }
        )
    }

    if (showInfoDialog) {
        TrackInfoDialog(
            track = track,
            diagnostics = state.downloadDiagnostics,
            onDismiss = { showInfoDialog = false }
        )
    }
}
