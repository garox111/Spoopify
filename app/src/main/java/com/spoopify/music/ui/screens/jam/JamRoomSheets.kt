package com.spoopify.music.ui.screens.jam

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.spoopify.music.domain.model.JamRoom
import com.spoopify.music.domain.model.OnlineSearchResult
import com.spoopify.music.domain.model.Track
import com.spoopify.music.jam.JamPlaybackSyncCalculator
import com.spoopify.music.ui.components.ArtworkImage
import com.spoopify.music.ui.theme.LocalSpoopifyPalette

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JamAddTrackSheet(
    canPlayImmediately: Boolean,
    allLocalTracks: List<Track>,
    onlineResults: List<OnlineSearchResult>,
    isSearchingOnline: Boolean,
    onlineSearchError: String?,
    onSearchOnline: (String) -> Unit,
    onQueueOnlineResult: (OnlineSearchResult) -> Unit,
    onPlayOnlineNow: (OnlineSearchResult) -> Unit,
    onQueueLocalTrack: (Track) -> Unit,
    onPlayLocalNow: (Track) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    var useOnlineTab by remember { mutableStateOf(true) }

    val filteredLocal = remember(query, allLocalTracks) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) allLocalTracks.take(40)
        else allLocalTracks.filter {
            it.title.lowercase().contains(q) || it.artist.lowercase().contains(q) || it.album.lowercase().contains(q)
        }.take(40)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.bgSecondary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Add Track to Jam",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = palette.textSecondary)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = useOnlineTab,
                    onClick = { useOnlineTab = true },
                    label = { Text("Online Catalog") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = palette.accent,
                        selectedLabelColor = palette.onAccent
                    )
                )
                FilterChip(
                    selected = !useOnlineTab,
                    onClick = { useOnlineTab = false },
                    label = { Text("My Library (${allLocalTracks.size})") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = palette.accent,
                        selectedLabelColor = palette.onAccent
                    )
                )
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(if (useOnlineTab) "Search song, artist, or Spotify URL" else "Filter library tracks") },
                singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = palette.textSecondary) },
                trailingIcon = {
                    if (useOnlineTab && query.isNotBlank()) {
                        TextButton(onClick = { onSearchOnline(query) }) {
                            Text("Go", color = palette.accent, fontWeight = FontWeight.Bold)
                        }
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = palette.accent,
                    unfocusedBorderColor = palette.divider,
                    focusedTextColor = palette.textPrimary,
                    unfocusedTextColor = palette.textPrimary
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        if (useOnlineTab && query.isNotBlank()) onSearchOnline(query)
                    }
                ),
                modifier = Modifier.fillMaxWidth()
            )

            if (useOnlineTab) {
                if (isSearchingOnline) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = palette.accent)
                        Spacer(Modifier.width(10.dp))
                        Text("Searching playable streams...", color = palette.textSecondary)
                    }
                } else if (!onlineSearchError.isNullOrBlank()) {
                    Text(onlineSearchError, color = palette.textSecondary, style = MaterialTheme.typography.bodySmall)
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 220.dp, max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(onlineResults.filter { it.isPlayable }, key = { "${it.id}_${it.streamUrl}" }) { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(palette.bgElevated, RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ArtworkImage(
                                artworkPath = item.artworkUrl,
                                contentDescription = item.title,
                                modifier = Modifier.size(44.dp),
                                shape = RoundedCornerShape(8.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    item.title,
                                    color = palette.textPrimary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${item.artist} • ${item.matchedSourceLabel}",
                                    color = palette.textSecondary,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (canPlayImmediately) {
                                IconButton(onClick = { onPlayOnlineNow(item) }) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Play now", tint = palette.accent)
                                }
                            }
                            IconButton(onClick = { onQueueOnlineResult(item) }) {
                                Icon(Icons.Rounded.Add, contentDescription = "Add to Jam queue", tint = palette.textPrimary)
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 220.dp, max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredLocal, key = { it.id }) { track ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(palette.bgElevated, RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ArtworkImage(
                                artworkPath = track.artworkPath,
                                contentDescription = track.title,
                                modifier = Modifier.size(44.dp),
                                shape = RoundedCornerShape(8.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    track.title,
                                    color = palette.textPrimary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    track.artist,
                                    color = palette.textSecondary,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (canPlayImmediately) {
                                IconButton(onClick = { onPlayLocalNow(track) }) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Play now", tint = palette.accent)
                                }
                            }
                            IconButton(onClick = { onQueueLocalTrack(track) }) {
                                Icon(Icons.Rounded.Add, contentDescription = "Add to Jam queue", tint = palette.textPrimary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun JamRoomSettingsDialog(
    room: JamRoom,
    onDismiss: () -> Unit,
    onSave: (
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
    onEndJam: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var roomName by remember { mutableStateOf(room.roomName) }
    var isPrivate by remember { mutableStateOf(room.isPrivate) }
    var isLocked by remember { mutableStateOf(room.isLocked) }
    var maxParticipants by remember { mutableFloatStateOf(room.maxParticipants.toFloat()) }
    var guestAddQueue by remember { mutableStateOf(room.allowGuestAddQueue) }
    var guestVoteSkip by remember { mutableStateOf(room.allowGuestVoteSkip) }
    var guestPlayback by remember { mutableStateOf(room.allowGuestPlaybackControl) }
    var skipThreshold by remember { mutableFloatStateOf(room.skipVoteThreshold) }
    var newPasscode by remember { mutableStateOf("") }
    var clearPasscode by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.bgElevated,
        title = { Text("Room Settings", color = palette.textPrimary) },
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
                    modifier = Modifier.fillMaxWidth()
                )
                PermissionSwitchRow("Lock Room (prevent new joins)", isLocked) { isLocked = it }
                PermissionSwitchRow("Private Room (invite only)", isPrivate) { isPrivate = it }
                PermissionSwitchRow("Guests can add songs to queue", guestAddQueue) { guestAddQueue = it }
                PermissionSwitchRow("Guests can vote to skip", guestVoteSkip) { guestVoteSkip = it }
                PermissionSwitchRow("Guests can control playback", guestPlayback) { guestPlayback = it }

                Column {
                    Text(
                        "Max Participants: ${maxParticipants.toInt()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textPrimary
                    )
                    Slider(
                        value = maxParticipants,
                        onValueChange = { maxParticipants = it },
                        valueRange = 2f..50f,
                        colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent)
                    )
                }

                Text("Skip Vote Threshold", style = MaterialTheme.typography.bodySmall, color = palette.textPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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

                OutlinedTextField(
                    value = newPasscode,
                    onValueChange = {
                        newPasscode = it.take(24)
                        if (it.isNotEmpty()) clearPasscode = false
                    },
                    label = { Text(if (room.hasPasscode) "Change Passcode" else "Set Passcode") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (room.hasPasscode) {
                    PermissionSwitchRow("Remove passcode requirement", clearPasscode) { clearPasscode = it }
                }

                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onEndJam()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("End Jam for Everyone", color = palette.danger, fontWeight = FontWeight.Bold)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        roomName,
                        isPrivate,
                        isLocked,
                        maxParticipants.toInt(),
                        guestAddQueue,
                        guestVoteSkip,
                        guestPlayback,
                        skipThreshold,
                        newPasscode.trim().takeIf { it.isNotEmpty() },
                        clearPasscode
                    )
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent)
            ) {
                Text("Save Changes", fontWeight = FontWeight.Bold)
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
fun JamInviteDialog(
    room: JamRoom,
    roomPasscode: String? = null,
    onDismiss: () -> Unit,
    onSendToFriends: (() -> Unit)? = null,
    onCopiedMessage: (String) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val context = LocalContext.current
    var includePasscode by remember { mutableStateOf(!roomPasscode.isNullOrBlank()) }
    val activePass = if (includePasscode && room.hasPasscode) roomPasscode?.takeIf { it.isNotBlank() } else null
    val inviteLink = JamPlaybackSyncCalculator.buildInviteWebLink(room.roomCode, activePass)
    val shareMessage = JamPlaybackSyncCalculator.buildShareInviteText(room, activePass)

    fun copyText(label: String, value: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
        onCopiedMessage("$label copied to clipboard")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.bgElevated,
        title = { Text("Invite Friends to Jam", color = palette.textPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(room.roomName, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)

                if (room.hasPasscode && !roomPasscode.isNullOrBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Include passcode in link",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textPrimary
                            )
                            Text(
                                "Friends auto-fill passcode when opening the link",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.textSecondary
                            )
                        }
                        androidx.compose.material3.Switch(
                            checked = includePasscode,
                            onCheckedChange = { includePasscode = it },
                            colors = androidx.compose.material3.SwitchDefaults.colors(
                                checkedThumbColor = palette.switchCheckedThumb,
                                checkedTrackColor = palette.accent
                            )
                        )
                    }
                }

                Surface(
                    color = palette.bgSecondary,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { copyText("Room code", room.roomCode) }
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("ROOM CODE", style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                            Text(
                                room.roomCode,
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                color = palette.accent
                            )
                        }
                        Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy code", tint = palette.accent)
                    }
                }

                Surface(
                    color = palette.bgSecondary,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { copyText("Invite link", inviteLink) }
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("INVITE LINK", style = MaterialTheme.typography.labelSmall, color = palette.accent)
                            Text(
                                inviteLink,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy invite link", tint = palette.accent)
                    }
                }

                if (onSendToFriends != null) {
                    Button(
                        onClick = onSendToFriends,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.accent.copy(alpha = 0.16f),
                            contentColor = palette.accent
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.People, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Send Invite to Friends", fontWeight = FontWeight.Bold)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "Join my Spoopify Jam: ${room.roomName}")
                        putExtra(Intent.EXTRA_TEXT, shareMessage)
                    }
                    context.startActivity(Intent.createChooser(intent, "Share Jam Invite"))
                },
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Share", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Done", color = palette.textSecondary)
            }
        }
    )
}
