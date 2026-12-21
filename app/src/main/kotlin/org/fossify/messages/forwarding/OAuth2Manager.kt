package org.fossify.messages.forwarding

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Pure-Kotlin OAuth2 Authorization Code + PKCE manager for Google (Gmail API)
 * and Microsoft (Hotmail / Outlook / M365 Graph API).
 * Launches the system browser directly — no embedded WebView, no third-party relay.
 */
object OAuth2Manager {
    const val REDIRECT_URI = "org.fossify.messages.otp:/oauth2redirect"
    private const val PREFS_NAME = "otp_oauth_pending"

    private const val GOOGLE_AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
    private const val GOOGLE_TOKEN_URL = "https://oauth2.googleapis.com/token"
    private const val GOOGLE_USERINFO_URL = "https://openidconnect.googleapis.com/v1/userinfo"
    private const val GOOGLE_SCOPES = "https://www.googleapis.com/auth/gmail.send openid email"

    private const val MS_AUTH_URL = "https://login.microsoftonline.com/common/oauth2/v2.0/authorize"
    private const val MS_TOKEN_URL = "https://login.microsoftonline.com/common/oauth2/v2.0/token"
    private const val MS_USERINFO_URL = "https://graph.microsoft.com/v1.0/me"
    private const val MS_SCOPES = "https://graph.microsoft.com/Mail.Send offline_access User.Read"

    fun startBrowserSignIn(
        context: Context,
        provider: EmailProvider,
        clientId: String,
        displayName: String
    ) {
        val verifier = randomUrlSafe(48)
        val challenge = sha256UrlSafe(verifier)
        val state = randomUrlSafe(24)

        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("provider", provider.name)
            .putString("clientId", clientId.trim())
            .putString("verifier", verifier)
            .putString("state", state)
            .putString("displayName", displayName.trim())
            .apply()

        val uri = if (provider == EmailProvider.GMAIL_OAUTH) {
            Uri.parse(GOOGLE_AUTH_URL).buildUpon()
                .appendQueryParameter("client_id", clientId.trim())
                .appendQueryParameter("redirect_uri", REDIRECT_URI)
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("scope", GOOGLE_SCOPES)
                .appendQueryParameter("code_challenge", challenge)
                .appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("state", state)
                .appendQueryParameter("access_type", "offline")
                .appendQueryParameter("prompt", "consent")
                .build()
        } else {
            Uri.parse(MS_AUTH_URL).buildUpon()
                .appendQueryParameter("client_id", clientId.trim())
                .appendQueryParameter("redirect_uri", REDIRECT_URI)
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("scope", MS_SCOPES)
                .appendQueryParameter("code_challenge", challenge)
                .appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("state", state)
                .appendQueryParameter("prompt", "select_account")
                .build()
        }

        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun handleRedirectUri(context: Context, uri: Uri): Result<EmailSenderAccount> {
        return runCatching {
            val error = uri.getQueryParameter("error")
            if (!error.isNullOrBlank()) {
                val desc = uri.getQueryParameter("error_description").orEmpty()
                throw IllegalStateException("OAuth error: $error ${desc.take(120)}")
            }
            val code = uri.getQueryParameter("code")
                ?: throw IllegalStateException("Missing authorization code")
            val returnedState = uri.getQueryParameter("state").orEmpty()

            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val expectedState = prefs.getString("state", "").orEmpty()
            val providerName = prefs.getString("provider", "").orEmpty()
            val clientId = prefs.getString("clientId", "").orEmpty()
            val verifier = prefs.getString("verifier", "").orEmpty()
            val displayName = prefs.getString("displayName", "").orEmpty()

            if (expectedState.isEmpty() || returnedState != expectedState) {
                throw IllegalStateException("OAuth state mismatch")
            }
            val provider = EmailProvider.valueOf(providerName)
            val tokenUrl = if (provider == EmailProvider.GMAIL_OAUTH) GOOGLE_TOKEN_URL else MS_TOKEN_URL

            val form = mapOf(
                "client_id" to clientId,
                "code" to code,
                "redirect_uri" to REDIRECT_URI,
                "grant_type" to "authorization_code",
                "code_verifier" to verifier
            )
            val tokenJson = postForm(tokenUrl, form)
            val accessToken = tokenJson.getString("access_token")
            val refreshToken = tokenJson.optString("refresh_token", "")
            val expiresIn = tokenJson.optLong("expires_in", 3600L)
            val expiryMs = System.currentTimeMillis() + (expiresIn - 60L) * 1000L

            val email = fetchUserEmail(provider, accessToken)
            val account = EmailSenderAccount(
                id = ForwardingStore.newId("acct"),
                displayName = displayName.ifBlank { "${provider.label} ($email)" },
                email = email,
                provider = provider,
                oauthClientId = clientId,
                accessToken = accessToken,
                refreshToken = refreshToken,
                tokenExpiryMs = expiryMs
            )
            ForwardingStore.upsertSenderAccount(context, account)
            prefs.edit().clear().apply()
            account
        }
    }

    fun getValidAccessToken(context: Context, account: EmailSenderAccount): String {
        val now = System.currentTimeMillis()
        if (account.accessToken.isNotBlank() && account.tokenExpiryMs > now + 30_000L) {
            return account.accessToken
        }
        if (account.refreshToken.isBlank()) {
            throw IllegalStateException("Missing refresh token for ${account.email}. Please sign in again.")
        }
        val tokenUrl = if (account.provider == EmailProvider.GMAIL_OAUTH) GOOGLE_TOKEN_URL else MS_TOKEN_URL
        val form = buildMap {
            put("client_id", account.oauthClientId)
            put("refresh_token", account.refreshToken)
            put("grant_type", "refresh_token")
            if (account.provider == EmailProvider.MICROSOFT_OAUTH) {
                put("scope", MS_SCOPES)
            }
        }
        val tokenJson = postForm(tokenUrl, form)
        val newAccess = tokenJson.getString("access_token")
        val newRefresh = tokenJson.optString("refresh_token", account.refreshToken)
            .ifBlank { account.refreshToken }
        val expiresIn = tokenJson.optLong("expires_in", 3600L)
        val updated = account.copy(
            accessToken = newAccess,
            refreshToken = newRefresh,
            tokenExpiryMs = System.currentTimeMillis() + (expiresIn - 60L) * 1000L
        )
        ForwardingStore.upsertSenderAccount(context, updated)
        return newAccess
    }

    private fun fetchUserEmail(provider: EmailProvider, accessToken: String): String {
        val url = if (provider == EmailProvider.GMAIL_OAUTH) GOOGLE_USERINFO_URL else MS_USERINFO_URL
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("Authorization", "Bearer $accessToken")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            if (code !in 200..299) throw IllegalStateException("Failed to fetch user email ($code)")
            val obj = JSONObject(text)
            if (provider == EmailProvider.GMAIL_OAUTH) {
                obj.optString("email", "")
            } else {
                obj.optString("mail", "").ifBlank { obj.optString("userPrincipalName", "") }
            }.ifBlank { "unknown@account" }
        } finally {
            conn.disconnect()
        }
    }

    private fun postForm(url: String, params: Map<String, String>): JSONObject {
        val body = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            if (code !in 200..299) {
                throw IllegalStateException("Token request failed ($code): ${text.take(200)}")
            }
            JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun randomUrlSafe(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun sha256UrlSafe(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }
}
