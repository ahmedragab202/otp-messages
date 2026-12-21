package org.fossify.messages.forwarding

import android.accounts.Account
import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.result.IntentSenderRequest
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Passwordless 1-tap Google Account authorization using Google Play Services
 * [Identity.getAuthorizationClient]. Uses the Google Account already signed in
 * on the device (and passkey/biometric prompt only when Google asks to confirm).
 */
object DeviceGoogleAuth {
    private val GMAIL_SEND_SCOPE = Scope("https://www.googleapis.com/auth/gmail.send")
    private val EMAIL_SCOPE = Scope("email")
    private const val USERINFO_URL = "https://openidconnect.googleapis.com/v1/userinfo"
    const val TOKEN_TTL_MS = 45 * 60 * 1000L

    fun startInteractiveAuthorize(
        activity: Activity,
        onTokenReady: (String) -> Unit,
        onNeedResolution: (IntentSenderRequest) -> Unit,
        onError: (Exception) -> Unit
    ) {
        val request = AuthorizationRequest.Builder()
            .setRequestedScopes(listOf(GMAIL_SEND_SCOPE, EMAIL_SCOPE))
            .build()

        Identity.getAuthorizationClient(activity)
            .authorize(request)
            .addOnSuccessListener { result ->
                if (result.hasResolution()) {
                    val pi = result.pendingIntent
                    if (pi != null) {
                        onNeedResolution(IntentSenderRequest.Builder(pi.intentSender).build())
                    } else {
                        onError(IllegalStateException("Authorization resolution intent is null"))
                    }
                } else {
                    val token = result.accessToken
                    if (!token.isNullOrBlank()) {
                        onTokenReady(token)
                    } else {
                        onError(IllegalStateException("No access token returned by Google"))
                    }
                }
            }
            .addOnFailureListener { e -> onError(e) }
    }

    fun extractTokenFromResult(context: Context, data: Intent?): String? {
        val result = Identity.getAuthorizationClient(context)
            .getAuthorizationResultFromIntent(data)
        return result.accessToken
    }

    fun getFreshTokenBlocking(context: Context, email: String): String {
        val builder = AuthorizationRequest.Builder()
            .setRequestedScopes(listOf(GMAIL_SEND_SCOPE))
        if (email.isNotBlank() && email.contains("@")) {
            builder.setAccount(Account(email.trim(), "com.google"))
        }
        val result = try {
            Tasks.await(Identity.getAuthorizationClient(context).authorize(builder.build()))
        } catch (e: Exception) {
            throw EmailSender.SendException(
                "Google authorization failed: ${e.message}. Re-authorize in Email Accounts.",
                isTransient = false
            )
        }
        if (result.hasResolution() || result.accessToken.isNullOrBlank()) {
            throw EmailSender.SendException(
                "Please re-authorize Gmail in Email Sender Accounts",
                isTransient = false
            )
        }
        return result.accessToken!!
    }

    fun fetchEmailFromToken(accessToken: String): String {
        val conn = (URL(USERINFO_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("Authorization", "Bearer $accessToken")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            if (code !in 200..299) {
                throw IllegalStateException("Could not read Google account email ($code)")
            }
            JSONObject(text).optString("email", "").ifBlank { "google-account" }
        } finally {
            conn.disconnect()
        }
    }
}
