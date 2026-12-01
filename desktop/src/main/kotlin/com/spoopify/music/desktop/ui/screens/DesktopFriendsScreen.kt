package com.spoopify.music.desktop.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.spoopify.music.desktop.social.DesktopNotificationManager
import com.spoopify.music.desktop.ui.components.DesktopAsyncImage
import com.spoopify.music.desktop.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.domain.model.AuthUiState
import com.spoopify.music.domain.model.FriendRequestDirection
import com.spoopify.music.domain.model.FriendSummary
import com.spoopify.music.domain.model.SocialUiState
import com.spoopify.music.domain.model.UsernameValidator
import com.spoopify.music.sharing.SpoopifyDeepLink
import com.spoopify.music.sharing.SpoopifyLinkCodec
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DesktopFriendsScreen(
    authState: AuthUiState,
    socialState: SocialUiState,
    authIsBusy: Boolean = false,
    authErrorMessage: String? = null,
    authInfoMessage: String? = null,
    onSignIn: (String, String) -> Unit,
    onSignUp: (String, String, String) -> Unit,
    onResendConfirmation: (String) -> Unit,
    onVerifyEmail: (String, String) -> Unit,
    onCancelConfirmation: () -> Unit,
    onClaimUsername: (String) -> Unit,
    onRefresh: () -> Unit,
    onSearchUsers: (String) -> Unit,
    onSendFriendRequest: (String) -> Unit,
    onRespondRequest: (String, Boolean) -> Unit,
    onCancelRequest: (String) -> Unit,
    onRemoveFriend: (FriendSummary) -> Unit,
    onOpenChat: (FriendSummary) -> Unit,
    onCloseChat: () -> Unit,
    onSendMessage: (String) -> Unit,
    onSendImageFile: (File, String) -> Unit,
    onOpenDeepLink: (String) -> Unit,
    onClearNotices: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current

    if (authState !is AuthUiState.SignedIn) {
        DesktopAuthGateCard(
            title = "Sign In to Spoopify Friends",
            subtitle = "Use the exact same Spoopify account as Android for Friends, DMs, listening status, and cross-platform Jams.",
            authState = authState,
            isBusy = authIsBusy || socialState.isBusy,
            errorMessage = authErrorMessage ?: socialState.errorMessage,
            infoMessage = authInfoMessage ?: socialState.infoMessage,
            onSignIn = onSignIn,
            onSignUp = onSignUp,
            onResendConfirmation = onResendConfirmation,
            onVerifyEmail = onVerifyEmail,
            onCancelConfirmation = onCancelConfirmation
        )
        return
    }

    if (socialState.needsUsernameSetup || socialState.myUsername.isNullOrBlank()) {
        UsernameSetupGateCard(
            isBusy = socialState.isBusy,
            errorMessage = socialState.errorMessage,
            onClaim = onClaimUsername
        )
        return
    }

    var leftTab by remember { mutableStateOf(0) }
    var searchInput by remember { mutableStateOf("") }
    var lightboxUrl by remember { mutableStateOf<String?>(null) }

    Row(modifier = Modifier.fillMaxSize().background(palette.bgMain)) {
        // Left Rail: Friends, Requests, Find People
        Column(
            modifier = Modifier
                .width(360.dp)
                .fillMaxHeight()
                .background(palette.bgSecondary)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Friends & Chat", style = MaterialTheme.typography.headlineMedium, color = palette.textPrimary)
                    Text("@${socialState.myUsername}", style = MaterialTheme.typography.labelMedium, color = palette.accentBright)
                }
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, "Refresh", tint = palette.textPrimary)
                }
            }

            if (socialState.errorMessage != null || socialState.infoMessage != null) {
                Surface(
                    color = if (socialState.errorMessage != null) palette.danger.copy(alpha = 0.16f) else palette.accentSubtle,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            socialState.errorMessage ?: socialState.infoMessage.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (socialState.errorMessage != null) palette.danger else palette.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = onClearNotices, modifier = Modifier.size(24.dp)) {
                            Icon(Icons.Default.Close, null, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            val reqCount = socialState.incomingRequests.size
            TabRow(selectedTabIndex = leftTab, containerColor = palette.bgSecondary, contentColor = palette.accentBright) {
                Tab(selected = leftTab == 0, onClick = { leftTab = 0 }, text = { Text("Friends (${socialState.friends.size})") })
                Tab(selected = leftTab == 1, onClick = { leftTab = 1 }, text = { Text(if (reqCount > 0) "Requests ($reqCount)" else "Requests") })
                Tab(selected = leftTab == 2, onClick = { leftTab = 2 }, text = { Text("Add") })
            }

            when (leftTab) {
                0 -> {
                    if (socialState.friends.isEmpty()) {
                        Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("No friends yet", color = palette.textSecondary)
                                Button(onClick = { leftTab = 2 }) {
                                    Icon(Icons.Default.PersonAdd, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Find Users")
                                }
                            }
                        }
                    } else {
                        LazyColumn(contentPadding = PaddingValues(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(socialState.friends, key = { it.friendUserId }) { friend ->
                                val selected = socialState.activeChatFriend?.friendUserId == friend.friendUserId
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) palette.accentSubtle else palette.bgElevated,
                                    border = if (selected) BorderStroke(1.dp, palette.accent) else null,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onOpenChat(friend) }
                                        .pointerHoverIcon(PointerIcon.Hand)
                                ) {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            Modifier
                                                .size(10.dp)
                                                .clip(CircleShape)
                                                .background(if (friend.isOnline) palette.success else palette.textMuted)
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text("@${friend.username}", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                                            val sub = friend.listeningStatusText ?: friend.lastMessagePreview ?: if (friend.isOnline) "Online" else "Offline"
                                            Text(
                                                sub,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (friend.listeningStatusText != null) palette.accentBright else palette.textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (friend.unreadCount > 0) {
                                            Box(
                                                modifier = Modifier.clip(CircleShape).background(palette.accent).padding(horizontal = 7.dp, vertical = 2.dp)
                                            ) {
                                                Text(friend.unreadCount.toString(), style = MaterialTheme.typography.labelSmall, color = palette.onAccent, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                1 -> {
                    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            Text("Incoming (${socialState.incomingRequests.size})", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                        }
                        items(socialState.incomingRequests, key = { it.id }) { req ->
                            Surface(shape = RoundedCornerShape(10.dp), color = palette.bgElevated) {
                                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("@${req.counterpartyUsername}", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary, modifier = Modifier.weight(1f))
                                    IconButton(onClick = { onRespondRequest(req.id, true) }) { Icon(Icons.Default.Check, "Accept", tint = palette.success) }
                                    IconButton(onClick = { onRespondRequest(req.id, false) }) { Icon(Icons.Default.Close, "Decline", tint = palette.danger) }
                                }
                            }
                        }
                        item {
                            Spacer(Modifier.height(6.dp))
                            Text("Sent (${socialState.outgoingRequests.size})", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                        }
                        items(socialState.outgoingRequests, key = { it.id }) { req ->
                            Surface(shape = RoundedCornerShape(10.dp), color = palette.bgElevated) {
                                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("@${req.counterpartyUsername}", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary, modifier = Modifier.weight(1f))
                                    TextButton(onClick = { onCancelRequest(req.id) }) { Text("Cancel") }
                                }
                            }
                        }
                    }
                }

                2 -> {
                    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = searchInput,
                            onValueChange = {
                                searchInput = it
                                onSearchUsers(it)
                            },
                            placeholder = { Text("Search @username...") },
                            leadingIcon = { Icon(Icons.Default.Search, null) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (socialState.isSearching) {
                            LinearIndicatorBar()
                        }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(socialState.searchResults, key = { it.userId }) { u ->
                                Surface(shape = RoundedCornerShape(10.dp), color = palette.bgElevated) {
                                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text("@${u.username}", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary, modifier = Modifier.weight(1f))
                                        when {
                                            u.isFriend -> Text("Friend", color = palette.success, style = MaterialTheme.typography.labelMedium)
                                            u.outgoingPending -> Text("Pending", color = palette.textMuted, style = MaterialTheme.typography.labelMedium)
                                            else -> Button(onClick = { onSendFriendRequest(u.username) }) { Text("Add") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Box(Modifier.width(1.dp).fillMaxHeight().background(palette.divider))

        // Right Pane: Direct Message Thread
        val activeFriend = socialState.activeChatFriend
        if (activeFriend == null) {
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Select a friend to start chatting", style = MaterialTheme.typography.headlineMedium, color = palette.textPrimary)
                    Text("Messages, shared songs, shared playlists, Jam invites, and photos sync in real time with Spoopify Android.", color = palette.textSecondary)
                }
            }
        } else {
            DirectChatPane(
                friend = activeFriend,
                socialState = socialState,
                myUserId = authState.session.user.id,
                onCloseChat = onCloseChat,
                onRemoveFriend = { onRemoveFriend(activeFriend) },
                onSendMessage = onSendMessage,
                onSendImageFile = onSendImageFile,
                onOpenDeepLink = onOpenDeepLink,
                onOpenLightbox = { lightboxUrl = it },
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
        }
    }

    if (lightboxUrl != null) {
        Dialog(onDismissRequest = { lightboxUrl = null }) {
            Surface(shape = RoundedCornerShape(12.dp), color = palette.bgMain) {
                Box(Modifier.padding(12.dp)) {
                    DesktopAsyncImage(
                        urlOrPath = lightboxUrl,
                        contentDescription = "Full image",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.widthIn(max = 720.dp).heightIn(max = 560.dp)
                    )
                    IconButton(onClick = { lightboxUrl = null }, modifier = Modifier.align(Alignment.TopEnd)) {
                        Icon(Icons.Default.Close, "Close", tint = palette.textPrimary)
                    }
                }
            }
        }
    }
}

@Composable
private fun DirectChatPane(
    friend: FriendSummary,
    socialState: SocialUiState,
    myUserId: String,
    onCloseChat: () -> Unit,
    onRemoveFriend: () -> Unit,
    onSendMessage: (String) -> Unit,
    onSendImageFile: (File, String) -> Unit,
    onOpenDeepLink: (String) -> Unit,
    onOpenLightbox: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalSpoopifyPalette.current
    var draft by remember(friend.friendUserId) { mutableStateOf("") }
    var confirmRemove by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val timeFmt = remember { SimpleDateFormat("h:mm a", Locale.US) }

    LaunchedEffect(socialState.activeMessages.size) {
        if (socialState.activeMessages.isNotEmpty()) {
            listState.animateScrollToItem(socialState.activeMessages.lastIndex)
        }
    }

    Column(modifier = modifier.background(palette.bgMain)) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth().background(palette.bgSecondary).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onCloseChat) { Icon(Icons.Default.ArrowBack, "Close chat", tint = palette.textPrimary) }
            Box(Modifier.size(10.dp).clip(CircleShape).background(if (friend.isOnline) palette.success else palette.textMuted))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("@${friend.username}", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                Text(
                    friend.listeningStatusText ?: if (friend.isOnline) "Online" else "Offline",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (friend.listeningStatusText != null) palette.accentBright else palette.textSecondary
                )
            }
            TextButton(onClick = { confirmRemove = true }) {
                Text("Remove Friend", color = palette.danger)
            }
        }
        Divider(color = palette.divider)

        // Messages
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(socialState.activeMessages, key = { it.id }) { msg ->
                val isMine = msg.senderId == myUserId
                val linkPairs = remember(msg.body) {
                    val regex = Regex("""(?:https?://|spoopify://)\S+""", RegexOption.IGNORE_CASE)
                    regex.findAll(msg.body).mapNotNull { m ->
                        val cleanUrl = m.value.trimEnd('.', ',', ')', ']')
                        SpoopifyLinkCodec.parseDeepLink(cleanUrl)?.let { parsed -> cleanUrl to parsed }
                    }.toList()
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = if (isMine) Alignment.End else Alignment.Start
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (isMine) palette.accent else palette.bgElevated,
                        modifier = Modifier.widthIn(max = 460.dp)
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (!msg.imageUrl.isNullOrBlank()) {
                                DesktopAsyncImage(
                                    urlOrPath = msg.imageUrl,
                                    contentDescription = "Chat photo",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .widthIn(max = 280.dp)
                                        .heightIn(max = 220.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { onOpenLightbox(msg.imageUrl!!) }
                                )
                            }
                            if (msg.body.isNotBlank()) {
                                Text(
                                    msg.body,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = if (isMine) palette.onAccent else palette.textPrimary
                                )
                            }
                            linkPairs.forEach { (rawLink, dl) ->
                                val cardLabel = when (dl) {
                                    is SpoopifyDeepLink.JamInvite -> "Join Jam Room (${dl.roomCode})"
                                    is SpoopifyDeepLink.SharedSong -> "Open Shared Song"
                                    is SpoopifyDeepLink.SharedPlaylist -> "Open Shared Playlist"
                                    is SpoopifyDeepLink.AuthCallback -> "Auth Link"
                                }
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (isMine) palette.bgMain.copy(alpha = 0.25f) else palette.accentSubtle,
                                    modifier = Modifier.clickable { onOpenDeepLink(rawLink) }.pointerHoverIcon(PointerIcon.Hand)
                                ) {
                                    Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Link, null, modifier = Modifier.size(16.dp), tint = if (isMine) palette.onAccent else palette.accentBright)
                                        Spacer(Modifier.width(6.dp))
                                        Text(cardLabel, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = if (isMine) palette.onAccent else palette.accentBright)
                                    }
                                }
                            }
                            Text(
                                if (msg.id.startsWith("local_")) "Sending..." else timeFmt.format(Date(msg.createdAtMs)),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isMine) palette.onAccent.copy(alpha = 0.72f) else palette.textMuted
                            )
                        }
                    }
                }
            }
        }

        Divider(color = palette.divider)
        Row(
            modifier = Modifier.fillMaxWidth().background(palette.bgSecondary).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IconButton(onClick = {
                DesktopNotificationManager.pickImageFile()?.let { file ->
                    onSendImageFile(file, draft.trim())
                    draft = ""
                }
            }) {
                Icon(Icons.Default.AddPhotoAlternate, "Send photo", tint = palette.accentBright)
            }
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                placeholder = { Text("Message @${friend.username}...") },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown && (ev.key == Key.Enter || ev.key == Key.NumPadEnter) && draft.isNotBlank()) {
                            onSendMessage(draft.trim())
                            draft = ""
                            true
                        } else false
                    }
            )
            Button(
                enabled = draft.isNotBlank(),
                onClick = { onSendMessage(draft.trim()); draft = "" }
            ) {
                Icon(Icons.Default.Send, "Send", modifier = Modifier.size(18.dp))
            }
        }
    }

    if (confirmRemove) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove @${friend.username}?") },
            text = { Text("You will stop sharing live listening status and need to send a new request to chat again.") },
            confirmButton = { Button(onClick = { confirmRemove = false; onRemoveFriend() }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun UsernameSetupGateCard(
    isBusy: Boolean,
    errorMessage: String?,
    onClaim: (String) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var username by remember { mutableStateOf("") }
    Box(Modifier.fillMaxSize().background(palette.bgMain), contentAlignment = Alignment.Center) {
        Surface(shape = RoundedCornerShape(16.dp), color = palette.bgElevated, border = BorderStroke(1.dp, palette.border), modifier = Modifier.widthIn(min = 380.dp, max = 460.dp)) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Choose Your @username", style = MaterialTheme.typography.headlineMedium, color = palette.textPrimary)
                Text("This unique username is shared across Spoopify Android & Desktop.", color = palette.textSecondary)
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it.lowercase().filter { ch -> ch.isLetterOrDigit() || ch == '_' } },
                    label = { Text("Username (3-24 chars)") },
                    prefix = { Text("@") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                UsernameValidator.validationError(username)?.takeIf { username.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.labelMedium, color = palette.warning)
                }
                errorMessage?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = palette.danger) }
                Button(
                    enabled = !isBusy && UsernameValidator.isValid(username),
                    onClick = { onClaim(username) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isBusy) CircularProgressIndicator(Modifier.size(18.dp), color = palette.onAccent) else Text("Claim @username")
                }
            }
        }
    }
}

@Composable
private fun LinearIndicatorBar() {
    androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
}
