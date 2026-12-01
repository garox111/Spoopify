package com.spoopify.music.data.supabase

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.spoopify.music.data.prefs.SupabaseSessionStore
import com.spoopify.music.domain.model.AuthUiState
import com.spoopify.music.domain.model.SupabaseSession
import com.spoopify.music.domain.model.SupabaseUser
import com.spoopify.music.domain.model.UsernameValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

sealed interface SignUpOutcome {
    data class SignedIn(val session: SupabaseSession) : SignUpOutcome
    data class ConfirmationRequired(val email: String, val resentExisting: Boolean = false) : SignUpOutcome
}

class SupabaseAuthClient(
    private val settingsRepository: SupabaseSessionStore?,
    private val config: SupabaseConfig = SupabaseConfig(),
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val refreshMutex = Mutex()

    private val _authState = MutableStateFlow<AuthUiState>(AuthUiState.Loading)
    val authState: StateFlow<AuthUiState> = _authState.asStateFlow()

    @Volatile
    private var cachedSession: SupabaseSession? = null

    suspend fun initialize(): SupabaseSession? = withContext(Dispatchers.IO) {
        val saved = settingsRepository?.getSupabaseSession()
        if (saved == null) {
            cachedSession = null
            _authState.value = AuthUiState.SignedOut
            return@withContext null
        }
        cachedSession = saved
        if (!saved.isExpiredOrExpiring()) {
            _authState.value = AuthUiState.SignedIn(saved)
            return@withContext saved
        }
        val refreshed = refreshIfNeeded(force = true)
        if (refreshed.isSuccess) {
            refreshed.getOrNull()
        } else {
            // Preserve session across offline/5xx startup failures; refreshIfNeeded already cleared revoked tokens
            val retained = cachedSession
            if (retained != null) {
                _authState.value = AuthUiState.SignedIn(retained)
                retained
            } else {
                _authState.value = AuthUiState.SignedOut
                null
            }
        }
    }

    fun currentSessionOrNull(): SupabaseSession? = cachedSession

    suspend fun getValidAccessToken(forceRefresh: Boolean = false): Result<String> {
        val current = cachedSession ?: return Result.failure(IllegalStateException("Sign in to join or create a Jam"))
        if (!forceRefresh && !current.isExpiredOrExpiring()) {
            return Result.success(current.accessToken)
        }
        return refreshIfNeeded(force = true).map { it.accessToken }
    }

    suspend fun signUp(email: String, password: String, username: String): Result<SignUpOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanEmail = email.trim()
            val normUsername = UsernameValidator.normalize(username)
            UsernameValidator.validationError(normUsername)?.let { throw IllegalArgumentException(it) }
            require(cleanEmail.contains("@")) { "Enter a valid email address" }
            require(password.length >= 6) { "Password must be at least 6 characters" }

            val payload = JsonObject().apply {
                addProperty("email", cleanEmail)
                addProperty("password", password)
                add("data", JsonObject().apply {
                    addProperty("username", normUsername)
                })
            }

            val encodedRedirect = URLEncoder.encode(config.authRedirectUrl, StandardCharsets.UTF_8.name())
            val req = Request.Builder()
                .url("${config.authBaseUrl}/signup?redirect_to=$encodedRedirect")
                .addHeader("apikey", config.publishableKey)
                .addHeader("Content-Type", "application/json")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()

            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException(parseAuthError(body, "Sign up failed (${resp.code})"))
                }
                val root = JsonParser.parseString(body).asJsonObject
                val session = parseSessionFromJson(root, fallbackUsername = normUsername)
                if (session != null) {
                    persistAndEmit(session)
                    SignUpOutcome.SignedIn(session)
                } else {
                    val userObj = if (root.has("user") && root.get("user").isJsonObject) {
                        root.getAsJsonObject("user")
                    } else {
                        root
                    }
                    val identities = userObj.get("identities")?.takeIf { it.isJsonArray }?.asJsonArray
                    val isExistingObfuscated = identities != null && identities.size() == 0
                    if (isExistingObfuscated) {
                        // Supabase /signup sends NO email when an unconfirmed/existing user signs up again;
                        // explicitly trigger /resend so an unconfirmed user actually receives their email.
                        resendConfirmation(cleanEmail).getOrThrow()
                    }
                    _authState.value = AuthUiState.AwaitingEmailConfirmation(cleanEmail)
                    SignUpOutcome.ConfirmationRequired(cleanEmail, resentExisting = isExistingObfuscated)
                }
            }
        }
    }

    suspend fun resendConfirmation(email: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JsonObject().apply {
                addProperty("type", "signup")
                addProperty("email", email.trim())
            }
            val encodedRedirect = URLEncoder.encode(config.authRedirectUrl, StandardCharsets.UTF_8.name())
            val req = Request.Builder()
                .url("${config.authBaseUrl}/resend?redirect_to=$encodedRedirect")
                .addHeader("apikey", config.publishableKey)
                .addHeader("Content-Type", "application/json")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()

            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException(parseAuthError(body, "Failed to resend verification email"))
                }
            }
        }
    }

    suspend fun verifyEmailOtp(email: String, code: String): Result<SupabaseSession> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanEmail = email.trim()
            val cleanCode = code.trim().replace(Regex("[\\s-]+"), "")
            require(cleanEmail.contains("@")) { "Enter a valid email address" }
            require(cleanCode.isNotEmpty()) { "Enter the verification code" }

            val types = listOf("signup", "email")
            var lastError = "Invalid or expired verification code"
            for (otpType in types) {
                val payload = JsonObject().apply {
                    addProperty("type", otpType)
                    addProperty("email", cleanEmail)
                    addProperty("token", cleanCode)
                }
                val req = Request.Builder()
                    .url("${config.authBaseUrl}/verify")
                    .addHeader("apikey", config.publishableKey)
                    .addHeader("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val root = JsonParser.parseString(body).asJsonObject
                        val session = parseSessionFromJson(root)
                            ?: throw IllegalStateException("Verified, but session could not be created")
                        persistAndEmit(session)
                        return@runCatching session
                    } else {
                        lastError = parseAuthError(body, lastError)
                    }
                }
            }
            throw IllegalStateException(lastError)
        }
    }

    suspend fun handleAuthCallbackUrl(rawUrl: String): Result<SupabaseSession> = withContext(Dispatchers.IO) {
        runCatching {
            val params = parseUrlParams(rawUrl)
            val errDesc = params["error_description"] ?: params["error"]
            if (!errDesc.isNullOrBlank()) {
                throw IllegalStateException(errDesc)
            }

            val tokenHash = params["token_hash"]
            val authType = params["type"] ?: "signup"
            if (!tokenHash.isNullOrBlank()) {
                val payload = JsonObject().apply {
                    addProperty("type", authType)
                    addProperty("token_hash", tokenHash)
                }
                val req = Request.Builder()
                    .url("${config.authBaseUrl}/verify")
                    .addHeader("apikey", config.publishableKey)
                    .addHeader("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IllegalStateException(parseAuthError(body, "Email verification failed (${resp.code})"))
                    }
                    val root = JsonParser.parseString(body).asJsonObject
                    val session = parseSessionFromJson(root)
                        ?: throw IllegalStateException("Email confirmed — please sign in with your password")
                    persistAndEmit(session)
                    return@runCatching session
                }
            }

            val accessToken = params["access_token"]
            val refreshToken = params["refresh_token"]
            if (accessToken.isNullOrBlank() || refreshToken.isNullOrBlank()) {
                throw IllegalStateException("No login tokens found in link")
            }

            val expiresAt = params["expires_at"]?.toLongOrNull()
                ?: ((System.currentTimeMillis() / 1000L) + (params["expires_in"]?.toLongOrNull() ?: 3600L))

            val userReq = Request.Builder()
                .url("${config.authBaseUrl}/user")
                .addHeader("apikey", config.publishableKey)
                .addHeader("Authorization", "Bearer $accessToken")
                .get()
                .build()

            val user = httpClient.newCall(userReq).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException(parseAuthError(body, "Unable to load confirmed profile"))
                }
                val userObj = JsonParser.parseString(body).asJsonObject
                val id = userObj.get("id")?.asString ?: throw IllegalStateException("Missing user id")
                val email = userObj.get("email")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                val rawMetaUsername = userObj.getAsJsonObject("user_metadata")
                    ?.get("username")?.takeIf { !it.isJsonNull }?.asString
                val resolvedUsername = rawMetaUsername?.let { UsernameValidator.normalize(it) }
                    ?.takeIf { UsernameValidator.isValid(it) }
                SupabaseUser(
                    id = id,
                    email = email,
                    username = resolvedUsername,
                    displayName = resolvedUsername.orEmpty()
                )
            }

            val session = SupabaseSession(
                accessToken = accessToken,
                refreshToken = refreshToken,
                expiresAtEpochSec = expiresAt,
                user = user
            )
            persistAndEmit(session)
            session
        }
    }

    fun resetToSignedOut() {
        _authState.value = AuthUiState.SignedOut
    }

    fun parseUrlParams(rawUrl: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val queryPart = rawUrl.substringAfter('?', "").substringBefore('#')
        val fragmentPart = rawUrl.substringAfter('#', "")
        listOf(queryPart, fragmentPart).forEach { part ->
            if (part.isBlank()) return@forEach
            part.split('&').forEach { pair ->
                val idx = pair.indexOf('=')
                if (idx > 0) {
                    val key = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrDefault("")
                    val value = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault("")
                    if (key.isNotBlank()) result[key] = value
                }
            }
        }
        return result
    }

    suspend fun signIn(email: String, password: String): Result<SupabaseSession> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanEmail = email.trim()
            require(cleanEmail.contains("@")) { "Enter a valid email address" }
            require(password.isNotEmpty()) { "Enter your password" }

            val payload = JsonObject().apply {
                addProperty("email", cleanEmail)
                addProperty("password", password)
            }

            val req = Request.Builder()
                .url("${config.authBaseUrl}/token?grant_type=password")
                .addHeader("apikey", config.publishableKey)
                .addHeader("Content-Type", "application/json")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()

            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException(parseAuthError(body, "Sign in failed (${resp.code})"))
                }
                val root = JsonParser.parseString(body).asJsonObject
                val session = parseSessionFromJson(root)
                    ?: throw IllegalStateException("Auth server did not return an active session")
                persistAndEmit(session)
                session
            }
        }
    }

    suspend fun refreshIfNeeded(force: Boolean = false): Result<SupabaseSession> = refreshMutex.withLock {
        val current = cachedSession ?: return Result.failure(IllegalStateException("Not signed in"))
        if (!force && !current.isExpiredOrExpiring()) {
            return Result.success(current)
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                val payload = JsonObject().apply {
                    addProperty("refresh_token", current.refreshToken)
                }
                val req = Request.Builder()
                    .url("${config.authBaseUrl}/token?grant_type=refresh_token")
                    .addHeader("apikey", config.publishableKey)
                    .addHeader("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val isAuthRejection = resp.code in setOf(400, 401, 403, 422) ||
                            body.contains("invalid_grant", ignoreCase = true) ||
                            body.contains("refresh_token_not_found", ignoreCase = true) ||
                            body.contains("Token Expired", ignoreCase = true)
                        if (isAuthRejection) {
                            clearSession()
                            throw IllegalStateException(parseAuthError(body, "Session expired. Please sign in again."))
                        }
                        throw IllegalStateException(parseAuthError(body, "Temporary session refresh error (${resp.code})."))
                    }
                    val root = JsonParser.parseString(body).asJsonObject
                    val refreshed = parseSessionFromJson(root, fallbackUsername = current.user.resolvedUsernameOrNull)
                        ?: throw IllegalStateException("Session refresh failed")
                    persistAndEmit(refreshed)
                    refreshed
                }
            }
        }
    }

    suspend fun updateCachedUsername(newUsername: String): SupabaseUser? {
        val norm = UsernameValidator.normalize(newUsername)
        if (!UsernameValidator.isValid(norm)) return null
        val cur = cachedSession ?: return null
        val updatedUser = cur.user.copy(username = norm, displayName = norm)
        val updatedSession = cur.copy(user = updatedUser)
        persistAndEmit(updatedSession)
        return updatedUser
    }

    suspend fun updateDisplayName(newName: String): Result<SupabaseUser> = withContext(Dispatchers.IO) {
        runCatching {
            val norm = UsernameValidator.normalize(newName)
            UsernameValidator.validationError(norm)?.let { throw IllegalArgumentException(it) }
            val token = getValidAccessToken().getOrThrow()

            val payload = JsonObject().apply {
                add("data", JsonObject().apply {
                    addProperty("username", norm)
                })
            }

            val req = Request.Builder()
                .url("${config.authBaseUrl}/user")
                .addHeader("apikey", config.publishableKey)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Content-Type", "application/json")
                .put(payload.toString().toRequestBody(jsonMedia))
                .build()

            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException(parseAuthError(body, "Failed to update username"))
                }
            }

            val cur = cachedSession ?: throw IllegalStateException("Not signed in")
            val updatedUser = cur.user.copy(username = norm, displayName = norm)
            val updatedSession = cur.copy(user = updatedUser)
            persistAndEmit(updatedSession)
            settingsRepository?.saveUsername(norm)
            updatedUser
        }
    }

    suspend fun signOut() {
        val token = cachedSession?.accessToken
        clearSession()
        if (!token.isNullOrBlank()) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val req = Request.Builder()
                        .url("${config.authBaseUrl}/logout")
                        .addHeader("apikey", config.publishableKey)
                        .addHeader("Authorization", "Bearer $token")
                        .post("".toRequestBody(null))
                        .build()
                    httpClient.newCall(req).execute().close()
                }
            }
        }
    }

    private suspend fun persistAndEmit(session: SupabaseSession) {
        cachedSession = session
        settingsRepository?.saveSupabaseSession(session)
        _authState.value = AuthUiState.SignedIn(session)
    }

    private suspend fun clearSession() {
        cachedSession = null
        settingsRepository?.saveSupabaseSession(null)
        _authState.value = AuthUiState.SignedOut
    }

    fun parseSessionFromJson(root: JsonObject, fallbackUsername: String? = null): SupabaseSession? {
        val access = root.get("access_token")?.takeIf { !it.isJsonNull }?.asString ?: return null
        val refresh = root.get("refresh_token")?.takeIf { !it.isJsonNull }?.asString ?: return null
        val expiresAt = root.get("expires_at")?.takeIf { !it.isJsonNull }?.asLong
            ?: ((System.currentTimeMillis() / 1000L) + (root.get("expires_in")?.asLong ?: 3600L))
        val userObj = root.getAsJsonObject("user") ?: return null
        if (userObj.has("email_confirmed_at") && userObj.get("email_confirmed_at").isJsonNull &&
            (!userObj.has("confirmed_at") || userObj.get("confirmed_at").isJsonNull)
        ) {
            // Do not accept an unconfirmed email session
            return null
        }
        val id = userObj.get("id")?.asString ?: return null
        val email = userObj.get("email")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        val metaObj = userObj.getAsJsonObject("user_metadata")
        val rawUsername = metaObj?.get("username")?.takeIf { !it.isJsonNull }?.asString
        val validUsername = rawUsername?.let { UsernameValidator.normalize(it) }?.takeIf { UsernameValidator.isValid(it) }
            ?: fallbackUsername?.let { UsernameValidator.normalize(it) }?.takeIf { UsernameValidator.isValid(it) }

        return SupabaseSession(
            accessToken = access,
            refreshToken = refresh,
            expiresAtEpochSec = expiresAt,
            user = SupabaseUser(
                id = id,
                email = email,
                username = validUsername,
                displayName = validUsername.orEmpty()
            )
        )
    }

    private fun parseAuthError(body: String, fallback: String): String {
        if (body.isBlank()) return fallback
        return runCatching {
            val obj = JsonParser.parseString(body).asJsonObject
            obj.get("msg")?.takeIf { !it.isJsonNull }?.asString
                ?: obj.get("error_description")?.takeIf { !it.isJsonNull }?.asString
                ?: obj.get("message")?.takeIf { !it.isJsonNull }?.asString
                ?: obj.get("error")?.takeIf { !it.isJsonNull }?.asString
                ?: fallback
        }.getOrDefault(fallback)
    }
}
