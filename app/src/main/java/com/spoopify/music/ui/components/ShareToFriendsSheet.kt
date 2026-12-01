package com.spoopify.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.spoopify.music.domain.model.AuthUiState
import com.spoopify.music.domain.model.FriendSummary
import com.spoopify.music.domain.model.SocialUiState
import com.spoopify.music.sharing.FriendShareTarget
import com.spoopify.music.ui.theme.LocalSpoopifyPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Bottom sheet that lists the user's latest direct-chat conversations with friends
 * and lets them share the selected song or playlist directly into a friend chat.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareToFriendsSheet(
    target: FriendShareTarget,
    authState: AuthUiState,
    socialState: SocialUiState,
    sendingToFriendId: String?,
    onDismiss: () -> Unit,
    onSelectFriend: (FriendSummary, String) -> Unit,
    onOpenFriendsTab: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var note by remember(target) { mutableStateOf("") }
    var filterQuery by remember(target) { mutableStateOf("") }

    val sortedFriends = remember(socialState.friends, filterQuery) {
        val needle = filterQuery.trim().removePrefix("@").lowercase()
        socialState.friends
            .filter { f -> needle.isEmpty() || f.username.lowercase().contains(needle) }
            .sortedWith(
                compareByDescending<FriendSummary> { it.lastMessageAtMs }
                    .thenBy { it.username.lowercase() }
            )
    }

    val latestChats = remember(sortedFriends) {
        sortedFriends.filter {
            it.conversationId != null || it.lastMessageAtMs > 0L || !it.lastMessagePreview.isNullOrBlank()
        }
    }
    val otherFriends = remember(sortedFriends) {
        sortedFriends.filter {
            it.conversationId == null && it.lastMessageAtMs <= 0L && it.lastMessagePreview.isNullOrBlank()
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (sendingToFriendId == null) onDismiss() },
        sheetState = sheetState,
        containerColor = palette.bgSecondary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 20.dp)
        ) {
            SongActionSheetHeader(
                title = target.displayTitle,
                subtitle = target.displaySubtitle,
                artworkPath = target.artworkPath,
                badgeText = when (target) {
                    is FriendShareTarget.JamInvite -> "Send Jam Invite to Friends"
                    else -> if (target.isPlaylist) "Share Playlist to Friends" else "Share Song to Friends"
                }
            )
            HorizontalDivider(color = palette.divider, modifier = Modifier.padding(vertical = 4.dp))

            when (authState) {
                AuthUiState.Loading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(28.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = palette.accent)
                    }
                }
                AuthUiState.SignedOut,
                is AuthUiState.AwaitingEmailConfirmation -> {
                    EmptyShareFriendsPrompt(
                        title = "Sign in to share with friends",
                        subtitle = "Sign in on the Friends tab to send songs and playlists directly in your friend chats.",
                        buttonLabel = "Open Friends & Sign In",
                        onAction = {
                            onDismiss()
                            onOpenFriendsTab()
                        }
                    )
                }
                is AuthUiState.SignedIn -> {
                    if (socialState.needsUsernameSetup) {
                        EmptyShareFriendsPrompt(
                            title = "Set your username first",
                            subtitle = "Pick a unique @username on the Friends tab so you can chat and share music.",
                            buttonLabel = "Go to Friends",
                            onAction = {
                                onDismiss()
                                onOpenFriendsTab()
                            }
                        )
                    } else if (socialState.friends.isEmpty()) {
                        if (socialState.isBusy) {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                color = palette.accent,
                                trackColor = palette.bgElevated
                            )
                        }
                        EmptyShareFriendsPrompt(
                            title = "No friend chats yet",
                            subtitle = "Add friends on the Friends tab to see your latest chats here and share songs or playlists.",
                            buttonLabel = "Find Friends",
                            onAction = {
                                onDismiss()
                                onOpenFriendsTab()
                            }
                        )
                    } else {
                        if (socialState.friends.size > 4) {
                            OutlinedTextField(
                                value = filterQuery,
                                onValueChange = { filterQuery = it },
                                placeholder = { Text("Filter friends by @username") },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Search, contentDescription = null, tint = palette.textSecondary)
                                },
                                trailingIcon = {
                                    if (filterQuery.isNotEmpty()) {
                                        IconButton(onClick = { filterQuery = "" }) {
                                            Icon(Icons.Rounded.Close, contentDescription = "Clear", tint = palette.textSecondary)
                                        }
                                    }
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = palette.accent,
                                    unfocusedBorderColor = palette.divider,
                                    focusedTextColor = palette.textPrimary,
                                    unfocusedTextColor = palette.textPrimary
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 6.dp)
                            )
                        }

                        OutlinedTextField(
                            value = note,
                            onValueChange = { note = it.take(300) },
                            placeholder = { Text("Add a note (optional)...") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = palette.accent,
                                unfocusedBorderColor = palette.divider,
                                focusedTextColor = palette.textPrimary,
                                unfocusedTextColor = palette.textPrimary
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 6.dp)
                        )

                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (sortedFriends.isEmpty()) {
                                item {
                                    Text(
                                        text = "No friends match \"$filterQuery\".",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = palette.textSecondary,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            } else {
                                if (latestChats.isNotEmpty()) {
                                    item(key = "header_latest_chats") {
                                        SectionHeaderRow(
                                            title = "Latest Chats",
                                            count = latestChats.size
                                        )
                                    }
                                    items(latestChats, key = { "chat_${it.friendUserId}" }) { friend ->
                                        ShareFriendChatRow(
                                            friend = friend,
                                            isSendingThis = sendingToFriendId == friend.friendUserId,
                                            enabled = sendingToFriendId == null,
                                            onSend = { onSelectFriend(friend, note) }
                                        )
                                    }
                                }
                                if (otherFriends.isNotEmpty()) {
                                    item(key = "header_other_friends") {
                                        SectionHeaderRow(
                                            title = if (latestChats.isNotEmpty()) "Other Friends" else "Friends",
                                            count = otherFriends.size
                                        )
                                    }
                                    items(otherFriends, key = { "friend_${it.friendUserId}" }) { friend ->
                                        ShareFriendChatRow(
                                            friend = friend,
                                            isSendingThis = sendingToFriendId == friend.friendUserId,
                                            enabled = sendingToFriendId == null,
                                            onSend = { onSelectFriend(friend, note) }
                                        )
                                    }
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
private fun SectionHeaderRow(title: String, count: Int) {
    val palette = LocalSpoopifyPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = palette.textSecondary
        )
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = palette.textMuted
        )
    }
}

@Composable
private fun ShareFriendChatRow(
    friend: FriendSummary,
    isSendingThis: Boolean,
    enabled: Boolean,
    onSend: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.bgElevated,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onSend)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(contentAlignment = Alignment.BottomEnd) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(palette.accent.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = friend.username.take(1).uppercase(),
                        color = palette.accent,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (friend.isOnline) {
                    Box(
                        modifier = Modifier
                            .size(11.dp)
                            .clip(CircleShape)
                            .background(palette.accent)
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "@${friend.username}",
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (friend.lastMessageAtMs > 0L) {
                        Text(
                            text = formatChatTimestamp(friend.lastMessageAtMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textMuted
                        )
                    }
                }
                val preview = friend.lastMessagePreview?.takeIf { it.isNotBlank() }
                    ?: if (friend.isOnline) "Online • Start chat" else "Tap to send in chat"
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(Modifier.width(10.dp))

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = palette.accent.copy(alpha = if (enabled || isSendingThis) 0.16f else 0.08f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (isSendingThis) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = palette.accent
                        )
                        Text(
                            text = "Sending",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.accent,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "Send to @${friend.username}",
                            tint = palette.accent,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "Send",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.accent,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyShareFriendsPrompt(
    title: String,
    subtitle: String,
    buttonLabel: String,
    onAction: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Rounded.ChatBubbleOutline,
            contentDescription = null,
            tint = palette.accent,
            modifier = Modifier.size(34.dp)
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = palette.textPrimary,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = palette.textSecondary
        )
        Spacer(Modifier.height(14.dp))
        Button(
            onClick = onAction,
            colors = ButtonDefaults.buttonColors(
                containerColor = palette.accent,
                contentColor = palette.onAccent
            ),
            shape = RoundedCornerShape(22.dp)
        ) {
            Icon(Icons.Rounded.People, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(buttonLabel, fontWeight = FontWeight.SemiBold)
        }
    }
}

private fun formatChatTimestamp(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    val diffSec = ((System.currentTimeMillis() - epochMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> "Just now"
        diffSec < 3600L -> "${diffSec / 60L}m"
        diffSec < 86400L -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMs))
        else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(epochMs))
    }
}
