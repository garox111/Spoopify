package com.spoopify.music.ui.screens.jam

import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.HowToVote
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults.SecondaryIndicator
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.spoopify.music.domain.model.JamConnectionStatus
import com.spoopify.music.domain.model.JamParticipant
import com.spoopify.music.domain.model.JamQueueItem
import com.spoopify.music.domain.model.JamUiState
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.PlaybackUiState
import com.spoopify.music.domain.model.Track
import com.spoopify.music.importer.TrackMatcher
import com.spoopify.music.jam.JamPlaybackSyncCalculator
import com.spoopify.music.ui.components.ArtworkImage
import com.spoopify.music.ui.theme.LocalSpoopifyPalette

private enum class JamRoomTab(val label: String) {
    PLAYER("Player"),
    QUEUE("Queue"),
    CHAT("Chat")
}

@Composable
fun JamActiveRoomScreen(
    jamState: JamUiState,
    playbackState: PlaybackUiState,
    allLocalTracks: List<Track>,
    onlineResults: List<OnlineSearchResult>,
    isSearchingOnline: Boolean,
    onlineSearchError: String?,
    onSearchOnline: (String) -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSyncNow: () -> Unit,
    onToggleSkipVote: () -> Unit,
    onPlayQueueItemNow: (JamQueueItem) -> Unit,
    onQueueOnlineResult: (OnlineSearchResult) -> Unit,
    onPlayOnlineNow: (OnlineSearchResult) -> Unit,
    onQueueLocalTrack: (Track) -> Unit,
    onPlayLocalNow: (Track) -> Unit,
    onRemoveQueueItem: (JamQueueItem) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onClearQueue: () -> Unit,
    onKickParticipant: (JamParticipant) -> Unit,
    onTransferHost: (JamParticipant) -> Unit,
    onUpdateRoomSettings: (
        roomName: String?,
        isPrivate: Boolean?,
        isLocked: Boolean?,
        maxParticipants: Int?,
        allowGuestAddQueue: Boolean?,
        allowGuestVoteSkip: Boolean?,
        allowGuestPlaybackControl: Boolean?,
        skipVoteThreshold: Float?,
        newPasscode: String?,
        clearPasscode: Boolean
    ) -> Unit,
    onSendReaction: (String) -> Unit,
    onSendChat: (String) -> Unit,
    onLeaveJam: () -> Unit,
    onEndJam: () -> Unit,
    onSendInviteToFriends: (() -> Unit)? = null,
    onShowSnackbar: (String) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val room = jamState.activeRoom ?: return
    var selectedTab by remember { mutableStateOf(JamRoomTab.PLAYER) }
    var showAddTrackSheet by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showInviteDialog by remember { mutableStateOf(false) }
    var showListenersDialog by remember { mutableStateOf(false) }
    var showLeaveConfirm by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bgMain)
    ) {
        // Top Header Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = room.roomName,
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = palette.accent.copy(alpha = 0.16f),
                        modifier = Modifier.clickable { showInviteDialog = true }
                    ) {
                        Text(
                            text = room.roomCode,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = palette.accent,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = palette.bgElevated,
                        modifier = Modifier.clickable { showListenersDialog = true }
                    ) {
                        Text(
                            text = "${jamState.participants.size}/${room.maxParticipants} listening",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textPrimary,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                    if (jamState.connectionStatus != JamConnectionStatus.CONNECTED) {
                        val statusColor = if (jamState.connectionStatus == JamConnectionStatus.ERROR) {
                            palette.danger
                        } else {
                            palette.textSecondary
                        }
                        Text(
                            text = when (jamState.connectionStatus) {
                                JamConnectionStatus.CONNECTING -> "Connecting…"
                                JamConnectionStatus.RECONNECTING -> "Reconnecting…"
                                JamConnectionStatus.ERROR -> "Sync error"
                                JamConnectionStatus.DISCONNECTED -> "Offline"
                                JamConnectionStatus.CONNECTED -> ""
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = statusColor
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!jamState.isHost) {
                    IconButton(onClick = onSyncNow) {
                        Icon(Icons.Rounded.Sync, contentDescription = "Resync", tint = palette.textSecondary)
                    }
                }
                IconButton(onClick = { showInviteDialog = true }) {
                    Icon(Icons.Rounded.Share, contentDescription = "Invite", tint = palette.accent)
                }
                if (jamState.isHost) {
                    IconButton(onClick = { showSettingsDialog = true }) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Room Settings", tint = palette.textPrimary)
                    }
                }
                IconButton(onClick = { showLeaveConfirm = true }) {
                    Icon(Icons.AutoMirrored.Rounded.ExitToApp, contentDescription = "Leave Jam", tint = palette.danger)
                }
            }
        }

        // Clean 3-tab Bar
        TabRow(
            selectedTabIndex = selectedTab.ordinal,
            containerColor = palette.bgMain,
            contentColor = palette.textPrimary,
            indicator = { positions ->
                SecondaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(positions[selectedTab.ordinal]),
                    color = palette.accent
                )
            }
        ) {
            JamRoomTab.entries.forEach { tab ->
                val badge = when (tab) {
                    JamRoomTab.PLAYER -> tab.label
                    JamRoomTab.QUEUE -> if (jamState.queue.isNotEmpty()) "Queue (${jamState.queue.size})" else "Queue"
                    JamRoomTab.CHAT -> if (jamState.chatMessages.isNotEmpty()) "Chat (${jamState.chatMessages.size})" else "Chat"
                }
                Tab(
                    selected = selectedTab == tab,
                    onClick = { selectedTab = tab },
                    text = {
                        Text(
                            badge,
                            maxLines = 1,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selectedTab == tab) FontWeight.Bold else FontWeight.Normal,
                            color = if (selectedTab == tab) palette.accent else palette.textSecondary
                        )
                    }
                )
            }
        }

        AnimatedContent(
            targetState = selectedTab,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            label = "JamTabContent"
        ) { tab ->
            when (tab) {
                JamRoomTab.PLAYER -> JamPlayerTab(
                    jamState = jamState,
                    playbackState = playbackState,
                    onTogglePlayPause = onTogglePlayPause,
                    onSeekTo = onSeekTo,
                    onSkipNext = onSkipNext,
                    onSkipPrevious = onSkipPrevious,
                    onToggleSkipVote = onToggleSkipVote,
                    onSendReaction = onSendReaction,
                    onOpenAddTrack = { showAddTrackSheet = true }
                )

                JamRoomTab.QUEUE -> JamQueueTab(
                    jamState = jamState,
                    onOpenAddTrack = { showAddTrackSheet = true },
                    onPlayNow = onPlayQueueItemNow,
                    onMoveItem = onMoveQueueItem,
                    onRemoveItem = onRemoveQueueItem,
                    onClearQueue = onClearQueue
                )

                JamRoomTab.CHAT -> JamChatTab(
                    jamState = jamState,
                    onSendChat = onSendChat,
                    onSendReaction = onSendReaction
                )
            }
        }
    }

    if (showListenersDialog) {
        AlertDialog(
            onDismissRequest = { showListenersDialog = false },
            containerColor = palette.bgElevated,
            title = { Text("Listeners (${jamState.participants.size}/${room.maxParticipants})", color = palette.textPrimary) },
            text = {
                Box(modifier = Modifier.heightIn(max = 360.dp)) {
                    JamParticipantsTab(
                        jamState = jamState,
                        onKickParticipant = onKickParticipant,
                        onTransferHost = onTransferHost
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showListenersDialog = false }) {
                    Text("Close", color = palette.accent)
                }
            }
        )
    }

    if (showAddTrackSheet) {
        JamAddTrackSheet(
            canPlayImmediately = jamState.canControlPlayback,
            allLocalTracks = allLocalTracks,
            onlineResults = onlineResults,
            isSearchingOnline = isSearchingOnline,
            onlineSearchError = onlineSearchError,
            onSearchOnline = onSearchOnline,
            onQueueOnlineResult = onQueueOnlineResult,
            onPlayOnlineNow = {
                showAddTrackSheet = false
                onPlayOnlineNow(it)
            },
            onQueueLocalTrack = onQueueLocalTrack,
            onPlayLocalNow = {
                showAddTrackSheet = false
                onPlayLocalNow(it)
            },
            onDismiss = { showAddTrackSheet = false }
        )
    }

    if (showSettingsDialog) {
        JamRoomSettingsDialog(
            room = room,
            onDismiss = { showSettingsDialog = false },
            onSave = onUpdateRoomSettings,
            onEndJam = onEndJam
        )
    }

    if (showInviteDialog) {
        JamInviteDialog(
            room = room,
            roomPasscode = jamState.activeRoomPasscode,
            onDismiss = { showInviteDialog = false },
            onSendToFriends = onSendInviteToFriends?.let { cb ->
                {
                    showInviteDialog = false
                    cb()
                }
            },
            onCopiedMessage = onShowSnackbar
        )
    }

    if (showLeaveConfirm) {
        AlertDialog(
            onDismissRequest = { showLeaveConfirm = false },
            containerColor = palette.bgElevated,
            title = { Text(if (jamState.isHost) "Leave or End Jam?" else "Leave Jam?", color = palette.textPrimary) },
            text = {
                Text(
                    if (jamState.isHost) {
                        "Leaving transfers host to the next listener automatically. Ending stops the Jam for everyone."
                    } else {
                        "You will disconnect from \"${room.roomName}\"."
                    },
                    color = palette.textSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showLeaveConfirm = false
                        onLeaveJam()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent)
                ) {
                    Text("Leave Jam", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                Row {
                    if (jamState.isHost) {
                        TextButton(onClick = {
                            showLeaveConfirm = false
                            onEndJam()
                        }) {
                            Text("End for All", color = palette.danger, fontWeight = FontWeight.Bold)
                        }
                    }
                    TextButton(onClick = { showLeaveConfirm = false }) {
                        Text("Stay", color = palette.textSecondary)
                    }
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JamPlayerTab(
    jamState: JamUiState,
    playbackState: PlaybackUiState,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onToggleSkipVote: () -> Unit,
    onSendReaction: (String) -> Unit,
    onOpenAddTrack: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val room = jamState.activeRoom ?: return
    val track = room.currentTrack
    val hostName = jamState.participants.firstOrNull { it.userId == room.hostId }?.displayName ?: "Host"

    var isScrubbing by remember(track?.id) { mutableStateOf(false) }
    var scrubValue by remember(track?.id) { mutableFloatStateOf(0f) }

    val matchesPlaybackTrack = remember(track?.id, track?.title, track?.artist, playbackState.currentTrack?.id, playbackState.currentTrack?.title) {
        val roomTrack = track ?: return@remember false
        val playerTrack = playbackState.currentTrack ?: return@remember false
        playerTrack.id == roomTrack.id ||
            (TrackMatcher.normalizeText(playerTrack.title) == TrackMatcher.normalizeText(roomTrack.title) &&
                (TrackMatcher.normalizeText(roomTrack.artist).isBlank() ||
                    TrackMatcher.normalizeText(playerTrack.artist) == TrackMatcher.normalizeText(roomTrack.artist)))
    }
    val rawDurationMs = maxOf(
        if (matchesPlaybackTrack) playbackState.durationMs else 0L,
        track?.durationMs ?: 0L
    )
    val canSeek = jamState.canControlPlayback && rawDurationMs > 0L
    val durationMs = rawDurationMs.coerceAtLeast(1L)
    val syncedFallbackPos = remember(room.playbackPositionMs, room.isPlaying, room.updatedAtMs, room.playbackSpeed) {
        JamPlaybackSyncCalculator.computeExpectedPositionMs(room, System.currentTimeMillis()).coerceIn(0L, durationMs)
    }
    val authorPositionMs = if (matchesPlaybackTrack) {
        playbackState.positionMs.coerceIn(0L, durationMs)
    } else {
        syncedFallbackPos
    }
    val livePosMs = if (isScrubbing) scrubValue.toLong() else authorPositionMs
    val effectiveIsPlaying = if (jamState.canControlPlayback && matchesPlaybackTrack) {
        playbackState.isPlaying
    } else {
        room.isPlaying
    }

    LaunchedEffect(authorPositionMs, track?.id) {
        if (!isScrubbing) {
            scrubValue = authorPositionMs.toFloat()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (!jamState.isHost) {
            Text(
                text = "Hosted by $hostName",
                style = MaterialTheme.typography.labelMedium,
                color = palette.textSecondary
            )
        }

        ArtworkImage(
            artworkPath = playbackState.currentTrack?.artworkPath ?: track?.artworkUrl,
            contentDescription = track?.title,
            modifier = Modifier.size(228.dp),
            shape = RoundedCornerShape(18.dp),
            iconSize = 64.dp
        )

        if (track == null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Nothing playing yet", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                Text(
                    if (jamState.canAddToQueue) "Add a song to kick off the listening party." else "Waiting for host to play a track.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
                if (jamState.canAddToQueue) {
                    Button(
                        onClick = onOpenAddTrack,
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                        shape = RoundedCornerShape(24.dp)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Pick a Song", fontWeight = FontWeight.Bold)
                    }
                }
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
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

            if (!jamState.unavailableTrackReason.isNullOrBlank()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = palette.danger.copy(alpha = 0.14f)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Rounded.Warning, contentDescription = null, tint = palette.danger)
                        Text(
                            text = jamState.unavailableTrackReason.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textPrimary
                        )
                    }
                }
            }

            if (playbackState.isBuffering) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = palette.accent,
                    trackColor = palette.bgElevated
                )
            }

            // Progress bar
            Column(modifier = Modifier.fillMaxWidth()) {
                Slider(
                    value = livePosMs.toFloat().coerceIn(0f, durationMs.toFloat()),
                    onValueChange = {
                        if (canSeek) {
                            isScrubbing = true
                            scrubValue = it
                        }
                    },
                    onValueChangeFinished = {
                        if (canSeek) {
                            isScrubbing = false
                            onSeekTo(scrubValue.toLong().coerceIn(0L, durationMs))
                        }
                    },
                    enabled = canSeek,
                    valueRange = 0f..durationMs.toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = if (jamState.canControlPlayback) palette.accent else palette.textMuted,
                        activeTrackColor = palette.accent,
                        disabledActiveTrackColor = palette.accent,
                        disabledThumbColor = palette.accent
                    )
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(Track.formatTimeMs(livePosMs), style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                    Text(Track.formatTimeMs(durationMs), style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                }
            }

            // Transport + Vote Skip Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onSkipPrevious,
                    enabled = jamState.canControlPlayback
                ) {
                    Icon(
                        Icons.Rounded.SkipPrevious,
                        contentDescription = "Restart / Previous",
                        tint = if (jamState.canControlPlayback) palette.textPrimary else palette.textMuted,
                        modifier = Modifier.size(34.dp)
                    )
                }
                Spacer(Modifier.width(18.dp))
                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .clip(CircleShape)
                        .background(if (jamState.canControlPlayback) palette.accent else palette.bgElevated)
                        .clickable(enabled = jamState.canControlPlayback, onClick = onTogglePlayPause),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (effectiveIsPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (effectiveIsPlaying) "Pause" else "Play",
                        tint = if (jamState.canControlPlayback) palette.onAccent else palette.textMuted,
                        modifier = Modifier.size(34.dp)
                    )
                }
                Spacer(Modifier.width(18.dp))
                IconButton(
                    onClick = onSkipNext,
                    enabled = jamState.canControlPlayback
                ) {
                    Icon(
                        Icons.Rounded.SkipNext,
                        contentDescription = "Next",
                        tint = if (jamState.canControlPlayback) palette.textPrimary else palette.textMuted,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }

            // Vote Skip Pill (shown to guests; host has direct skip button above)
            if (jamState.canVoteSkip && !jamState.isHost) {
                val voteCount = jamState.activeSkipVoterIds.size
                val requiredVotes = jamState.requiredSkipVotes
                FilledTonalButton(
                    onClick = onToggleSkipVote,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (jamState.hasVotedToSkip) palette.accent else palette.bgElevated,
                        contentColor = if (jamState.hasVotedToSkip) palette.onAccent else palette.textPrimary
                    ),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Icon(Icons.Rounded.HowToVote, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (jamState.hasVotedToSkip) {
                            "Voted to Skip ($voteCount/$requiredVotes)"
                        } else {
                            "Vote to Skip ($voteCount/$requiredVotes)"
                        },
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Emoji Reaction Bar & Recent Floating Reactions
        Card(
            colors = CardDefaults.cardColors(containerColor = palette.bgSecondary),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    listOf("🔥", "❤️", "🎧", "✨", "🙌", "😮").forEach { emoji ->
                        Surface(
                            shape = CircleShape,
                            color = palette.bgElevated,
                            modifier = Modifier.clickable { onSendReaction(emoji) }
                        ) {
                            Text(
                                text = emoji,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                if (jamState.recentReactions.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        jamState.recentReactions.takeLast(6).forEach { reaction ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = palette.bgElevated
                            ) {
                                Text(
                                    text = "${reaction.emoji} ${reaction.senderName}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.textSecondary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun JamQueueTab(
    jamState: JamUiState,
    onOpenAddTrack: () -> Unit,
    onPlayNow: (JamQueueItem) -> Unit,
    onMoveItem: (Int, Int) -> Unit,
    onRemoveItem: (JamQueueItem) -> Unit,
    onClearQueue: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (jamState.canAddToQueue) {
                Button(
                    onClick = onOpenAddTrack,
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                    shape = RoundedCornerShape(22.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add Song", fontWeight = FontWeight.Bold)
                }
            } else {
                Text(
                    "Only host can add tracks",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
            }

            if (jamState.isHost && jamState.queue.isNotEmpty()) {
                TextButton(onClick = onClearQueue) {
                    Icon(Icons.Rounded.ClearAll, contentDescription = null, tint = palette.danger, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Clear", color = palette.danger)
                }
            }
        }

        if (jamState.queue.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Shared queue is empty", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                    Text(
                        "Songs added by listeners appear here live.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(jamState.queue, key = { _, item -> item.id }) { index, item ->
                    val canRemove = jamState.isHost || item.addedBy == jamState.currentUserId
                    Card(
                        colors = CardDefaults.cardColors(containerColor = palette.bgSecondary),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${index + 1}",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.textMuted,
                                modifier = Modifier.width(24.dp)
                            )
                            ArtworkImage(
                                artworkPath = item.track.artworkUrl,
                                contentDescription = item.track.title,
                                modifier = Modifier.size(44.dp),
                                shape = RoundedCornerShape(8.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    item.track.title,
                                    color = palette.textPrimary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${item.track.artist} • Added by ${item.addedByName}",
                                    color = palette.textSecondary,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (jamState.canControlPlayback) {
                                IconButton(onClick = { onPlayNow(item) }) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Play now", tint = palette.accent)
                                }
                            }
                            if (jamState.isHost) {
                                IconButton(
                                    onClick = { onMoveItem(index, index - 1) },
                                    enabled = index > 0
                                ) {
                                    Icon(
                                        Icons.Rounded.ArrowUpward,
                                        contentDescription = "Move up",
                                        tint = if (index > 0) palette.textSecondary else palette.textMuted
                                    )
                                }
                                IconButton(
                                    onClick = { onMoveItem(index, index + 1) },
                                    enabled = index < jamState.queue.lastIndex
                                ) {
                                    Icon(
                                        Icons.Rounded.ArrowDownward,
                                        contentDescription = "Move down",
                                        tint = if (index < jamState.queue.lastIndex) palette.textSecondary else palette.textMuted
                                    )
                                }
                            }
                            if (canRemove) {
                                IconButton(onClick = { onRemoveItem(item) }) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Remove", tint = palette.danger)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun JamParticipantsTab(
    jamState: JamUiState,
    onKickParticipant: (JamParticipant) -> Unit,
    onTransferHost: (JamParticipant) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(jamState.participants, key = { it.userId }) { person ->
            val isMe = person.userId == jamState.currentUserId
            val isLive = person.isOnline || jamState.presenceOnlineUserIds.contains(person.userId)
            var menuExpanded by remember { mutableStateOf(false) }

            Card(
                colors = CardDefaults.cardColors(containerColor = palette.bgSecondary),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(contentAlignment = Alignment.BottomEnd) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(palette.accent.copy(alpha = 0.2f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = person.displayName.removePrefix("@").take(1).uppercase(),
                                color = palette.accent,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(11.dp)
                                .clip(CircleShape)
                                .background(if (isLive) palette.accent else palette.textMuted)
                        )
                    }

                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = person.displayName + if (isMe) " (You)" else "",
                                color = palette.textPrimary,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (person.isHost) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = palette.accent.copy(alpha = 0.2f)
                                ) {
                                    Text(
                                        text = "HOST",
                                        color = palette.accent,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = if (isLive) "Listening live" else "Away",
                            color = palette.textSecondary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    if (jamState.isHost && !isMe) {
                        Box {
                            IconButton(onClick = { menuExpanded = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "Participant actions", tint = palette.textSecondary)
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                                modifier = Modifier.background(palette.bgElevated)
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Make Host", color = palette.textPrimary) },
                                    onClick = {
                                        menuExpanded = false
                                        onTransferHost(person)
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Remove from Jam", color = palette.danger) },
                                    onClick = {
                                        menuExpanded = false
                                        onKickParticipant(person)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun JamChatTab(
    jamState: JamUiState,
    onSendChat: (String) -> Unit,
    onSendReaction: (String) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var draft by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (jamState.chatMessages.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "Say hi or drop an emoji reaction!",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary
                        )
                    }
                }
            } else {
                items(jamState.chatMessages, key = { it.id }) { msg ->
                    val isMine = msg.userId == jamState.currentUserId
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = if (isMine) Alignment.End else Alignment.Start
                    ) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isMine) palette.accent.copy(alpha = 0.22f) else palette.bgElevated
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                Text(
                                    text = msg.senderName,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isMine) palette.accent else palette.textSecondary
                                )
                                Text(
                                    text = msg.text,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textPrimary
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.bgSecondary)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            listOf("🔥", "❤️", "🎧", "✨", "🙌").forEach { emoji ->
                Text(
                    text = emoji,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier
                        .clickable { onSendReaction(emoji) }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.bgSecondary)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.take(240) },
                placeholder = { Text("Message room...") },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = palette.accent,
                    unfocusedBorderColor = palette.divider,
                    focusedTextColor = palette.textPrimary,
                    unfocusedTextColor = palette.textPrimary
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (draft.isNotBlank()) {
                            onSendChat(draft)
                            draft = ""
                        }
                    }
                ),
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = {
                    if (draft.isNotBlank()) {
                        onSendChat(draft)
                        draft = ""
                    }
                },
                enabled = draft.isNotBlank()
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.Send,
                    contentDescription = "Send",
                    tint = if (draft.isNotBlank()) palette.accent else palette.textMuted
                )
            }
        }
    }
}
