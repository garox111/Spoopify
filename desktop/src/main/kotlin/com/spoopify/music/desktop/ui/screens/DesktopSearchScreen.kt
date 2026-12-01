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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.spoopify.music.desktop.ui.components.ArtworkImage
import com.spoopify.music.desktop.ui.components.DesktopTrackRow
import com.spoopify.music.desktop.ui.components.formatTimeMs
import com.spoopify.music.desktop.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.domain.model.ActiveDownloadInfo
import com.spoopify.music.domain.model.OnlineSearchEngine
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.SpotifyLinkMetadata
import com.spoopify.music.domain.model.Track

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DesktopSearchScreen(
    searchQuery: String,
    onlineEngine: OnlineSearchEngine,
    onlineResults: List<OnlineSearchResult>,
    isSearchingOnline: Boolean,
    onlineSearchError: String?,
    onlineSearchStatus: String?,
    searchHistory: List<String>,
    allTracks: List<Track>,
    currentTrackId: String?,
    isPlaying: Boolean,
    activeDownloads: Map<String, ActiveDownloadInfo>,
    spotifyPreview: SpotifyLinkMetadata?,
    spotifyPreviewError: String?,
    isLookingUpLink: Boolean,
    onQueryChange: (String) -> Unit,
    onSelectEngine: (OnlineSearchEngine) -> Unit,
    onSearchOnline: (String) -> Unit,
    onClearOnlineResults: () -> Unit,
    onRemoveHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    onPlayLocalTrack: (Track, List<Track>, String) -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onLocalTrackMoreClick: (Track) -> Unit,
    onPlayOnlineResult: (OnlineSearchResult) -> Unit,
    onDownloadOnlineResult: (OnlineSearchResult) -> Unit,
    onOnlineMoreClick: (OnlineSearchResult) -> Unit,
    onCancelDownload: (String) -> Unit,
    onLookupSpotifyLink: (String) -> Unit,
    onClearSpotifyPreview: () -> Unit,
    onOpenDeepLink: (String) -> Unit,
    isSpotifyUrl: (String) -> Boolean
) {
    val palette = LocalSpoopifyPalette.current
    val trimmed = searchQuery.trim()
    val localMatches = if (trimmed.isEmpty()) emptyList() else allTracks.filter {
        it.title.contains(trimmed, true) || it.artist.contains(trimmed, true) || it.album.contains(trimmed, true)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(palette.bgMain),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Text("Search", style = MaterialTheme.typography.headlineLarge, color = palette.textPrimary)
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onQueryChange,
                    placeholder = { Text("Search tracks, artists, albums, or paste Spoopify / Spotify links...") },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onQueryChange(""); onClearOnlineResults(); onClearSpotifyPreview() }) {
                                Icon(Icons.Default.Clear, "Clear")
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown && (ev.key == Key.Enter || ev.key == Key.NumPadEnter)) {
                                if (trimmed.contains("spoopify.pages.dev", true) || trimmed.startsWith("spoopify://", true)) {
                                    onOpenDeepLink(trimmed)
                                } else if (isSpotifyUrl(trimmed)) {
                                    onLookupSpotifyLink(trimmed)
                                } else {
                                    onSearchOnline(trimmed)
                                }
                                true
                            } else false
                        }
                )
                Button(
                    enabled = trimmed.isNotEmpty(),
                    onClick = {
                        if (trimmed.contains("spoopify.pages.dev", true) || trimmed.startsWith("spoopify://", true)) {
                            onOpenDeepLink(trimmed)
                        } else if (isSpotifyUrl(trimmed)) {
                            onLookupSpotifyLink(trimmed)
                        } else {
                            onSearchOnline(trimmed)
                        }
                    },
                    modifier = Modifier.height(54.dp)
                ) {
                    Text(if (isSpotifyUrl(trimmed)) "Inspect" else "Search")
                }
            }
        }

        // Engine selector chips
        item {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OnlineSearchEngine.entries.forEach { engine ->
                    val selected = onlineEngine == engine
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectEngine(engine) },
                        label = { Text(engine.displayName) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = palette.accent,
                            selectedLabelColor = palette.onAccent
                        )
                    )
                }
            }
        }

        // Spotify link lookup preview card
        if (isLookingUpLink || spotifyPreview != null || spotifyPreviewError != null) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = palette.cardBg,
                    border = BorderStroke(1.dp, palette.accent)
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (isLookingUpLink) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), color = palette.accentBright)
                            Spacer(Modifier.width(12.dp))
                            Text("Fetching Spotify metadata...", color = palette.textPrimary)
                        } else if (spotifyPreview != null) {
                            ArtworkImage(spotifyPreview.thumbnailUrl, size = 54.dp, cornerRadius = 8.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(spotifyPreview.title, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                                Text(spotifyPreview.artist, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
                            }
                            Button(onClick = {
                                val q = "${spotifyPreview.artist} ${spotifyPreview.title}".trim()
                                onQueryChange(q)
                                onSearchOnline(q)
                            }) {
                                Text("Find Audio")
                            }
                        } else {
                            Text(spotifyPreviewError ?: "Lookup error", color = palette.danger, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        // Recent Search History
        if (trimmed.isEmpty() && searchHistory.isNotEmpty()) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Recent Searches", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClearHistory) { Text("Clear all") }
                }
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    searchHistory.forEach { term ->
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = palette.bgElevated,
                            border = BorderStroke(1.dp, palette.border),
                            modifier = Modifier.clickable { onQueryChange(term); onSearchOnline(term) }.pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.History, null, tint = palette.textSecondary, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(term, style = MaterialTheme.typography.bodyMedium, color = palette.textPrimary)
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    Icons.Default.Close,
                                    null,
                                    tint = palette.textMuted,
                                    modifier = Modifier.size(16.dp).clickable { onRemoveHistory(term) }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Local Matches
        if (localMatches.isNotEmpty()) {
            item {
                Text("In Your Library (${localMatches.size})", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
            }
            items(localMatches.take(8), key = { "loc_${it.id}" }) { tr ->
                DesktopTrackRow(
                    track = tr,
                    isCurrentTrack = tr.id == currentTrackId,
                    isPlaying = isPlaying && tr.id == currentTrackId,
                    onClick = { onPlayLocalTrack(tr, localMatches, "Search") },
                    onToggleFavorite = { onToggleFavorite(tr) },
                    onMoreClick = { onLocalTrackMoreClick(tr) }
                )
            }
        }

        // Online Status / Errors / Results
        if (isSearchingOnline) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 12.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp, color = palette.accentBright)
                    Spacer(Modifier.width(12.dp))
                    Text(onlineSearchStatus ?: "Searching online...", style = MaterialTheme.typography.bodyLarge, color = palette.textSecondary)
                }
            }
        }

        if (onlineSearchError != null && onlineResults.isEmpty()) {
            item {
                Text(onlineSearchError, style = MaterialTheme.typography.bodyLarge, color = palette.textSecondary)
            }
        }

        if (onlineResults.isNotEmpty()) {
            item {
                Text("Online Results • ${onlineEngine.displayName}", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
            }
            items(onlineResults, key = { it.id }) { res ->
                val url = res.sourcePageUrl?.takeIf { it.isNotBlank() } ?: res.streamUrl
                val dlInfo = activeDownloads.values.firstOrNull {
                    it.sourceUrl == url || (it.title.equals(res.title, true) && it.artist.equals(res.artist, true))
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = palette.cardBg.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, palette.border.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onPlayOnlineResult(res) }
                        .pointerHoverIcon(PointerIcon.Hand)
                ) {
                    Column {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ArtworkImage(res.artworkUrl, size = 48.dp, cornerRadius = 6.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(res.title, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val sub = buildString {
                                    append(res.artist)
                                    if (res.album.isNotBlank()) append(" • ").append(res.album)
                                    append(" • ").append(res.matchedSourceLabel)
                                }
                                Text(sub, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(formatTimeMs(res.durationMs), style = MaterialTheme.typography.labelMedium, color = palette.textMuted)
                            Spacer(Modifier.width(8.dp))
                            if (dlInfo != null && dlInfo.isActive) {
                                IconButton(onClick = { onCancelDownload(dlInfo.trackId) }) {
                                    Icon(Icons.Default.Close, "Cancel", tint = palette.danger)
                                }
                            } else {
                                IconButton(onClick = { onPlayOnlineResult(res) }) {
                                    Icon(Icons.Default.PlayArrow, "Play", tint = palette.accentBright)
                                }
                                IconButton(onClick = { onDownloadOnlineResult(res) }) {
                                    Icon(Icons.Default.Download, "Download", tint = palette.textSecondary)
                                }
                            }
                            IconButton(onClick = { onOnlineMoreClick(res) }) {
                                Icon(Icons.Default.MoreVert, "More", tint = palette.textSecondary)
                            }
                        }
                        if (dlInfo != null && dlInfo.isActive) {
                            LinearProgressIndicator(
                                progress = dlInfo.progress.coerceIn(0f, 1f),
                                modifier = Modifier.fillMaxWidth().height(3.dp),
                                color = palette.accentBright,
                                trackColor = palette.progressTrack
                            )
                        }
                    }
                }
            }
        }
    }
}
