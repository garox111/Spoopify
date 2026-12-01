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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExitToApp
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.spoopify.music.desktop.social.DesktopNotificationManager
import com.spoopify.music.desktop.ui.components.ArtworkImage
import com.spoopify.music.desktop.ui.components.formatTimeMs
import com.spoopify.music.desktop.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.domain.model.AuthUiState
import com.spoopify.music.domain.model.JamConnectionStatus
import com.spoopify.music.domain.model.JamParticipant
import com.spoopify.music.domain.model.JamQueueItem
import com.spoopify.music.domain.model.JamUiState
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.PlaybackUiState
import com.spoopify.music.domain.model.Track
import com.spoopify.music.domain.model.UsernameValidator
import com.spoopify.music.jam.JamPlaybackSyncCalculator

@Composable
fun DesktopAuthGateCard(
    title: String,
    subtitle: String,
    authState: AuthUiState,
    isBusy: Boolean = false,
    errorMessage: String?,
    infoMessage: String?,
    onSignIn: (String, String) -> Unit,
    onSignUp: (String, String, String) -> Unit,
    onResendConfirmation: (String) -> Unit,
    onVerifyEmail: (String, String) -> Unit,
    onCancelConfirmation: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var isSignUp by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var verifyCode by remember { mutableStateOf("") }

    Box(Modifier.fillMaxSize().background(palette.bgMain), contentAlignment = Alignment.Center) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = palette.bgElevated,
            border = BorderStroke(1.dp, palette.border),
            modifier = Modifier.widthIn(min = 400.dp, max = 480.dp)
        ) {
            Column(Modifier.padding(26.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, style = MaterialTheme.typography.headlineMedium, color = palette.textPrimary)
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)

                when (authState) {
                    AuthUiState.Loading -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator(Modifier.size(22.dp), color = palette.accentBright)
                            Text("Connecting to Spoopify...", color = palette.textPrimary)
                        }
                    }

                    is AuthUiState.AwaitingEmailConfirmation -> {
                        Text("Enter the 6-digit verification code sent to ${authState.email}", style = MaterialTheme.typography.titleMedium, color = palette.accentBright)
                        OutlinedTextField(
                            value = verifyCode,
                            onValueChange = { verifyCode = it },
                            label = { Text("6-Digit Code or Confirmation Link") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        errorMessage?.let { Text(it, color = palette.danger, style = MaterialTheme.typography.labelMedium) }
                        infoMessage?.let { Text(it, color = palette.success, style = MaterialTheme.typography.labelMedium) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = !isBusy && verifyCode.isNotBlank(), onClick = { onVerifyEmail(authState.email, verifyCode) }, modifier = Modifier.weight(1f)) {
                                Text(if (isBusy) "Working..." else "Verify")
                            }
                            OutlinedButton(enabled = !isBusy, onClick = { onResendConfirmation(authState.email) }) { Text("Resend") }
                            TextButton(enabled = !isBusy, onClick = onCancelConfirmation) { Text("Back") }
                        }
                    }

                    else -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { isSignUp = false },
                                border = BorderStroke(if (!isSignUp) 2.dp else 1.dp, if (!isSignUp) palette.accentBright else palette.border),
                                modifier = Modifier.weight(1f)
                            ) { Text("Sign In") }
                            OutlinedButton(
                                onClick = { isSignUp = true },
                                border = BorderStroke(if (isSignUp) 2.dp else 1.dp, if (isSignUp) palette.accentBright else palette.border),
                                modifier = Modifier.weight(1f)
                            ) { Text("Create Account") }
                        }

                        if (isSignUp) {
                            OutlinedTextField(
                                value = username,
                                onValueChange = { username = it.lowercase().filter { ch -> ch.isLetterOrDigit() || ch == '_' } },
                                label = { Text("Username") },
                                prefix = { Text("@") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            UsernameValidator.validationError(username)?.takeIf { username.isNotEmpty() }?.let {
                                Text(it, color = palette.warning, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        OutlinedTextField(email, { email = it }, label = { Text("Email") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(password, { password = it }, label = { Text("Password") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())

                        errorMessage?.let { Text(it, color = palette.danger, style = MaterialTheme.typography.labelMedium) }
                        infoMessage?.let { Text(it, color = palette.success, style = MaterialTheme.typography.labelMedium) }

                        Button(
                            enabled = !isBusy && email.isNotBlank() && password.length >= 6 && (!isSignUp || UsernameValidator.isValid(username)),
                            onClick = {
                                if (isSignUp) onSignUp(email.trim(), password, username.trim())
                                else onSignIn(email.trim(), password)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.onAccent)
                            } else {
                                Text(if (isSignUp) "Create Spoopify Account" else "Sign In")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DesktopJamsRootScreen(
    authState: AuthUiState,
    jamState: JamUiState,
    playbackState: PlaybackUiState,
    pendingInviteCode: String?,
    pendingInvitePasscode: String?,
    localTracks: List<Track>,
    onlineResults: List<OnlineSearchResult>,
    isSearchingOnline: Boolean,
    onConsumeInviteCode: () -> Unit,
    onSignIn: (String, String) -> Unit,
    onSignUp: (String, String, String) -> Unit,
    onResendConfirmation: (String) -> Unit,
    onVerifyEmail: (String, String) -> Unit,
    onCancelConfirmation: () -> Unit,
    onSignOut: () -> Unit,
    onRefreshPublicRooms: () -> Unit,
    onCreateJam: (String, String, Boolean, Int, String?, Boolean, Boolean, Boolean, Float) -> Unit,
    onJoinJam: (String, String, String?) -> Unit,
    onLeaveJam: () -> Unit,
    onEndJam: () -> Unit,
    onSyncNow: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onVoteSkip: () -> Unit,
    onSendReaction: (String) -> Unit,
    onSendChat: (String) -> Unit,
    onPlayQueueItemNow: (JamQueueItem) -> Unit,
    onAddLocalTrackToJam: (Track) -> Unit,
    onAddOnlineToJam: (OnlineSearchResult) -> Unit,
    onPlayOnlineInJam: (OnlineSearchResult) -> Unit,
    onRemoveQueueItem: (JamQueueItem) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onClearQueue: () -> Unit,
    onKickParticipant: (JamParticipant) -> Unit,
    onTransferHost: (JamParticipant) -> Unit,
    onUpdateRoomSettings: (String?, Boolean?, Boolean?, Int?, Boolean?, Boolean?, Boolean?, Float?, String?, Boolean) -> Unit,
    onShareJamToFriends: () -> Unit,
    onSearchOnlineForJam: (String) -> Unit
) {
    if (authState !is AuthUiState.SignedIn) {
        DesktopAuthGateCard(
            title = "Sign In for Cross-Platform Jams",
            subtitle = "Listen together live across Spoopify Android & Spoopify Desktop with synchronized playback, queue, skip votes, and chat.",
            authState = authState,
            isBusy = jamState.isBusy,
            errorMessage = jamState.errorMessage,
            infoMessage = jamState.infoMessage,
            onSignIn = onSignIn,
            onSignUp = onSignUp,
            onResendConfirmation = onResendConfirmation,
            onVerifyEmail = onVerifyEmail,
            onCancelConfirmation = onCancelConfirmation
        )
        return
    }

    if (jamState.activeRoom != null) {
        DesktopJamActiveRoomScreen(
            jamState = jamState,
            playbackState = playbackState,
            localTracks = localTracks,
            onlineResults = onlineResults,
            isSearchingOnline = isSearchingOnline,
            onLeaveJam = onLeaveJam,
            onEndJam = onEndJam,
            onSyncNow = onSyncNow,
            onTogglePlayPause = onTogglePlayPause,
            onSeekTo = onSeekTo,
            onSkipNext = onSkipNext,
            onSkipPrevious = onSkipPrevious,
            onVoteSkip = onVoteSkip,
            onSendReaction = onSendReaction,
            onSendChat = onSendChat,
            onPlayQueueItemNow = onPlayQueueItemNow,
            onAddLocalTrackToJam = onAddLocalTrackToJam,
            onAddOnlineToJam = onAddOnlineToJam,
            onPlayOnlineInJam = onPlayOnlineInJam,
            onRemoveQueueItem = onRemoveQueueItem,
            onMoveQueueItem = onMoveQueueItem,
            onClearQueue = onClearQueue,
            onKickParticipant = onKickParticipant,
            onTransferHost = onTransferHost,
            onUpdateRoomSettings = onUpdateRoomSettings,
            onShareJamToFriends = onShareJamToFriends,
            onSearchOnlineForJam = onSearchOnlineForJam
        )
    } else {
        DesktopJamHomeScreen(
            authState = authState,
            jamState = jamState,
            pendingInviteCode = pendingInviteCode,
            pendingInvitePasscode = pendingInvitePasscode,
            onConsumeInviteCode = onConsumeInviteCode,
            onRefreshPublicRooms = onRefreshPublicRooms,
            onCreateJam = onCreateJam,
            onJoinJam = onJoinJam,
            onSignOut = onSignOut
        )
    }
}

@Composable
private fun DesktopJamHomeScreen(
    authState: AuthUiState.SignedIn,
    jamState: JamUiState,
    pendingInviteCode: String?,
    pendingInvitePasscode: String?,
    onConsumeInviteCode: () -> Unit,
    onRefreshPublicRooms: () -> Unit,
    onCreateJam: (String, String, Boolean, Int, String?, Boolean, Boolean, Boolean, Float) -> Unit,
    onJoinJam: (String, String, String?) -> Unit,
    onSignOut: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var showCreate by remember { mutableStateOf(false) }
    var showJoin by remember { mutableStateOf(false) }
    var joinCode by remember { mutableStateOf("") }
    var joinPasscode by remember { mutableStateOf("") }
    val myHandle = jamState.currentUsername ?: authState.session.user.resolvedUsernameOrNull ?: authState.session.user.email.substringBefore('@')

    LaunchedEffect(Unit) { onRefreshPublicRooms() }
    LaunchedEffect(pendingInviteCode) {
        val code = pendingInviteCode
        if (!code.isNullOrBlank()) {
            joinCode = code
            joinPasscode = pendingInvitePasscode.orEmpty()
            showJoin = true
            onConsumeInviteCode()
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(palette.bgMain),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Spoopify Jams", style = MaterialTheme.typography.headlineLarge, color = palette.textPrimary)
                    Text("Signed in as @$myHandle • Works seamlessly with Spoopify Android & Desktop", color = palette.textSecondary)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(onClick = onRefreshPublicRooms) { Icon(Icons.Default.Refresh, "Refresh", tint = palette.textPrimary) }
                    OutlinedButton(onClick = onSignOut) {
                        Icon(Icons.Default.Logout, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Sign Out")
                    }
                }
            }
        }

        if (jamState.errorMessage != null || jamState.infoMessage != null) {
            item {
                Surface(shape = RoundedCornerShape(10.dp), color = if (jamState.errorMessage != null) palette.danger.copy(0.16f) else palette.accentSubtle) {
                    Text(
                        jamState.errorMessage ?: jamState.infoMessage.orEmpty(),
                        color = if (jamState.errorMessage != null) palette.danger else palette.textPrimary,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    enabled = !jamState.isBusy,
                    onClick = { showCreate = true },
                    modifier = Modifier.height(48.dp)
                ) {
                    Icon(Icons.Default.Add, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Start a Jam")
                }
                OutlinedButton(
                    enabled = !jamState.isBusy,
                    onClick = { showJoin = true },
                    modifier = Modifier.height(48.dp)
                ) {
                    Icon(Icons.Default.Group, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Join with Code or Link")
                }
            }
        }

        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Live Public Jams", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary, modifier = Modifier.weight(1f))
                if (jamState.isLoadingRooms) CircularProgressIndicator(Modifier.size(18.dp), color = palette.accentBright)
            }
        }

        val liveRooms = jamState.publicRooms.filter { it.participantCount > 0 }
        if (liveRooms.isEmpty()) {
            item {
                Surface(shape = RoundedCornerShape(12.dp), color = palette.bgSecondary, border = BorderStroke(1.dp, palette.border)) {
                    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("No active public Jams right now.", color = palette.textSecondary)
                        Spacer(Modifier.height(4.dp))
                        Text("Start your own Jam or join a friend's invite link!", style = MaterialTheme.typography.bodyMedium, color = palette.textMuted)
                    }
                }
            }
        } else {
            items(liveRooms, key = { it.id }) { room ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = palette.cardBg,
                    border = BorderStroke(1.dp, palette.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        ArtworkImage(room.currentTrack?.artworkUrl, size = 56.dp, cornerRadius = 8.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(room.roomName, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                                if (room.hasPasscode) Icon(Icons.Default.Lock, "Passcode", tint = palette.warning, modifier = Modifier.size(15.dp))
                            }
                            Text(
                                "Host: ${room.hostName} • ${room.participantCount}/${room.maxParticipants} listening • Code ${room.roomCode}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary
                            )
                            room.currentTrack?.let { tr ->
                                Text("Playing: ${tr.title} — ${tr.artist}", style = MaterialTheme.typography.labelMedium, color = palette.accentBright, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Button(
                            enabled = !room.isLocked && !jamState.isBusy,
                            onClick = {
                                if (room.hasPasscode) {
                                    joinCode = room.roomCode
                                    joinPasscode = ""
                                    showJoin = true
                                } else {
                                    onJoinJam(room.roomCode, myHandle, null)
                                }
                            }
                        ) {
                            Text(if (room.isLocked) "Locked" else "Join")
                        }
                    }
                }
            }
        }
    }

    if (showCreate) {
        DesktopCreateJamDialog(
            defaultRoomName = "$myHandle's Jam",
            onDismiss = { showCreate = false },
            onCreate = { name, isPriv, maxP, pass, addQ, voteS, ctrl, thresh ->
                showCreate = false
                onCreateJam(name, myHandle, isPriv, maxP, pass, addQ, voteS, ctrl, thresh)
            }
        )
    }

    if (showJoin) {
        AlertDialog(
            onDismissRequest = { showJoin = false },
            title = { Text("Join a Spoopify Jam") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(joinCode, { joinCode = it }, label = { Text("Room Code or Invite URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(joinPasscode, { joinPasscode = it }, label = { Text("Passcode (if private)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(enabled = joinCode.isNotBlank(), onClick = {
                    onJoinJam(joinCode.trim(), myHandle, joinPasscode.trim().ifBlank { null })
                    showJoin = false
                }) { Text("Join Jam") }
            },
            dismissButton = { TextButton(onClick = { showJoin = false }) { Text("Cancel") } }
        )
    }
}

@Composable
fun DesktopCreateJamDialog(
    defaultRoomName: String,
    onDismiss: () -> Unit,
    onCreate: (
        roomName: String,
        isPrivate: Boolean,
        maxParticipants: Int,
        passcode: String?,
        allowGuestAddQueue: Boolean,
        allowGuestVoteSkip: Boolean,
        allowGuestPlaybackControl: Boolean,
        skipVoteThreshold: Float
    ) -> Unit
) {
    var name by remember { mutableStateOf(defaultRoomName) }
    var isPrivate by remember { mutableStateOf(false) }
    var maxParticipants by remember { mutableStateOf(16) }
    var passcode by remember { mutableStateOf("") }
    var allowQueue by remember { mutableStateOf(true) }
    var allowSkip by remember { mutableStateOf(true) }
    var allowCtrl by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Start a Live Jam") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Room Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(isPrivate, { isPrivate = it })
                    Text("Private Room (unlisted from Public Jams)")
                }
                OutlinedTextField(passcode, { passcode = it }, label = { Text("Passcode (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(allowQueue, { allowQueue = it })
                    Text("Allow guests to add songs to queue")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(allowSkip, { allowSkip = it })
                    Text("Allow guests to vote skip")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(allowCtrl, { allowCtrl = it })
                    Text("Allow all guests to pause/seek/skip directly")
                }
            }
        },
        confirmButton = {
            Button(enabled = name.isNotBlank(), onClick = {
                onCreate(name.trim(), isPrivate, maxParticipants, passcode.trim().ifBlank { null }, allowQueue, allowSkip, allowCtrl, 0.5f)
            }) { Text("Create Jam") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DesktopJamActiveRoomScreen(
    jamState: JamUiState,
    playbackState: PlaybackUiState,
    localTracks: List<Track>,
    onlineResults: List<OnlineSearchResult>,
    isSearchingOnline: Boolean,
    onLeaveJam: () -> Unit,
    onEndJam: () -> Unit,
    onSyncNow: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onVoteSkip: () -> Unit,
    onSendReaction: (String) -> Unit,
    onSendChat: (String) -> Unit,
    onPlayQueueItemNow: (JamQueueItem) -> Unit,
    onAddLocalTrackToJam: (Track) -> Unit,
    onAddOnlineToJam: (OnlineSearchResult) -> Unit,
    onPlayOnlineInJam: (OnlineSearchResult) -> Unit,
    onRemoveQueueItem: (JamQueueItem) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onClearQueue: () -> Unit,
    onKickParticipant: (JamParticipant) -> Unit,
    onTransferHost: (JamParticipant) -> Unit,
    onUpdateRoomSettings: (String?, Boolean?, Boolean?, Int?, Boolean?, Boolean?, Boolean?, Float?, String?, Boolean) -> Unit,
    onShareJamToFriends: () -> Unit,
    onSearchOnlineForJam: (String) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val room = jamState.activeRoom ?: return
    var rightTab by remember { mutableStateOf(0) } // 0=Queue, 1=Chat, 2=Listeners, 3=Settings
    var showAddTrackModal by remember { mutableStateOf(false) }
    var copiedNotice by remember { mutableStateOf(false) }
    var chatDraft by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxSize().background(palette.bgMain)) {
        // Room Header
        Row(
            modifier = Modifier.fillMaxWidth().background(palette.bgSecondary).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(room.roomName, style = MaterialTheme.typography.headlineMedium, color = palette.textPrimary)
                    Surface(shape = RoundedCornerShape(6.dp), color = palette.accentSubtle) {
                        Text(room.roomCode, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium, color = palette.accentBright, fontWeight = FontWeight.Bold)
                    }
                    Surface(shape = RoundedCornerShape(6.dp), color = if (jamState.connectionStatus == JamConnectionStatus.CONNECTED) palette.success.copy(0.2f) else palette.warning.copy(0.2f)) {
                        Text(jamState.syncStatus.statusText, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = if (jamState.connectionStatus == JamConnectionStatus.CONNECTED) palette.success else palette.warning)
                    }
                }
                Text(
                    "${jamState.participants.size} listening • ${if (jamState.isHost) "You are Host" else "Guest"}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val link = JamPlaybackSyncCalculator.buildInviteWebLink(room.roomCode, jamState.activeRoomPasscode)
                    DesktopNotificationManager.copyToClipboard(link)
                    copiedNotice = true
                }) {
                    Icon(if (copiedNotice) Icons.Default.Check else Icons.Default.ContentCopy, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (copiedNotice) "Copied Link" else "Copy Invite")
                }
                OutlinedButton(onClick = onShareJamToFriends) {
                    Icon(Icons.Default.Send, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Invite Friends")
                }
                IconButton(onClick = onSyncNow) { Icon(Icons.Default.Sync, "Sync now", tint = palette.accentBright) }
                Button(
                    onClick = if (jamState.isHost) onEndJam else onLeaveJam,
                    colors = ButtonDefaults.buttonColors(containerColor = palette.danger, contentColor = palette.onDanger)
                ) {
                    Icon(Icons.Default.ExitToApp, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (jamState.isHost) "End Jam" else "Leave")
                }
            }
        }

        Divider(color = palette.divider)

        // Body: Left Synced Player Card | Right Queue/Chat/Listeners/Settings Workspace
        Row(Modifier.weight(1f).fillMaxWidth()) {
            // Left Column: Now Playing in Jam + Reactions + Skip Vote
            Column(
                modifier = Modifier.width(380.dp).fillMaxHeight().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Surface(shape = RoundedCornerShape(16.dp), color = palette.cardBg, border = BorderStroke(1.dp, palette.border)) {
                    Column(Modifier.padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val tr = room.currentTrack
                        ArtworkImage(tr?.artworkUrl, size = 210.dp, cornerRadius = 12.dp)
                        Text(tr?.title ?: "No Track Playing", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(tr?.artist ?: "Add a track to start the Jam", style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary, maxLines = 1)

                        jamState.unavailableTrackReason?.let { reason ->
                            Text(reason, color = palette.warning, style = MaterialTheme.typography.labelMedium)
                        }

                        val dur = playbackState.durationMs.takeIf { it > 0L } ?: tr?.durationMs ?: 0L
                        val pos = playbackState.positionMs.coerceIn(0L, maxOf(dur, 1L))
                        Slider(
                            value = if (dur > 0L) pos.toFloat() / dur.toFloat() else 0f,
                            enabled = jamState.canControlPlayback && dur > 0L,
                            onValueChange = { frac -> onSeekTo((frac * dur).toLong()) },
                            colors = SliderDefaults.colors(thumbColor = palette.accentBright, activeTrackColor = palette.accentBright)
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(formatTimeMs(pos), style = MaterialTheme.typography.labelSmall, color = palette.textMuted)
                            Text(formatTimeMs(dur), style = MaterialTheme.typography.labelSmall, color = palette.textMuted)
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(enabled = jamState.canControlPlayback, onClick = onSkipPrevious) {
                                Icon(Icons.Default.SkipPrevious, "Previous", tint = palette.textPrimary, modifier = Modifier.size(28.dp))
                            }
                            Surface(
                                shape = CircleShape,
                                color = if (jamState.canControlPlayback) palette.accent else palette.bgHover,
                                modifier = Modifier.size(52.dp).clickable(enabled = jamState.canControlPlayback, onClick = onTogglePlayPause)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        if (playbackState.isPlaying || room.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        null,
                                        tint = palette.onAccent,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                            }
                            IconButton(enabled = jamState.canControlPlayback, onClick = onSkipNext) {
                                Icon(Icons.Default.SkipNext, "Next", tint = palette.textPrimary, modifier = Modifier.size(28.dp))
                            }
                        }

                        if (!jamState.canControlPlayback) {
                            Text("Host controls playback", style = MaterialTheme.typography.labelSmall, color = palette.textMuted)
                        }
                    }
                }

                // Vote to skip
                if (jamState.canVoteSkip) {
                    OutlinedButton(onClick = onVoteSkip, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            if (jamState.hasVotedToSkip) "Voted to Skip (${jamState.activeSkipVoterIds.size}/${jamState.requiredSkipVotes})"
                            else "Vote to Skip (${jamState.activeSkipVoterIds.size}/${jamState.requiredSkipVotes})"
                        )
                    }
                }

                // Live Reactions
                Surface(shape = RoundedCornerShape(12.dp), color = palette.bgSecondary) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
                            listOf("🔥", "❤️", "🎵", "🙌", "😭", "🎉").forEach { emoji ->
                                TextButton(onClick = { onSendReaction(emoji) }) {
                                    Text(emoji, fontSize = 20.sp)
                                }
                            }
                        }
                        jamState.recentReactions.lastOrNull()?.let { r ->
                            Text("${r.senderName} reacted ${r.emoji}", style = MaterialTheme.typography.labelMedium, color = palette.accentBright)
                        }
                    }
                }
            }

            Box(Modifier.width(1.dp).fillMaxHeight().background(palette.divider))

            // Right Column: Tabs + Content
            Column(Modifier.weight(1f).fillMaxHeight()) {
                TabRow(selectedTabIndex = rightTab, containerColor = palette.bgSecondary, contentColor = palette.accentBright) {
                    Tab(selected = rightTab == 0, onClick = { rightTab = 0 }, icon = { Icon(Icons.Default.QueueMusic, null) }, text = { Text("Queue (${jamState.queue.size})") })
                    Tab(selected = rightTab == 1, onClick = { rightTab = 1 }, icon = { Icon(Icons.Default.ChatBubbleOutline, null) }, text = { Text("Chat (${jamState.chatMessages.size})") })
                    Tab(selected = rightTab == 2, onClick = { rightTab = 2 }, icon = { Icon(Icons.Default.People, null) }, text = { Text("Listeners (${jamState.participants.size})") })
                    Tab(selected = rightTab == 3, onClick = { rightTab = 3 }, icon = { Icon(Icons.Default.Settings, null) }, text = { Text("Settings") })
                }

                when (rightTab) {
                    0 -> {
                        Column(Modifier.fillMaxSize().padding(16.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Up Next", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (jamState.isHost && jamState.queue.isNotEmpty()) {
                                        TextButton(onClick = onClearQueue) { Text("Clear", color = palette.danger) }
                                    }
                                    if (jamState.canAddToQueue) {
                                        Button(onClick = { showAddTrackModal = true }) {
                                            Icon(Icons.Default.AddCircleOutline, null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Add Song")
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                itemsIndexed(jamState.queue, key = { _, q -> q.id }) { idx, item ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = palette.cardBg,
                                        modifier = Modifier.fillMaxWidth().clickable(enabled = jamState.canControlPlayback) { onPlayQueueItemNow(item) }
                                    ) {
                                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                            ArtworkImage(item.track.artworkUrl, size = 42.dp, cornerRadius = 6.dp)
                                            Spacer(Modifier.width(10.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(item.track.title, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text("${item.track.artist} • added by ${item.addedByName}", style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
                                            }
                                            if (jamState.isHost || item.addedBy == jamState.currentUserId) {
                                                if (idx > 0 && jamState.isHost) {
                                                    IconButton(onClick = { onMoveQueueItem(idx, idx - 1) }) { Icon(Icons.Default.ArrowUpward, null, modifier = Modifier.size(16.dp)) }
                                                }
                                                if (idx < jamState.queue.lastIndex && jamState.isHost) {
                                                    IconButton(onClick = { onMoveQueueItem(idx, idx + 1) }) { Icon(Icons.Default.ArrowDownward, null, modifier = Modifier.size(16.dp)) }
                                                }
                                                IconButton(onClick = { onRemoveQueueItem(item) }) { Icon(Icons.Default.Delete, null, tint = palette.danger, modifier = Modifier.size(16.dp)) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    1 -> {
                        Column(Modifier.fillMaxSize()) {
                            LazyColumn(Modifier.weight(1f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(jamState.chatMessages, key = { it.id }) { m ->
                                    val mine = m.userId == jamState.currentUserId
                                    Surface(shape = RoundedCornerShape(10.dp), color = if (mine) palette.accentSubtle else palette.bgSecondary) {
                                        Column(Modifier.padding(10.dp)) {
                                            Text(m.senderName, style = MaterialTheme.typography.labelMedium, color = palette.accentBright, fontWeight = FontWeight.Bold)
                                            Text(m.text, style = MaterialTheme.typography.bodyMedium, color = palette.textPrimary)
                                        }
                                    }
                                }
                            }
                            Divider(color = palette.divider)
                            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = chatDraft,
                                    onValueChange = { chatDraft = it },
                                    placeholder = { Text("Send message to Jam room...") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f).onPreviewKeyEvent { ev ->
                                        if (ev.type == KeyEventType.KeyDown && (ev.key == Key.Enter || ev.key == Key.NumPadEnter) && chatDraft.isNotBlank()) {
                                            onSendChat(chatDraft.trim()); chatDraft = ""; true
                                        } else false
                                    }
                                )
                                Button(enabled = chatDraft.isNotBlank(), onClick = { onSendChat(chatDraft.trim()); chatDraft = "" }) {
                                    Icon(Icons.Default.Send, null, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }

                    2 -> {
                        LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(jamState.participants, key = { it.userId }) { p ->
                                Surface(shape = RoundedCornerShape(10.dp), color = palette.cardBg) {
                                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        val online = p.isOnline || p.userId in jamState.presenceOnlineUserIds
                                        Box(Modifier.size(10.dp).clip(CircleShape).background(if (online) palette.success else palette.textMuted))
                                        Spacer(Modifier.width(10.dp))
                                        Text(p.displayName, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary, modifier = Modifier.weight(1f))
                                        if (p.isHost) {
                                            Text("HOST", style = MaterialTheme.typography.labelSmall, color = palette.accentBright, fontWeight = FontWeight.Bold)
                                        } else if (jamState.isHost) {
                                            TextButton(onClick = { onTransferHost(p) }) { Text("Make Host") }
                                            TextButton(onClick = { onKickParticipant(p) }) { Text("Kick", color = palette.danger) }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    3 -> {
                        Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("Room Permissions & Controls", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Text("Lock Room", modifier = Modifier.weight(1f), color = palette.textPrimary)
                                Switch(checked = room.isLocked, enabled = jamState.isHost, onCheckedChange = {
                                    onUpdateRoomSettings(null, null, it, null, null, null, null, null, null, false)
                                })
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Text("Allow Guests to Add to Queue", modifier = Modifier.weight(1f), color = palette.textPrimary)
                                Switch(checked = room.allowGuestAddQueue, enabled = jamState.isHost, onCheckedChange = {
                                    onUpdateRoomSettings(null, null, null, null, it, null, null, null, null, false)
                                })
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Text("Allow Guests to Vote Skip", modifier = Modifier.weight(1f), color = palette.textPrimary)
                                Switch(checked = room.allowGuestVoteSkip, enabled = jamState.isHost, onCheckedChange = {
                                    onUpdateRoomSettings(null, null, null, null, null, it, null, null, null, false)
                                })
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Text("Allow Guests to Control Playback", modifier = Modifier.weight(1f), color = palette.textPrimary)
                                Switch(checked = room.allowGuestPlaybackControl, enabled = jamState.isHost, onCheckedChange = {
                                    onUpdateRoomSettings(null, null, null, null, null, null, it, null, null, false)
                                })
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddTrackModal) {
        JamAddTrackDialog(
            localTracks = localTracks,
            onlineResults = onlineResults,
            isSearchingOnline = isSearchingOnline,
            canPlayNow = jamState.canControlPlayback,
            onSearchOnline = onSearchOnlineForJam,
            onAddOnline = onAddOnlineToJam,
            onPlayOnlineNow = onPlayOnlineInJam,
            onAddLocal = onAddLocalTrackToJam,
            onDismiss = { showAddTrackModal = false }
        )
    }
}

@Composable
private fun JamAddTrackDialog(
    localTracks: List<Track>,
    onlineResults: List<OnlineSearchResult>,
    isSearchingOnline: Boolean,
    canPlayNow: Boolean,
    onSearchOnline: (String) -> Unit,
    onAddOnline: (OnlineSearchResult) -> Unit,
    onPlayOnlineNow: (OnlineSearchResult) -> Unit,
    onAddLocal: (Track) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var q by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), color = palette.bgElevated, border = BorderStroke(1.dp, palette.border), modifier = Modifier.widthIn(min = 480.dp, max = 580.dp).height(520.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Add Song to Jam", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, null, tint = palette.textSecondary) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(q, { q = it }, placeholder = { Text("Search online or filter library...") }, singleLine = true, modifier = Modifier.weight(1f))
                    Button(enabled = q.isNotBlank(), onClick = { onSearchOnline(q.trim()) }) { Text("Search") }
                }
                if (isSearchingOnline) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = palette.accentBright)
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (onlineResults.isNotEmpty()) {
                        items(onlineResults, key = { "jo_${it.id}" }) { res ->
                            Surface(shape = RoundedCornerShape(8.dp), color = palette.bgSecondary) {
                                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    ArtworkImage(res.artworkUrl, size = 38.dp, cornerRadius = 6.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(res.title, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(res.artist, style = MaterialTheme.typography.labelMedium, color = palette.textSecondary, maxLines = 1)
                                    }
                                    if (canPlayNow) {
                                        TextButton(onClick = { onPlayOnlineNow(res); onDismiss() }) { Text("Play Now") }
                                    }
                                    Button(onClick = { onAddOnline(res); onDismiss() }) { Text("Queue") }
                                }
                            }
                        }
                    }
                    val matchingLocal = localTracks.filter {
                        q.isBlank() || it.title.contains(q, true) || it.artist.contains(q, true)
                    }.take(12)
                    items(matchingLocal, key = { "jl_${it.id}" }) { tr ->
                        Surface(shape = RoundedCornerShape(8.dp), color = palette.bgSecondary) {
                            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                ArtworkImage(tr.artworkPath, size = 38.dp, cornerRadius = 6.dp)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(tr.title, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary, maxLines = 1)
                                    Text(tr.artist, style = MaterialTheme.typography.labelMedium, color = palette.textSecondary, maxLines = 1)
                                }
                                OutlinedButton(onClick = { onAddLocal(tr); onDismiss() }) { Text("Queue") }
                            }
                        }
                    }
                }
            }
        }
    }
}
