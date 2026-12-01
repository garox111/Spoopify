package com.spoopify.music

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.spoopify.music.domain.model.AlbumSummary
import com.spoopify.music.domain.model.ArtistSummary
import com.spoopify.music.domain.model.Playlist
import com.spoopify.music.ui.LibraryFilterTab
import com.spoopify.music.ui.MainViewModel
import com.spoopify.music.ui.components.EmbeddedPlayerSheet
import com.spoopify.music.ui.components.LocalAllowRemoteArtwork
import com.spoopify.music.ui.components.MiniPlayer
import com.spoopify.music.ui.components.ShareToFriendsSheet
import com.spoopify.music.ui.screens.CollectionDetailScreen
import com.spoopify.music.ui.screens.FullPlayerOverlay
import com.spoopify.music.ui.screens.HomeScreen
import com.spoopify.music.ui.screens.ImportScreen
import com.spoopify.music.ui.screens.LibraryScreen
import com.spoopify.music.ui.screens.LyricsScreen
import com.spoopify.music.ui.screens.PlaylistDetailScreen
import com.spoopify.music.ui.screens.QueueSheet
import com.spoopify.music.ui.screens.SearchScreen
import com.spoopify.music.ui.screens.SettingsScreen
import com.spoopify.music.ui.screens.SharedPlaylistScreen
import com.spoopify.music.ui.screens.SharedSongDialog
import com.spoopify.music.ui.screens.jam.JamActiveRoomScreen
import com.spoopify.music.ui.screens.jam.JamHomeScreen
import com.spoopify.music.ui.screens.social.FriendsScreen
import com.spoopify.music.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.ui.theme.SpoopifyTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private enum class MainTab(val label: String) {
    HOME("Home"),
    SEARCH("Search"),
    LIBRARY("Library"),
    FRIENDS("Friends"),
    JAMS("Jams")
}

private sealed interface SubScreen {
    data class PlaylistDetail(val playlistId: String) : SubScreen
    data object SharedPlaylist : SubScreen
    data class AlbumDetail(val album: AlbumSummary) : SubScreen
    data class ArtistDetail(val artist: ArtistSummary) : SubScreen
    data object ImportManager : SubScreen
    data object Settings : SubScreen
}

class MainActivity : ComponentActivity() {
    private val deepLinkDataFlow = MutableStateFlow<String?>(null)
    private val openChatUserIdFlow = MutableStateFlow<String?>(null)

    private fun extractNotificationChatSender(intent: Intent?): String? {
        if (intent?.action != com.spoopify.music.social.ChatNotificationManager.ACTION_OPEN_DIRECT_CHAT) {
            return null
        }
        return intent.getStringExtra(com.spoopify.music.social.ChatNotificationManager.EXTRA_CHAT_SENDER_ID)
            ?.takeIf { it.isNotBlank() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as SpoopifyApp).container
        deepLinkDataFlow.value = intent?.dataString
        openChatUserIdFlow.value = extractNotificationChatSender(intent)

        setContent {
            val viewModel: MainViewModel = viewModel(factory = MainViewModel.Factory(container))
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val deepLinkData by deepLinkDataFlow.collectAsStateWithLifecycle()
            val openChatUserId by openChatUserIdFlow.collectAsStateWithLifecycle()

            LaunchedEffect(deepLinkData) {
                deepLinkData?.let { raw ->
                    viewModel.handleIncomingDeepLink(raw)
                    deepLinkDataFlow.value = null
                }
            }

            LaunchedEffect(openChatUserId) {
                openChatUserId?.let { senderId ->
                    viewModel.openDirectChatFromNotification(senderId)
                    openChatUserIdFlow.value = null
                }
            }

            SpoopifyTheme(
                themePreset = settings.themePreset,
                customTheme = settings.customTheme,
                darkTheme = settings.darkMode
            ) {
                SpoopifyRoot(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        deepLinkDataFlow.value = intent.dataString
        extractNotificationChatSender(intent)?.let { senderId ->
            openChatUserIdFlow.value = senderId
        }
    }
}

@Composable
private fun SpoopifyRoot(viewModel: MainViewModel) {
    val palette = LocalSpoopifyPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()
    val lyricsState by viewModel.lyricsState.collectAsStateWithLifecycle()
    val equalizerState by viewModel.equalizerState.collectAsStateWithLifecycle()
    val queue by viewModel.queue.collectAsStateWithLifecycle()
    val currentQueueIndex by viewModel.currentQueueIndex.collectAsStateWithLifecycle()

    val allTracks by viewModel.allTracks.collectAsStateWithLifecycle()
    val favoriteTracks by viewModel.favoriteTracks.collectAsStateWithLifecycle()
    val recentlyPlayed by viewModel.recentlyPlayed.collectAsStateWithLifecycle()
    val recentlyAdded by viewModel.recentlyAdded.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val albums by viewModel.albums.collectAsStateWithLifecycle()
    val artists by viewModel.artists.collectAsStateWithLifecycle()
    val dailyMixes by viewModel.dailyMixes.collectAsStateWithLifecycle()
    val duplicateGroups by viewModel.duplicateGroups.collectAsStateWithLifecycle()
    val searchHistory by viewModel.searchHistory.collectAsStateWithLifecycle()
    val importJobs by viewModel.importJobs.collectAsStateWithLifecycle()

    val libraryTab by viewModel.libraryTab.collectAsStateWithLifecycle()
    val sortOption by viewModel.sortOption.collectAsStateWithLifecycle()
    val sortAscending by viewModel.sortAscending.collectAsStateWithLifecycle()
    val libraryFilterQuery by viewModel.libraryFilterQuery.collectAsStateWithLifecycle()
    val sortedLibraryTracks by viewModel.sortedLibraryTracks.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val spotifyPreview by viewModel.spotifyPreview.collectAsStateWithLifecycle()
    val spotifyPreviewError by viewModel.spotifyPreviewError.collectAsStateWithLifecycle()
    val isLookingUpLink by viewModel.isLookingUpLink.collectAsStateWithLifecycle()
    val onlineEngine by viewModel.onlineEngine.collectAsStateWithLifecycle()
    val onlineResults by viewModel.onlineResults.collectAsStateWithLifecycle()
    val isSearchingOnline by viewModel.isSearchingOnline.collectAsStateWithLifecycle()
    val onlineSearchError by viewModel.onlineSearchError.collectAsStateWithLifecycle()
    val onlineSearchStatus by viewModel.onlineSearchStatus.collectAsStateWithLifecycle()
    val activeDownloads by viewModel.activeDownloads.collectAsStateWithLifecycle()
    val ytDlpRuntimeInfo by viewModel.ytDlpRuntimeInfo.collectAsStateWithLifecycle()
    val ytDlpUpdateStatus by viewModel.ytDlpUpdateStatus.collectAsStateWithLifecycle()
    val embeddedPlayerState by viewModel.embeddedPlayerState.collectAsStateWithLifecycle()
    val authState by viewModel.authState.collectAsStateWithLifecycle()
    val jamState by viewModel.jamState.collectAsStateWithLifecycle()
    val socialState by viewModel.socialState.collectAsStateWithLifecycle()
    val pendingInviteCode by viewModel.pendingInviteCode.collectAsStateWithLifecycle()
    val pendingInvitePasscode by viewModel.pendingInvitePasscode.collectAsStateWithLifecycle()
    val navigateToJams by viewModel.navigateToJamsRequested.collectAsStateWithLifecycle()
    val navigateToFriends by viewModel.navigateToFriendsRequested.collectAsStateWithLifecycle()
    val sharedContentState by viewModel.sharedContentState.collectAsStateWithLifecycle()
    val openSharedPlaylist by viewModel.openSharedPlaylistRequested.collectAsStateWithLifecycle()
    val friendShareTarget by viewModel.friendShareTarget.collectAsStateWithLifecycle()
    val sendingFriendShareUserId by viewModel.sendingFriendShareUserId.collectAsStateWithLifecycle()
    val networkStatus by viewModel.networkStatus.collectAsStateWithLifecycle()
    val networkUsage by viewModel.networkUsage.collectAsStateWithLifecycle()

    var currentTab by remember { mutableStateOf(MainTab.HOME) }
    var activeSubScreen by remember { mutableStateOf<SubScreen?>(null) }
    var showFullPlayer by remember { mutableStateOf(false) }
    var showLyricsScreen by remember { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var jamStartPlaylistTarget by remember { mutableStateOf<Playlist?>(null) }

    val startJamWithPlaylist: (Playlist) -> Unit = { playlist ->
        val signedInHandle = jamState.currentUsername
            ?: socialState.myUsername
            ?: (authState as? com.spoopify.music.domain.model.AuthUiState.SignedIn)?.session?.user?.resolvedUsernameOrNull
        if (authState !is com.spoopify.music.domain.model.AuthUiState.SignedIn || signedInHandle.isNullOrBlank()) {
            activeSubScreen = null
            currentTab = MainTab.JAMS
            scope.launch { snackbarHostState.showSnackbar("Sign in & set a username to start a playlist Jam") }
        } else {
            jamStartPlaylistTarget = playlist
        }
    }

    LaunchedEffect(playbackState.currentTrack) {
        if (playbackState.currentTrack == null) {
            showLyricsScreen = false
        }
    }

    LaunchedEffect(showLyricsScreen, playbackState.currentTrack?.id) {
        viewModel.setLyricsScreenVisible(showLyricsScreen && playbackState.currentTrack != null)
    }

    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { viewModel.setLyricsScreenVisible(false) }
    }

    // Request notification permission gracefully on Android 13+ so background media controls appear
    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    val audioPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    val audioPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.scanDeviceMediaStore()
            activeSubScreen = SubScreen.ImportManager
        }
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(playbackState.errorMessage) {
        playbackState.errorMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearPlaybackError()
        }
    }

    LaunchedEffect(pendingInviteCode, navigateToJams) {
        if (!pendingInviteCode.isNullOrBlank() || navigateToJams) {
            showLyricsScreen = false
            showFullPlayer = false
            activeSubScreen = null
            currentTab = MainTab.JAMS
            if (navigateToJams) viewModel.consumeNavigateToJams()
        }
    }

    LaunchedEffect(navigateToFriends) {
        if (navigateToFriends) {
            showLyricsScreen = false
            showFullPlayer = false
            activeSubScreen = null
            currentTab = MainTab.FRIENDS
            viewModel.consumeNavigateToFriends()
        }
    }

    LaunchedEffect(openSharedPlaylist) {
        if (openSharedPlaylist) {
            showLyricsScreen = false
            showFullPlayer = false
            activeSubScreen = SubScreen.SharedPlaylist
            viewModel.consumeOpenSharedPlaylist()
        }
    }

    LaunchedEffect(Unit) {
        viewModel.shareSheetEvents.collect { result ->
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, result.shareTitle)
                putExtra(Intent.EXTRA_TEXT, result.shareMessage)
            }
            context.startActivity(Intent.createChooser(shareIntent, "Share via Spoopify"))
            result.warningMessage?.let { warn ->
                snackbarHostState.showSnackbar(warn)
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.friendShareEvents.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    LaunchedEffect(jamState.errorMessage, jamState.infoMessage, authState) {
        val err = jamState.errorMessage
        val info = jamState.infoMessage
        if (!err.isNullOrBlank()) {
            snackbarHostState.showSnackbar(err)
            viewModel.clearJamMessages()
        } else if (!info.isNullOrBlank() && authState is com.spoopify.music.domain.model.AuthUiState.SignedIn) {
            snackbarHostState.showSnackbar(info)
            viewModel.clearJamMessages()
        }
    }

    LaunchedEffect(socialState.errorMessage, socialState.infoMessage) {
        val err = socialState.errorMessage
        val info = socialState.infoMessage
        if (!err.isNullOrBlank()) {
            snackbarHostState.showSnackbar(err)
            viewModel.clearSocialNotices()
        } else if (!info.isNullOrBlank()) {
            snackbarHostState.showSnackbar(info)
            viewModel.clearSocialNotices()
        }
    }

    BackHandler(enabled = showLyricsScreen || showFullPlayer || activeSubScreen != null) {
        when {
            showLyricsScreen -> showLyricsScreen = false
            showFullPlayer -> showFullPlayer = false
            activeSubScreen == SubScreen.SharedPlaylist -> {
                activeSubScreen = null
                viewModel.dismissSharedContent()
            }
            activeSubScreen != null -> activeSubScreen = null
        }
    }

    val openScanFlow = {
        val granted = ContextCompat.checkSelfPermission(context, audioPerm) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            viewModel.scanDeviceMediaStore()
            activeSubScreen = SubScreen.ImportManager
        } else {
            audioPermLauncher.launch(audioPerm)
        }
    }

    val allowRemoteArtwork = !settings.wifiOnlyArtwork || !networkStatus.isMetered
    val isDataSaverActive = settings.dataSaverEnabled || (settings.autoDataSaverOnMobile && networkStatus.isMetered)

    androidx.compose.runtime.CompositionLocalProvider(LocalAllowRemoteArtwork provides allowRemoteArtwork) {
    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = palette.bgMain,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                Column {
                    val activeRoom = jamState.activeRoom
                    if (activeRoom != null && (currentTab != MainTab.JAMS || activeSubScreen != null)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(palette.accent.copy(alpha = 0.16f))
                                .clickable {
                                    activeSubScreen = null
                                    currentTab = MainTab.JAMS
                                }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Groups,
                                    contentDescription = null,
                                    tint = palette.accent,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "In Jam: ${activeRoom.roomName} (${jamState.participants.size})",
                                    color = palette.textPrimary,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = "Open",
                                color = palette.accent,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    val showMini = playbackState.currentTrack != null &&
                        !showFullPlayer &&
                        !(jamState.isInJam && currentTab == MainTab.JAMS && activeSubScreen == null)
                    AnimatedVisibility(
                        visible = showMini,
                        enter = slideInVertically { it } + fadeIn(),
                        exit = slideOutVertically { it } + fadeOut()
                    ) {
                        MiniPlayer(
                            state = playbackState,
                            onOpenFullPlayer = { showFullPlayer = true },
                            onTogglePlayPause = { viewModel.togglePlayPause() },
                            onNext = { viewModel.skipNext() },
                            onToggleFavorite = {
                                playbackState.currentTrack?.let { viewModel.toggleFavorite(it) }
                            }
                        )
                    }

                    NavigationBar(
                        containerColor = palette.navBg.copy(alpha = 0.98f)
                    ) {
                        NavigationBarItem(
                            selected = currentTab == MainTab.HOME && activeSubScreen == null,
                            onClick = {
                                activeSubScreen = null
                                currentTab = MainTab.HOME
                            },
                            icon = { Icon(Icons.Rounded.Home, contentDescription = "Home") },
                            label = { Text("Home") },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = palette.navSelected,
                                selectedTextColor = palette.navSelected,
                                unselectedIconColor = palette.navUnselected,
                                unselectedTextColor = palette.navUnselected,
                                indicatorColor = Color.Transparent
                            )
                        )
                        NavigationBarItem(
                            selected = currentTab == MainTab.SEARCH && activeSubScreen == null,
                            onClick = {
                                activeSubScreen = null
                                currentTab = MainTab.SEARCH
                            },
                            icon = { Icon(Icons.Rounded.Search, contentDescription = "Search") },
                            label = { Text("Search") },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = palette.navSelected,
                                selectedTextColor = palette.navSelected,
                                unselectedIconColor = palette.navUnselected,
                                unselectedTextColor = palette.navUnselected,
                                indicatorColor = Color.Transparent
                            )
                        )
                        NavigationBarItem(
                            selected = currentTab == MainTab.LIBRARY && activeSubScreen == null,
                            onClick = {
                                activeSubScreen = null
                                currentTab = MainTab.LIBRARY
                            },
                            icon = { Icon(Icons.Rounded.LibraryMusic, contentDescription = "Library") },
                            label = { Text("Library") },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = palette.navSelected,
                                selectedTextColor = palette.navSelected,
                                unselectedIconColor = palette.navUnselected,
                                unselectedTextColor = palette.navUnselected,
                                indicatorColor = Color.Transparent
                            )
                        )
                        NavigationBarItem(
                            selected = currentTab == MainTab.FRIENDS && activeSubScreen == null,
                            onClick = {
                                activeSubScreen = null
                                currentTab = MainTab.FRIENDS
                            },
                            icon = {
                                val badgeCount = socialState.pendingBadgeCount
                                androidx.compose.material3.BadgedBox(
                                    badge = {
                                        if (badgeCount > 0) {
                                            androidx.compose.material3.Badge(
                                                containerColor = palette.accent,
                                                contentColor = palette.onAccent
                                            ) {
                                                Text(if (badgeCount > 9) "9+" else badgeCount.toString())
                                            }
                                        }
                                    }
                                ) {
                                    Icon(Icons.Rounded.People, contentDescription = "Friends")
                                }
                            },
                            label = { Text("Friends", maxLines = 1, softWrap = false) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = palette.navSelected,
                                selectedTextColor = palette.navSelected,
                                unselectedIconColor = palette.navUnselected,
                                unselectedTextColor = palette.navUnselected,
                                indicatorColor = Color.Transparent
                            )
                        )
                        NavigationBarItem(
                            selected = currentTab == MainTab.JAMS && activeSubScreen == null,
                            onClick = {
                                activeSubScreen = null
                                currentTab = MainTab.JAMS
                            },
                            icon = { Icon(Icons.Rounded.Groups, contentDescription = "Jams") },
                            label = { Text(if (jamState.isInJam) "Jam • Live" else "Jams", maxLines = 1, softWrap = false) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = palette.navSelected,
                                selectedTextColor = palette.navSelected,
                                unselectedIconColor = palette.navUnselected,
                                unselectedTextColor = palette.navUnselected,
                                indicatorColor = Color.Transparent
                            )
                        )
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (val sub = activeSubScreen) {
                    is SubScreen.PlaylistDetail -> {
                        val playlist = playlists.find { it.id == sub.playlistId }
                        if (playlist != null) {
                            val plTracks by viewModel.observePlaylistTracks(playlist.id)
                                .collectAsStateWithLifecycle(initialValue = emptyList())
                            PlaylistDetailScreen(
                                playlist = playlist,
                                tracks = plTracks,
                                allPlaylists = playlists,
                                currentTrackId = playbackState.currentTrack?.id,
                                onBack = { activeSubScreen = null },
                                onPlayAll = { shuffle, startIdx ->
                                    viewModel.playPlaylist(playlist, plTracks, shuffle, startIdx)
                                },
                                onRenamePlaylist = { name, desc ->
                                    viewModel.renamePlaylist(playlist.id, name, desc)
                                },
                                onMoveTrack = { from, to ->
                                    viewModel.moveTrackInPlaylist(playlist.id, from, to)
                                },
                                onRemoveTrack = { track ->
                                    viewModel.removeTrackFromPlaylist(playlist.id, track.id)
                                },
                                onToggleFavorite = viewModel::toggleFavorite,
                                onPlayNext = {
                                    viewModel.playNext(it)
                                    scope.launch { snackbarHostState.showSnackbar("Playing next: ${it.title}") }
                                },
                                onAddToQueue = {
                                    viewModel.addToQueue(it)
                                    scope.launch { snackbarHostState.showSnackbar("Added to queue: ${it.title}") }
                                },
                                onAddTrackToPlaylist = { pl, t -> viewModel.addTrackToPlaylist(pl.id, t) },
                                onCreatePlaylistAndAdd = { name, t -> viewModel.createPlaylist(name, "", listOf(t)) },
                                onUpdateMetadata = viewModel::updateTrackMetadata,
                                onSharePlaylist = { viewModel.sharePlaylist(playlist) },
                                onSharePlaylistToFriends = { viewModel.openSharePlaylistToFriends(playlist) },
                                onAddPlaylistToQueue = {
                                    viewModel.addPlaylistToQueue(playlist) {
                                        scope.launch { snackbarHostState.showSnackbar("Playlist is empty") }
                                    }
                                    if (plTracks.isNotEmpty()) {
                                        scope.launch { snackbarHostState.showSnackbar("Added \"${playlist.name}\" (${plTracks.size} songs) to queue") }
                                    }
                                },
                                onAddPlaylistToJamQueue = if (jamState.isInJam && jamState.canAddToQueue) {
                                    {
                                        viewModel.addPlaylistToJamQueue(playlist) {
                                            scope.launch { snackbarHostState.showSnackbar("Playlist is empty") }
                                        }
                                    }
                                } else null,
                                onStartJamFromPlaylist = { startJamWithPlaylist(playlist) },
                                onShareTrack = viewModel::shareTrack,
                                onShareTrackToFriends = viewModel::openShareTrackToFriends,
                                onStartTrackRadio = { track ->
                                    viewModel.startSongRadio(track)
                                    scope.launch { snackbarHostState.showSnackbar("Starting ${track.title} Radio") }
                                }
                            )
                        } else {
                            activeSubScreen = null
                        }
                    }

                    SubScreen.SharedPlaylist -> {
                        SharedPlaylistScreen(
                            state = sharedContentState,
                            currentTrackTitle = playbackState.currentTrack?.title,
                            allTracks = allTracks,
                            playlists = playlists,
                            onBack = {
                                activeSubScreen = null
                                viewModel.dismissSharedContent()
                            },
                            onPlayTrack = { pl, idx ->
                                viewModel.playSharedPlaylist(pl, shuffle = false, startIndex = idx)
                            },
                            onPlayAll = { pl, shuffle ->
                                viewModel.playSharedPlaylist(pl, shuffle = shuffle, startIndex = 0)
                            },
                            onPlayNextTrack = { pl, item ->
                                viewModel.playNextSharedPlaylistTrack(pl, item)
                                scope.launch { snackbarHostState.showSnackbar("Playing next: ${item.title}") }
                            },
                            onQueueTrack = { pl, item ->
                                viewModel.queueSharedPlaylistTrack(pl, item)
                                scope.launch { snackbarHostState.showSnackbar("Added to queue: ${item.title}") }
                            },
                            onToggleFavoriteTrack = { pl, item ->
                                val added = viewModel.toggleFavoriteSharedPlaylistTrack(pl, item)
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        if (added) "Added to Favorites: ${item.title}" else "Removed from Favorites: ${item.title}"
                                    )
                                }
                            },
                            onDownloadTrack = { pl, item ->
                                viewModel.downloadSharedPlaylistTrack(pl, item)
                                scope.launch { snackbarHostState.showSnackbar("Downloading: ${item.title}") }
                            },
                            onAddTrackToPlaylist = { pl, item, targetPl ->
                                viewModel.addSharedPlaylistTrackToPlaylist(pl, item, targetPl.id)
                                scope.launch { snackbarHostState.showSnackbar("Saving & adding to ${targetPl.name}...") }
                            },
                            onCreatePlaylistAndAddTrack = { name, pl, item ->
                                viewModel.createPlaylistAndAddSharedPlaylistTrack(name, pl, item)
                                scope.launch { snackbarHostState.showSnackbar("Created \"$name\" and adding ${item.title}...") }
                            },
                            onSavePlaylist = { pl ->
                                viewModel.saveSharedPlaylistToLibrary(pl)
                                scope.launch { snackbarHostState.showSnackbar("Saving \"${pl.name}\" to Library...") }
                            },
                            onSharePlaylist = viewModel::shareSharedPlaylistLink,
                            onSharePlaylistToFriends = viewModel::openShareSharedPlaylistToFriends,
                            onRetry = viewModel::retrySharedContent
                        )
                    }

                    is SubScreen.AlbumDetail -> {
                        val albumTracks = remember(allTracks, sub.album) {
                            allTracks.filter { it.album == sub.album.name }
                                .sortedWith(compareBy({ it.trackNumber }, { it.title }))
                        }
                        CollectionDetailScreen(
                            title = sub.album.name,
                            subtitle = sub.album.artist,
                            artworkPath = sub.album.artworkPath,
                            tracks = albumTracks,
                            allPlaylists = playlists,
                            currentTrackId = playbackState.currentTrack?.id,
                            onBack = { activeSubScreen = null },
                            onPlayTrack = viewModel::playTrack,
                            onPlayAll = viewModel::playTracks,
                            onToggleFavorite = viewModel::toggleFavorite,
                            onPlayNext = viewModel::playNext,
                            onAddToQueue = viewModel::addToQueue,
                            onAddTrackToPlaylist = { pl, t -> viewModel.addTrackToPlaylist(pl.id, t) },
                            onCreatePlaylistAndAdd = { name, t -> viewModel.createPlaylist(name, "", listOf(t)) },
                            onUpdateMetadata = viewModel::updateTrackMetadata,
                            onDeleteTrack = viewModel::deleteTrack,
                            onShareTrack = viewModel::shareTrack,
                            onShareTrackToFriends = viewModel::openShareTrackToFriends,
                            onStartTrackRadio = { track ->
                                viewModel.startSongRadio(track)
                                scope.launch { snackbarHostState.showSnackbar("Starting ${track.title} Radio") }
                            }
                        )
                    }

                    is SubScreen.ArtistDetail -> {
                        val artistTracks = remember(allTracks, sub.artist) {
                            allTracks.filter { it.artist == sub.artist.name }
                                .sortedBy { it.title.lowercase() }
                        }
                        CollectionDetailScreen(
                            title = sub.artist.name,
                            subtitle = "${sub.artist.albumCount} albums",
                            artworkPath = sub.artist.artworkPath,
                            tracks = artistTracks,
                            allPlaylists = playlists,
                            currentTrackId = playbackState.currentTrack?.id,
                            onBack = { activeSubScreen = null },
                            onPlayTrack = viewModel::playTrack,
                            onPlayAll = viewModel::playTracks,
                            onToggleFavorite = viewModel::toggleFavorite,
                            onPlayNext = viewModel::playNext,
                            onAddToQueue = viewModel::addToQueue,
                            onAddTrackToPlaylist = { pl, t -> viewModel.addTrackToPlaylist(pl.id, t) },
                            onCreatePlaylistAndAdd = { name, t -> viewModel.createPlaylist(name, "", listOf(t)) },
                            onUpdateMetadata = viewModel::updateTrackMetadata,
                            onDeleteTrack = viewModel::deleteTrack,
                            onShareTrack = viewModel::shareTrack,
                            onShareTrackToFriends = viewModel::openShareTrackToFriends,
                            onStartTrackRadio = { track ->
                                viewModel.startSongRadio(track)
                                scope.launch { snackbarHostState.showSnackbar("Starting ${track.title} Radio") }
                            }
                        )
                    }

                    SubScreen.ImportManager -> {
                        val (tracksBytes, artBytes) = remember(importJobs, allTracks) {
                            viewModel.getStorageStats()
                        }
                        ImportScreen(
                            jobs = importJobs,
                            storageTracksBytes = tracksBytes,
                            storageArtworkBytes = artBytes,
                            isSpotifyUrl = viewModel::isSpotifyUrl,
                            isLookingUpLink = isLookingUpLink,
                            spotifyPreview = spotifyPreview,
                            spotifyPreviewError = spotifyPreviewError,
                            onBack = { activeSubScreen = null },
                            onImportFiles = viewModel::importLocalFiles,
                            onImportFolder = viewModel::importLocalFolder,
                            onScanDevice = viewModel::scanDeviceMediaStore,
                            onImportUrl = viewModel::importFromUrl,
                            onLookupSpotifyLink = viewModel::lookupSpotifyLinkMetadata,
                            onCancelJob = viewModel::cancelImportJob,
                            onRetryJob = viewModel::retryImportJob,
                            onRemoveJob = viewModel::removeImportJob,
                            onClearFinished = viewModel::clearFinishedImportJobs
                        )
                    }

                    SubScreen.Settings -> {
                        val (tracksBytes, artBytes) = remember(allTracks) {
                            viewModel.getStorageStats()
                        }
                        val resolvedAccountUsername = socialState.myUsername
                            ?: (authState as? com.spoopify.music.domain.model.AuthUiState.SignedIn)
                                ?.session?.user?.resolvedUsernameOrNull
                        SettingsScreen(
                            settings = settings,
                            equalizerState = equalizerState,
                            storageTracksBytes = tracksBytes,
                            storageArtworkBytes = artBytes,
                            authState = authState,
                            accountUsername = resolvedAccountUsername,
                            isAccountBusy = socialState.isBusy,
                            onOpenSignIn = {
                                activeSubScreen = null
                                currentTab = MainTab.FRIENDS
                            },
                            onChangeUsername = { newName ->
                                viewModel.claimUsername(newName)
                            },
                            onSignOut = {
                                viewModel.signOutJam()
                            },
                            onSetShareListeningActivity = viewModel::setShareListeningActivity,
                            onBack = { activeSubScreen = null },
                            onOpenImport = { activeSubScreen = SubScreen.ImportManager },
                            onSetDarkMode = viewModel::setDarkMode,
                            onSelectThemePreset = viewModel::selectThemePreset,
                            onUpdateCustomTheme = viewModel::updateCustomTheme,
                            onResetCustomTheme = viewModel::resetCustomTheme,
                            onSetAutoplayEnabled = viewModel::setAutoplayEnabled,
                            onSetAutoplaySource = viewModel::setAutoplaySource,
                            onSetCrossfadeSeconds = viewModel::setCrossfadeSeconds,
                            onSetGaplessPlayback = viewModel::setGaplessPlayback,
                            onSetVolumeNormalization = viewModel::setVolumeNormalization,
                            onSetPlaybackSpeed = viewModel::setPlaybackSpeed,
                            onSetAudioQuality = viewModel::setAudioQuality,
                            onSetRestoreQueueOnStart = viewModel::setRestoreQueueOnStart,
                            onSetEqualizerEnabled = viewModel::setEqualizerEnabled,
                            onSelectEqPreset = viewModel::selectEqualizerPreset,
                            onSetEqBand = viewModel::setEqualizerBand,
                            onSetBassBoost = viewModel::setBassBoostStrength,
                            ytDlpRuntimeInfo = ytDlpRuntimeInfo,
                            ytDlpUpdateStatus = ytDlpUpdateStatus,
                            onUpdateYtDlp = viewModel::updateYtDlpRuntime,
                            networkStatus = networkStatus,
                            networkUsage = networkUsage,
                            onSetDataSaverEnabled = viewModel::setDataSaverEnabled,
                            onSetAutoDataSaverOnMobile = viewModel::setAutoDataSaverOnMobile,
                            onSetWifiOnlyArtwork = viewModel::setWifiOnlyArtwork,
                            onResetNetworkStats = {
                                viewModel.resetNetworkUsageStats()
                                scope.launch { snackbarHostState.showSnackbar("Session network stats reset") }
                            },
                            onClearHttpCache = {
                                val freed = viewModel.clearHttpCache()
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        "Cleared ${com.spoopify.music.data.network.NetworkUsageSnapshot.formatBytes(freed)} of HTTP cache"
                                    )
                                }
                            }
                        )
                    }

                    null -> {
                        when (currentTab) {
                            MainTab.HOME -> HomeScreen(
                                allTracks = allTracks,
                                favoriteTracks = favoriteTracks,
                                recentlyPlayed = recentlyPlayed,
                                recentlyAdded = recentlyAdded,
                                playlists = playlists,
                                albums = albums,
                                dailyMixes = dailyMixes,
                                playbackState = playbackState,
                                onPlayTrack = viewModel::playTrack,
                                onPlayMix = { mix ->
                                    viewModel.playMix(mix)
                                    scope.launch { snackbarHostState.showSnackbar("Playing ${mix.title}") }
                                },
                                onTogglePlayPause = viewModel::togglePlayPause,
                                onOpenPlaylist = { pl -> activeSubScreen = SubScreen.PlaylistDetail(pl.id) },
                                onOpenAlbum = { al -> activeSubScreen = SubScreen.AlbumDetail(al) },
                                onOpenFavorites = {
                                    viewModel.setLibraryTab(LibraryFilterTab.FAVORITES)
                                    currentTab = MainTab.LIBRARY
                                },
                                onOpenImport = { activeSubScreen = SubScreen.ImportManager },
                                onOpenSettings = { activeSubScreen = SubScreen.Settings },
                                onScanDevice = openScanFlow,
                                onOpenFullPlayer = { showFullPlayer = true },
                                onShuffleAll = { viewModel.playTracks(allTracks, shuffle = true, sourceLabel = "Library Shuffle") },
                                onOpenJams = { currentTab = MainTab.JAMS },
                                isDataSaverActive = isDataSaverActive
                            )

                            MainTab.SEARCH -> {
                                val trimmed = searchQuery.trim().lowercase()
                                val isUrl = trimmed.startsWith("http://") || trimmed.startsWith("https://")
                                SearchScreen(
                                    query = searchQuery,
                                    onQueryChange = {
                                        viewModel.setSearchQuery(it)
                                        viewModel.clearSpotifyPreview()
                                    },
                                    onCommitQuery = viewModel::saveSearchHistory,
                                    searchHistory = searchHistory,
                                    onRemoveHistory = viewModel::removeSearchHistory,
                                    onClearHistory = viewModel::clearSearchHistory,
                                    allTracks = allTracks,
                                    playlists = playlists,
                                    albums = albums,
                                    artists = artists,
                                    currentTrackId = playbackState.currentTrack?.id,
                                    currentTrackSourceUrl = playbackState.currentTrack?.sourceUrl,
                                    isCurrentTrackBuffering = playbackState.isBuffering,
                                    isSpotifyUrl = viewModel.isSpotifyUrl(searchQuery),
                                    isUrlQuery = isUrl,
                                    isLookingUpLink = isLookingUpLink,
                                    spotifyPreview = spotifyPreview,
                                    spotifyPreviewError = spotifyPreviewError,
                                    onLookupSpotifyLink = viewModel::lookupSpotifyLinkMetadata,
                                    onImportDirectUrl = { url ->
                                        viewModel.importFromUrl(url)
                                        activeSubScreen = SubScreen.ImportManager
                                    },
                                    onlineEngine = onlineEngine,
                                    onSelectOnlineEngine = viewModel::setOnlineSearchEngine,
                                    onlineResults = onlineResults,
                                    isSearchingOnline = isSearchingOnline,
                                    onlineSearchError = onlineSearchError,
                                    onlineSearchStatus = onlineSearchStatus,
                                    onSearchOnline = viewModel::searchOnline,
                                    onClearOnlineResults = viewModel::clearOnlineResults,
                                    onPlayOnlineResult = viewModel::playOnlineResult,
                                    onPlayNextOnlineResult = { res ->
                                        viewModel.playNextOnlineResult(res)
                                        scope.launch { snackbarHostState.showSnackbar("Playing next: ${res.title}") }
                                    },
                                    onDownloadOnlineResult = { res ->
                                        if (viewModel.downloadOnlineResult(res)) {
                                            scope.launch { snackbarHostState.showSnackbar("Downloading: ${res.title}") }
                                        }
                                    },
                                    onQueueOnlineResult = { res ->
                                        viewModel.queueOnlineResult(res)
                                        scope.launch { snackbarHostState.showSnackbar("Added to queue: ${res.title}") }
                                    },
                                    onToggleFavoriteOnlineResult = { res ->
                                        val added = viewModel.toggleFavoriteOnlineResult(res)
                                        scope.launch {
                                            snackbarHostState.showSnackbar(
                                                if (added) "Added to Favorites: ${res.title}" else "Removed from Favorites: ${res.title}"
                                            )
                                        }
                                    },
                                    onAddOnlineResultToPlaylist = { res, pl ->
                                        viewModel.downloadAndAddOnlineResultToPlaylist(res, pl.id)
                                        scope.launch { snackbarHostState.showSnackbar("Saving & adding to ${pl.name}...") }
                                    },
                                    onCreatePlaylistAndAddOnlineResult = { name, res ->
                                        viewModel.createPlaylistAndAddOnlineResult(name, res)
                                        scope.launch { snackbarHostState.showSnackbar("Created \"$name\" and adding ${res.title}...") }
                                    },
                                    onShareOnlineResult = viewModel::shareOnlineResult,
                                    onShareOnlineResultToFriends = viewModel::openShareOnlineResultToFriends,
                                    activeDownloadJobs = importJobs,
                                    activeDownloads = activeDownloads,
                                    onCancelImportJob = viewModel::cancelImportJob,
                                    onCancelActiveDownload = viewModel::cancelActiveDownload,
                                    audioQuality = settings.audioQuality,
                                    onSetAudioQuality = viewModel::setAudioQuality,
                                    onPlayTrack = viewModel::playTrack,
                                    onToggleFavorite = viewModel::toggleFavorite,
                                    onPlayNext = {
                                        viewModel.playNext(it)
                                        scope.launch { snackbarHostState.showSnackbar("Playing next: ${it.title}") }
                                    },
                                    onAddToQueue = {
                                        viewModel.addToQueue(it)
                                        scope.launch { snackbarHostState.showSnackbar("Added to queue: ${it.title}") }
                                    },
                                    onAddTrackToPlaylist = { pl, t -> viewModel.addTrackToPlaylist(pl.id, t) },
                                    onCreatePlaylistAndAdd = { name, t -> viewModel.createPlaylist(name, "", listOf(t)) },
                                    onUpdateMetadata = viewModel::updateTrackMetadata,
                                    onCompressTrack = { track, profile ->
                                        viewModel.transcodeTrack(track, profile)
                                        scope.launch { snackbarHostState.showSnackbar("Compressing ${track.title} to ${profile.displayName}...") }
                                    },
                                    onDeleteTrack = viewModel::deleteTrack,
                                    onOpenPlaylist = { pl -> activeSubScreen = SubScreen.PlaylistDetail(pl.id) },
                                    onOpenAlbum = { al -> activeSubScreen = SubScreen.AlbumDetail(al) },
                                    onOpenArtist = { ar -> activeSubScreen = SubScreen.ArtistDetail(ar) },
                                    onShareTrack = viewModel::shareTrack,
                                    onShareTrackToFriends = viewModel::openShareTrackToFriends,
                                    onStartTrackRadio = { track ->
                                        viewModel.startSongRadio(track)
                                        scope.launch { snackbarHostState.showSnackbar("Starting ${track.title} Radio") }
                                    }
                                )
                            }

                            MainTab.LIBRARY -> LibraryScreen(
                                selectedTab = libraryTab,
                                onSelectTab = viewModel::setLibraryTab,
                                tracks = sortedLibraryTracks,
                                filterQuery = libraryFilterQuery,
                                onFilterQueryChange = viewModel::setLibraryFilterQuery,
                                playlists = playlists,
                                albums = albums,
                                artists = artists,
                                duplicateGroups = duplicateGroups,
                                sortOption = sortOption,
                                sortAscending = sortAscending,
                                onCycleSort = viewModel::cycleSortOption,
                                onToggleSortDir = viewModel::toggleSortDirection,
                                currentTrackId = playbackState.currentTrack?.id,
                                onPlayTrack = viewModel::playTrack,
                                onPlayAll = viewModel::playTracks,
                                onToggleFavorite = viewModel::toggleFavorite,
                                onPlayNext = {
                                    viewModel.playNext(it)
                                    scope.launch { snackbarHostState.showSnackbar("Playing next: ${it.title}") }
                                },
                                onAddToQueue = {
                                    viewModel.addToQueue(it)
                                    scope.launch { snackbarHostState.showSnackbar("Added to queue: ${it.title}") }
                                },
                                onAddTracksToQueue = viewModel::addToQueue,
                                onAddTrackToPlaylist = { pl, t -> viewModel.addTrackToPlaylist(pl.id, t) },
                                onCreatePlaylist = viewModel::createPlaylist,
                                onRenamePlaylist = { pl, name, desc -> viewModel.renamePlaylist(pl.id, name, desc) },
                                onDuplicatePlaylist = { pl -> viewModel.duplicatePlaylist(pl.id) },
                                onDeletePlaylist = { pl -> viewModel.deletePlaylist(pl.id) },
                                onOpenPlaylist = { pl -> activeSubScreen = SubScreen.PlaylistDetail(pl.id) },
                                onOpenAlbum = { al -> activeSubScreen = SubScreen.AlbumDetail(al) },
                                onOpenArtist = { ar -> activeSubScreen = SubScreen.ArtistDetail(ar) },
                                onUpdateMetadata = viewModel::updateTrackMetadata,
                                onCompressTrack = { track, profile ->
                                    viewModel.transcodeTrack(track, profile)
                                    scope.launch { snackbarHostState.showSnackbar("Compressing ${track.title} to ${profile.displayName}...") }
                                },
                                onDeleteTrack = viewModel::deleteTrack,
                                onDeleteTracks = viewModel::deleteTracks,
                                onOpenImport = { activeSubScreen = SubScreen.ImportManager },
                                onShareTrack = viewModel::shareTrack,
                                onSharePlaylist = viewModel::sharePlaylist,
                                onShareTrackToFriends = viewModel::openShareTrackToFriends,
                                onStartTrackRadio = { track ->
                                    viewModel.startSongRadio(track)
                                    scope.launch { snackbarHostState.showSnackbar("Starting ${track.title} Radio") }
                                },
                                onSharePlaylistToFriends = viewModel::openSharePlaylistToFriends,
                                onAddPlaylistToQueue = { pl ->
                                    viewModel.addPlaylistToQueue(pl) {
                                        scope.launch { snackbarHostState.showSnackbar("Playlist \"${pl.name}\" is empty") }
                                    }
                                    if (pl.trackCount > 0) {
                                        scope.launch { snackbarHostState.showSnackbar("Added \"${pl.name}\" to queue") }
                                    }
                                },
                                onAddPlaylistToJamQueue = if (jamState.isInJam && jamState.canAddToQueue) {
                                    { pl ->
                                        viewModel.addPlaylistToJamQueue(pl) {
                                            scope.launch { snackbarHostState.showSnackbar("Playlist \"${pl.name}\" is empty") }
                                        }
                                    }
                                } else null,
                                onStartJamFromPlaylist = startJamWithPlaylist
                            )

                            MainTab.FRIENDS -> {
                                FriendsScreen(
                                    authState = authState,
                                    socialState = socialState,
                                    authIsBusy = jamState.isBusy,
                                    authErrorMessage = jamState.errorMessage,
                                    authInfoMessage = jamState.infoMessage,
                                    onSignIn = viewModel::signInJam,
                                    onSignUp = viewModel::signUpJam,
                                    onResendConfirmation = viewModel::resendJamConfirmation,
                                    onVerifyEmailInput = viewModel::verifyJamEmailInput,
                                    onBackToSignIn = viewModel::cancelJamEmailConfirmation,
                                    onSignOut = viewModel::signOutJam,
                                    onClaimUsername = { uname -> viewModel.claimUsername(uname) },
                                    onSearchUsers = viewModel::searchSocialUsers,
                                    onSendFriendRequest = viewModel::sendFriendRequest,
                                    onRespondFriendRequest = viewModel::respondFriendRequest,
                                    onCancelFriendRequest = viewModel::cancelFriendRequest,
                                    onRemoveFriend = viewModel::removeFriend,
                                    onOpenChat = viewModel::openDirectChat,
                                    onCloseChat = viewModel::closeDirectChat,
                                    onSendDirectMessage = viewModel::sendDirectMessage,
                                    onSendDirectImage = viewModel::sendDirectImageMessage,
                                    onOpenSharedLink = viewModel::handleIncomingDeepLink,
                                    onRefresh = viewModel::refreshSocial
                                )
                            }
                            MainTab.JAMS -> {
                                if (jamState.isInJam) {
                                    JamActiveRoomScreen(
                                        jamState = jamState,
                                        playbackState = playbackState,
                                        allLocalTracks = allTracks,
                                        onlineResults = onlineResults,
                                        isSearchingOnline = isSearchingOnline,
                                        onlineSearchError = onlineSearchError,
                                        onSearchOnline = viewModel::searchOnline,
                                        onTogglePlayPause = viewModel::togglePlayPause,
                                        onSeekTo = viewModel::seekTo,
                                        onSkipNext = viewModel::skipNext,
                                        onSkipPrevious = viewModel::skipPrevious,
                                        onSyncNow = viewModel::syncJamNow,
                                        onToggleSkipVote = viewModel::toggleJamSkipVote,
                                        onPlayQueueItemNow = viewModel::playJamQueueItemNow,
                                        onQueueOnlineResult = viewModel::addJamQueueOnline,
                                        onPlayOnlineNow = viewModel::playJamOnlineNow,
                                        onQueueLocalTrack = viewModel::addJamQueueTrack,
                                        onPlayLocalNow = viewModel::playJamTrackNow,
                                        onRemoveQueueItem = viewModel::removeJamQueueItem,
                                        onMoveQueueItem = viewModel::moveJamQueueItem,
                                        onClearQueue = viewModel::clearJamQueue,
                                        onKickParticipant = viewModel::kickJamParticipant,
                                        onTransferHost = viewModel::transferJamHost,
                                        onUpdateRoomSettings = viewModel::updateJamRoomSettings,
                                        onSendReaction = viewModel::sendJamReaction,
                                        onSendChat = viewModel::sendJamChat,
                                        onLeaveJam = viewModel::leaveJam,
                                        onEndJam = viewModel::endJam,
                                        onSendInviteToFriends = viewModel::openShareJamInviteToFriends,
                                        onShowSnackbar = { msg ->
                                            scope.launch { snackbarHostState.showSnackbar(msg) }
                                        }
                                    )
                                } else {
                                    JamHomeScreen(
                                        authState = authState,
                                        jamState = jamState,
                                        pendingInviteCode = pendingInviteCode,
                                        pendingInvitePasscode = pendingInvitePasscode,
                                        onConsumePendingInviteCode = viewModel::consumePendingInviteCode,
                                        onSignIn = viewModel::signInJam,
                                        onSignUp = viewModel::signUpJam,
                                        onResendConfirmation = viewModel::resendJamConfirmation,
                                        onVerifyEmailInput = viewModel::verifyJamEmailInput,
                                        onBackToSignIn = viewModel::cancelJamEmailConfirmation,
                                        onClaimUsername = { uname -> viewModel.claimUsername(uname) },
                                        needsUsernameSetup = socialState.needsUsernameSetup,
                                        onUpdateDisplayName = viewModel::updateJamDisplayName,
                                        onSignOut = viewModel::signOutJam,
                                        onRefreshPublicRooms = viewModel::refreshPublicJams,
                                        onCreateJam = viewModel::createJam,
                                        onJoinJam = viewModel::joinJam,
                                        onRemoveRecentRoom = viewModel::removeRecentJam
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Full-Screen Player Overlay with smooth slide-up transition
        AnimatedVisibility(
            visible = showFullPlayer && playbackState.currentTrack != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut()
        ) {
            FullPlayerOverlay(
                state = playbackState,
                playlists = playlists,
                hasReadyLyrics = lyricsState is com.spoopify.music.lyrics.LyricsUiState.Ready,
                onOpenLyrics = { showLyricsScreen = true },
                onCollapse = { showFullPlayer = false },
                onTogglePlayPause = viewModel::togglePlayPause,
                onSeekTo = viewModel::seekTo,
                onNext = viewModel::skipNext,
                onPrevious = viewModel::skipPrevious,
                onToggleShuffle = viewModel::toggleShuffle,
                onCycleRepeat = viewModel::cycleRepeatMode,
                onToggleFavorite = viewModel::toggleFavorite,
                onOpenQueue = { showQueueSheet = true },
                onOpenEffectsSettings = {
                    showFullPlayer = false
                    activeSubScreen = SubScreen.Settings
                },
                onSetSpeed = viewModel::setPlaybackSpeed,
                onSetSleepTimer = viewModel::startSleepTimer,
                onAddTrackToPlaylist = { pl, t -> viewModel.addTrackToPlaylist(pl.id, t) },
                onCreatePlaylistAndAdd = { name, t -> viewModel.createPlaylist(name, "", listOf(t)) },
                onUpdateMetadata = viewModel::updateTrackMetadata,
                onShareTrack = viewModel::shareTrack,
                onShareToFriends = viewModel::openShareTrackToFriends,
                onStartSongRadio = { track ->
                    viewModel.startSongRadio(track)
                    scope.launch { snackbarHostState.showSnackbar("Starting ${track.title} Radio") }
                },
                onStartOrOpenJam = {
                    val currentTrack = playbackState.currentTrack
                    if (jamState.isInJam && currentTrack != null) {
                        viewModel.playJamTrackNow(currentTrack)
                    }
                    showLyricsScreen = false
                    showFullPlayer = false
                    activeSubScreen = null
                    currentTab = MainTab.JAMS
                }
            )
        }

        // Dedicated Full-Screen Lyrics Experience
        AnimatedVisibility(
            visible = showLyricsScreen && playbackState.currentTrack != null,
            enter = slideInVertically { it / 4 } + fadeIn(),
            exit = slideOutVertically { it / 4 } + fadeOut()
        ) {
            LyricsScreen(
                playbackState = playbackState,
                lyricsState = lyricsState,
                onClose = { showLyricsScreen = false },
                onTogglePlayPause = viewModel::togglePlayPause,
                onSeekTo = viewModel::seekTo,
                onTapLyricLine = viewModel::tapLyricLine,
                onPrevious = viewModel::skipPrevious,
                onNext = viewModel::skipNext,
                onToggleFavorite = viewModel::toggleFavorite,
                onRetryLyrics = viewModel::retryLyrics,
                onAdjustOffset = viewModel::adjustLyricsOffset,
                onResetOffset = viewModel::resetLyricsOffset
            )
        }

        if (showQueueSheet) {
            QueueSheet(
                queue = queue,
                currentIndex = currentQueueIndex,
                sourceLabel = playbackState.sourceLabel,
                autoplayEnabled = playbackState.autoplayEnabled,
                onDismiss = { showQueueSheet = false },
                onJumpTo = viewModel::jumpToQueueIndex,
                onMove = viewModel::moveQueueItem,
                onRemove = viewModel::removeQueueItem,
                onClear = {
                    viewModel.clearQueue()
                    showQueueSheet = false
                    showFullPlayer = false
                },
                onSaveAsPlaylist = { name ->
                    viewModel.saveQueueAsPlaylist(name)
                    scope.launch { snackbarHostState.showSnackbar("Saved queue as \"$name\"") }
                }
            )
        }

        embeddedPlayerState?.let { embState ->
            EmbeddedPlayerSheet(
                state = embState,
                onDismiss = viewModel::dismissEmbeddedPlayer
            )
        }

        SharedSongDialog(
            state = sharedContentState,
            allTracks = allTracks,
            playlists = playlists,
            onPlay = viewModel::playSharedSong,
            onPlayNext = { song ->
                viewModel.playNextSharedSong(song)
                scope.launch { snackbarHostState.showSnackbar("Playing next: ${song.title}") }
            },
            onQueue = { song ->
                viewModel.queueSharedSong(song)
                scope.launch { snackbarHostState.showSnackbar("Added to queue: ${song.title}") }
            },
            onToggleFavorite = { song ->
                val added = viewModel.toggleFavoriteSharedSong(song)
                scope.launch {
                    snackbarHostState.showSnackbar(
                        if (added) "Added to Favorites: ${song.title}" else "Removed from Favorites: ${song.title}"
                    )
                }
            },
            onAddToPlaylist = { song, pl ->
                viewModel.addSharedSongToPlaylist(song, pl.id)
                scope.launch { snackbarHostState.showSnackbar("Saving & adding to ${pl.name}...") }
            },
            onCreatePlaylistAndAdd = { name, song ->
                viewModel.createPlaylistAndAddSharedSong(name, song)
                scope.launch { snackbarHostState.showSnackbar("Created \"$name\" and adding ${song.title}...") }
            },
            onDownload = { song ->
                viewModel.downloadSharedSong(song)
                scope.launch { snackbarHostState.showSnackbar("Downloading: ${song.title}") }
            },
            onShare = viewModel::shareSharedSongLink,
            onShareToFriends = viewModel::openShareSharedSongToFriends,
            onRetry = viewModel::retrySharedContent,
            onDismiss = viewModel::dismissSharedContent
        )

        jamStartPlaylistTarget?.let { pl ->
            val hostHandle = jamState.currentUsername
                ?: socialState.myUsername
                ?: (authState as? com.spoopify.music.domain.model.AuthUiState.SignedIn)?.session?.user?.resolvedUsernameOrNull
                ?: "Host"
            com.spoopify.music.ui.screens.jam.CreateJamDialog(
                defaultDisplayName = hostHandle,
                initialRoomName = "${pl.name} Jam",
                onDismiss = { jamStartPlaylistTarget = null },
                onCreate = { name, _, isPrivate, maxP, pass, gAdd, gVote, gCtrl, thresh ->
                    jamStartPlaylistTarget = null
                    activeSubScreen = null
                    viewModel.startJamFromPlaylist(
                        playlist = pl,
                        roomName = name,
                        displayName = hostHandle,
                        isPrivate = isPrivate,
                        maxParticipants = maxP,
                        passcode = pass,
                        allowGuestAddQueue = gAdd,
                        allowGuestVoteSkip = gVote,
                        allowGuestPlaybackControl = gCtrl,
                        skipVoteThreshold = thresh
                    )
                }
            )
        }

        friendShareTarget?.let { target ->
            ShareToFriendsSheet(
                target = target,
                authState = authState,
                socialState = socialState,
                sendingToFriendId = sendingFriendShareUserId,
                onDismiss = viewModel::dismissFriendSharePicker,
                onSelectFriend = { friend, note ->
                    viewModel.sendFriendShare(friend, note)
                },
                onOpenFriendsTab = {
                    showLyricsScreen = false
                    showFullPlayer = false
                    activeSubScreen = null
                    currentTab = MainTab.FRIENDS
                }
            )
        }
    }
    }
}
