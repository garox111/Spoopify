package com.spoopify.music.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import com.spoopify.music.desktop.social.DesktopNotificationManager
import com.spoopify.music.desktop.ui.components.DesktopCreatePlaylistDialog
import com.spoopify.music.desktop.ui.components.DesktopDuplicateTracksDialog
import com.spoopify.music.desktop.ui.components.DesktopEditMetadataDialog
import com.spoopify.music.desktop.ui.components.DesktopImageLoaderEnv
import com.spoopify.music.desktop.ui.components.DesktopOnlineSongActionsDialog
import com.spoopify.music.desktop.ui.components.DesktopRenamePlaylistDialog
import com.spoopify.music.desktop.ui.components.DesktopShareToFriendsDialog
import com.spoopify.music.desktop.ui.components.DesktopSongActionsDialog
import com.spoopify.music.desktop.ui.components.LocalDesktopImageEnv
import com.spoopify.music.desktop.ui.screens.DesktopAlbumDetailScreen
import com.spoopify.music.desktop.ui.screens.DesktopArtistDetailScreen
import com.spoopify.music.desktop.ui.screens.DesktopBottomPlayerBar
import com.spoopify.music.desktop.ui.screens.DesktopCreateJamDialog
import com.spoopify.music.desktop.ui.screens.DesktopFriendsScreen
import com.spoopify.music.desktop.ui.screens.DesktopFullPlayerOverlay
import com.spoopify.music.desktop.ui.screens.DesktopHomeScreen
import com.spoopify.music.desktop.ui.screens.DesktopImportScreen
import com.spoopify.music.desktop.ui.screens.DesktopJamsRootScreen
import com.spoopify.music.desktop.ui.screens.DesktopLibraryScreen
import com.spoopify.music.desktop.ui.screens.DesktopLyricsOverlay
import com.spoopify.music.desktop.ui.screens.DesktopPlaylistDetailScreen
import com.spoopify.music.desktop.ui.screens.DesktopQueueOverlay
import com.spoopify.music.desktop.ui.screens.DesktopSearchScreen
import com.spoopify.music.desktop.ui.screens.DesktopSettingsScreen
import com.spoopify.music.desktop.ui.screens.DesktopSharedContentOverlay
import com.spoopify.music.desktop.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.desktop.ui.theme.SpoopifyDesktopTheme
import com.spoopify.music.domain.model.AuthUiState
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.domain.model.Track
import com.spoopify.music.sharing.SharePublishResult
import kotlinx.coroutines.launch
import java.awt.Dimension
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener

private enum class DesktopNavSection(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Default.Home),
    SEARCH("Search", Icons.Default.Search),
    LIBRARY("Your Library", Icons.Default.LibraryMusic),
    JAMS("Jams", Icons.Default.Group),
    FRIENDS("Friends", Icons.Default.People),
    IMPORT("Downloads", Icons.Default.Download),
    SETTINGS("Settings", Icons.Default.Settings)
}

private sealed class DesktopDetailRoute {
    data class PlaylistDetail(val playlistId: String) : DesktopDetailRoute()
    data class AlbumDetail(val albumName: String) : DesktopDetailRoute()
    data class ArtistDetail(val artistName: String) : DesktopDetailRoute()
}

fun main(args: Array<String>) {
    if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) {
        runCatching { javax.swing.UIManager.setLookAndFeel(javax.swing.UIManager.getSystemLookAndFeelClassName()) }
    }
    val startupLink = args.firstOrNull { it.isNotBlank() }
    application {
        val container = remember { DesktopAppContainer() }
        val viewModel = remember { SpoopifyDesktopViewModel(container) }

        DisposableEffect(Unit) {
            startupLink?.let { viewModel.handleIncomingDeepLink(it) }
            onDispose {
                container.notificationManager.unregisterSystemTrayIcon()
                viewModel.release()
            }
        }

        val settings by viewModel.settings.collectAsState()

        Window(
            onCloseRequest = {
                container.notificationManager.unregisterSystemTrayIcon()
                exitApplication()
            },
            title = "Spoopify Desktop",
            icon = painterResource("icon.png"),
            state = WindowState(size = DpSize(1280.dp, 820.dp))
        ) {
            LaunchedEffect(window) {
                window.minimumSize = Dimension(920, 620)
                container.notificationManager.registerSystemTrayIcon {
                    javax.swing.SwingUtilities.invokeLater {
                        if (!window.isVisible) window.isVisible = true
                        window.extendedState = window.extendedState and java.awt.Frame.ICONIFIED.inv()
                        window.toFront()
                        window.requestFocus()
                    }
                }
                val focusListener = object : WindowFocusListener {
                    override fun windowGainedFocus(e: WindowEvent?) {
                        container.notificationManager.isAppWindowFocused = true
                    }
                    override fun windowLostFocus(e: WindowEvent?) {
                        container.notificationManager.isAppWindowFocused = false
                    }
                }
                window.addWindowFocusListener(focusListener)
            }

            val imgEnv = remember {
                DesktopImageLoaderEnv(
                    httpClient = container.networkOptimizer.sharedOkHttpClient,
                    cacheDir = container.paths.cacheImagesDir
                )
            }

            CompositionLocalProvider(LocalDesktopImageEnv provides imgEnv) {
                SpoopifyDesktopTheme(
                    themePreset = settings.themePreset,
                    customTheme = settings.customTheme,
                    darkTheme = settings.darkMode
                ) {
                    SpoopifyDesktopApp(viewModel = viewModel)
                }
            }
        }
    }
}

@Composable
private fun SpoopifyDesktopApp(viewModel: SpoopifyDesktopViewModel) {
    val palette = LocalSpoopifyPalette.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val settings by viewModel.settings.collectAsState()
    val playbackState by viewModel.playbackState.collectAsState()
    val equalizerState by viewModel.equalizerState.collectAsState()
    val queue by viewModel.queue.collectAsState()
    val currentQueueIndex by viewModel.currentQueueIndex.collectAsState()
    val allTracks by viewModel.allTracks.collectAsState()
    val favoriteTracks by viewModel.favoriteTracks.collectAsState()
    val recentlyPlayed by viewModel.recentlyPlayed.collectAsState()
    val recentlyAdded by viewModel.recentlyAdded.collectAsState()
    val playlists by viewModel.playlists.collectAsState()
    val albums by viewModel.albums.collectAsState()
    val artists by viewModel.artists.collectAsState()
    val duplicateGroups by viewModel.duplicateGroups.collectAsState()
    val dailyMixes by viewModel.dailyMixes.collectAsState()
    val libraryTab by viewModel.libraryTab.collectAsState()
    val sortOption by viewModel.sortOption.collectAsState()
    val sortAscending by viewModel.sortAscending.collectAsState()
    val libraryFilterQuery by viewModel.libraryFilterQuery.collectAsState()
    val sortedLibraryTracks by viewModel.sortedLibraryTracks.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val searchHistory by viewModel.searchHistory.collectAsState()
    val onlineEngine by viewModel.onlineEngine.collectAsState()
    val onlineResults by viewModel.onlineResults.collectAsState()
    val isSearchingOnline by viewModel.isSearchingOnline.collectAsState()
    val onlineSearchError by viewModel.onlineSearchError.collectAsState()
    val onlineSearchStatus by viewModel.onlineSearchStatus.collectAsState()
    val activeDownloads by viewModel.activeDownloads.collectAsState()
    val importJobs by viewModel.importJobs.collectAsState()
    val spotifyPreview by viewModel.spotifyPreview.collectAsState()
    val spotifyPreviewError by viewModel.spotifyPreviewError.collectAsState()
    val isLookingUpLink by viewModel.isLookingUpLink.collectAsState()
    val networkStatus by viewModel.networkStatus.collectAsState()
    val networkUsage by viewModel.networkUsage.collectAsState()
    val ytDlpRuntimeInfo by viewModel.ytDlpRuntimeInfo.collectAsState()
    val ytDlpUpdateStatus by viewModel.ytDlpUpdateStatus.collectAsState()
    val authState by viewModel.authState.collectAsState()
    val jamState by viewModel.jamState.collectAsState()
    val socialState by viewModel.socialState.collectAsState()
    val lyricsState by viewModel.lyricsState.collectAsState()
    val pendingInviteCode by viewModel.pendingInviteCode.collectAsState()
    val pendingInvitePasscode by viewModel.pendingInvitePasscode.collectAsState()
    val sharedContentState by viewModel.sharedContentState.collectAsState()
    val friendShareTarget by viewModel.friendShareTarget.collectAsState()
    val sendingFriendShareUserId by viewModel.sendingFriendShareUserId.collectAsState()
    val navigateToJamsRequested by viewModel.navigateToJamsRequested.collectAsState()
    val navigateToFriendsRequested by viewModel.navigateToFriendsRequested.collectAsState()

    var currentSection by remember { mutableStateOf(DesktopNavSection.HOME) }
    var detailRoute by remember { mutableStateOf<DesktopDetailRoute?>(null) }
    var showFullPlayer by remember { mutableStateOf(false) }
    var showLyricsOverlay by remember { mutableStateOf(false) }
    var showQueueOverlay by remember { mutableStateOf(false) }

    var actionTrack by remember { mutableStateOf<Track?>(null) }
    var actionOnline by remember { mutableStateOf<OnlineSearchResult?>(null) }
    var editingMetadataTrack by remember { mutableStateOf<Track?>(null) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var renamingPlaylist by remember { mutableStateOf<Playlist?>(null) }
    var startJamPlaylist by remember { mutableStateOf<Playlist?>(null) }
    var showDuplicatesDialog by remember { mutableStateOf(false) }
    var sharePublishResult by remember { mutableStateOf<SharePublishResult?>(null) }

    LaunchedEffect(playbackState.currentTrack?.id) {
        if (playbackState.currentTrack == null) {
            showLyricsOverlay = false
            showFullPlayer = false
        }
    }
    LaunchedEffect(navigateToJamsRequested) {
        if (navigateToJamsRequested) {
            currentSection = DesktopNavSection.JAMS
            detailRoute = null
            showFullPlayer = false
            viewModel.consumeNavigateToJams()
        }
    }
    LaunchedEffect(navigateToFriendsRequested) {
        if (navigateToFriendsRequested) {
            currentSection = DesktopNavSection.FRIENDS
            detailRoute = null
            showFullPlayer = false
            viewModel.consumeNavigateToFriends()
        }
    }
    LaunchedEffect(Unit) {
        viewModel.shareSheetEvents.collect { res -> sharePublishResult = res }
    }
    LaunchedEffect(Unit) {
        viewModel.friendShareEvents.collect { msg -> snackbarHostState.showSnackbar(msg) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = palette.bgMain,
        modifier = Modifier
            .fillMaxSize()
            .onKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                when {
                    ev.key == Key.Escape -> {
                        when {
                            showLyricsOverlay -> { showLyricsOverlay = false; true }
                            showQueueOverlay -> { showQueueOverlay = false; true }
                            showFullPlayer -> { showFullPlayer = false; true }
                            else -> false
                        }
                    }
                    ev.isCtrlPressed && ev.key == Key.F -> {
                        currentSection = DesktopNavSection.SEARCH; detailRoute = null; true
                    }
                    ev.isCtrlPressed && ev.key == Key.K -> {
                        currentSection = DesktopNavSection.SEARCH; detailRoute = null; true
                    }
                    ev.isCtrlPressed && ev.key == Key.One -> { currentSection = DesktopNavSection.HOME; detailRoute = null; true }
                    ev.isCtrlPressed && ev.key == Key.Two -> { currentSection = DesktopNavSection.SEARCH; detailRoute = null; true }
                    ev.isCtrlPressed && ev.key == Key.Three -> { currentSection = DesktopNavSection.LIBRARY; detailRoute = null; true }
                    ev.isCtrlPressed && ev.key == Key.Four -> { currentSection = DesktopNavSection.JAMS; detailRoute = null; true }
                    ev.isCtrlPressed && ev.key == Key.Five -> { currentSection = DesktopNavSection.FRIENDS; detailRoute = null; true }
                    ev.isCtrlPressed && ev.key == Key.Six -> { currentSection = DesktopNavSection.SETTINGS; detailRoute = null; true }
                    ev.isCtrlPressed && ev.key == Key.Spacebar -> { viewModel.togglePlayPause(); true }
                    ev.isCtrlPressed && ev.key == Key.DirectionLeft -> { viewModel.seekTo((playbackState.positionMs - 5000L).coerceAtLeast(0L)); true }
                    ev.isCtrlPressed && ev.key == Key.DirectionRight -> { viewModel.seekTo(playbackState.positionMs + 5000L); true }
                    ev.isCtrlPressed && ev.key == Key.N -> { viewModel.skipNext(); true }
                    ev.isCtrlPressed && ev.key == Key.P -> { viewModel.skipPrevious(); true }
                    ev.isCtrlPressed && ev.key == Key.L -> {
                        if (playbackState.currentTrack != null) {
                            showLyricsOverlay = !showLyricsOverlay
                            showQueueOverlay = false
                        } else {
                            showLyricsOverlay = false
                        }
                        true
                    }
                    ev.isCtrlPressed && ev.key == Key.Q -> { showQueueOverlay = !showQueueOverlay; showLyricsOverlay = false; true }
                    else -> false
                }
            }
    ) { innerPadding ->
        Box(Modifier.fillMaxSize().padding(innerPadding)) {
            Column(Modifier.fillMaxSize()) {
                // Active Jam Top Banner if currently in a session and NOT already on the Jams tab
                jamState.activeRoom?.let { activeRoom ->
                    if (currentSection != DesktopNavSection.JAMS || detailRoute != null || showFullPlayer) {
                        Surface(
                            color = palette.accentSubtle,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { currentSection = DesktopNavSection.JAMS; detailRoute = null; showFullPlayer = false }
                                .pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Row(
                                Modifier.padding(horizontal = 18.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Group, null, tint = palette.accentBright, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "Live Jam: ${activeRoom.roomName} (${activeRoom.roomCode}) • ${jamState.participants.size} listening • ${jamState.syncStatus.statusText}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = palette.textPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                Text("Open Room →", style = MaterialTheme.typography.labelMedium, color = palette.accentBright, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // Middle Workspace: Sidebar + Content
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    DesktopSidebar(
                        currentSection = currentSection,
                        hasDetailRoute = detailRoute != null,
                        playlists = playlists,
                        jamActive = jamState.isInJam,
                        friendsBadge = socialState.pendingBadgeCount,
                        onSelectSection = { sec ->
                            currentSection = sec
                            detailRoute = null
                            showFullPlayer = false
                            showLyricsOverlay = false
                            showQueueOverlay = false
                        },
                        onSelectPlaylist = { pl ->
                            currentSection = DesktopNavSection.LIBRARY
                            detailRoute = DesktopDetailRoute.PlaylistDetail(pl.id)
                        },
                        onCreatePlaylist = { showCreatePlaylist = true }
                    )

                    Box(Modifier.width(1.dp).fillMaxHeight().background(palette.divider))

                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        when (val route = detailRoute) {
                            is DesktopDetailRoute.PlaylistDetail -> {
                                val pl = playlists.firstOrNull { it.id == route.playlistId }
                                if (pl == null) {
                                    detailRoute = null
                                } else {
                                    val plTracks by viewModel.observePlaylistTracks(pl.id).collectAsState(initial = emptyList())
                                    DesktopPlaylistDetailScreen(
                                        playlist = pl,
                                        tracks = plTracks,
                                        currentTrackId = playbackState.currentTrack?.id,
                                        isPlaying = playbackState.isPlaying,
                                        isJamActive = jamState.isInJam,
                                        onBack = { detailRoute = null },
                                        onPlayAll = { shuf, idx -> viewModel.playPlaylist(pl, plTracks, shuf, idx) },
                                        onAddToQueue = {
                                            viewModel.addPlaylistToQueue(pl) {
                                                scope.launch { snackbarHostState.showSnackbar("Playlist is empty") }
                                            }
                                        },
                                        onAddToJamQueue = {
                                            viewModel.addPlaylistToJamQueue(pl) {
                                                scope.launch { snackbarHostState.showSnackbar("Playlist is empty") }
                                            }
                                        },
                                        onStartJamWithPlaylist = { startJamPlaylist = pl },
                                        onShare = { viewModel.sharePlaylist(pl) },
                                        onShareToFriends = { viewModel.openSharePlaylistToFriends(pl) },
                                        onRename = { renamingPlaylist = pl },
                                        onDuplicate = { viewModel.duplicatePlaylist(pl.id) },
                                        onDelete = { viewModel.deletePlaylist(pl.id); detailRoute = null },
                                        onMoveTrack = { from, to -> viewModel.moveTrackInPlaylist(pl.id, from, to) },
                                        onRemoveTrack = { tid -> viewModel.removeTrackFromPlaylist(pl.id, tid) },
                                        onToggleFavorite = viewModel::toggleFavorite,
                                        onTrackMoreClick = { actionTrack = it }
                                    )
                                }
                            }

                            is DesktopDetailRoute.AlbumDetail -> {
                                val albTracks = remember(allTracks, route.albumName) {
                                    allTracks.filter { it.album.ifBlank { "Single" }.equals(route.albumName, true) }
                                        .sortedBy { it.trackNumber }
                                }
                                DesktopAlbumDetailScreen(
                                    albumName = route.albumName,
                                    tracks = albTracks,
                                    currentTrackId = playbackState.currentTrack?.id,
                                    isPlaying = playbackState.isPlaying,
                                    onBack = { detailRoute = null },
                                    onPlayTrack = viewModel::playTrack,
                                    onPlayAll = viewModel::playTracks,
                                    onAddAllToQueue = viewModel::addToQueue,
                                    onToggleFavorite = viewModel::toggleFavorite,
                                    onTrackMoreClick = { actionTrack = it }
                                )
                            }

                            is DesktopDetailRoute.ArtistDetail -> {
                                val artTracks = remember(allTracks, route.artistName) {
                                    allTracks.filter { it.artist.ifBlank { "Unknown Artist" }.equals(route.artistName, true) }
                                }
                                DesktopArtistDetailScreen(
                                    artistName = route.artistName,
                                    tracks = artTracks,
                                    currentTrackId = playbackState.currentTrack?.id,
                                    isPlaying = playbackState.isPlaying,
                                    onBack = { detailRoute = null },
                                    onPlayTrack = viewModel::playTrack,
                                    onPlayAll = viewModel::playTracks,
                                    onOpenAlbum = { alb -> detailRoute = DesktopDetailRoute.AlbumDetail(alb) },
                                    onToggleFavorite = viewModel::toggleFavorite,
                                    onTrackMoreClick = { actionTrack = it }
                                )
                            }

                            null -> {
                                when (currentSection) {
                                    DesktopNavSection.HOME -> DesktopHomeScreen(
                                        allTracks = allTracks,
                                        favoriteTracks = favoriteTracks,
                                        recentlyPlayed = recentlyPlayed,
                                        recentlyAdded = recentlyAdded,
                                        playlists = playlists,
                                        dailyMixes = dailyMixes,
                                        currentTrackId = playbackState.currentTrack?.id,
                                        isPlaying = playbackState.isPlaying,
                                        onPlayTrack = viewModel::playTrack,
                                        onPlayAll = viewModel::playTracks,
                                        onPlayMix = viewModel::playMix,
                                        onToggleFavorite = viewModel::toggleFavorite,
                                        onTrackMoreClick = { actionTrack = it },
                                        onOpenFavorites = {
                                            viewModel.setLibraryTab(DesktopLibraryFilterTab.FAVORITES)
                                            currentSection = DesktopNavSection.LIBRARY
                                        },
                                        onOpenPlaylist = { pl -> detailRoute = DesktopDetailRoute.PlaylistDetail(pl.id) },
                                        onOpenSearch = { currentSection = DesktopNavSection.SEARCH },
                                        onOpenImport = { currentSection = DesktopNavSection.IMPORT },
                                        onCreatePlaylist = { showCreatePlaylist = true },
                                        onOpenDeepLink = viewModel::handleIncomingDeepLink
                                    )

                                    DesktopNavSection.SEARCH -> DesktopSearchScreen(
                                        searchQuery = searchQuery,
                                        onlineEngine = onlineEngine,
                                        onlineResults = onlineResults,
                                        isSearchingOnline = isSearchingOnline,
                                        onlineSearchError = onlineSearchError,
                                        onlineSearchStatus = onlineSearchStatus,
                                        searchHistory = searchHistory,
                                        allTracks = allTracks,
                                        currentTrackId = playbackState.currentTrack?.id,
                                        isPlaying = playbackState.isPlaying,
                                        activeDownloads = activeDownloads,
                                        spotifyPreview = spotifyPreview,
                                        spotifyPreviewError = spotifyPreviewError,
                                        isLookingUpLink = isLookingUpLink,
                                        onQueryChange = viewModel::setSearchQuery,
                                        onSelectEngine = viewModel::setOnlineSearchEngine,
                                        onSearchOnline = viewModel::searchOnline,
                                        onClearOnlineResults = viewModel::clearOnlineResults,
                                        onRemoveHistory = viewModel::removeSearchHistory,
                                        onClearHistory = viewModel::clearSearchHistory,
                                        onPlayLocalTrack = viewModel::playTrack,
                                        onToggleFavorite = viewModel::toggleFavorite,
                                        onLocalTrackMoreClick = { actionTrack = it },
                                        onPlayOnlineResult = viewModel::playOnlineResult,
                                        onDownloadOnlineResult = { viewModel.downloadOnlineResult(it) },
                                        onOnlineMoreClick = { actionOnline = it },
                                        onCancelDownload = viewModel::cancelActiveDownload,
                                        onLookupSpotifyLink = viewModel::lookupSpotifyLinkMetadata,
                                        onClearSpotifyPreview = viewModel::clearSpotifyPreview,
                                        onOpenDeepLink = viewModel::handleIncomingDeepLink,
                                        isSpotifyUrl = viewModel::isSpotifyUrl
                                    )

                                    DesktopNavSection.LIBRARY -> DesktopLibraryScreen(
                                        selectedTab = libraryTab,
                                        filterQuery = libraryFilterQuery,
                                        sortOption = sortOption,
                                        sortAscending = sortAscending,
                                        tracks = sortedLibraryTracks,
                                        playlists = playlists,
                                        albums = albums,
                                        artists = artists,
                                        duplicateGroupsCount = duplicateGroups.size,
                                        currentTrackId = playbackState.currentTrack?.id,
                                        isPlaying = playbackState.isPlaying,
                                        isJamActive = jamState.isInJam,
                                        onSelectTab = viewModel::setLibraryTab,
                                        onFilterQueryChange = viewModel::setLibraryFilterQuery,
                                        onSelectSort = viewModel::setSortOption,
                                        onToggleSortDirection = viewModel::toggleSortDirection,
                                        onPlayTrack = viewModel::playTrack,
                                        onPlayTracks = viewModel::playTracks,
                                        onToggleFavorite = viewModel::toggleFavorite,
                                        onTrackMoreClick = { actionTrack = it },
                                        onOpenPlaylist = { pl -> detailRoute = DesktopDetailRoute.PlaylistDetail(pl.id) },
                                        onCreatePlaylist = { showCreatePlaylist = true },
                                        onRenamePlaylist = { renamingPlaylist = it },
                                        onDuplicatePlaylist = { viewModel.duplicatePlaylist(it.id) },
                                        onDeletePlaylist = { viewModel.deletePlaylist(it.id) },
                                        onAddPlaylistToQueue = { viewModel.addPlaylistToQueue(it) },
                                        onAddPlaylistToJam = { viewModel.addPlaylistToJamQueue(it) },
                                        onStartPlaylistJam = { startJamPlaylist = it },
                                        onSharePlaylist = { viewModel.sharePlaylist(it) },
                                        onSharePlaylistToFriends = { viewModel.openSharePlaylistToFriends(it) },
                                        onOpenAlbum = { detailRoute = DesktopDetailRoute.AlbumDetail(it) },
                                        onOpenArtist = { detailRoute = DesktopDetailRoute.ArtistDetail(it) },
                                        onOpenDuplicates = { showDuplicatesDialog = true }
                                    )

                                    DesktopNavSection.JAMS -> DesktopJamsRootScreen(
                                        authState = authState,
                                        jamState = jamState,
                                        playbackState = playbackState,
                                        pendingInviteCode = pendingInviteCode,
                                        pendingInvitePasscode = pendingInvitePasscode,
                                        localTracks = allTracks,
                                        onlineResults = onlineResults,
                                        isSearchingOnline = isSearchingOnline,
                                        onConsumeInviteCode = viewModel::consumePendingInviteCode,
                                        onSignIn = viewModel::signInJam,
                                        onSignUp = viewModel::signUpJam,
                                        onResendConfirmation = viewModel::resendJamConfirmation,
                                        onVerifyEmail = viewModel::verifyJamEmailInput,
                                        onCancelConfirmation = viewModel::cancelJamEmailConfirmation,
                                        onSignOut = viewModel::signOutJam,
                                        onRefreshPublicRooms = viewModel::refreshPublicJams,
                                        onCreateJam = viewModel::createJam,
                                        onJoinJam = viewModel::joinJam,
                                        onLeaveJam = viewModel::leaveJam,
                                        onEndJam = viewModel::endJam,
                                        onSyncNow = viewModel::syncJamNow,
                                        onTogglePlayPause = viewModel::togglePlayPause,
                                        onSeekTo = viewModel::seekTo,
                                        onSkipNext = viewModel::skipNext,
                                        onSkipPrevious = viewModel::skipPrevious,
                                        onVoteSkip = viewModel::toggleJamSkipVote,
                                        onSendReaction = viewModel::sendJamReaction,
                                        onSendChat = viewModel::sendJamChat,
                                        onPlayQueueItemNow = viewModel::playJamQueueItemNow,
                                        onAddLocalTrackToJam = viewModel::addJamQueueTrack,
                                        onAddOnlineToJam = viewModel::addJamQueueOnline,
                                        onPlayOnlineInJam = viewModel::playJamOnlineNow,
                                        onRemoveQueueItem = viewModel::removeJamQueueItem,
                                        onMoveQueueItem = viewModel::moveJamQueueItem,
                                        onClearQueue = viewModel::clearJamQueue,
                                        onKickParticipant = viewModel::kickJamParticipant,
                                        onTransferHost = viewModel::transferJamHost,
                                        onUpdateRoomSettings = viewModel::updateJamRoomSettings,
                                        onShareJamToFriends = viewModel::openShareJamInviteToFriends,
                                        onSearchOnlineForJam = viewModel::searchOnline
                                    )

                                    DesktopNavSection.FRIENDS -> DesktopFriendsScreen(
                                        authState = authState,
                                        socialState = socialState,
                                        authIsBusy = jamState.isBusy,
                                        authErrorMessage = jamState.errorMessage,
                                        authInfoMessage = jamState.infoMessage,
                                        onSignIn = viewModel::signInJam,
                                        onSignUp = viewModel::signUpJam,
                                        onResendConfirmation = viewModel::resendJamConfirmation,
                                        onVerifyEmail = viewModel::verifyJamEmailInput,
                                        onCancelConfirmation = viewModel::cancelJamEmailConfirmation,
                                        onClaimUsername = { viewModel.claimUsername(it) },
                                        onRefresh = viewModel::refreshSocial,
                                        onSearchUsers = viewModel::searchSocialUsers,
                                        onSendFriendRequest = viewModel::sendFriendRequest,
                                        onRespondRequest = viewModel::respondFriendRequest,
                                        onCancelRequest = viewModel::cancelFriendRequest,
                                        onRemoveFriend = viewModel::removeFriend,
                                        onOpenChat = viewModel::openDirectChat,
                                        onCloseChat = viewModel::closeDirectChat,
                                        onSendMessage = viewModel::sendDirectMessage,
                                        onSendImageFile = viewModel::sendDirectImageFile,
                                        onOpenDeepLink = viewModel::handleIncomingDeepLink,
                                        onClearNotices = viewModel::clearSocialNotices
                                    )

                                    DesktopNavSection.IMPORT -> DesktopImportScreen(
                                        importJobs = importJobs,
                                        onImportFiles = viewModel::importLocalFiles,
                                        onImportFolder = viewModel::importLocalFolder,
                                        onScanDefaultFolders = viewModel::scanDefaultFolders,
                                        onImportFromUrl = viewModel::importFromUrl,
                                        onCancelJob = viewModel::cancelImportJob,
                                        onRetryJob = viewModel::retryImportJob,
                                        onRemoveJob = viewModel::removeImportJob,
                                        onClearFinishedJobs = viewModel::clearFinishedImportJobs
                                    )

                                    DesktopNavSection.SETTINGS -> {
                                        val (tracksBytes, artBytes) = viewModel.getStorageStats()
                                        DesktopSettingsScreen(
                                            settings = settings,
                                            equalizerState = equalizerState,
                                            authState = authState,
                                            socialState = socialState,
                                            networkStatus = networkStatus,
                                            networkUsage = networkUsage,
                                            ytDlpRuntimeInfo = ytDlpRuntimeInfo,
                                            ytDlpUpdateStatus = ytDlpUpdateStatus,
                                            tracksCount = allTracks.size,
                                            tracksStorageBytes = tracksBytes,
                                            artworkCacheBytes = artBytes,
                                            onSelectThemePreset = viewModel::selectThemePreset,
                                            onUpdateCustomTheme = viewModel::updateCustomTheme,
                                            onResetCustomTheme = viewModel::resetCustomTheme,
                                            onSetShareListeningActivity = viewModel::setShareListeningActivity,
                                            onClaimUsername = { viewModel.claimUsername(it) },
                                            onSignOut = viewModel::signOutJam,
                                            onGoToAccountLogin = { currentSection = DesktopNavSection.JAMS; detailRoute = null },
                                            onSetAudioQuality = viewModel::setAudioQuality,
                                            onSetPlaybackSpeed = viewModel::setPlaybackSpeed,
                                            onSetAutoplayEnabled = viewModel::setAutoplayEnabled,
                                            onSetAutoplaySource = viewModel::setAutoplaySource,
                                            onSetCrossfadeSeconds = viewModel::setCrossfadeSeconds,
                                            onSetGaplessPlayback = viewModel::setGaplessPlayback,
                                            onSetVolumeNormalization = viewModel::setVolumeNormalization,
                                            onSetRestoreQueueOnStart = viewModel::setRestoreQueueOnStart,
                                            onSetEqualizerEnabled = viewModel::setEqualizerEnabled,
                                            onSelectEqPreset = viewModel::selectEqualizerPreset,
                                            onSetEqBand = viewModel::setEqualizerBand,
                                            onSetBassBoost = viewModel::setBassBoostStrength,
                                            onSetDataSaverEnabled = viewModel::setDataSaverEnabled,
                                            onSetWifiOnlyArtwork = viewModel::setWifiOnlyArtwork,
                                            onResetNetworkUsage = viewModel::resetNetworkUsageStats,
                                            onClearHttpCache = { viewModel.clearHttpCache() },
                                            onSaveApiKeys = viewModel::saveProviderApiKeys,
                                            onUpdateYtDlp = viewModel::updateYtDlpRuntime,
                                            onOpenImportManager = { currentSection = DesktopNavSection.IMPORT; detailRoute = null },
                                            onScanMusicFolders = viewModel::scanDefaultFolders
                                        )
                                    }
                                }
                            }
                        }

                        // Secondary Overlay Views (Lyrics / Queue / Full Player)
                        if (showQueueOverlay) {
                            DesktopQueueOverlay(
                                queue = queue,
                                currentIndex = currentQueueIndex,
                                sourceLabel = playbackState.sourceLabel,
                                isPlaying = playbackState.isPlaying,
                                onDismiss = { showQueueOverlay = false },
                                onJumpTo = viewModel::jumpToQueueIndex,
                                onMoveItem = viewModel::moveQueueItem,
                                onRemoveItem = viewModel::removeQueueItem,
                                onClearQueue = viewModel::clearQueue,
                                onSaveQueueAsPlaylist = viewModel::saveQueueAsPlaylist
                            )
                        }
                        if (showLyricsOverlay && playbackState.currentTrack != null) {
                            DesktopLyricsOverlay(
                                playbackState = playbackState,
                                lyricsState = lyricsState,
                                onDismiss = { showLyricsOverlay = false },
                                onTapLine = viewModel::tapLyricLine,
                                onAdjustOffset = viewModel::adjustLyricsOffset,
                                onResetOffset = viewModel::resetLyricsOffset,
                                onRetry = viewModel::retryLyrics,
                                onLyricsVisibleChanged = viewModel::setLyricsScreenVisible
                            )
                        }
                    }
                }

                // Persistent Desktop Player Bar
                DesktopBottomPlayerBar(
                    playbackState = playbackState,
                    onTogglePlayPause = viewModel::togglePlayPause,
                    onSkipNext = viewModel::skipNext,
                    onSkipPrevious = viewModel::skipPrevious,
                    onSeekTo = viewModel::seekTo,
                    onToggleShuffle = viewModel::toggleShuffle,
                    onCycleRepeat = viewModel::cycleRepeatMode,
                    onToggleFavorite = viewModel::toggleFavorite,
                    onOpenFullPlayer = {
                        if (playbackState.currentTrack != null) {
                            showFullPlayer = true; showQueueOverlay = false; showLyricsOverlay = false
                        }
                    },
                    onOpenLyrics = {
                        if (playbackState.currentTrack != null) {
                            showLyricsOverlay = !showLyricsOverlay; showQueueOverlay = false; showFullPlayer = false
                        }
                    },
                    onOpenQueue = { showQueueOverlay = !showQueueOverlay; showLyricsOverlay = false; showFullPlayer = false },
                    onShareTrack = viewModel::shareTrack,
                    onClearError = viewModel::clearPlaybackError
                )
            }

            if (showFullPlayer) {
                DesktopFullPlayerOverlay(
                    playbackState = playbackState,
                    lyricsState = lyricsState,
                    onDismiss = { showFullPlayer = false },
                    onTogglePlayPause = viewModel::togglePlayPause,
                    onSkipNext = viewModel::skipNext,
                    onSkipPrevious = viewModel::skipPrevious,
                    onSeekTo = viewModel::seekTo,
                    onTapLyricLine = viewModel::tapLyricLine,
                    onToggleShuffle = viewModel::toggleShuffle,
                    onCycleRepeat = viewModel::cycleRepeatMode,
                    onSetSpeed = viewModel::setPlaybackSpeed,
                    onSleepTimer = viewModel::startSleepTimer,
                    onToggleFavorite = viewModel::toggleFavorite,
                    onStartRadio = { tr -> viewModel.startSongRadio(tr); showFullPlayer = false },
                    onShareTrack = viewModel::shareTrack,
                    onOpenQueue = { showFullPlayer = false; showQueueOverlay = true },
                    onOpenTrackActions = { tr -> actionTrack = tr },
                    onLyricsVisibleChanged = viewModel::setLyricsScreenVisible
                )
            }
        }
    }

    // Global Dialogs & Popups
    actionTrack?.let { track ->
        DesktopSongActionsDialog(
            track = track,
            playlists = playlists,
            isJamActive = jamState.isInJam,
            onDismiss = { actionTrack = null },
            onPlayNext = { viewModel.playNext(track) },
            onAddToQueue = { viewModel.addToQueue(track) },
            onSendToJam = { viewModel.addJamQueueTrack(track) },
            onToggleFavorite = { viewModel.toggleFavorite(track) },
            onAddToPlaylist = { pid -> viewModel.addTrackToPlaylist(pid, track) },
            onCreatePlaylistAndAdd = { name -> viewModel.createPlaylist(name, initialTracks = listOf(track)) },
            onStartRadio = { viewModel.startSongRadio(track) },
            onGoToAlbum = {
                currentSection = DesktopNavSection.LIBRARY
                detailRoute = DesktopDetailRoute.AlbumDetail(track.album.ifBlank { "Single" })
            },
            onGoToArtist = {
                currentSection = DesktopNavSection.LIBRARY
                detailRoute = DesktopDetailRoute.ArtistDetail(track.artist.ifBlank { "Unknown Artist" })
            },
            onShare = { viewModel.shareTrack(track) },
            onShareToFriends = { viewModel.openShareTrackToFriends(track) },
            onCompress = { q -> viewModel.transcodeTrack(track, q) },
            onEditMetadata = { editingMetadataTrack = track },
            onDelete = { viewModel.deleteTrack(track) }
        )
    }

    actionOnline?.let { res ->
        DesktopOnlineSongActionsDialog(
            result = res,
            playlists = playlists,
            isFavorite = allTracks.any { it.title.equals(res.title, true) && it.artist.equals(res.artist, true) && it.isFavorite },
            isJamActive = jamState.isInJam,
            onDismiss = { actionOnline = null },
            onPlayNow = { viewModel.playOnlineResult(res) },
            onPlayNext = { viewModel.playNextOnlineResult(res) },
            onAddToQueue = { viewModel.queueOnlineResult(res) },
            onAddToJam = { viewModel.addJamQueueOnline(res) },
            onToggleFavorite = { viewModel.toggleFavoriteOnlineResult(res) },
            onDownload = { q -> viewModel.downloadOnlineResult(res, q) },
            onAddToPlaylist = { pid -> viewModel.downloadAndAddOnlineResultToPlaylist(res, pid) },
            onCreatePlaylistAndAdd = { name -> viewModel.createPlaylistAndAddOnlineResult(name, res) },
            onShare = { viewModel.shareOnlineResult(res) },
            onShareToFriends = { viewModel.openShareOnlineResultToFriends(res) }
        )
    }

    editingMetadataTrack?.let { tr ->
        DesktopEditMetadataDialog(
            track = tr,
            onDismiss = { editingMetadataTrack = null },
            onSave = { title, artist, album, genre, num ->
                viewModel.updateTrackMetadata(tr.id, title, artist, album, genre, num)
            }
        )
    }

    if (showCreatePlaylist) {
        DesktopCreatePlaylistDialog(
            onDismiss = { showCreatePlaylist = false },
            onCreate = { name, desc -> viewModel.createPlaylist(name, desc); showCreatePlaylist = false }
        )
    }

    renamingPlaylist?.let { pl ->
        DesktopRenamePlaylistDialog(
            playlist = pl,
            onDismiss = { renamingPlaylist = null },
            onSave = { n, d -> viewModel.renamePlaylist(pl.id, n, d); renamingPlaylist = null }
        )
    }

    startJamPlaylist?.let { pl ->
        val handle = (authState as? AuthUiState.SignedIn)?.session?.user?.resolvedUsernameOrNull ?: "Host"
        DesktopCreateJamDialog(
            defaultRoomName = "${pl.name} Jam",
            onDismiss = { startJamPlaylist = null },
            onCreate = { roomName, priv, maxP, pass, addQ, voteS, ctrl, thresh ->
                startJamPlaylist = null
                viewModel.startJamFromPlaylist(pl, roomName, handle, priv, maxP, pass, addQ, voteS, ctrl, thresh)
            }
        )
    }

    if (showDuplicatesDialog) {
        DesktopDuplicateTracksDialog(
            groups = duplicateGroups,
            onDismiss = { showDuplicatesDialog = false },
            onDeleteTrack = viewModel::deleteTrack
        )
    }

    friendShareTarget?.let { target ->
        DesktopShareToFriendsDialog(
            target = target,
            friends = socialState.friends,
            sendingFriendId = sendingFriendShareUserId,
            onDismiss = viewModel::dismissFriendSharePicker,
            onSendToFriend = viewModel::sendFriendShare
        )
    }

    sharePublishResult?.let { pub ->
        AlertDialog(
            onDismissRequest = { sharePublishResult = null },
            title = { Text("Share \"${pub.shareTitle}\"") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(pub.shareUrl, style = MaterialTheme.typography.bodyLarge, color = palette.accentBright)
                    Text(
                        if (pub.syncedRemotely) "Link synced to Spoopify cloud — opens in both Spoopify Android & Desktop."
                        else "Offline snapshot created.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    DesktopNotificationManager.copyToClipboard(pub.shareUrl)
                    sharePublishResult = null
                    scope.launch { snackbarHostState.showSnackbar("Copied link to clipboard") }
                }) {
                    Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Copy Link")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { DesktopNotificationManager.openInBrowser(pub.shareUrl) }) {
                        Icon(Icons.Default.OpenInBrowser, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Open")
                    }
                    TextButton(onClick = { sharePublishResult = null }) { Text("Done") }
                }
            }
        )
    }

    DesktopSharedContentOverlay(
        state = sharedContentState,
        playlists = playlists,
        onDismiss = viewModel::dismissSharedContent,
        onRetry = viewModel::retrySharedContent,
        onPlaySong = viewModel::playSharedSong,
        onPlayNextSong = viewModel::playNextSharedSong,
        onQueueSong = viewModel::queueSharedSong,
        onToggleFavoriteSong = { viewModel.toggleFavoriteSharedSong(it) },
        onDownloadSong = viewModel::downloadSharedSong,
        onAddSongToPlaylist = viewModel::addSharedSongToPlaylist,
        onCreatePlaylistAndAddSong = viewModel::createPlaylistAndAddSharedSong,
        onShareSong = viewModel::shareSharedSongLink,
        onShareSongToFriends = viewModel::openShareSharedSongToFriends,
        onPlayPlaylist = viewModel::playSharedPlaylist,
        onSavePlaylistToLibrary = viewModel::saveSharedPlaylistToLibrary,
        onSharePlaylist = viewModel::shareSharedPlaylistLink,
        onSharePlaylistToFriends = viewModel::openShareSharedPlaylistToFriends,
        onPlayNextPlaylistTrack = viewModel::playNextSharedPlaylistTrack,
        onQueuePlaylistTrack = viewModel::queueSharedPlaylistTrack,
        onDownloadPlaylistTrack = viewModel::downloadSharedPlaylistTrack
    )
}

@Composable
private fun DesktopSidebar(
    currentSection: DesktopNavSection,
    hasDetailRoute: Boolean,
    playlists: List<Playlist>,
    jamActive: Boolean,
    friendsBadge: Int,
    onSelectSection: (DesktopNavSection) -> Unit,
    onSelectPlaylist: (Playlist) -> Unit,
    onCreatePlaylist: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Column(
        modifier = Modifier
            .width(236.dp)
            .fillMaxHeight()
            .background(palette.navBg)
            .padding(vertical = 16.dp, horizontal = 10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Image(
                painter = painterResource("icon.png"),
                contentDescription = "Spoopify Icon",
                modifier = Modifier.size(30.dp).clip(RoundedCornerShape(7.dp))
            )
            Text(
                "Spoopify",
                style = MaterialTheme.typography.headlineMedium,
                color = palette.accentBright,
                fontWeight = FontWeight.ExtraBold
            )
        }
        Spacer(Modifier.height(8.dp))

        DesktopNavSection.entries.forEach { sec ->
            val selected = !hasDetailRoute && currentSection == sec
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) palette.accentSubtle else Color.Transparent)
                    .clickable { onSelectSection(sec) }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    sec.icon,
                    null,
                    tint = if (selected) palette.navSelected else palette.navUnselected,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    sec.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (selected) palette.textPrimary else palette.navUnselected,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                if (sec == DesktopNavSection.JAMS && jamActive) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(palette.success))
                } else if (sec == DesktopNavSection.FRIENDS && friendsBadge > 0) {
                    Box(Modifier.clip(CircleShape).background(palette.accent).padding(horizontal = 6.dp, vertical = 1.dp)) {
                        Text(friendsBadge.toString(), style = MaterialTheme.typography.labelSmall, color = palette.onAccent, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Divider(color = palette.divider)
        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("PLAYLISTS", style = MaterialTheme.typography.labelSmall, color = palette.textMuted, modifier = Modifier.weight(1f))
            IconButton(onClick = onCreatePlaylist, modifier = Modifier.size(26.dp)) {
                Icon(Icons.Default.Add, "New playlist", tint = palette.textSecondary, modifier = Modifier.size(16.dp))
            }
        }

        LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(vertical = 4.dp)) {
            items(playlists, key = { it.id }) { pl ->
                Text(
                    text = pl.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onSelectPlaylist(pl) }
                        .pointerHoverIcon(PointerIcon.Hand)
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                )
            }
        }
    }
}
