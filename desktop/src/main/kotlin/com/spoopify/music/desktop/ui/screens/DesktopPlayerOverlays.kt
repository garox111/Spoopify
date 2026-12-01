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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spoopify.music.desktop.ui.components.ArtworkImage
import com.spoopify.music.desktop.ui.components.DesktopImageCache
import com.spoopify.music.desktop.ui.components.LocalDesktopImageEnv
import com.spoopify.music.desktop.ui.components.NowPlayingEqualizerBars
import com.spoopify.music.desktop.ui.components.formatTimeMs
import com.spoopify.music.desktop.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.domain.model.PlaybackUiState
import com.spoopify.music.domain.model.RepeatMode
import com.spoopify.music.domain.model.Track
import com.spoopify.music.lyrics.LyricsUiState
import java.util.Locale

@Composable
fun DesktopBottomPlayerBar(
    playbackState: PlaybackUiState,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onOpenFullPlayer: () -> Unit,
    onOpenLyrics: () -> Unit,
    onOpenQueue: () -> Unit,
    onShareTrack: (Track) -> Unit,
    onClearError: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val track = playbackState.currentTrack
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableStateOf(0f) }

    val durMs = playbackState.durationMs.takeIf { it > 0L } ?: track?.durationMs ?: 0L
    val liveFrac = if (durMs > 0L) (playbackState.positionMs.toFloat() / durMs).coerceIn(0f, 1f) else 0f
    val shownFrac = if (isScrubbing) scrubFraction else liveFrac
    val shownPosMs = if (isScrubbing && durMs > 0L) (scrubFraction * durMs).toLong() else playbackState.positionMs

    Surface(
        color = palette.miniPlayerBg,
        border = BorderStroke(1.dp, palette.miniPlayerBorder),
        modifier = Modifier.fillMaxWidth().height(92.dp)
    ) {
        Column(Modifier.fillMaxSize()) {
            if (playbackState.errorMessage != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().background(palette.danger.copy(alpha = 0.9f)).padding(horizontal = 16.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(playbackState.errorMessage!!, style = MaterialTheme.typography.labelSmall, color = palette.onDanger, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Dismiss", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = palette.onDanger, modifier = Modifier.clickable(onClick = onClearError))
                }
            }

            Row(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left: Track Info
                Row(
                    modifier = Modifier.weight(0.28f).clickable(enabled = track != null, onClick = onOpenFullPlayer).pointerHoverIcon(PointerIcon.Hand),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ArtworkImage(track?.artworkPath, size = 56.dp, cornerRadius = 8.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(track?.title ?: "Nothing playing", style = MaterialTheme.typography.titleMedium, color = palette.onMiniPlayer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            track?.let {
                                val st = playbackState.streamStatusMessage?.takeIf { playbackState.isBuffering }
                                st ?: it.artist
                            } ?: "Pick a song to start listening",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.onMiniPlayerSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (track != null) {
                        IconButton(onClick = { onToggleFavorite(track) }) {
                            Icon(
                                if (track.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                "Favorite",
                                tint = if (track.isFavorite) palette.miniPlayerAccent else palette.onMiniPlayerSecondary,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        IconButton(onClick = { onShareTrack(track) }) {
                            Icon(Icons.Default.Share, "Share", tint = palette.onMiniPlayerSecondary, modifier = Modifier.size(18.dp))
                        }
                    }
                }

                // Center: Transport + Interactive Seek Bar
                Column(
                    modifier = Modifier.weight(0.46f).padding(horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        IconButton(onClick = onToggleShuffle, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Shuffle, "Shuffle", tint = if (playbackState.shuffleEnabled) palette.miniPlayerAccent else palette.onMiniPlayerSecondary, modifier = Modifier.size(18.dp))
                        }
                        IconButton(enabled = track != null, onClick = onSkipPrevious, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.SkipPrevious, "Previous", tint = palette.onMiniPlayer, modifier = Modifier.size(24.dp))
                        }
                        Surface(
                            shape = CircleShape,
                            color = palette.onMiniPlayer,
                            modifier = Modifier
                                .size(38.dp)
                                .clickable(enabled = track != null, onClick = onTogglePlayPause)
                                .pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                when {
                                    playbackState.isBuffering && !playbackState.isPlaying -> {
                                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.miniPlayerBg)
                                    }
                                    playbackState.isPlaying -> Icon(Icons.Default.Pause, "Pause", tint = palette.miniPlayerBg, modifier = Modifier.size(22.dp))
                                    else -> Icon(Icons.Default.PlayArrow, "Play", tint = palette.miniPlayerBg, modifier = Modifier.size(22.dp))
                                }
                            }
                        }
                        IconButton(enabled = track != null, onClick = onSkipNext, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.SkipNext, "Next", tint = palette.onMiniPlayer, modifier = Modifier.size(24.dp))
                        }
                        IconButton(onClick = onCycleRepeat, modifier = Modifier.size(32.dp)) {
                            Icon(
                                if (playbackState.repeatMode == RepeatMode.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                                "Repeat",
                                tint = if (playbackState.repeatMode != RepeatMode.OFF) palette.miniPlayerAccent else palette.onMiniPlayerSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(formatTimeMs(shownPosMs), style = MaterialTheme.typography.labelSmall, color = palette.onMiniPlayerSecondary, modifier = Modifier.width(40.dp))
                        Slider(
                            value = shownFrac,
                            enabled = track != null && durMs > 0L,
                            onValueChange = { f -> isScrubbing = true; scrubFraction = f },
                            onValueChangeFinished = {
                                if (durMs > 0L) onSeekTo((scrubFraction * durMs).toLong())
                                isScrubbing = false
                            },
                            modifier = Modifier.weight(1f).height(22.dp),
                            colors = SliderDefaults.colors(
                                thumbColor = palette.onMiniPlayer,
                                activeTrackColor = palette.miniPlayerAccent,
                                inactiveTrackColor = palette.miniPlayerTrack
                            )
                        )
                        Text(formatTimeMs(durMs), style = MaterialTheme.typography.labelSmall, color = palette.onMiniPlayerSecondary, modifier = Modifier.width(40.dp), textAlign = TextAlign.End)
                    }
                }

                // Right: Speed, Lyrics, Queue, Full Player
                Row(
                    modifier = Modifier.weight(0.26f),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (kotlin.math.abs(playbackState.playbackSpeed - 1.0f) >= 0.02f) {
                        Text(String.format(Locale.US, "%.2fx", playbackState.playbackSpeed), style = MaterialTheme.typography.labelMedium, color = palette.miniPlayerAccent)
                        Spacer(Modifier.width(6.dp))
                    }
                    IconButton(enabled = track != null, onClick = onOpenLyrics) {
                        Icon(Icons.Default.Lyrics, "Lyrics", tint = palette.onMiniPlayerSecondary)
                    }
                    IconButton(onClick = onOpenQueue) {
                        Icon(Icons.Default.QueueMusic, "Queue", tint = palette.onMiniPlayerSecondary)
                    }
                    IconButton(enabled = track != null, onClick = onOpenFullPlayer) {
                        Icon(Icons.Default.OpenInFull, "Expand player", tint = palette.onMiniPlayer)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DesktopFullPlayerOverlay(
    playbackState: PlaybackUiState,
    lyricsState: LyricsUiState,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onTapLyricLine: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSetSpeed: (Float) -> Unit,
    onSleepTimer: (Int?) -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onStartRadio: (Track) -> Unit,
    onShareTrack: (Track) -> Unit,
    onOpenQueue: () -> Unit,
    onOpenTrackActions: (Track) -> Unit,
    onLyricsVisibleChanged: (Boolean) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val track = playbackState.currentTrack ?: return
    val imgEnv = LocalDesktopImageEnv.current
    var dynamicTint by remember { mutableStateOf<Color?>(null) }
    var showSleepMenu by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onLyricsVisibleChanged(true)
        onDispose { onLyricsVisibleChanged(false) }
    }

    LaunchedEffect(track.artworkPath, palette.isDark) {
        dynamicTint = DesktopImageCache.extractPlayerAccent(track.artworkPath, palette.isDark, imgEnv)
    }

    val bgTop = dynamicTint ?: palette.headerGlow
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(bgTop, palette.bgMain, palette.bgMain)))
            .padding(28.dp)
    ) {
        Column(Modifier.fillMaxSize()) {
            // Top bar
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss) { Icon(Icons.Default.ExpandMore, "Close", tint = palette.textPrimary, modifier = Modifier.size(30.dp)) }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("PLAYING FROM", style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                    Text(playbackState.sourceLabel, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                }
                IconButton(onClick = { onOpenTrackActions(track) }) { Icon(Icons.Default.MoreHoriz, "More", tint = palette.textPrimary) }
            }

            Spacer(Modifier.height(16.dp))

            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                // Left column: Artwork & Controls
                Column(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    ArtworkImage(track.artworkPath, size = 300.dp, cornerRadius = 16.dp)
                    Spacer(Modifier.height(22.dp))
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(track.title, style = MaterialTheme.typography.headlineMedium, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${track.artist} • ${track.album}", style = MaterialTheme.typography.bodyLarge, color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { onToggleFavorite(track) }) {
                            Icon(if (track.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder, null, tint = if (track.isFavorite) palette.accentBright else palette.textSecondary)
                        }
                        IconButton(onClick = { onStartRadio(track) }) { Icon(Icons.Default.Radio, "Song Radio", tint = palette.textSecondary) }
                        IconButton(onClick = { onShareTrack(track) }) { Icon(Icons.Default.Share, "Share", tint = palette.textSecondary) }
                    }

                    Spacer(Modifier.height(12.dp))
                    val dur = playbackState.durationMs.takeIf { it > 0L } ?: track.durationMs
                    Slider(
                        value = if (dur > 0L) (playbackState.positionMs.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                        enabled = dur > 0L,
                        onValueChange = { f -> onSeekTo((f * dur).toLong()) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        colors = SliderDefaults.colors(thumbColor = palette.textPrimary, activeTrackColor = palette.accentBright, inactiveTrackColor = palette.progressTrack)
                    )
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(formatTimeMs(playbackState.positionMs), style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
                        Text(formatTimeMs(dur), style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
                    }

                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        IconButton(onClick = onToggleShuffle) {
                            Icon(Icons.Default.Shuffle, null, tint = if (playbackState.shuffleEnabled) palette.accentBright else palette.textSecondary)
                        }
                        IconButton(onClick = onSkipPrevious) { Icon(Icons.Default.SkipPrevious, null, tint = palette.textPrimary, modifier = Modifier.size(34.dp)) }
                        Surface(
                            shape = CircleShape,
                            color = palette.playButtonBg,
                            modifier = Modifier.size(62.dp).clickable(onClick = onTogglePlayPause).pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(if (playbackState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, null, tint = palette.onPlayButton, modifier = Modifier.size(34.dp))
                            }
                        }
                        IconButton(onClick = onSkipNext) { Icon(Icons.Default.SkipNext, null, tint = palette.textPrimary, modifier = Modifier.size(34.dp)) }
                        IconButton(onClick = onCycleRepeat) {
                            Icon(
                                if (playbackState.repeatMode == RepeatMode.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                                null,
                                tint = if (playbackState.repeatMode != RepeatMode.OFF) palette.accentBright else palette.textSecondary
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0.75f, 1.0f, 1.25f, 1.5f).forEach { spd ->
                            FilterChip(
                                selected = kotlin.math.abs(playbackState.playbackSpeed - spd) < 0.02f,
                                onClick = { onSetSpeed(spd) },
                                label = { Text("${spd}x") },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = palette.accent, selectedLabelColor = palette.onAccent)
                            )
                        }
                        OutlinedButton(onClick = { showSleepMenu = true }) {
                            Icon(Icons.Default.Timer, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(playbackState.sleepTimerRemainingMs?.let { "${it / 60000}m" } ?: "Sleep")
                        }
                        OutlinedButton(onClick = onOpenQueue) {
                            Icon(Icons.Default.QueueMusic, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Queue")
                        }
                    }
                }

                // Right column: Live Inline Synced Lyrics
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = palette.bgSecondary.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, palette.border.copy(alpha = 0.5f)),
                    modifier = Modifier.weight(0.95f).fillMaxHeight()
                ) {
                    SyncedLyricsPanel(
                        lyricsState = lyricsState,
                        positionMs = playbackState.positionMs,
                        onTapLine = onTapLyricLine,
                        onAdjustOffset = {},
                        onResetOffset = {},
                        onRetry = {},
                        compact = true
                    )
                }
            }
        }
    }

    if (showSleepMenu) {
        AlertDialog(
            onDismissRequest = { showSleepMenu = false },
            title = { Text("Sleep Timer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(null to "Off", 15 to "15 minutes", 30 to "30 minutes", 45 to "45 minutes", 60 to "60 minutes").forEach { (mins, label) ->
                        OutlinedButton(onClick = { onSleepTimer(mins); showSleepMenu = false }, modifier = Modifier.fillMaxWidth()) {
                            Text(label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSleepMenu = false }) { Text("Close") } }
        )
    }
}

@Composable
fun DesktopLyricsOverlay(
    playbackState: PlaybackUiState,
    lyricsState: LyricsUiState,
    onDismiss: () -> Unit,
    onTapLine: (Long) -> Unit,
    onAdjustOffset: (Long) -> Unit,
    onResetOffset: () -> Unit,
    onRetry: () -> Unit,
    onLyricsVisibleChanged: (Boolean) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    DisposableEffect(Unit) {
        onLyricsVisibleChanged(true)
        onDispose { onLyricsVisibleChanged(false) }
    }
    Column(Modifier.fillMaxSize().background(palette.bgMain).padding(24.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Synced Lyrics", style = MaterialTheme.typography.headlineMedium, color = palette.textPrimary)
                playbackState.currentTrack?.let { Text("${it.title} — ${it.artist}", color = palette.textSecondary) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { onAdjustOffset(-250L) }) { Text("-0.25s") }
                OutlinedButton(onClick = onResetOffset) { Text("Reset Sync") }
                OutlinedButton(onClick = { onAdjustOffset(250L) }) { Text("+0.25s") }
                IconButton(onClick = onRetry) { Icon(Icons.Default.Refresh, "Retry", tint = palette.textPrimary) }
                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close", tint = palette.textPrimary) }
            }
        }
        Spacer(Modifier.height(14.dp))
        Surface(shape = RoundedCornerShape(16.dp), color = palette.bgSecondary, border = BorderStroke(1.dp, palette.border), modifier = Modifier.fillMaxSize()) {
            SyncedLyricsPanel(
                lyricsState = lyricsState,
                positionMs = playbackState.positionMs,
                onTapLine = onTapLine,
                onAdjustOffset = onAdjustOffset,
                onResetOffset = onResetOffset,
                onRetry = onRetry,
                compact = false
            )
        }
    }
}

@Composable
private fun SyncedLyricsPanel(
    lyricsState: LyricsUiState,
    positionMs: Long,
    onTapLine: (Long) -> Unit,
    onAdjustOffset: (Long) -> Unit,
    onResetOffset: () -> Unit,
    onRetry: () -> Unit,
    compact: Boolean
) {
    val palette = LocalSpoopifyPalette.current
    val listState = rememberLazyListState()

    when (lyricsState) {
        LyricsUiState.Empty, is LyricsUiState.Loading -> {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                if (lyricsState is LyricsUiState.Loading) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(color = palette.accentBright)
                        Text("Searching LRCLIB & sidecar lyrics...", color = palette.textSecondary)
                    }
                } else {
                    Text("No active track", color = palette.textSecondary)
                }
            }
        }
        is LyricsUiState.Unavailable, is LyricsUiState.Error -> {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        when (lyricsState) {
                            is LyricsUiState.Error -> lyricsState.userMessage
                            is LyricsUiState.Unavailable -> lyricsState.reason
                            else -> "Lyrics not found for this song."
                        },
                        color = palette.textSecondary
                    )
                    if (!compact) {
                        OutlinedButton(onClick = onRetry) { Text("Retry Lookup") }
                    }
                }
            }
        }
        is LyricsUiState.Ready -> {
            val doc = lyricsState.document
            val effectivePos = (positionMs + lyricsState.effectiveOffsetMs).coerceAtLeast(0L)
            if (doc.isSynced) {
                val activeIdx = remember(doc, effectivePos) {
                    var found = -1
                    doc.syncedLines.forEachIndexed { idx, line ->
                        if (line.timeMs <= effectivePos + 120L) found = idx
                    }
                    found
                }
                LaunchedEffect(activeIdx) {
                    if (activeIdx >= 0) {
                        runCatching { listState.animateScrollToItem(activeIdx.coerceAtLeast(0), scrollOffset = -120) }
                    }
                }
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(doc.syncedLines) { idx, line ->
                        val isActive = idx == activeIdx
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isActive) palette.lyricsActiveBg else Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onTapLine(line.timeMs) }
                                .pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Text(
                                text = line.text.ifBlank { "♪" },
                                fontSize = if (compact) 18.sp else 24.sp,
                                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                                color = if (isActive) palette.lyricsActiveLine else palette.lyricsInactiveLine,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                    val plain = doc.plainLines
                    itemsIndexed(plain) { _, lineText ->
                        Text(lineText, fontSize = if (compact) 16.sp else 20.sp, color = palette.textPrimary)
                    }
                }
            }
        }
    }
}

@Composable
fun DesktopQueueOverlay(
    queue: List<Track>,
    currentIndex: Int,
    sourceLabel: String,
    isPlaying: Boolean,
    onDismiss: () -> Unit,
    onJumpTo: (Int) -> Unit,
    onMoveItem: (Int, Int) -> Unit,
    onRemoveItem: (Int) -> Unit,
    onClearQueue: () -> Unit,
    onSaveQueueAsPlaylist: (String) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var showSaveDialog by remember { mutableStateOf(false) }
    var plName by remember { mutableStateOf("Queue Mix") }

    Column(Modifier.fillMaxSize().background(palette.bgMain).padding(24.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Queue", style = MaterialTheme.typography.headlineMedium, color = palette.textPrimary)
                Text("${queue.size} tracks • From $sourceLabel", color = palette.textSecondary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (queue.isNotEmpty()) {
                    OutlinedButton(onClick = { showSaveDialog = true }) {
                        Icon(Icons.Default.PlaylistAdd, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Save as Playlist")
                    }
                    OutlinedButton(onClick = onClearQueue) { Text("Clear", color = palette.danger) }
                }
                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close", tint = palette.textPrimary) }
            }
        }
        Spacer(Modifier.height(12.dp))
        Divider(color = palette.divider)
        Spacer(Modifier.height(12.dp))
        if (queue.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Queue is empty.", color = palette.textSecondary)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(queue, key = { idx, tr -> "${tr.id}_q_$idx" }) { idx, tr ->
                    val isCur = idx == currentIndex
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (isCur) palette.accentSubtle else palette.cardBg,
                        border = BorderStroke(1.dp, if (isCur) palette.accent else palette.border),
                        modifier = Modifier.fillMaxWidth().clickable { onJumpTo(idx) }
                    ) {
                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(28.dp)) {
                                if (isCur) NowPlayingEqualizerBars(isPlaying = isPlaying, color = palette.accentBright)
                                else Text("${idx + 1}", style = MaterialTheme.typography.labelMedium, color = palette.textMuted)
                            }
                            ArtworkImage(tr.artworkPath, size = 42.dp, cornerRadius = 6.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(tr.title, style = MaterialTheme.typography.titleMedium, color = if (isCur) palette.accentBright else palette.textPrimary, maxLines = 1)
                                Text(tr.artist, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary, maxLines = 1)
                            }
                            Text(formatTimeMs(tr.durationMs), style = MaterialTheme.typography.labelMedium, color = palette.textMuted)
                            if (idx > 0) {
                                IconButton(onClick = { onMoveItem(idx, idx - 1) }) { Icon(Icons.Default.ArrowUpward, null, modifier = Modifier.size(16.dp)) }
                            }
                            if (idx < queue.lastIndex) {
                                IconButton(onClick = { onMoveItem(idx, idx + 1) }) { Icon(Icons.Default.ArrowDownward, null, modifier = Modifier.size(16.dp)) }
                            }
                            IconButton(onClick = { onRemoveItem(idx) }) { Icon(Icons.Default.Delete, null, tint = palette.danger, modifier = Modifier.size(16.dp)) }
                        }
                    }
                }
            }
        }
    }

    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text("Save Queue as Playlist") },
            text = { OutlinedTextField(plName, { plName = it }, label = { Text("Playlist Name") }, singleLine = true) },
            confirmButton = { Button(enabled = plName.isNotBlank(), onClick = { onSaveQueueAsPlaylist(plName); showSaveDialog = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { showSaveDialog = false }) { Text("Cancel") } }
        )
    }
}
