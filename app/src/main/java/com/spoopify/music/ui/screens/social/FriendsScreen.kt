package com.spoopify.music.ui.screens.social

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import com.spoopify.music.domain.model.AuthUiState
import com.spoopify.music.domain.model.FriendRequestItem
import com.spoopify.music.domain.model.FriendSummary
import com.spoopify.music.domain.model.SocialUiState
import com.spoopify.music.domain.model.UsernameSearchResult
import com.spoopify.music.domain.model.UsernameValidator
import com.spoopify.music.sharing.SpoopifyDeepLink
import com.spoopify.music.sharing.SpoopifyLinkCodec
import com.spoopify.music.ui.screens.jam.EditDisplayNameDialog
import com.spoopify.music.ui.screens.jam.JamAuthGate
import com.spoopify.music.ui.screens.jam.UsernameSetupCard
import com.spoopify.music.ui.theme.LocalSpoopifyPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun FriendsScreen(
    authState: AuthUiState,
    socialState: SocialUiState,
    authIsBusy: Boolean = false,
    authErrorMessage: String? = null,
    authInfoMessage: String? = null,
    onSignIn: (String, String) -> Unit,
    onSignUp: (String, String, String) -> Unit,
    onResendConfirmation: (String) -> Unit,
    onVerifyEmailInput: (String, String) -> Unit,
    onBackToSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onClaimUsername: (String) -> Unit,
    onSearchUsers: (String) -> Unit,
    onSendFriendRequest: (String) -> Unit,
    onRespondFriendRequest: (String, Boolean) -> Unit,
    onCancelFriendRequest: (String) -> Unit,
    onRemoveFriend: (FriendSummary) -> Unit,
    onOpenChat: (FriendSummary) -> Unit,
    onCloseChat: () -> Unit,
    onSendDirectMessage: (String) -> Unit,
    onSendDirectImage: (Uri, String) -> Unit = { _, _ -> },
    onOpenSharedLink: (String) -> Unit = {},
    onRefresh: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current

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
                isBusy = authIsBusy || socialState.isBusy,
                errorMessage = authErrorMessage ?: socialState.errorMessage,
                infoMessage = authInfoMessage ?: socialState.infoMessage,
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
    val resolvedUsername = socialState.myUsername ?: signedInUser.resolvedUsernameOrNull
    if (resolvedUsername.isNullOrBlank() || socialState.needsUsernameSetup) {
        UsernameSetupCard(
            email = signedInUser.email,
            isBusy = socialState.isBusy,
            errorMessage = socialState.errorMessage,
            onClaimUsername = onClaimUsername,
            onSignOut = onSignOut
        )
        return
    }

    val activeFriend = socialState.activeChatFriend
    if (activeFriend != null && socialState.activeConversationId != null) {
        BackHandler(onBack = onCloseChat)
        DirectChatThreadScreen(
            myUserId = signedInUser.id,
            friend = activeFriend,
            socialState = socialState,
            onBack = onCloseChat,
            onSendMessage = onSendDirectMessage,
            onSendImageMessage = onSendDirectImage,
            onOpenSharedLink = onOpenSharedLink
        )
        return
    }

    var pendingUnfriend by remember { mutableStateOf<FriendSummary?>(null) }
    var showAccountDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bgMain),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Friends",
                        style = MaterialTheme.typography.headlineLarge,
                        color = palette.textPrimary
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showAccountDialog = true }
                            .padding(vertical = 2.dp, horizontal = 2.dp)
                    ) {
                        Text(
                            text = "@$resolvedUsername",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.accent,
                            fontWeight = FontWeight.SemiBold
                        )
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "Account & username",
                            tint = palette.accent,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onRefresh, enabled = !socialState.isBusy) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh friends", tint = palette.textSecondary)
                    }
                    IconButton(onClick = { showAccountDialog = true }) {
                        Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = "Account & sign out", tint = palette.danger)
                    }
                }
            }
        }

        if (socialState.isBusy) {
            item {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = palette.accent,
                    trackColor = palette.bgElevated
                )
            }
        }

        // Find users strictly by unique username
        item {
            OutlinedTextField(
                value = socialState.searchQuery,
                onValueChange = onSearchUsers,
                leadingIcon = {
                    Icon(Icons.Rounded.Search, contentDescription = null, tint = palette.textSecondary)
                },
                trailingIcon = {
                    if (socialState.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchUsers("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search", tint = palette.textSecondary)
                        }
                    }
                },
                placeholder = { Text("Search users by @username") },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = palette.accent,
                    unfocusedBorderColor = palette.border,
                    focusedTextColor = palette.textPrimary,
                    unfocusedTextColor = palette.textPrimary
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (socialState.searchQuery.trim().removePrefix("@").length >= 2) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Search Results",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary
                    )
                    if (socialState.isSearching) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = palette.accent)
                    }
                }
            }
            if (!socialState.isSearching && socialState.searchResults.isEmpty()) {
                item {
                    Text(
                        text = "No matching users found.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                }
            } else {
                items(socialState.searchResults, key = { it.userId }) { user ->
                    val matchingIncoming = socialState.incomingRequests.firstOrNull { it.counterpartyUserId == user.userId }
                    UsernameSearchResultRow(
                        user = user,
                        onAdd = { onSendFriendRequest(user.username) },
                        onAcceptIncoming = matchingIncoming?.let { req ->
                            { onRespondFriendRequest(req.id, true) }
                        }
                    )
                }
            }
        }

        if (socialState.incomingRequests.isNotEmpty()) {
            item {
                Text(
                    text = "Incoming Requests (${socialState.incomingRequests.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary
                )
            }
            items(socialState.incomingRequests, key = { it.id }) { req ->
                IncomingRequestRow(
                    request = req,
                    isBusy = socialState.isBusy,
                    onAccept = { onRespondFriendRequest(req.id, true) },
                    onDecline = { onRespondFriendRequest(req.id, false) }
                )
            }
        }

        if (socialState.outgoingRequests.isNotEmpty()) {
            item {
                Text(
                    text = "Sent Requests (${socialState.outgoingRequests.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary
                )
            }
            items(socialState.outgoingRequests, key = { it.id }) { req ->
                OutgoingRequestRow(
                    request = req,
                    isBusy = socialState.isBusy,
                    onCancel = { onCancelFriendRequest(req.id) }
                )
            }
        }

        item {
            Text(
                text = "Your Friends (${socialState.friends.size})",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary
            )
        }

        if (socialState.friends.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = palette.bgSecondary),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.People,
                            contentDescription = null,
                            tint = palette.textMuted,
                            modifier = Modifier.size(38.dp)
                        )
                        Text(
                            text = "No friends yet",
                            style = MaterialTheme.typography.titleSmall,
                            color = palette.textPrimary
                        )
                        Text(
                            text = "Search by username above to send a friend request and start messaging.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary
                        )
                    }
                }
            }
        } else {
            items(socialState.friends, key = { it.friendUserId }) { friend ->
                FriendListRow(
                    friend = friend,
                    onOpenChat = { onOpenChat(friend) },
                    onRequestRemove = { pendingUnfriend = friend }
                )
            }
        }

        item { Spacer(Modifier.height(28.dp)) }
    }

    pendingUnfriend?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingUnfriend = null },
            containerColor = palette.bgElevated,
            title = { Text("Remove @${target.username}?", color = palette.textPrimary) },
            text = {
                Text(
                    "You can still send a new friend request later by searching their username.",
                    color = palette.textSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRemoveFriend(target)
                        pendingUnfriend = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.danger, contentColor = palette.onDanger)
                ) {
                    Text("Remove", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingUnfriend = null }) {
                    Text("Cancel", color = palette.textSecondary)
                }
            }
        )
    }

    if (showAccountDialog) {
        EditDisplayNameDialog(
            currentName = resolvedUsername,
            email = signedInUser.email,
            onDismiss = { showAccountDialog = false },
            onSave = { newUsername -> onClaimUsername(newUsername) },
            onSignOut = onSignOut
        )
    }
}

@Composable
private fun UsernameSearchResultRow(
    user: UsernameSearchResult,
    onAdd: () -> Unit,
    onAcceptIncoming: (() -> Unit)?
) {
    val palette = LocalSpoopifyPalette.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.bgSecondary,
        border = BorderStroke(1.dp, palette.border)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(palette.accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = user.username.take(1).uppercase(),
                    color = palette.accent,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "@${user.username}",
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (user.isOnline) "Online now" else formatLastSeen(user.lastSeenAtMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (user.isOnline) palette.accent else palette.textMuted
                )
            }
            when {
                user.isFriend -> {
                    Surface(shape = RoundedCornerShape(16.dp), color = palette.accentSubtle) {
                        Text(
                            text = "Friends",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.accent,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
                user.incomingPending && onAcceptIncoming != null -> {
                    Button(
                        onClick = onAcceptIncoming,
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Accept", fontWeight = FontWeight.Bold)
                    }
                }
                user.outgoingPending -> {
                    Surface(shape = RoundedCornerShape(16.dp), color = palette.bgElevated) {
                        Text(
                            text = "Pending",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textSecondary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
                else -> {
                    Button(
                        onClick = onAdd,
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Rounded.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun IncomingRequestRow(
    request: FriendRequestItem,
    isBusy: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.bgElevated,
        border = BorderStroke(1.dp, palette.border)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.Person, contentDescription = null, tint = palette.accent)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "@${request.counterpartyUsername}",
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.textPrimary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Wants to be friends",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary
                )
            }
            IconButton(onClick = onAccept, enabled = !isBusy) {
                Icon(Icons.Rounded.Check, contentDescription = "Accept", tint = palette.accent)
            }
            IconButton(onClick = onDecline, enabled = !isBusy) {
                Icon(Icons.Rounded.Close, contentDescription = "Decline", tint = palette.danger)
            }
        }
    }
}

@Composable
private fun OutgoingRequestRow(
    request: FriendRequestItem,
    isBusy: Boolean,
    onCancel: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.bgSecondary
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "@${request.counterpartyUsername}",
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.textPrimary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Request sent · awaiting confirmation",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textMuted
                )
            }
            OutlinedButton(
                onClick = onCancel,
                enabled = !isBusy,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Text("Cancel", color = palette.textSecondary)
            }
        }
    }
}

@Composable
private fun FriendListRow(
    friend: FriendSummary,
    onOpenChat: () -> Unit,
    onRequestRemove: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var menuOpen by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.bgSecondary,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenChat)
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
                        .size(44.dp)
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
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(if (friend.isOnline) palette.accent else palette.textMuted)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "@${friend.username}",
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (friend.unreadCount > 0) {
                        Surface(
                            shape = CircleShape,
                            color = palette.accent
                        ) {
                            Text(
                                text = friend.unreadCount.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.onAccent,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
                val listening = friend.listeningStatusText
                if (listening != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = listening,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.accent,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                val sub = when {
                    !friend.lastMessagePreview.isNullOrBlank() -> friend.lastMessagePreview
                    listening != null -> null
                    friend.isOnline -> "Online"
                    else -> formatLastSeen(friend.lastSeenAtMs)
                }
                if (sub != null) {
                    Text(
                        text = sub,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (friend.unreadCount > 0) palette.textPrimary else palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            IconButton(onClick = onOpenChat) {
                Icon(Icons.Rounded.ChatBubbleOutline, contentDescription = "Message @${friend.username}", tint = palette.accent)
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "Friend options", tint = palette.textSecondary)
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                    modifier = Modifier.background(palette.bgElevated)
                ) {
                    DropdownMenuItem(
                        text = { Text("Open Chat", color = palette.textPrimary) },
                        onClick = {
                            menuOpen = false
                            onOpenChat()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Remove Friend", color = palette.danger) },
                        onClick = {
                            menuOpen = false
                            onRequestRemove()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun DirectChatThreadScreen(
    myUserId: String,
    friend: FriendSummary,
    socialState: SocialUiState,
    onBack: () -> Unit,
    onSendMessage: (String) -> Unit,
    onSendImageMessage: (Uri, String) -> Unit = { _, _ -> },
    onOpenSharedLink: (String) -> Unit = {}
) {
    val palette = LocalSpoopifyPalette.current
    var draft by remember { mutableStateOf("") }
    var stagedImageUri by remember { mutableStateOf<Uri?>(null) }
    var previewImageUrl by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()

    val pickImageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            stagedImageUri = uri
        }
    }

    fun submitCurrentMessage() {
        val picked = stagedImageUri
        if (picked != null) {
            if (socialState.isSendingMessage) return
            onSendImageMessage(picked, draft)
            stagedImageUri = null
            draft = ""
        } else if (draft.isNotBlank()) {
            onSendMessage(draft)
            draft = ""
        }
    }

    LaunchedEffect(socialState.activeMessages.size) {
        if (socialState.activeMessages.isNotEmpty()) {
            listState.animateScrollToItem(socialState.activeMessages.lastIndex)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bgMain)
    ) {
        // Header
        Surface(color = palette.bgSecondary) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = palette.textPrimary)
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(palette.accent.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = friend.username.take(1).uppercase(),
                        color = palette.accent,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "@${friend.username}",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    val chatListening = friend.listeningStatusText
                    if (chatListening != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MusicNote,
                                contentDescription = null,
                                tint = palette.accent,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = chatListening,
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.accent,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        Text(
                            text = if (friend.isOnline) "Online" else formatLastSeen(friend.lastSeenAtMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (friend.isOnline) palette.accent else palette.textMuted
                        )
                    }
                }
            }
        }

        if (socialState.isLoadingMessages) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = palette.accent,
                trackColor = palette.bgElevated
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!socialState.isLoadingMessages && socialState.activeMessages.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Start a conversation with @${friend.username}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary
                        )
                    }
                }
            } else {
                items(socialState.activeMessages, key = { it.id }) { msg ->
                    val isMine = msg.senderId == myUserId
                    val deepLink = remember(msg.body) { SpoopifyLinkCodec.parseDeepLink(msg.body) }
                    val displayText = remember(msg.body, deepLink) {
                        if (deepLink is SpoopifyDeepLink.SharedSong ||
                            deepLink is SpoopifyDeepLink.SharedPlaylist ||
                            deepLink is SpoopifyDeepLink.JamInvite
                        ) {
                            msg.body.lines()
                                .filterNot { line -> SpoopifyLinkCodec.parseDeepLink(line) != null }
                                .joinToString("\n")
                                .trim()
                        } else {
                            msg.body
                        }
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = if (isMine) Alignment.End else Alignment.Start
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = if (isMine) palette.accent else palette.bgElevated,
                            modifier = Modifier.widthIn(max = 290.dp)
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp)) {
                                if (!msg.imageUrl.isNullOrBlank()) {
                                    AsyncImage(
                                        model = msg.imageUrl,
                                        contentDescription = "Shared photo",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 120.dp, max = 240.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable { previewImageUrl = msg.imageUrl }
                                    )
                                    if (displayText.isNotEmpty()) {
                                        Spacer(Modifier.height(8.dp))
                                    }
                                }
                                if (displayText.isNotEmpty()) {
                                    Text(
                                        text = displayText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (isMine) palette.onAccent else palette.textPrimary
                                    )
                                }
                                if (deepLink is SpoopifyDeepLink.SharedSong ||
                                    deepLink is SpoopifyDeepLink.SharedPlaylist ||
                                    deepLink is SpoopifyDeepLink.JamInvite
                                ) {
                                    Spacer(Modifier.height(if (displayText.isNotEmpty()) 8.dp else 2.dp))
                                    val (badgeIcon, badgeLabel) = when (deepLink) {
                                        is SpoopifyDeepLink.SharedSong -> Icons.Rounded.MusicNote to "Open Shared Song"
                                        is SpoopifyDeepLink.SharedPlaylist -> Icons.AutoMirrored.Rounded.QueueMusic to "Open Shared Playlist"
                                        is SpoopifyDeepLink.JamInvite -> Icons.Rounded.Groups to "Open Jam Invite"
                                        else -> Icons.Rounded.MusicNote to "Open in Spoopify"
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (isMine) palette.onAccent.copy(alpha = 0.16f) else palette.accent.copy(alpha = 0.16f),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { onOpenSharedLink(msg.body) }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = badgeIcon,
                                                contentDescription = null,
                                                tint = if (isMine) palette.onAccent else palette.accent,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Text(
                                                text = badgeLabel,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (isMine) palette.onAccent else palette.accent
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = if (msg.id.startsWith("local_")) "Sending…" else formatMessageTime(msg.createdAtMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isMine) palette.onAccent.copy(alpha = 0.72f) else palette.textMuted
                                )
                            }
                        }
                    }
                }
            }
        }

        Surface(color = palette.bgSecondary) {
            Column(modifier = Modifier.fillMaxWidth()) {
                stagedImageUri?.let { uri ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AsyncImage(
                            model = uri,
                            contentDescription = "Selected photo",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(54.dp)
                                .clip(RoundedCornerShape(10.dp))
                        )
                        Text(
                            text = "Photo ready to send",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { stagedImageUri = null }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Remove photo", tint = palette.textSecondary)
                        }
                    }
                }
                val canSend = draft.isNotBlank() || (stagedImageUri != null && !socialState.isSendingMessage)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconButton(
                        onClick = {
                            pickImageLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        enabled = !socialState.isSendingMessage
                    ) {
                        if (socialState.isSendingMessage) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.accent)
                        } else {
                            Icon(
                                Icons.Rounded.AddPhotoAlternate,
                                contentDescription = "Attach photo",
                                tint = palette.accent
                            )
                        }
                    }
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it.take(1000) },
                        placeholder = {
                            Text(if (stagedImageUri != null) "Add caption…" else "Message @${friend.username}…")
                        },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = palette.accent,
                            unfocusedBorderColor = palette.divider,
                            focusedTextColor = palette.textPrimary,
                            unfocusedTextColor = palette.textPrimary
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { submitCurrentMessage() }),
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { submitCurrentMessage() },
                        enabled = canSend
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "Send",
                            tint = if (canSend) palette.accent else palette.textMuted
                        )
                    }
                }
            }
        }
    }

    previewImageUrl?.let { url ->
        Dialog(onDismissRequest = { previewImageUrl = null }) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color.Black,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { previewImageUrl = null }
            ) {
                AsyncImage(
                    model = url,
                    contentDescription = "Full photo",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp)
                )
            }
        }
    }
}

private fun formatMessageTime(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMs))
}

private fun formatLastSeen(lastSeenMs: Long): String {
    if (lastSeenMs <= 0L) return "Offline"
    val diffSec = ((System.currentTimeMillis() - lastSeenMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 120L -> "Active recently"
        diffSec < 3600L -> "Seen ${diffSec / 60L}m ago"
        diffSec < 86400L -> "Seen ${diffSec / 3600L}h ago"
        else -> "Seen ${SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(lastSeenMs))}"
    }
}
