package org.fossify.messages.forwarding

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import org.fossify.messages.forwarding.ui.EmailAccountsActivity
import kotlin.concurrent.thread

/**
 * Receives OAuth2 redirect URI (`org.fossify.messages.otp:/oauth2redirect`),
 * completes the PKCE token exchange in background, saves the sender account,
 * and returns to [EmailAccountsActivity].
 */
class OAuthRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        if (uri == null) {
            finish()
            return
        }
        Toast.makeText(this, "Completing sign-in...", Toast.LENGTH_SHORT).show()
        thread(name = "oauth-exchange") {
            val result = OAuth2Manager.handleRedirectUri(applicationContext, uri)
            runOnUiThread {
                result.onSuccess { acct ->
                    Toast.makeText(
                        applicationContext,
                        "Connected sender: ${acct.email}",
                        Toast.LENGTH_LONG
                    ).show()
                }.onFailure { err ->
                    Toast.makeText(
                        applicationContext,
                        "Sign-in failed: ${err.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
                startActivity(
                    Intent(this, EmailAccountsActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
                finish()
            }
        }
    }
}
