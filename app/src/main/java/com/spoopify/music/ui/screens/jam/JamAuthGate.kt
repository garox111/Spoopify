package com.spoopify.music.ui.screens.jam

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.MarkEmailRead
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.spoopify.music.domain.model.AuthUiState
import com.spoopify.music.domain.model.UsernameValidator
import com.spoopify.music.ui.theme.LocalSpoopifyPalette

@Composable
fun JamAuthGate(
    authState: AuthUiState,
    isBusy: Boolean,
    errorMessage: String?,
    infoMessage: String?,
    pendingInviteCode: String? = null,
    onSignIn: (email: String, password: String) -> Unit,
    onSignUp: (email: String, password: String, username: String) -> Unit,
    onResendConfirmation: (email: String) -> Unit,
    onVerifyEmailInput: (email: String, codeOrUrl: String) -> Unit,
    onBackToSignIn: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var isCreateMode by rememberSaveable { mutableStateOf(false) }
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var usernameInput by rememberSaveable { mutableStateOf("") }
    var verifyInput by rememberSaveable { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    val normalizedUsername = UsernameValidator.normalize(usernameInput)
    val usernameError = if (isCreateMode && usernameInput.isNotEmpty()) UsernameValidator.validationError(normalizedUsername) else null

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = palette.accent,
        unfocusedBorderColor = palette.divider,
        focusedTextColor = palette.textPrimary,
        unfocusedTextColor = palette.textPrimary,
        focusedLabelColor = palette.accent,
        unfocusedLabelColor = palette.textSecondary,
        cursorColor = palette.accent
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(68.dp)
                .clip(CircleShape)
                .background(palette.accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Groups,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(36.dp)
            )
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = "Spoopify Jams",
            style = MaterialTheme.typography.headlineMedium,
            color = palette.textPrimary
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Listen together in real-time sync with shared queues, skip votes, and reactions.",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary
        )
        if (!pendingInviteCode.isNullOrBlank()) {
            Spacer(Modifier.height(12.dp))
            androidx.compose.material3.Surface(
                color = palette.accent.copy(alpha = 0.16f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Jam invite link ready for room $pendingInviteCode — sign in below to join automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.accent,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
        Spacer(Modifier.height(20.dp))

        if (authState is AuthUiState.AwaitingEmailConfirmation) {
            Card(
                colors = CardDefaults.cardColors(containerColor = palette.bgElevated),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.MarkEmailRead, contentDescription = null, tint = palette.accent)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Enter verification code",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary
                        )
                    }
                    Text(
                        "Enter the 6-digit verification code sent to ${authState.email}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                    OutlinedTextField(
                        value = verifyInput,
                        onValueChange = { verifyInput = it },
                        label = { Text("6-digit verification code") },
                        placeholder = { Text("123456") },
                        singleLine = true,
                        colors = fieldColors,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Text,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (!isBusy && verifyInput.isNotBlank()) {
                                    onVerifyEmailInput(authState.email, verifyInput)
                                }
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onVerifyEmailInput(authState.email, verifyInput) },
                            enabled = !isBusy && verifyInput.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent)
                        ) {
                            Text("Verify Code", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { onResendConfirmation(authState.email) },
                            enabled = !isBusy
                        ) {
                            Text("Resend Code", color = palette.textPrimary)
                        }
                        TextButton(onClick = {
                            isCreateMode = false
                            if (email.isBlank()) email = authState.email
                            onBackToSignIn()
                        }) {
                            Text("Sign In", color = palette.accent)
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = palette.bgSecondary),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text(
                    text = if (isCreateMode) "Create Spoopify Account" else "Sign In to Spoopify",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
                Spacer(Modifier.height(14.dp))

                if (isCreateMode) {
                    OutlinedTextField(
                        value = usernameInput,
                        onValueChange = { raw ->
                            usernameInput = raw.lowercase().replace(Regex("[^a-z0-9_]"), "").take(24)
                        },
                        label = { Text("Unique Username") },
                        prefix = { Text("@", color = palette.accent, fontWeight = FontWeight.Bold) },
                        supportingText = {
                            Text(
                                text = usernameError ?: "3–24 lowercase letters, numbers, or underscores",
                                color = if (usernameError != null) palette.danger else palette.textMuted
                            )
                        },
                        isError = usernameError != null,
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
                    )
                    Spacer(Modifier.height(10.dp))
                }

                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email,
                        imeAction = ImeAction.Next
                    )
                )
                Spacer(Modifier.height(10.dp))

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "Toggle password",
                                tint = palette.textSecondary
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (!isBusy) {
                                if (isCreateMode) {
                                    if (UsernameValidator.isValid(normalizedUsername)) {
                                        onSignUp(email, password, normalizedUsername)
                                    }
                                } else {
                                    onSignIn(email, password)
                                }
                            }
                        }
                    )
                )

                if (!errorMessage.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = errorMessage,
                        color = palette.danger,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                if (!infoMessage.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = infoMessage,
                        color = palette.accent,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Spacer(Modifier.height(16.dp))
                val canSubmit = !isBusy && email.isNotBlank() && password.isNotBlank() &&
                    (!isCreateMode || UsernameValidator.isValid(normalizedUsername))
                Button(
                    onClick = {
                        if (isCreateMode) onSignUp(email, password, normalizedUsername)
                        else onSignIn(email, password)
                    },
                    enabled = canSubmit,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent
                    ),
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = palette.onAccent
                        )
                    } else {
                        Text(
                            text = if (isCreateMode) "Create Account" else "Sign In",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isCreateMode) "Already have an account?" else "New to Jams?",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                    TextButton(onClick = { isCreateMode = !isCreateMode }) {
                        Text(
                            text = if (isCreateMode) "Sign In" else "Create Account",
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
fun UsernameSetupCard(
    email: String,
    isBusy: Boolean,
    errorMessage: String?,
    onClaimUsername: (String) -> Unit,
    onSignOut: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var usernameInput by rememberSaveable { mutableStateOf("") }
    val normalized = UsernameValidator.normalize(usernameInput)
    val err = if (usernameInput.isNotEmpty()) UsernameValidator.validationError(normalized) else null
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = palette.accent,
        unfocusedBorderColor = palette.divider,
        focusedTextColor = palette.textPrimary,
        unfocusedTextColor = palette.textPrimary,
        focusedLabelColor = palette.accent,
        unfocusedLabelColor = palette.textSecondary,
        cursorColor = palette.accent
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = palette.bgSecondary),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Choose Your Spoopify Username",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
                Text(
                    text = "Your unique username identifies you across Jams, Friend requests, and Chats ($email).",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
                OutlinedTextField(
                    value = usernameInput,
                    onValueChange = { raw ->
                        usernameInput = raw.lowercase().replace(Regex("[^a-z0-9_]"), "").take(24)
                    },
                    label = { Text("Username") },
                    prefix = { Text("@", color = palette.accent, fontWeight = FontWeight.Bold) },
                    supportingText = {
                        Text(
                            text = err ?: "3–24 lowercase letters, numbers, or underscores",
                            color = if (err != null) palette.danger else palette.textMuted
                        )
                    },
                    isError = err != null,
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                if (!errorMessage.isNullOrBlank()) {
                    Text(text = errorMessage, color = palette.danger, style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    onClick = { onClaimUsername(normalized) },
                    enabled = !isBusy && UsernameValidator.isValid(normalized),
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (isBusy) "Saving…" else "Save Username", fontWeight = FontWeight.Bold)
                }
                TextButton(onClick = onSignOut, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text("Sign Out", color = palette.danger)
                }
            }
        }
    }
}

@Composable
fun EditDisplayNameDialog(
    currentName: String,
    email: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onSignOut: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var name by remember { mutableStateOf(UsernameValidator.normalize(currentName)) }
    val valid = UsernameValidator.isValid(name)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.bgElevated,
        title = { Text("Spoopify Profile", color = palette.textPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(email, style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)
                OutlinedTextField(
                    value = name,
                    onValueChange = { raw ->
                        name = raw.lowercase().replace(Regex("[^a-z0-9_]"), "").take(24)
                    },
                    label = { Text("Username") },
                    prefix = { Text("@", color = palette.accent, fontWeight = FontWeight.Bold) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(name)
                    onDismiss()
                },
                enabled = valid,
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent)
            ) {
                Text("Save", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    onSignOut()
                    onDismiss()
                }) {
                    Text("Sign Out", color = palette.danger)
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = palette.textSecondary)
                }
            }
        }
    )
}
