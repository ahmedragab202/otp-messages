package org.fossify.messages.forwarding.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.google.android.material.card.MaterialCardView
import org.fossify.commons.extensions.updateTextColors
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.messages.activities.SimpleActivity
import org.fossify.messages.databinding.ActivityForwardingListBinding
import org.fossify.messages.forwarding.DeviceGoogleAuth
import org.fossify.messages.forwarding.EmailProvider
import org.fossify.messages.forwarding.EmailSender
import org.fossify.messages.forwarding.EmailSenderAccount
import org.fossify.messages.forwarding.ForwardingStore
import org.fossify.messages.forwarding.OAuth2Manager
import kotlin.concurrent.thread

class EmailAccountsActivity : SimpleActivity() {
    private val binding by viewBinding(ActivityForwardingListBinding::inflate)

    private val googleAuthLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
            if (res.resultCode != RESULT_OK) {
                Toast.makeText(this, "Google sign-in canceled", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            runCatching {
                DeviceGoogleAuth.extractTokenFromResult(this, res.data)
            }.onSuccess { token ->
                if (!token.isNullOrBlank()) {
                    completeDeviceGoogleSignIn(token)
                } else {
                    Toast.makeText(this, "No token returned by Google", Toast.LENGTH_LONG).show()
                }
            }.onFailure { err ->
                AlertDialog.Builder(this)
                    .setTitle("Google Sign-In Failed")
                    .setMessage(err.message ?: "Unknown error")
                    .setPositiveButton("OK", null)
                    .show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        binding.listToolbar.title = "Email Sender Accounts"
        setupEdgeToEdge(padBottomImeAndSystem = listOf(binding.listScroll))
        setupMaterialScrollListener(binding.listScroll, binding.listAppbar)

        binding.listFab.setOnClickListener { showProviderPicker() }
    }

    override fun onResume() {
        super.onResume()
        setupTopAppBar(binding.listAppbar, NavigationIcon.Arrow)
        renderAccounts()
        updateTextColors(binding.listContainer)
    }

    private fun renderAccounts() {
        val container = binding.listContainer
        container.removeAllViews()
        val accounts = ForwardingStore.load(this).senderAccounts
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }

        if (accounts.isEmpty()) {
            container.addView(TextView(this).apply {
                text = "No sender accounts connected yet.\n\nTap the button below to sign in with Google, Microsoft/Hotmail, Yahoo, or any Custom SMTP server."
                textSize = 14f
                setPadding(dp(4), dp(20), dp(4), dp(20))
            })
            return
        }

        for (acct in accounts) {
            val card = MaterialCardView(this).apply {
                radius = dp(12).toFloat()
                cardElevation = dp(1).toFloat()
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            inner.addView(TextView(this).apply {
                text = "${acct.displayName}  •  ${acct.provider.label}"
                textSize = 14.5f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            inner.addView(TextView(this).apply {
                text = acct.email
                textSize = 13f
                setPadding(0, dp(2), 0, dp(8))
            })

            val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val testBtn = Button(this).apply {
                text = "Send Test"
                setOnClickListener { promptSendTest(acct) }
            }
            val delBtn = Button(this).apply {
                text = "Remove"
                setOnClickListener {
                    ForwardingStore.deleteSenderAccount(this@EmailAccountsActivity, acct.id)
                    renderAccounts()
                }
            }
            btnRow.addView(testBtn)
            btnRow.addView(delBtn)
            inner.addView(btnRow)
            card.addView(inner)
            container.addView(card)
        }
    }

    private fun showProviderPicker() {
        val options = arrayOf(
            "Sign in with Device Google Account (No Password)",
            "Sign in with Google / Gmail (Browser OAuth2)",
            "Sign in with Microsoft / Hotmail / Outlook (OAuth2)",
            "Gmail (Quick App Password)",
            "Yahoo Mail (App Password)",
            "Custom / Company SMTP Server"
        )
        AlertDialog.Builder(this)
            .setTitle("Add Sender Account")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> startDeviceGoogleSignIn()
                    1 -> showOAuthDialog(EmailProvider.GMAIL_OAUTH)
                    2 -> showOAuthDialog(EmailProvider.MICROSOFT_OAUTH)
                    3 -> showSmtpDialog(EmailProvider.GMAIL_APP_PASSWORD, "smtp.gmail.com", 465, true, "https://myaccount.google.com/apppasswords")
                    4 -> showSmtpDialog(EmailProvider.YAHOO_APP_PASSWORD, "smtp.mail.yahoo.com", 465, true, "https://login.yahoo.com/account/security")
                    5 -> showSmtpDialog(EmailProvider.CUSTOM_SMTP, "", 587, false, null)
                }
            }
            .show()
    }

    private fun startDeviceGoogleSignIn() {
        Toast.makeText(this, "Opening Google account picker...", Toast.LENGTH_SHORT).show()
        DeviceGoogleAuth.startInteractiveAuthorize(
            activity = this,
            onTokenReady = { token -> completeDeviceGoogleSignIn(token) },
            onNeedResolution = { request -> googleAuthLauncher.launch(request) },
            onError = { err ->
                AlertDialog.Builder(this)
                    .setTitle("Google Sign-In Failed")
                    .setMessage(err.message ?: "Check Google Cloud OAuth setup (SHA-1 & Test Users).")
                    .setPositiveButton("OK", null)
                    .show()
            }
        )
    }

    private fun completeDeviceGoogleSignIn(accessToken: String) {
        Toast.makeText(this, "Connecting Google account...", Toast.LENGTH_SHORT).show()
        thread(name = "device-google-userinfo") {
            val emailRes = runCatching { DeviceGoogleAuth.fetchEmailFromToken(accessToken) }
            val email = emailRes.getOrElse { "google-account" }
            val acct = EmailSenderAccount(
                id = ForwardingStore.newId("acct"),
                displayName = "Google ($email)",
                email = email,
                provider = EmailProvider.GMAIL_DEVICE_ACCOUNT,
                accessToken = accessToken,
                tokenExpiryMs = System.currentTimeMillis() + DeviceGoogleAuth.TOKEN_TTL_MS
            )
            ForwardingStore.upsertSenderAccount(applicationContext, acct)
            runOnUiThread {
                renderAccounts()
                Toast.makeText(this, "Connected $email", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showOAuthDialog(provider: EmailProvider) {
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val info = TextView(this).apply {
            text = if (provider == EmailProvider.GMAIL_OAUTH) {
                "Enter your free Google Cloud Android/Web OAuth Client ID.\nRedirect URI:\n${OAuth2Manager.REDIRECT_URI}\nScope: gmail.send"
            } else {
                "Enter your free Microsoft Entra (Azure) App Client ID (personal + work accounts).\nRedirect URI:\n${OAuth2Manager.REDIRECT_URI}\nScope: Mail.Send"
            }
            textSize = 12f
        }
        val etName = EditText(this).apply { hint = "Label (e.g. Work Gmail)" }
        val etClientId = EditText(this).apply { hint = "OAuth2 Client ID" }
        layout.addView(info)
        layout.addView(etName)
        layout.addView(etClientId)

        AlertDialog.Builder(this)
            .setTitle(provider.label)
            .setView(layout)
            .setPositiveButton("Sign In via Browser") { _, _ ->
                val clientId = etClientId.text.toString().trim()
                if (clientId.isEmpty()) {
                    Toast.makeText(this, "Client ID is required", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                runCatching {
                    OAuth2Manager.startBrowserSignIn(
                        context = this,
                        provider = provider,
                        clientId = clientId,
                        displayName = etName.text.toString().trim()
                    )
                }.onFailure {
                    Toast.makeText(this, "Cannot launch browser: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSmtpDialog(
        provider: EmailProvider,
        defaultHost: String,
        defaultPort: Int,
        defaultSsl: Boolean,
        helpUrl: String?
    ) {
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val etLabel = EditText(this).apply { hint = "Label (e.g. Company Mail)" }
        val etEmail = EditText(this).apply {
            hint = "Email address"
            inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        val etPassword = EditText(this).apply {
            hint = if (provider == EmailProvider.CUSTOM_SMTP) "Password" else "App Password (16 chars)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val etHost = EditText(this).apply {
            hint = "SMTP Host (e.g. smtp.company.com)"
            setText(defaultHost)
        }
        val etPort = EditText(this).apply {
            hint = "Port (465 SSL / 587 STARTTLS)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(defaultPort.toString())
        }
        val swSsl = Switch(this).apply {
            text = "Use implicit SSL/TLS (off = STARTTLS)"
            isChecked = defaultSsl
        }

        layout.addView(etLabel)
        layout.addView(etEmail)
        layout.addView(etPassword)
        if (provider == EmailProvider.CUSTOM_SMTP) {
            layout.addView(etHost)
            layout.addView(etPort)
            layout.addView(swSsl)
        }
        if (helpUrl != null) {
            layout.addView(Button(this).apply {
                text = "Open App Password Help Page"
                setOnClickListener {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(helpUrl))) }
                }
            })
        }

        AlertDialog.Builder(this)
            .setTitle(provider.label)
            .setView(layout)
            .setPositiveButton("Save Account") { _, _ ->
                val email = etEmail.text.toString().trim()
                val pass = etPassword.text.toString().trim()
                if (email.isEmpty() || pass.isEmpty()) {
                    Toast.makeText(this, "Email and password are required", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val acct = EmailSenderAccount(
                    id = ForwardingStore.newId("acct"),
                    displayName = etLabel.text.toString().trim().ifBlank { provider.label },
                    email = email,
                    provider = provider,
                    smtpHost = etHost.text.toString().trim().ifBlank { defaultHost },
                    smtpPort = etPort.text.toString().toIntOrNull() ?: defaultPort,
                    useSsl = if (provider == EmailProvider.CUSTOM_SMTP) swSsl.isChecked else defaultSsl,
                    username = email,
                    password = pass
                )
                ForwardingStore.upsertSenderAccount(this, acct)
                renderAccounts()
                Toast.makeText(this, "Saved ${acct.email}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun promptSendTest(account: EmailSenderAccount) {
        val et = EditText(this).apply {
            hint = "Recipient email"
            setText(account.email)
            inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        AlertDialog.Builder(this)
            .setTitle("Send Test Email")
            .setView(et)
            .setPositiveButton("Send") { _, _ ->
                val to = et.text.toString().trim()
                if (to.isEmpty()) return@setPositiveButton
                Toast.makeText(this, "Sending test email...", Toast.LENGTH_SHORT).show()
                thread(name = "smtp-test") {
                    val res = runCatching { EmailSender.sendTestEmail(applicationContext, account, to) }
                    runOnUiThread {
                        res.onSuccess {
                            Toast.makeText(this, "Test email sent to $to", Toast.LENGTH_LONG).show()
                        }.onFailure { err ->
                            AlertDialog.Builder(this)
                                .setTitle("Send Failed")
                                .setMessage(err.message ?: "Unknown error")
                                .setPositiveButton("OK", null)
                                .show()
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
