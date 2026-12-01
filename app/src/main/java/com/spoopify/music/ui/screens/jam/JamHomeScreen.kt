package com.spoopify.music.ui.screens.jam

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import com.spoopify.music.domain.model.AuthUiState
import com.spoopify.music.domain.model.JamUiState
import com.spoopify.music.domain.model.PublicJamSummary
import com.spoopify.music.jam.JamPlaybackSyncCalculator
import com.spoopify.music.ui.components.ArtworkImage
import com.spoopify.music.ui.theme.LocalSpoopifyPalette

@Composable
fun JamHomeScreen(
    authState: AuthUiState,
    jamState: JamUiState,
    pendingInviteCode: String?,
    pendingInvitePasscode: String? = null,
    onConsumePendingInviteCode: () -> Unit,
    onSignIn: (String, String) -> Unit,
    onSignUp: (String, String, String) -> Unit,
    onResendConfirmation: (String) -> Unit,
    onVerifyEmailInput: (String, String) -> Unit,
    onBackToSignIn: () -> Unit,
    onClaimUsername: (String) -> Unit = {},
    needsUsernameSetup: Boolean = false,
    onUpdateDisplayName: (String) -> Unit,
    onSignOut: () -> Unit,
    onRefreshPublicRooms: () -> Unit,
    onCreateJam: (
        roomName: String,
        displayName: String,
        isPrivate: Boolean,
        maxParticipants: Int,
        passcode: String?,
        allowGuestAddQueue: Boolean,
        allowGuestVoteSkip: Boolean,
        allowGuestPlaybackControl: Boolean,
        skipVoteThreshold: Float
    ) -> Unit,
    onJoinJam: (codeOrLink: String, displayName: String, passcode: String?) -> Unit,
    onRemoveRecentRoom: (String) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var showCreateDialog by remember { mutableStateOf(false) }
    var joinDialogInitialCode by remember { mutableStateOf<String?>(null) }
    var joinDialogInitialPasscode by remember { mutableStateOf("") }
    var joinDialogRequiresPasscode by remember { mutableStateOf(false) }
    var lastAttemptedJoinCode by remember { mutableStateOf<String?>(null) }
    var showProfileDialog by remember { mutableStateOf(false) }

    val signedInUserId = (authState as? AuthUiState.SignedIn)?.session?.user?.id
    val signedInHandle = jamState.currentUsername
        ?: (authState as? AuthUiState.SignedIn)?.session?.user?.resolvedUsernameOrNull

    LaunchedEffect(signedInUserId, signedInHandle, needsUsernameSetup) {
        if (signedInUserId != null && !signedInHandle.isNullOrBlank() && !needsUsernameSetup) {
            onRefreshPublicRooms()
        }
    }

    LaunchedEffect(pendingInviteCode, pendingInvitePasscode, authState) {
        val uname = (authState as? AuthUiState.SignedIn)?.session?.user?.resolvedUsernameOrNull
        if (!pendingInviteCode.isNullOrBlank() && authState is AuthUiState.SignedIn && !uname.isNullOrBlank() && !jamState.isInJam) {
            lastAttemptedJoinCode = pendingInviteCode
            onJoinJam(pendingInviteCode, uname, pendingInvitePasscode)
            onConsumePendingInviteCode()
        }
    }

    LaunchedEffect(jamState.errorMessage, pendingInviteCode, lastAttemptedJoinCode) {
        val err = jamState.errorMessage.orEmpty()
        val failedCode = lastAttemptedJoinCode ?: pendingInviteCode
        if (err.contains("passcode", ignoreCase = true) && !failedCode.isNullOrBlank()) {
            joinDialogInitialCode = failedCode
            joinDialogInitialPasscode = pendingInvitePasscode.orEmpty()
            joinDialogRequiresPasscode = true
        }
    }

    when (authState) {
        AuthUiState.Loading -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = palette.accent)
            }
            return
        }
        AuthUiState.SignedOut,
        is AuthUiState.AwaitingEmailConfirmation -> {
            JamAuthGate(
                authState = authState,
                isBusy = jamState.isBusy,
                errorMessage = jamState.errorMessage,
                infoMessage = jamState.infoMessage,
                pendingInviteCode = pendingInviteCode,
                onSignIn = onSignIn,
                onSignUp = onSignUp,
                onResendConfirmation = onResendConfirmation,
                onVerifyEmailInput = onVerifyEmailInput,
                onBackToSignIn = onBackToSignIn
            )
            return
        }
        is AuthUiState.SignedIn -> Unit
    }

    val signedInUser = authState.session.user
    val resolvedUsername = jamState.currentUsername ?: signedInUser.resolvedUsernameOrNull
    if (resolvedUsername.isNullOrBlank() || needsUsernameSetup) {
        UsernameSetupCard(
            email = signedInUser.email,
            isBusy = jamState.isBusy,
            errorMessage = jamState.errorMessage,
            onClaimUsername = { uname ->
                onUpdateDisplayName(uname)
                onClaimUsername(uname)
            },
            onSignOut = onSignOut
        )
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bgMain),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Jams",
                        style = MaterialTheme.typography.headlineLarge,
                        color = palette.textPrimary
                    )
                    Text(
                        text = "Real-time listening parties",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                }

                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = palette.bgElevated,
                    modifier = Modifier.clickable { showProfileDialog = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Person,
                            contentDescription = "Profile",
                            tint = palette.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "@$resolvedUsername",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        if (jamState.isBusy) {
            item {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = palette.accent,
                    trackColor = palette.bgElevated
                )
            }
        }

        // Primary Actions: Create or Join
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Card(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { showCreateDialog = true },
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.Transparent)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(palette.accent, palette.accent.copy(alpha = 0.72f))
                                )
                            )
                            .padding(16.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(palette.onAccent.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, tint = palette.onAccent)
                            }
                            Text(
                                "Start a Jam",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = palette.onAccent
                            )
                            Text(
                                "Host & sync tracks live",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.onAccent.copy(alpha = 0.80f)
                            )
                        }
                    }
                }

                Card(
                    modifier = Modifier
                        .weight(1f)
                        .clickable {
                            joinDialogInitialCode = ""
                            joinDialogRequiresPasscode = false
                        },
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.bgElevated)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(palette.accent.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Login, contentDescription = null, tint = palette.accent)
                        }
                        Text(
                            "Join a Jam",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary
                        )
                        Text(
                            "Enter room code or link",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary
                        )
                    }
                }
            }
        }

        // Live Public Jams Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.Public, contentDescription = null, tint = palette.accent, modifier = Modifier.size(20.dp))
                    Text(
                        "Live Public Jams",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary
                    )
                }
                IconButton(onClick = onRefreshPublicRooms, enabled = !jamState.isLoadingRooms) {
                    if (jamState.isLoadingRooms) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.accent)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = palette.textSecondary)
                    }
                }
            }
        }

        if (jamState.publicRooms.isEmpty() && !jamState.isLoadingRooms) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = palette.bgSecondary),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Headphones,
                            contentDescription = null,
                            tint = palette.textMuted,
                            modifier = Modifier.size(32.dp)
                        )
                        Text(
                            "No public Jams live right now",
                            style = MaterialTheme.typography.titleSmall,
                            color = palette.textPrimary
                        )
                        Text(
                            "Start your own above or join with a code.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary
                        )
                    }
                }
            }
        } else {
            items(jamState.publicRooms, key = { it.id }) { room ->
                PublicJamRow(
                    room = room,
                    onClick = {
                        if (room.hasPasscode) {
                            joinDialogInitialCode = room.roomCode
                            joinDialogRequiresPasscode = true
                        } else {
                            lastAttemptedJoinCode = room.roomCode
                            onJoinJam(room.roomCode, resolvedUsername, null)
                        }
                    }
                )
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }

    if (showCreateDialog) {
        CreateJamDialog(
            defaultDisplayName = "@$resolvedUsername",
            onDismiss = { showCreateDialog = false },
            onCreate = { name, _, isPrivate, maxP, pass, gAdd, gVote, gCtrl, thresh ->
                showCreateDialog = false
                onCreateJam(name, resolvedUsername, isPrivate, maxP, pass, gAdd, gVote, gCtrl, thresh)
            }
        )
    }

    joinDialogInitialCode?.let { initialCode ->
        JoinJamDialog(
            initialCode = initialCode,
            initialPasscode = joinDialogInitialPasscode,
            defaultDisplayName = "@$resolvedUsername",
            emphasizePasscode = joinDialogRequiresPasscode,
            onDismiss = {
                joinDialogInitialCode = null
                joinDialogInitialPasscode = ""
            },
            onJoin = { code, _, pass ->
                val targetCode = JamPlaybackSyncCalculator.extractInviteRoomCode(code) ?: code.trim().uppercase()
                lastAttemptedJoinCode = targetCode
                joinDialogInitialCode = null
                joinDialogInitialPasscode = ""
                onJoinJam(code, resolvedUsername, pass)
            }
        )
    }

    if (showProfileDialog) {
        EditDisplayNameDialog(
            currentName = resolvedUsername,
            email = signedInUser.email,
            onDismiss = { showProfileDialog = false },
            onSave = { newName ->
                onUpdateDisplayName(newName)
                onClaimUsername(newName)
            },
            onSignOut = onSignOut
        )
    }
}

@Composable
private fun PublicJamRow(
    room: PublicJamSummary,
    onClick: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = palette.bgSecondary),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !room.isLocked, onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ArtworkImage(
                artworkPath = room.currentTrack?.artworkUrl,
                contentDescription = room.roomName,
                modifier = Modifier.size(56.dp),
                shape = RoundedCornerShape(10.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = room.roomName,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (room.hasPasscode) {
                        Icon(Icons.Rounded.Key, contentDescription = "Passcode required", tint = palette.accent, modifier = Modifier.size(15.dp))
                    }
                    if (room.isLocked) {
                        Icon(Icons.Rounded.Lock, contentDescription = "Locked", tint = palette.danger, modifier = Modifier.size(15.dp))
                    }
                }
                Text(
                    text = "Hosted by ${room.hostName} • ${room.participantCount}/${room.maxParticipants} listening",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val nowPlaying = room.currentTrack?.let {
                    "${if (room.isPlaying) "▶" else "⏸"} ${it.title} — ${it.artist}"
                } ?: "Waiting for a track..."
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = palette.accent, modifier = Modifier.size(13.dp))
                    Text(
                        text = nowPlaying,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(
                onClick = onClick,
                enabled = !room.isLocked,
                shape = RoundedCornerShape(20.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    text = if (room.isLocked) "Locked" else "Join",
                    color = if (room.isLocked) palette.textMuted else palette.accent,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
fun CreateJamDialog(
    defaultDisplayName: String,
    initialRoomName: String? = null,
    onDismiss: () -> Unit,
    onCreate: (
        roomName: String,
        displayName: String,
        isPrivate: Boolean,
        maxParticipants: Int,
        passcode: String?,
        allowGuestAddQueue: Boolean,
        allowGuestVoteSkip: Boolean,
        allowGuestPlaybackControl: Boolean,
        skipVoteThreshold: Float
    ) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val cleanHandle = defaultDisplayName.removePrefix("@")
    var roomName by remember(initialRoomName) {
        mutableStateOf((initialRoomName?.takeIf { it.isNotBlank() } ?: "$cleanHandle's Jam").take(40))
    }
    var isPrivate by remember { mutableStateOf(false) }
    var maxParticipants by remember { mutableFloatStateOf(20f) }
    var passcode by remember { mutableStateOf("") }
    var guestAddQueue by remember { mutableStateOf(true) }
    var guestVoteSkip by remember { mutableStateOf(true) }
    var guestPlaybackControl by remember { mutableStateOf(false) }
    var skipThreshold by remember { mutableFloatStateOf(0.5f) }
    var showAdvanced by remember { mutableStateOf(false) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = palette.accent,
        unfocusedBorderColor = palette.divider,
        focusedTextColor = palette.textPrimary,
        unfocusedTextColor = palette.textPrimary
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.bgElevated,
        title = { Text("Start a Jam", color = palette.textPrimary) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = roomName,
                    onValueChange = { roomName = it.take(60) },
                    label = { Text("Room Name") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = passcode,
                    onValueChange = { passcode = it.take(24) },
                    label = { Text("Passcode (Optional)") },
                    placeholder = { Text("Leave empty for open entry") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Private Room", color = palette.textPrimary, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (isPrivate) "Invite link or room code only" else "Listed in Live Public Jams",
                            color = palette.textSecondary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Switch(
                        checked = isPrivate,
                        onCheckedChange = { isPrivate = it },
                        colors = SwitchDefaults.colors(checkedThumbColor = palette.switchCheckedThumb, checkedTrackColor = palette.accent)
                    )
                }

                TextButton(
                    onClick = { showAdvanced = !showAdvanced },
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (showAdvanced) "Hide room options" else "Room permissions & limits",
                        color = palette.accent,
                        style = MaterialTheme.typography.labelLarge
                    )
                }

                if (showAdvanced) {
                    Column {
                        Text(
                            "Max Listeners: ${maxParticipants.toInt()}",
                            color = palette.textPrimary,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Slider(
                            value = maxParticipants,
                            onValueChange = { maxParticipants = it },
                            valueRange = 2f..50f,
                            colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent)
                        )
                    }

                    PermissionSwitchRow("Guests can add songs", guestAddQueue) { guestAddQueue = it }
                    PermissionSwitchRow("Guests can vote to skip", guestVoteSkip) { guestVoteSkip = it }
                    PermissionSwitchRow("Guests can control playback", guestPlaybackControl) { guestPlaybackControl = it }

                    if (guestVoteSkip) {
                        Text("Skip Vote Threshold", color = palette.textPrimary, style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0.35f to "35%", 0.5f to "50%", 0.7f to "70%", 1.0f to "100%").forEach { (value, label) ->
                                FilterChip(
                                    selected = kotlin.math.abs(skipThreshold - value) < 0.05f,
                                    onClick = { skipThreshold = value },
                                    label = { Text(label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = palette.accent,
                                        selectedLabelColor = palette.onAccent
                                    )
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onCreate(
                        roomName,
                        defaultDisplayName,
                        isPrivate,
                        maxParticipants.toInt().coerceIn(2, 100),
                        passcode.trim().takeIf { it.isNotEmpty() },
                        guestAddQueue,
                        guestVoteSkip,
                        guestPlaybackControl,
                        skipThreshold
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent)
            ) {
                Text("Start Jam", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.textSecondary)
            }
        }
    )
}

@Composable
fun JoinJamDialog(
    initialCode: String,
    initialPasscode: String = "",
    defaultDisplayName: String,
    emphasizePasscode: Boolean = false,
    onDismiss: () -> Unit,
    onJoin: (codeOrLink: String, displayName: String, passcode: String?) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val context = LocalContext.current
    var codeInput by remember(initialCode) { mutableStateOf(initialCode) }
    var passcode by remember(initialPasscode) { mutableStateOf(initialPasscode) }

    fun applyRawInvite(raw: String) {
        val parsed = JamPlaybackSyncCalculator.extractInviteDetails(raw)
        if (parsed != null) {
            codeInput = parsed.roomCode
            val extractedPass = parsed.passcode
            if (!extractedPass.isNullOrBlank()) {
                passcode = extractedPass
            }
        } else {
            codeInput = raw
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.bgElevated,
        title = { Text("Join a Jam", color = palette.textPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = codeInput,
                    onValueChange = { applyRawInvite(it) },
                    label = { Text("Room Code or Invite Link") },
                    placeholder = { Text("e.g. A1B2C3D4 or spoopify://jam/...") },
                    trailingIcon = {
                        IconButton(onClick = {
                            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            val clip = clipboard.primaryClip
                                ?.takeIf { it.itemCount > 0 }
                                ?.getItemAt(0)
                                ?.coerceToText(context)
                                ?.toString()
                                .orEmpty()
                            if (clip.isNotBlank()) applyRawInvite(clip)
                        }) {
                            Icon(Icons.Rounded.ContentPaste, contentDescription = "Paste invite link", tint = palette.accent)
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Joining as $defaultDisplayName",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.accent
                )
                OutlinedTextField(
                    value = passcode,
                    onValueChange = { passcode = it.take(24) },
                    label = { Text(if (emphasizePasscode) "Passcode (Required)" else "Passcode (If required)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onJoin(codeInput, defaultDisplayName, passcode.trim().takeIf { it.isNotEmpty() })
                },
                enabled = codeInput.isNotBlank() && (!emphasizePasscode || passcode.isNotBlank()),
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent)
            ) {
                Text("Join Room", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.textSecondary)
            }
        }
    )
}

@Composable
internal fun PermissionSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = palette.textPrimary,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedThumbColor = palette.switchCheckedThumb, checkedTrackColor = palette.accent)
        )
    }
}
