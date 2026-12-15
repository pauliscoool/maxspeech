package com.maxspeech.android.data

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

private val Context.authStore by preferencesDataStore("maxspeech_auth")

data class AuthUser(
    val id: String,
    val email: String,
    val username: String,
    val planTier: String,
    val local: Boolean = false,
    val accessToken: String? = null,
)

/** Shared MaxSpeech / Maximus Dev accounts on the VPS (replaced Supabase Auth). */
class AuthRepository(
    private val context: Context,
    private val settings: SettingsRepository,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /** The server treats a reused refresh token as stolen, so only one refresh may run at a time. */
    private val refreshLock = Mutex()

    val user: Flow<AuthUser?> = context.authStore.data.map { prefs ->
        val id = prefs[Keys.id] ?: return@map null
        AuthUser(
            id = id,
            email = prefs[Keys.email].orEmpty(),
            username = prefs[Keys.username].orEmpty(),
            planTier = prefs[Keys.tier] ?: "free",
            local = prefs[Keys.local] == "true",
            accessToken = prefs[Keys.token],
        )
    }

    suspend fun current(): AuthUser? = user.first()

    suspend fun signIn(email: String, password: String): AuthUser = withContext(Dispatchers.IO) {
        val clean = email.trim().lowercase()
        if (!clean.contains("@") || password.isBlank()) {
            throw IllegalStateException("Enter your email and password.")
        }
        val json = execute(post("auth/login", JSONObject().put("email", clean).put("password", password)))
        finishSignIn(json)
    }

    /** Stores the tokens from /auth/login or /auth/token and loads the account's plan. */
    private suspend fun finishSignIn(json: JSONObject): AuthUser {
        val token = json.optString("access_token").ifBlank { null }
            ?: throw IllegalStateException("Sign in failed — try again.")
        saveRefreshToken(json.optString("refresh_token"))
        val profile = fetchProfile(token)
        persist(profile.copy(accessToken = token, local = false))
        settings.setLocalMode(false)
        return profile.copy(accessToken = token)
    }

    /**
     * A valid access token for account API calls. Access tokens last 15 minutes, so refresh
     * shortly before expiry. Null for local mode or when the session has ended.
     */
    suspend fun freshToken(): String? = withContext(Dispatchers.IO) {
        refreshLock.withLock {
            val cur = current() ?: return@withLock null
            if (cur.local) return@withLock null
            val token = cur.accessToken
            if (!token.isNullOrBlank() && !expiresSoon(token)) return@withLock token
            val refresh = context.authStore.data.first()[Keys.refresh]
            if (refresh.isNullOrBlank()) return@withLock null
            runCatching {
                val body = JSONObject().put("grant_type", "refresh_token").put("refresh_token", refresh)
                val json = execute(post("auth/token", body))
                val next = json.optString("access_token").ifBlank { null } ?: return@runCatching null
                persist(cur.copy(accessToken = next))
                saveRefreshToken(json.optString("refresh_token"))
                next
            }.getOrNull()
        }
    }

    private suspend fun saveRefreshToken(token: String) {
        if (token.isBlank()) return
        context.authStore.edit { it[Keys.refresh] = token }
    }

    private fun expiresSoon(jwt: String): Boolean = runCatching {
        val payload = jwt.split('.')[1]
        val json = JSONObject(String(Base64.decode(payload, Base64.URL_SAFE), Charsets.UTF_8))
        json.getLong("exp") * 1000 < System.currentTimeMillis() + 60_000
    }.getOrDefault(true)

    /** Always needs the emailed confirmation link; the server answers the same for new and existing emails. */
    suspend fun signUp(email: String, password: String, username: String): Pair<AuthUser, Boolean> =
        withContext(Dispatchers.IO) {
            val cleanEmail = email.trim().lowercase()
            val cleanUser = username.trim().ifBlank { cleanEmail.substringBefore("@") }
            if (!cleanEmail.contains("@")) throw IllegalStateException("Enter a valid email.")
            if (password.length < 8) throw IllegalStateException("Password must be at least 8 characters.")
            if (cleanUser.length < 2) throw IllegalStateException("Pick a username.")
            val body = JSONObject()
                .put("email", cleanEmail)
                .put("password", password)
                .put("username", cleanUser)
            execute(post("auth/signup", body))
            AuthUser(id = "pending", email = cleanEmail, username = cleanUser, planTier = "free") to true
        }

    suspend fun requestPasswordReset(email: String) = withContext(Dispatchers.IO) {
        val clean = email.trim().lowercase()
        if (!clean.contains("@")) throw IllegalStateException("Enter the email for your account.")
        execute(post("auth/password/forgot", JSONObject().put("email", clean)))
    }

    /**
     * Google / GitHub: a URL for the browser. The server sends the browser back to
     * maxspeech://auth/callback with a one-time code that only works with the verifier kept here.
     */
    suspend fun oauthStartUrl(provider: String): String {
        val verifier = randomToken()
        val state = randomToken()
        context.authStore.edit {
            it[Keys.oauthVerifier] = verifier
            it[Keys.oauthState] = state
        }
        return Uri.parse("$ACCOUNTS_URL/auth/oauth/$provider/start").buildUpon()
            .appendQueryParameter("redirect_uri", OAUTH_REDIRECT)
            .appendQueryParameter("code_challenge", s256(verifier))
            .appendQueryParameter("state", state)
            .build()
            .toString()
    }

    /** Finishes a Google / GitHub sign-in from the maxspeech://auth/callback intent. */
    suspend fun completeOAuth(callback: Uri): AuthUser = withContext(Dispatchers.IO) {
        val prefs = context.authStore.data.first()
        val verifier = prefs[Keys.oauthVerifier]
        val expected = prefs[Keys.oauthState]
        context.authStore.edit {
            it.remove(Keys.oauthVerifier)
            it.remove(Keys.oauthState)
        }
        if (verifier.isNullOrBlank() || expected.isNullOrBlank() || callback.getQueryParameter("state") != expected) {
            throw IllegalStateException("That sign-in link is not from this phone. Try again.")
        }
        when (callback.getQueryParameter("error")) {
            null -> Unit
            "email_not_verified" -> throw IllegalStateException("Verify the email on that account first, then try again.")
            else -> throw IllegalStateException("Sign-in was cancelled.")
        }
        val body = JSONObject()
            .put("grant_type", "authorization_code")
            .put("code", callback.getQueryParameter("code").orEmpty())
            .put("code_verifier", verifier)
            .put("redirect_uri", OAUTH_REDIRECT)
        finishSignIn(execute(post("auth/token", body)))
    }

    suspend fun signOut() {
        val refresh = context.authStore.data.first()[Keys.refresh]
        context.authStore.edit { it.clear() }
        settings.setLocalMode(false)
        if (!refresh.isNullOrBlank()) {
            withContext(Dispatchers.IO) {
                runCatching { execute(post("auth/logout", JSONObject().put("refresh_token", refresh))) }
            }
        }
    }

    suspend fun refreshProfile() {
        val cur = current() ?: return
        if (cur.local || cur.accessToken.isNullOrBlank()) return
        val token = freshToken() ?: return
        runCatching {
            val profile = withContext(Dispatchers.IO) { fetchProfile(token) }
            persist(profile.copy(accessToken = token, local = false))
        }
    }

    private suspend fun persist(user: AuthUser) {
        context.authStore.edit {
            it[Keys.id] = user.id
            it[Keys.email] = user.email
            it[Keys.username] = user.username
            it[Keys.tier] = user.planTier
            it[Keys.local] = if (user.local) "true" else "false"
            if (user.accessToken != null) it[Keys.token] = user.accessToken else it.remove(Keys.token)
        }
    }

    private fun fetchProfile(token: String): AuthUser {
        val req = Request.Builder()
            .url("$ACCOUNTS_URL/api/me/profile")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .build()
        val row = execute(req)
        return AuthUser(
            id = row.getString("id"),
            email = row.optString("email"),
            username = row.optString("username"),
            planTier = row.optString("plan_tier", "free"),
            accessToken = token,
        )
    }

    private fun post(path: String, json: JSONObject): Request =
        Request.Builder()
            .url("$ACCOUNTS_URL/$path")
            .header("Accept", "application/json")
            .post(json.toString().toRequestBody(JSON))
            .build()

    private fun execute(request: Request): JSONObject {
        val resp = try {
            http.newCall(request).execute()
        } catch (_: java.io.IOException) {
            throw IllegalStateException("Can't reach MaxSpeech. Check your connection.")
        }
        resp.use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException(authErrorMessage(text, r.code))
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        }
    }

    private fun authErrorMessage(text: String, code: Int): String {
        val detail = runCatching { JSONObject(text).opt("detail") }.getOrNull()
        return if (detail is String && detail.isNotBlank()) detail else "Request failed ($code)"
    }

    private object Keys {
        val id = stringPreferencesKey("id")
        val email = stringPreferencesKey("email")
        val username = stringPreferencesKey("username")
        val tier = stringPreferencesKey("tier")
        val local = stringPreferencesKey("local")
        val token = stringPreferencesKey("token")
        val refresh = stringPreferencesKey("refresh_token")
        val oauthVerifier = stringPreferencesKey("oauth_verifier")
        val oauthState = stringPreferencesKey("oauth_state")
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        const val OWNER_EMAIL = "pauldimov5@gmail.com"
        const val ACCOUNTS_URL = "https://maxspeech.maximus-dev.com"
        const val OAUTH_REDIRECT = "maxspeech://auth/callback"
        private const val B64 = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP

        private fun randomToken(): String =
            Base64.encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) }, B64)

        private fun s256(verifier: String): String =
            Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()), B64)
    }
}
