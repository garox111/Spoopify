package com.spoopify.music.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spoopify.music.domain.model.PlaybackUiState
import com.spoopify.music.domain.model.Track
import com.spoopify.music.lyrics.LyricsDocument
import com.spoopify.music.lyrics.LyricsSynchronizer
import com.spoopify.music.lyrics.LyricsUiState
import com.spoopify.music.ui.components.ArtworkImage
import com.spoopify.music.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.ui.theme.rememberDynamicArtworkColor
import kotlinx.coroutines.delay

@Composable
fun LyricsScreen(
    playbackState: PlaybackUiState,
    lyricsState: LyricsUiState,
    onClose: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onTapLyricLine: (Long) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onRetryLyrics: () -> Unit,
    onAdjustOffset: (Long) -> Unit,
    onResetOffset: () -> Unit,
    modifier: Modifier = Modifier
) {
    val track = playbackState.currentTrack ?: return
    val palette = LocalSpoopifyPalette.current

    val rawDynamicColor = rememberDynamicArtworkColor(track.artworkPath, palette.bgElevated)
    val animatedTint by animateColorAsState(
        targetValue = if (palette.isDark) rawDynamicColor else palette.bgElevated,
        animationSpec = tween(550),
        label = "lyrics_bg_tint"
    )

    var showSyncMenu by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
    ) {
        // 1. Blurred ambient artwork + Spoopify contrast scrim (adapts cleanly for Dark & Light modes)
        if (!track.artworkPath.isNullOrBlank()) {
            ArtworkImage(
                artworkPath = track.artworkPath,
                contentDescription = null,
                shape = RoundedCornerShape(0.dp),
                iconSize = 0.dp,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(36.dp)
                    .alpha(if (palette.isDark) 0.42f else 0.16f)
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = if (palette.isDark) {
                            listOf(
                                animatedTint.copy(alpha = 0.88f),
                                palette.bgSecondary.copy(alpha = 0.90f),
                                palette.bgMain.copy(alpha = 0.97f)
                            )
                        } else {
                            listOf(
                                animatedTint.copy(alpha = 0.84f),
                                palette.bgSecondary.copy(alpha = 0.92f),
                                palette.bgMain.copy(alpha = 0.98f)
                            )
                        }
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // 2. Sticky Header (Close, Track Metadata, Mode Badge & Timing Offset Control)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "Close lyrics",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(30.dp)
                    )
                }

                Spacer(modifier = Modifier.width(4.dp))

                ArtworkImage(
                    artworkPath = track.artworkPath,
                    contentDescription = track.title,
                    modifier = Modifier.size(42.dp),
                    shape = RoundedCornerShape(8.dp),
                    iconSize = 20.dp
                )

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = track.artist,
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                }

                if (lyricsState is LyricsUiState.Ready && lyricsState.document.isSynced) {
                    Box {
                        IconButton(onClick = { showSyncMenu = true }) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = "Adjust lyric timing offset",
                                tint = if (lyricsState.userOffsetMs != 0L) palette.accent else palette.textSecondary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = showSyncMenu,
                            onDismissRequest = { showSyncMenu = false }
                        ) {
                            val offsetSec = lyricsState.userOffsetMs / 1000.0
                            val formatted = String.format("%+.1fs", offsetSec)
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "Timing offset: $formatted",
                                        fontWeight = FontWeight.Bold,
                                        color = palette.accent
                                    )
                                },
                                onClick = { },
                                enabled = false
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Earlier  -0.5s") },
                                onClick = { onAdjustOffset(500L) }
                            )
                            DropdownMenuItem(
                                text = { Text("Earlier  -0.2s") },
                                onClick = { onAdjustOffset(200L) }
                            )
                            DropdownMenuItem(
                                text = { Text("Later    +0.2s") },
                                onClick = { onAdjustOffset(-200L) }
                            )
                            DropdownMenuItem(
                                text = { Text("Later    +0.5s") },
                                onClick = { onAdjustOffset(-500L) }
                            )
                            if (lyricsState.userOffsetMs != 0L) {
                                DropdownMenuItem(
                                    text = { Text("Reset offset (0.0s)") },
                                    onClick = {
                                        onResetOffset()
                                        showSyncMenu = false
                                    }
                                )
                            }
                        }
                    }
                } else if (lyricsState is LyricsUiState.Error || lyricsState is LyricsUiState.Unavailable) {
                    IconButton(onClick = onRetryLyrics) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Retry loading lyrics",
                            tint = palette.textSecondary
                        )
                    }
                }
            }

            // 3. Main Lyrics Body (Synced / Plain Fallback / Loading / Empty & Error States)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                when (lyricsState) {
                    is LyricsUiState.Empty,
                    is LyricsUiState.Loading -> {
                        LyricsLoadingPlaceholder(trackTitle = track.title)
                    }

                    is LyricsUiState.Ready -> {
                        val doc = lyricsState.document
                        if (doc.isSynced) {
                            SyncedLyricsContent(
                                doc = doc,
                                positionMs = playbackState.positionMs,
                                effectiveOffsetMs = lyricsState.effectiveOffsetMs,
                                onTapLine = onTapLyricLine
                            )
                        } else {
                            PlainLyricsContent(doc = doc)
                        }
                    }

                    is LyricsUiState.Unavailable -> {
                        LyricsStatusMessageView(
                            isOffline = false,
                            isInstrumental = lyricsState.isInstrumental,
                            title = if (lyricsState.isInstrumental) "Instrumental track" else "No lyrics available",
                            subtitle = lyricsState.reason,
                            showRetry = !lyricsState.isInstrumental,
                            onRetry = onRetryLyrics
                        )
                    }

                    is LyricsUiState.Error -> {
                        LyricsStatusMessageView(
                            isOffline = lyricsState.isOffline,
                            isInstrumental = false,
                            title = if (lyricsState.isOffline) "You're offline" else "Couldn't load lyrics",
                            subtitle = lyricsState.userMessage,
                            showRetry = true,
                            onRetry = onRetryLyrics
                        )
                    }
                }
            }

            // 4. Compact Bottom Player Controls
            LyricsBottomPlayerControls(
                state = playbackState,
                track = track,
                onTogglePlayPause = onTogglePlayPause,
                onSeekTo = onSeekTo,
                onPrevious = onPrevious,
                onNext = onNext,
                onToggleFavorite = onToggleFavorite
            )
        }
    }
}

@Composable
private fun SyncedLyricsContent(
    doc: LyricsDocument,
    positionMs: Long,
    effectiveOffsetMs: Long,
    onTapLine: (Long) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val listState = rememberLazyListState()
    val density = LocalDensity.current

    val activeLineIndex by remember(doc.cacheKey, doc.syncedLines, positionMs, effectiveOffsetMs) {
        derivedStateOf {
            LyricsSynchronizer.findActiveLineIndex(
                lines = doc.syncedLines,
                positionMs = positionMs,
                offsetMs = effectiveOffsetMs
            )
        }
    }

    var userDetachedScroll by remember(doc.cacheKey) { mutableStateOf(false) }

    LaunchedEffect(listState.isScrollInProgress, doc.cacheKey) {
        if (listState.isScrollInProgress) {
            userDetachedScroll = true
        } else if (userDetachedScroll) {
            delay(3200L)
            userDetachedScroll = false
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val focalOffsetPx = with(density) { (maxHeight * 0.30f).toPx().toInt() }

        LaunchedEffect(activeLineIndex, userDetachedScroll, doc.cacheKey) {
            if (!userDetachedScroll) {
                val targetIndex = if (activeLineIndex >= 0) activeLineIndex else 0
                val scrollOffset = if (activeLineIndex >= 0) -focalOffsetPx else 0
                listState.animateScrollToItem(
                    index = targetIndex,
                    scrollOffset = scrollOffset
                )
            }
        }

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 48.dp, bottom = 140.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.08f to Color.Black,
                            0.90f to Color.Black,
                            1f to Color.Transparent
                        ),
                        blendMode = BlendMode.DstIn
                    )
                }
        ) {
            itemsIndexed(
                items = doc.syncedLines,
                key = { index, line -> "${doc.cacheKey}_${index}_${line.timeMs}" }
            ) { index, line ->
                val isActive = (index == activeLineIndex)
                val isPassed = activeLineIndex >= 0 && index < activeLineIndex

                val targetAlpha = when {
                    isActive -> 1f
                    isPassed -> 0.40f
                    else -> 0.68f
                }
                val animAlpha by animateFloatAsState(
                    targetValue = targetAlpha,
                    animationSpec = tween(220),
                    label = "lyric_line_alpha"
                )
                val animScale by animateFloatAsState(
                    targetValue = if (isActive) 1.02f else 1.0f,
                    animationSpec = tween(220),
                    label = "lyric_line_scale"
                )
                val lineColor by animateColorAsState(
                    targetValue = when {
                        isActive -> palette.lyricsActiveLine
                        else -> palette.lyricsInactiveLine
                    },
                    animationSpec = tween(220),
                    label = "lyric_line_color"
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (isActive) palette.lyricsActiveBg else Color.Transparent
                        )
                        .clickable {
                            userDetachedScroll = false
                            onTapLine(line.timeMs)
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = line.text,
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontSize = if (isActive) 24.sp else 21.sp,
                            lineHeight = if (isActive) 33.sp else 29.sp,
                            fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.SemiBold,
                            letterSpacing = (-0.2).sp
                        ),
                        color = lineColor,
                        modifier = Modifier
                            .graphicsLayer {
                                alpha = animAlpha
                                scaleX = animScale
                                scaleY = animScale
                            }
                    )
                }
            }

            if (doc.sourceProvider.isNotBlank()) {
                item(key = "${doc.cacheKey}_provider_footer") {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Lyrics provided by ${doc.sourceProvider}",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textMuted,
                        modifier = Modifier.padding(horizontal = 10.dp)
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = userDetachedScroll && activeLineIndex >= 0,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp)
        ) {
            Surface(
                onClick = { userDetachedScroll = false },
                shape = RoundedCornerShape(50),
                color = palette.bgElevated.copy(alpha = 0.94f),
                shadowElevation = 6.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CenterFocusStrong,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Sync to current line",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = palette.textPrimary
                    )
                }
            }
        }
    }
}

@Composable
private fun PlainLyricsContent(doc: LyricsDocument) {
    val palette = LocalSpoopifyPalette.current
    LazyColumn(
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.05f to Color.Black,
                        0.93f to Color.Black,
                        1f to Color.Transparent
                    ),
                    blendMode = BlendMode.DstIn
                )
            }
    ) {
        item(key = "${doc.cacheKey}_plain_banner") {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = palette.bgElevated.copy(alpha = 0.55f),
                modifier = Modifier.padding(bottom = 6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = palette.textSecondary,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Unsynchronized lyrics — tap play/seek below anytime",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary
                    )
                }
            }
        }

        itemsIndexed(
            items = doc.plainLines,
            key = { index, _ -> "${doc.cacheKey}_plain_$index" }
        ) { _, line ->
            if (line.isBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
            } else {
                Text(
                    text = line,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 19.sp,
                        lineHeight = 29.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = palette.textPrimary.copy(alpha = 0.92f)
                )
            }
        }

        if (doc.sourceProvider.isNotBlank()) {
            item(key = "${doc.cacheKey}_plain_footer") {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Lyrics provided by ${doc.sourceProvider}",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textMuted
                )
            }
        }
    }
}

@Composable
private fun LyricsLoadingPlaceholder(trackTitle: String) {
    val palette = LocalSpoopifyPalette.current
    val transition = rememberInfiniteTransition(label = "lyrics_shimmer")
    val pulseAlpha by transition.animateFloat(
        initialValue = 0.14f,
        targetValue = 0.34f,
        animationSpec = infiniteRepeatable(
            animation = tween(750),
            repeatMode = RepeatMode.Reverse
        ),
        label = "lyrics_shimmer_alpha"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 26.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Text(
            text = "Finding lyrics for $trackTitle...",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        val widths = listOf(0.82f, 0.64f, 0.90f, 0.72f, 0.56f, 0.85f, 0.68f)
        widths.forEach { w ->
            Box(
                modifier = Modifier
                    .fillMaxWidth(w)
                    .height(26.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.textPrimary.copy(alpha = pulseAlpha))
            )
        }
    }
}

@Composable
private fun LyricsStatusMessageView(
    isOffline: Boolean,
    isInstrumental: Boolean,
    title: String,
    subtitle: String,
    showRetry: Boolean,
    onRetry: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = palette.bgElevated.copy(alpha = 0.72f),
                modifier = Modifier.size(64.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = when {
                            isOffline -> Icons.Rounded.WifiOff
                            isInstrumental -> Icons.Rounded.MusicNote
                            else -> Icons.Rounded.Lyrics
                        },
                        contentDescription = null,
                        tint = if (isInstrumental) palette.accent else palette.textSecondary,
                        modifier = Modifier.size(30.dp)
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = palette.textPrimary,
                textAlign = TextAlign.Center
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                textAlign = TextAlign.Center
            )
            if (showRetry) {
                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = onRetry,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent
                    ),
                    shape = RoundedCornerShape(50)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Try again", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun LyricsBottomPlayerControls(
    state: PlaybackUiState,
    track: Track,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleFavorite: (Track) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var isDragging by remember(track.id) { mutableStateOf(false) }
    var dragFraction by remember(track.id) { mutableFloatStateOf(0f) }

    val canSeek = state.durationMs > 0L
    val duration = state.durationMs.coerceAtLeast(1L)
    val maxSeekFraction = state.playableLimitMs?.let { limit ->
        if (state.durationMs > 0L) (limit.toFloat() / duration.toFloat()).coerceIn(0f, 1f) else 1f
    } ?: 1f
    val currentPos = if (isDragging) (dragFraction * duration).toLong() else state.positionMs
    val sliderValue = if (isDragging) dragFraction else (state.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp)
    ) {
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
                val targetMs = if (safeDur > 0L) (dragFraction.coerceIn(0f, 1f) * safeDur).toLong() else 0L
                isDragging = false
                if (safeDur > 0L) {
                    onSeekTo(targetMs)
                }
            },
            enabled = canSeek,
            colors = SliderDefaults.colors(
                thumbColor = palette.textPrimary,
                activeTrackColor = palette.accent,
                inactiveTrackColor = palette.divider
            ),
            modifier = Modifier.fillMaxWidth()
        )
        if (state.playableLimitMs != null && maxSeekFraction < 0.999f) {
            LinearProgressIndicator(
                progress = { maxSeekFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .padding(horizontal = 6.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = palette.accent.copy(alpha = 0.45f),
                trackColor = palette.divider.copy(alpha = 0.4f)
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
            if (state.isBuffering) {
                Text(
                    text = state.streamStatusMessage ?: "Buffering...",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = Track.formatTimeMs(state.durationMs),
                style = MaterialTheme.typography.labelSmall,
                color = palette.textSecondary
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { onToggleFavorite(track) }) {
                Icon(
                    imageVector = if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = "Favorite",
                    tint = if (track.isFavorite) palette.accent else palette.textSecondary,
                    modifier = Modifier.size(24.dp)
                )
            }

            IconButton(onClick = onPrevious, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Rounded.SkipPrevious,
                    contentDescription = "Previous",
                    tint = palette.textPrimary,
                    modifier = Modifier.size(34.dp)
                )
            }

            Box(
                modifier = Modifier
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(palette.playButtonBg)
                    .clickable(onClick = onTogglePlayPause),
                contentAlignment = Alignment.Center
            ) {
                if (state.isBuffering && !state.isPlaying) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(26.dp),
                        strokeWidth = 2.5.dp,
                        color = palette.onPlayButton
                    )
                } else {
                    AnimatedContent(targetState = state.isPlaying, label = "lyrics_play_pause") { playing ->
                        Icon(
                            imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (playing) "Pause" else "Play",
                            tint = palette.onPlayButton,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                }
            }

            IconButton(onClick = onNext, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = "Next",
                    tint = palette.textPrimary,
                    modifier = Modifier.size(34.dp)
                )
            }

            // Balance right spacing symmetrically opposite the favorite button
            Spacer(modifier = Modifier.size(48.dp))
        }
    }
}
