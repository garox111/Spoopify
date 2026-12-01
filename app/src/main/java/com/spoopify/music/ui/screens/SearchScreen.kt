package com.spoopify.music.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.spoopify.music.domain.model.ActiveDownloadInfo
import com.spoopify.music.domain.model.AlbumSummary
import com.spoopify.music.domain.model.ArtistSummary
import com.spoopify.music.domain.model.AudioQualityProfile
import com.spoopify.music.domain.model.ImportJob
import com.spoopify.music.domain.model.ImportStatus
import com.spoopify.music.domain.model.OnlineSearchEngine
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.PipelineState
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.SpotifyLinkMetadata
import com.spoopify.music.domain.model.StreamKind
import com.spoopify.music.domain.model.Track
import com.spoopify.music.sharing.SpoopifyLinkCodec
import com.spoopify.music.ui.components.AddToPlaylistSheet
import com.spoopify.music.ui.components.ArtworkImage
import com.spoopify.music.ui.components.CompressTrackDialog
import com.spoopify.music.ui.components.EditTrackDialog
import com.spoopify.music.ui.components.OnlineAddToPlaylistSheet
import com.spoopify.music.ui.components.OnlineResultActionsBottomSheet
import com.spoopify.music.ui.components.TrackActionsBottomSheet
import com.spoopify.music.ui.components.TrackInfoDialog
import com.spoopify.music.ui.components.TrackRow
import com.spoopify.music.ui.theme.LocalSpoopifyPalette

@Composable
fun SearchScreen(
    query: String,
    onQueryChange: (String) -> Unit,
    onCommitQuery: (String) -> Unit,
    searchHistory: List<String>,
    onRemoveHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    allTracks: List<Track>,
    playlists: List<Playlist>,
    albums: List<AlbumSummary>,
    artists: List<ArtistSummary>,
    currentTrackId: String?,
    currentTrackSourceUrl: String? = null,
    isCurrentTrackBuffering: Boolean,
    isSpotifyUrl: Boolean,
    isUrlQuery: Boolean,
    isLookingUpLink: Boolean,
    spotifyPreview: SpotifyLinkMetadata?,
    spotifyPreviewError: String?,
    onLookupSpotifyLink: (String) -> Unit,
    onImportDirectUrl: (String) -> Unit,
    // Online multi-provider search props
    onlineEngine: OnlineSearchEngine,
    onSelectOnlineEngine: (OnlineSearchEngine) -> Unit,
    onlineResults: List<OnlineSearchResult>,
    isSearchingOnline: Boolean,
    onlineSearchError: String?,
    onlineSearchStatus: String? = null,
    onSearchOnline: (String) -> Unit,
    onClearOnlineResults: () -> Unit,
    onPlayOnlineResult: (OnlineSearchResult) -> Unit,
    onPlayNextOnlineResult: (OnlineSearchResult) -> Unit = {},
    onDownloadOnlineResult: (OnlineSearchResult) -> Unit,
    onQueueOnlineResult: (OnlineSearchResult) -> Unit,
    onToggleFavoriteOnlineResult: (OnlineSearchResult) -> Unit = {},
    onAddOnlineResultToPlaylist: (OnlineSearchResult, Playlist) -> Unit,
    onCreatePlaylistAndAddOnlineResult: (String, OnlineSearchResult) -> Unit = { _, _ -> },
    onShareOnlineResult: (OnlineSearchResult) -> Unit = {},
    onShareOnlineResultToFriends: ((OnlineSearchResult) -> Unit)? = null,
    activeDownloadJobs: List<ImportJob>,
    activeDownloads: Map<String, ActiveDownloadInfo> = emptyMap(),
    onCancelImportJob: (String) -> Unit,
    onCancelActiveDownload: (String) -> Unit = {},
    audioQuality: AudioQualityProfile,
    onSetAudioQuality: (AudioQualityProfile) -> Unit,
    // Local library actions
    onPlayTrack: (Track, List<Track>, String) -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddTrackToPlaylist: (Playlist, Track) -> Unit,
    onCreatePlaylistAndAdd: (String, Track) -> Unit,
    onUpdateMetadata: (String, String, String, String, String, Int) -> Unit,
    onCompressTrack: (Track, AudioQualityProfile) -> Unit,
    onDeleteTrack: (Track) -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onOpenAlbum: (AlbumSummary) -> Unit,
    onOpenArtist: (ArtistSummary) -> Unit,
    onShareTrack: (Track) -> Unit = {},
    onShareTrackToFriends: ((Track) -> Unit)? = null,
    onStartTrackRadio: ((Track) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val palette = LocalSpoopifyPalette.current
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    var onlineMode by rememberSaveable { mutableStateOf(true) }
    var showQualityDialog by remember { mutableStateOf(false) }
    var playlistTarget by remember { mutableStateOf<Track?>(null) }
    var onlinePlaylistTarget by remember { mutableStateOf<OnlineSearchResult?>(null) }
    var onlineMenuTarget by remember { mutableStateOf<OnlineSearchResult?>(null) }
    var localMenuTarget by remember { mutableStateOf<Track?>(null) }
    var editTarget by remember { mutableStateOf<Track?>(null) }
    var infoTarget by remember { mutableStateOf<Track?>(null) }
    var compressTarget by remember { mutableStateOf<Track?>(null) }

    val q = query.trim().lowercase()
    val matchingTracks = remember(allTracks, q) {
        if (q.isEmpty()) emptyList()
        else allTracks.filter {
            it.title.lowercase().contains(q) ||
                it.artist.lowercase().contains(q) ||
                it.album.lowercase().contains(q) ||
                it.genre.lowercase().contains(q)
        }
    }
    val matchingAlbums = remember(albums, q) {
        if (q.isEmpty()) emptyList()
        else albums.filter { it.name.lowercase().contains(q) || it.artist.lowercase().contains(q) }
    }
    val matchingArtists = remember(artists, q) {
        if (q.isEmpty()) emptyList()
        else artists.filter { it.name.lowercase().contains(q) }
    }
    val matchingPlaylists = remember(playlists, q) {
        if (q.isEmpty()) emptyList()
        else playlists.filter { it.name.lowercase().contains(q) }
    }

    val downloadedUrls = remember(allTracks, activeDownloads) {
        allTracks.filter { track ->
            val isActivelyDl = activeDownloads.containsKey(track.id)
            track.sourceUrl != null && track.isLocalAudioReady(isActivelyDl)
        }.mapNotNull { it.sourceUrl }.toSet()
    }
    val runningJobs = remember(activeDownloadJobs) {
        activeDownloadJobs.filter { it.status == ImportStatus.RUNNING || it.status == ImportStatus.PENDING }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.bgMain)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Search",
                style = MaterialTheme.typography.headlineMedium,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = { showQualityDialog = true },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (audioQuality.isLowBitrate) "${audioQuality.bitrateBps / 1000} kbps" else "Original",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (audioQuality.isLowBitrate) palette.accent else palette.textSecondary
                )
            }
        }

        // Mode switcher: Online Search primary, My Library second
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = onlineMode,
                onClick = { onlineMode = true },
                label = { Text("Online Search") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = palette.accent,
                    selectedLabelColor = palette.onAccent,
                    containerColor = palette.bgElevated,
                    labelColor = palette.textPrimary
                ),
                border = null
            )
            FilterChip(
                selected = !onlineMode,
                onClick = { onlineMode = false },
                label = { Text("My Library") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = palette.accent,
                    selectedLabelColor = palette.onAccent,
                    containerColor = palette.bgElevated,
                    labelColor = palette.textPrimary
                ),
                border = null
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = {
                    val hint = if (!onlineMode) {
                        "Songs, artists, albums, or audio URL"
                    } else {
                        "Search songs, artists, or paste a link"
                    }
                    Text(
                        hint,
                        color = palette.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(Icons.Rounded.Search, contentDescription = null, tint = palette.textSecondary)
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Rounded.Clear, contentDescription = "Clear", tint = palette.textSecondary)
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        focusManager.clearFocus()
                        if (onlineMode) {
                            onSearchOnline(query)
                        } else {
                            onCommitQuery(query)
                        }
                    }
                ),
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
                modifier = Modifier.weight(1f)
            )
            if (onlineMode) {
                Spacer(modifier = Modifier.width(6.dp))
                IconButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clipText = clipboard.primaryClip
                            ?.takeIf { it.itemCount > 0 }
                            ?.getItemAt(0)
                            ?.coerceToText(context)
                            ?.toString()
                            ?.replace("\"", "")?.trim().orEmpty()
                        if (clipText.isNotEmpty()) {
                            onQueryChange(clipText)
                        }
                    },
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.bgElevated)
                ) {
                    Icon(Icons.Rounded.ContentPaste, contentDescription = "Paste", tint = palette.textPrimary, modifier = Modifier.size(20.dp))
                }
                Spacer(modifier = Modifier.width(6.dp))
                Button(
                    onClick = {
                        focusManager.clearFocus()
                        onSearchOnline(query)
                    },
                    enabled = query.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp)
                ) {
                    Text("Search", fontWeight = FontWeight.Bold)
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Show download progress ONLY when user manually downloads via the Download button
        val manualDownloadBanner = activeDownloads.values.firstOrNull { it.isActive && it.isManualDownload }
        if (manualDownloadBanner != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(8.dp),
                color = palette.bgElevated
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "${manualDownloadBanner.title}: ${manualDownloadBanner.statusMessage}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { onCancelActiveDownload(manualDownloadBanner.trackId) },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Rounded.Cancel, contentDescription = "Cancel", tint = palette.danger, modifier = Modifier.size(18.dp))
                        }
                    }
                    LinearProgressIndicator(
                        progress = { manualDownloadBanner.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(3.dp),
                        color = palette.accent,
                        trackColor = palette.divider
                    )
                }
            }
        } else runningJobs.firstOrNull()?.let { job ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(8.dp),
                color = palette.bgElevated
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "${job.title}: ${job.statusMessage}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { onCancelImportJob(job.id) }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Rounded.Cancel, contentDescription = "Cancel", tint = palette.danger, modifier = Modifier.size(18.dp))
                        }
                    }
                    LinearProgressIndicator(
                        progress = { job.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(3.dp),
                        color = palette.accent,
                        trackColor = palette.divider
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 110.dp)
        ) {
            // Optional modular URL / Spotify metadata action
            if (isUrlQuery) {
                item {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        shape = RoundedCornerShape(10.dp),
                        color = palette.bgElevated
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Link, contentDescription = null, tint = palette.accent)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (isSpotifyUrl) "Music Link Detected" else "Audio Link Detected",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = palette.textPrimary
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            if (isSpotifyUrl) {
                                Text(
                                    text = "Tap Search & Play to find and play this song.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Button(
                                    onClick = {
                                        onlineMode = true
                                        onSearchOnline(query)
                                    },
                                    enabled = !isSearchingOnline,
                                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent)
                                ) {
                                    Text("Search & Play", fontWeight = FontWeight.Bold)
                                }
                            } else {
                                Text(
                                    text = "Download & import at ${audioQuality.displayName}.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Button(
                                    onClick = { onImportDirectUrl(query) },
                                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent)
                                ) {
                                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Import Audio URL")
                                }
                            }
                        }
                    }
                }
            }

            if (onlineMode) {
                if (isSearchingOnline) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(32.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(color = palette.accent, modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = "Searching...",
                                color = palette.textSecondary
                            )
                        }
                    }
                } else if (onlineSearchError != null && onlineResults.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(onlineSearchError, style = MaterialTheme.typography.bodyLarge, color = palette.textSecondary)
                        }
                    }
                } else if (onlineResults.isEmpty()) {
                    if (query.isBlank() && searchHistory.isNotEmpty()) {
                        item {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Recent searches",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = palette.textPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = onClearHistory) {
                                    Text("Clear", color = palette.textSecondary)
                                }
                            }
                        }
                        items(searchHistory, key = { "online_hist_$it" }) { itemQuery ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        focusManager.clearFocus()
                                        onQueryChange(itemQuery)
                                        onSearchOnline(itemQuery)
                                    }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.History, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = itemQuery,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = palette.textPrimary,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                IconButton(onClick = { onRemoveHistory(itemQuery) }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Rounded.Clear, contentDescription = "Remove", tint = palette.textMuted, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    } else {
                        item {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "Search Music",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = palette.textPrimary
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Find and play songs, artists, or paste a music link.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary
                                )
                            }
                        }
                    }
                } else {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Results (${onlineResults.size})",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onClearOnlineResults) {
                                Text("Clear", color = palette.textSecondary)
                            }
                        }
                    }
                    items(onlineResults, key = { it.id }) { res ->
                        val resUrl = res.sourcePageUrl?.takeIf { it.isNotBlank() } ?: res.streamUrl
                        val isSaved = resUrl in downloadedUrls
                        val activeStream = activeDownloads.values.firstOrNull {
                            it.sourceUrl.equals(resUrl, ignoreCase = true) && it.isActive
                        }
                        val manualActiveDownload = activeStream?.takeIf { it.isManualDownload }
                        val activeJob = runningJobs.firstOrNull { it.sourceUri == resUrl && resUrl.isNotBlank() }
                        val latestJob = activeDownloadJobs.firstOrNull {
                            it.sourceUri == resUrl && resUrl.isNotBlank()
                        }
                        val isThisCurrent = currentTrackId == res.id ||
                            (activeStream != null && currentTrackId == activeStream.trackId) ||
                            (!currentTrackSourceUrl.isNullOrBlank() && currentTrackSourceUrl.equals(resUrl, ignoreCase = true))
                        OnlineResultRow(
                            result = res,
                            isCurrent = isThisCurrent,
                            isBuffering = isThisCurrent && isCurrentTrackBuffering,
                            isSaved = isSaved,
                            isDownloading = manualActiveDownload != null || activeJob != null,
                            downloadProgress = manualActiveDownload?.progress ?: activeJob?.progress,
                            isDownloadFailed = latestJob?.status == ImportStatus.FAILED && manualActiveDownload == null && activeJob == null && !isSaved,
                            onPlay = { onPlayOnlineResult(res) },
                            onDownload = { onDownloadOnlineResult(res) },
                            onOpenMoreMenu = { onlineMenuTarget = res }
                        )
                    }
                }
                return@LazyColumn
            }

            // Local Search Mode: Empty query -> Search History
            if (q.isEmpty()) {
                if (searchHistory.isNotEmpty()) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Recent searches",
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onClearHistory) {
                                Text("Clear", color = palette.textSecondary)
                            }
                        }
                    }
                    items(searchHistory, key = { it }) { itemQuery ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onQueryChange(itemQuery) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.History, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = itemQuery,
                                style = MaterialTheme.typography.bodyLarge,
                                color = palette.textPrimary,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            IconButton(onClick = { onRemoveHistory(itemQuery) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.Clear, contentDescription = "Remove", tint = palette.textMuted, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                } else {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text("Play what you love", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                "Search across your library or switch to Online Search to stream and download tracks.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary
                            )
                        }
                    }
                }
                return@LazyColumn
            }

            // Local search results
            val hasResults = matchingTracks.isNotEmpty() ||
                matchingAlbums.isNotEmpty() ||
                matchingArtists.isNotEmpty() ||
                matchingPlaylists.isNotEmpty()

            if (!hasResults && !isUrlQuery) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("No library results for \"$query\"", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(onClick = {
                            onlineMode = true
                            onSearchOnline(query)
                        }) {
                            Text("Search \"$query\" Online")
                        }
                    }
                }
            }

            if (matchingTracks.isNotEmpty()) {
                item { SearchGroupHeader("Songs") }
                items(matchingTracks, key = { "st_${it.id}" }) { track ->
                    TrackRow(
                        track = track,
                        isCurrentTrack = track.id == currentTrackId,
                        onClick = {
                            onCommitQuery(query)
                            onPlayTrack(track, matchingTracks, "Search: $query")
                        },
                        onToggleFavorite = { onToggleFavorite(track) },
                        onPlayNext = { onPlayNext(track) },
                        onAddToQueue = { onAddToQueue(track) },
                        onAddToPlaylist = { playlistTarget = track },
                        onEditMetadata = { editTarget = track },
                        onShowInfo = { infoTarget = track },
                        onShare = { onShareTrack(track) },
                        onShareToFriends = onShareTrackToFriends?.let { cb -> { cb(track) } },
                        onStartRadio = onStartTrackRadio?.let { cb -> { cb(track) } },
                        onCompress = { compressTarget = track },
                        onDelete = { onDeleteTrack(track) },
                        onOpenMoreSheet = { localMenuTarget = track }
                    )
                }
            }

            if (matchingArtists.isNotEmpty()) {
                item { SearchGroupHeader("Artists") }
                items(matchingArtists, key = { "sar_${it.name}" }) { artist ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onCommitQuery(query)
                                onOpenArtist(artist)
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Person,
                            contentDescription = null,
                            tint = palette.textSecondary,
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(22.dp))
                                .background(palette.bgElevated)
                                .padding(10.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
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

            if (matchingAlbums.isNotEmpty()) {
                item { SearchGroupHeader("Albums") }
                items(matchingAlbums, key = { "sal_${it.name}" }) { album ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onCommitQuery(query)
                                onOpenAlbum(album)
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ArtworkImage(
                            artworkPath = album.artworkPath,
                            contentDescription = album.name,
                            modifier = Modifier.size(46.dp),
                            iconSize = 22.dp
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(album.name, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                            Text(
                                "${album.artist} • ${album.trackCount} songs",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary
                            )
                        }
                    }
                }
            }

            if (matchingPlaylists.isNotEmpty()) {
                item { SearchGroupHeader("Playlists") }
                items(matchingPlaylists, key = { "spl_${it.id}" }) { pl ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onCommitQuery(query)
                                onOpenPlaylist(pl)
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ArtworkImage(
                            artworkPath = pl.artworkPath,
                            contentDescription = pl.name,
                            modifier = Modifier.size(46.dp),
                            iconSize = 22.dp
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(pl.name, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                            Text(
                                "${pl.trackCount} songs",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary
                            )
                        }
                    }
                }
            }
        }
    }

    if (showQualityDialog) {
        AlertDialog(
            onDismissRequest = { showQualityDialog = false },
            containerColor = palette.bgElevated,
            title = { Text("Audio Quality Profile", color = palette.textPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AudioQualityProfile.entries.forEach { profile ->
                        val active = profile == audioQuality
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    onSetAudioQuality(profile)
                                    showQualityDialog = false
                                },
                            color = if (active) palette.accent.copy(alpha = 0.2f) else Color.Transparent
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    profile.displayName,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (active) palette.accent else palette.textPrimary
                                )
                                Text(profile.description, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showQualityDialog = false }) { Text("Close") } }
        )
    }

    onlineMenuTarget?.let { res ->
        val resUrl = res.sourcePageUrl?.takeIf { it.isNotBlank() } ?: res.streamUrl
        val matchedTrack = SpoopifyLinkCodec.findMatchingLibraryTrack(allTracks, res.title, res.artist, resUrl)
        val isFav = matchedTrack?.isFavorite == true
        val isSaved = resUrl in downloadedUrls
        val activeStream = activeDownloads.values.firstOrNull {
            it.sourceUrl.equals(resUrl, ignoreCase = true) && it.isActive
        }
        val manualActiveDownload = activeStream?.takeIf { it.isManualDownload }
        val activeJob = runningJobs.firstOrNull { it.sourceUri == resUrl && resUrl.isNotBlank() }
        val isThisCurrent = currentTrackId == res.id ||
            (activeStream != null && currentTrackId == activeStream.trackId) ||
            (!currentTrackSourceUrl.isNullOrBlank() && currentTrackSourceUrl.equals(resUrl, ignoreCase = true))

        OnlineResultActionsBottomSheet(
            result = res,
            isCurrent = isThisCurrent,
            isFavorite = isFav,
            isSaved = isSaved,
            isDownloading = manualActiveDownload != null || activeJob != null,
            downloadProgress = manualActiveDownload?.progress ?: activeJob?.progress,
            onDismiss = { onlineMenuTarget = null },
            onPlay = { onPlayOnlineResult(res) },
            onPlayNext = { onPlayNextOnlineResult(res) },
            onAddToQueue = { onQueueOnlineResult(res) },
            onToggleFavorite = { onToggleFavoriteOnlineResult(res) },
            onAddToPlaylist = { onlinePlaylistTarget = res },
            onDownload = { onDownloadOnlineResult(res) },
            onShare = { onShareOnlineResult(res) },
            onShareToFriends = onShareOnlineResultToFriends?.let { cb -> { cb(res) } }
        )
    }

    localMenuTarget?.let { track ->
        TrackActionsBottomSheet(
            track = track,
            onDismiss = { localMenuTarget = null },
            onPlay = {
                onCommitQuery(query)
                onPlayTrack(track, matchingTracks, "Search: $query")
            },
            onPlayNext = { onPlayNext(track) },
            onAddToQueue = { onAddToQueue(track) },
            onToggleFavorite = { onToggleFavorite(track) },
            onAddToPlaylist = { playlistTarget = track },
            onShare = { onShareTrack(track) },
            onShareToFriends = onShareTrackToFriends?.let { cb -> { cb(track) } },
            onStartRadio = onStartTrackRadio?.let { cb -> { cb(track) } },
            onEditMetadata = { editTarget = track },
            onShowInfo = { infoTarget = track },
            onCompress = { compressTarget = track },
            onDelete = { onDeleteTrack(track) }
        )
    }

    onlinePlaylistTarget?.let { res ->
        OnlineAddToPlaylistSheet(
            title = res.title,
            subtitle = res.artist,
            playlists = playlists,
            onDismiss = { onlinePlaylistTarget = null },
            onSelectPlaylist = { pl ->
                onAddOnlineResultToPlaylist(res, pl)
                onlinePlaylistTarget = null
            },
            onCreatePlaylistAndAdd = { name ->
                onCreatePlaylistAndAddOnlineResult(name, res)
                onlinePlaylistTarget = null
            }
        )
    }

    playlistTarget?.let { track ->
        AddToPlaylistSheet(
            track = track,
            playlists = playlists,
            onDismiss = { playlistTarget = null },
            onSelectPlaylist = { pl -> onAddTrackToPlaylist(pl, track) },
            onCreatePlaylistAndAdd = { name -> onCreatePlaylistAndAdd(name, track) }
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

    infoTarget?.let { track -> TrackInfoDialog(track = track, onDismiss = { infoTarget = null }) }
    compressTarget?.let { track ->
        CompressTrackDialog(
            track = track,
            onDismiss = { compressTarget = null },
            onConfirm = { profile -> onCompressTrack(track, profile) }
        )
    }
}

@Composable
private fun OnlineResultRow(
    result: OnlineSearchResult,
    isCurrent: Boolean,
    isBuffering: Boolean,
    isSaved: Boolean,
    isDownloading: Boolean,
    downloadProgress: Float? = null,
    isDownloadFailed: Boolean = false,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    onOpenMoreMenu: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val context = LocalContext.current

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onPlay),
        color = palette.bgSecondary
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(palette.bgElevated),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = palette.textMuted)
                if (!result.artworkUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = ImageRequest.Builder(context).data(result.artworkUrl).crossfade(true).build(),
                        contentDescription = result.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            Spacer(modifier = Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = result.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium
                    ),
                    color = if (isCurrent) palette.accent else palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${result.artist} • ${result.formattedDuration}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(
                onClick = onPlay,
                enabled = result.isPlayable,
                modifier = Modifier.size(34.dp)
            ) {
                if (isBuffering) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.accent)
                } else {
                    Icon(
                        Icons.Rounded.PlayArrow,
                        contentDescription = if (result.isPlayable) "Instant play" else "Unavailable",
                        tint = if (result.isPlayable) palette.accent else palette.textMuted
                    )
                }
            }

            IconButton(
                onClick = onDownload,
                enabled = result.isFullDownloadable && !isSaved && !isDownloading,
                modifier = Modifier.size(40.dp)
            ) {
                when {
                    isSaved -> Icon(Icons.Rounded.CheckCircle, contentDescription = "Saved", tint = palette.accent, modifier = Modifier.size(20.dp))
                    isDownloading -> {
                        val pct = ((downloadProgress ?: 0f) * 100f).toInt().coerceIn(0, 99)
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = palette.accent)
                            if (pct > 0) {
                                Text(
                                    text = "$pct%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.accent
                                )
                            }
                        }
                    }
                    isDownloadFailed && result.isFullDownloadable -> Text(
                        text = "✕",
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.danger
                    )
                    result.isFullDownloadable -> Icon(Icons.Rounded.Download, contentDescription = "Download", tint = palette.textPrimary, modifier = Modifier.size(20.dp))
                    else -> Icon(Icons.Rounded.Download, contentDescription = "Full download unavailable", tint = palette.textMuted.copy(alpha = 0.35f), modifier = Modifier.size(20.dp))
                }
            }

            IconButton(
                onClick = onOpenMoreMenu,
                modifier = Modifier.size(34.dp)
            ) {
                Icon(
                    Icons.Rounded.MoreVert,
                    contentDescription = "More options",
                    tint = palette.textSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun SearchGroupHeader(title: String) {
    val palette = LocalSpoopifyPalette.current
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
        color = palette.textPrimary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
    )
}
