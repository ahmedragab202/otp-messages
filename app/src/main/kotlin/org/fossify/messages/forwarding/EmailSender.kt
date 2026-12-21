package org.fossify.messages.forwarding

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

object EmailSender {

    class SendException(message: String, val isTransient: Boolean = false) : Exception(message)

    fun send(
        context: Context,
        account: EmailSenderAccount,
        toEmails: List<String>,
        ccEmails: List<String> = emptyList(),
        subject: String,
        bodyText: String
    ) {
        val cleanTo = toEmails.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val cleanCc = ccEmails.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanTo.isEmpty() && cleanCc.isEmpty()) {
            throw SendException("No recipient email addresses configured")
        }

        when (account.provider) {
            EmailProvider.GMAIL_DEVICE_ACCOUNT -> sendViaDeviceGoogleAccount(context, account, cleanTo, cleanCc, subject, bodyText)
            EmailProvider.GMAIL_OAUTH -> sendViaGmailApi(context, account, cleanTo, cleanCc, subject, bodyText)
            EmailProvider.MICROSOFT_OAUTH -> sendViaMicrosoftGraph(context, account, cleanTo, cleanCc, subject, bodyText)
            EmailProvider.GMAIL_APP_PASSWORD -> sendViaSmtp(
                host = account.smtpHost.ifBlank { "smtp.gmail.com" },
                port = if (account.smtpPort > 0) account.smtpPort else 465,
                useSsl = true,
                account = account,
                toEmails = cleanTo,
                ccEmails = cleanCc,
                subject = subject,
                bodyText = bodyText
            )
            EmailProvider.YAHOO_APP_PASSWORD -> sendViaSmtp(
                host = account.smtpHost.ifBlank { "smtp.mail.yahoo.com" },
                port = if (account.smtpPort > 0) account.smtpPort else 465,
                useSsl = true,
                account = account,
                toEmails = cleanTo,
                ccEmails = cleanCc,
                subject = subject,
                bodyText = bodyText
            )
            EmailProvider.CUSTOM_SMTP -> sendViaSmtp(
                host = account.smtpHost,
                port = if (account.smtpPort > 0) account.smtpPort else if (account.useSsl) 465 else 587,
                useSsl = account.useSsl,
                account = account,
                toEmails = cleanTo,
                ccEmails = cleanCc,
                subject = subject,
                bodyText = bodyText
            )
        }
    }

    fun sendTestEmail(context: Context, account: EmailSenderAccount, toEmail: String) {
        send(
            context = context,
            account = account,
            toEmails = listOf(toEmail.trim()),
            subject = "[OTP Messages] Test Email OK",
            bodyText = "This is a test message from OTP Messages v0.1.\nSender account: ${account.displayName} (${account.email})\nProvider: ${account.provider.label}"
        )
    }

    private fun sendViaSmtp(
        host: String,
        port: Int,
        useSsl: Boolean,
        account: EmailSenderAccount,
        toEmails: List<String>,
        ccEmails: List<String>,
        subject: String,
        bodyText: String
    ) {
        try {
            SmtpClient.sendEmail(
                host = host,
                port = port,
                useSsl = useSsl,
                username = account.username.ifBlank { account.email },
                password = account.password,
                fromEmail = account.email,
                toEmails = toEmails,
                ccEmails = ccEmails,
                subject = subject,
                bodyText = bodyText
            )
        } catch (e: SmtpClient.SmtpException) {
            throw SendException(e.message ?: "SMTP error", e.isTransient)
        }
    }

    private fun sendViaDeviceGoogleAccount(
        context: Context,
        account: EmailSenderAccount,
        toEmails: List<String>,
        ccEmails: List<String>,
        subject: String,
        bodyText: String
    ) {
        val now = System.currentTimeMillis()
        val usedCached = account.accessToken.isNotBlank() && account.tokenExpiryMs > now + 30_000L
        var token = if (usedCached) {
            account.accessToken
        } else {
            val fresh = DeviceGoogleAuth.getFreshTokenBlocking(context, account.email)
            ForwardingStore.upsertSenderAccount(
                context,
                account.copy(
                    accessToken = fresh,
                    tokenExpiryMs = System.currentTimeMillis() + DeviceGoogleAuth.TOKEN_TTL_MS
                )
            )
            fresh
        }

        val mime = SmtpClient.buildRfc2822Message(account.email, toEmails, ccEmails, subject, bodyText)
        val raw = Base64.encodeToString(
            mime.toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        val payload = JSONObject().put("raw", raw).toString()

        try {
            postJson("https://gmail.googleapis.com/gmail/v1/users/me/messages/send", token, payload)
        } catch (e: SendException) {
            if (usedCached && e.message?.startsWith("HTTP 401") == true) {
                token = DeviceGoogleAuth.getFreshTokenBlocking(context, account.email)
                ForwardingStore.upsertSenderAccount(
                    context,
                    account.copy(
                        accessToken = token,
                        tokenExpiryMs = System.currentTimeMillis() + DeviceGoogleAuth.TOKEN_TTL_MS
                    )
                )
                postJson("https://gmail.googleapis.com/gmail/v1/users/me/messages/send", token, payload)
            } else {
                throw e
            }
        }
    }

    private fun sendViaGmailApi(
        context: Context,
        account: EmailSenderAccount,
        toEmails: List<String>,
        ccEmails: List<String>,
        subject: String,
        bodyText: String
    ) {
        val token = try {
            OAuth2Manager.getValidAccessToken(context, account)
        } catch (e: Exception) {
            throw SendException(e.message ?: "Gmail token refresh failed", isTransient = false)
        }
        val mime = SmtpClient.buildRfc2822Message(account.email, toEmails, ccEmails, subject, bodyText)
        val raw = Base64.encodeToString(
            mime.toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        val payload = JSONObject().put("raw", raw).toString()
        postJson("https://gmail.googleapis.com/gmail/v1/users/me/messages/send", token, payload)
    }

    private fun sendViaMicrosoftGraph(
        context: Context,
        account: EmailSenderAccount,
        toEmails: List<String>,
        ccEmails: List<String>,
        subject: String,
        bodyText: String
    ) {
        val token = try {
            OAuth2Manager.getValidAccessToken(context, account)
        } catch (e: Exception) {
            throw SendException(e.message ?: "Microsoft token refresh failed", isTransient = false)
        }

        fun recipientsArray(list: List<String>): JSONArray = JSONArray().apply {
            list.forEach { addr ->
                put(JSONObject().put("emailAddress", JSONObject().put("address", addr)))
            }
        }

        val message = JSONObject().apply {
            put("subject", subject)
            put("body", JSONObject().put("contentType", "Text").put("content", bodyText))
            put("toRecipients", recipientsArray(toEmails))
            if (ccEmails.isNotEmpty()) {
                put("ccRecipients", recipientsArray(ccEmails))
            }
        }
        val payload = JSONObject().apply {
            put("message", message)
            put("saveToSentItems", true)
        }.toString()
        postJson("https://graph.microsoft.com/v1.0/me/sendMail", token, payload)
    }

    private fun postJson(url: String, bearerToken: String, jsonBody: String) {
        val conn = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("Authorization", "Bearer $bearerToken")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
        } catch (e: Exception) {
            throw SendException(e.message ?: "Network open error", isTransient = true)
        }
        try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(jsonBody) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val errText = runCatching {
                    BufferedReader(InputStreamReader(conn.errorStream, Charsets.UTF_8)).use { it.readText() }
                }.getOrDefault("")
                val transient = code == 429 || code in 500..599
                throw SendException("HTTP $code: ${errText.take(200)}", isTransient = transient)
            }
        } catch (e: SendException) {
            throw e
        } catch (e: Exception) {
            throw SendException(e.message ?: "Network error", isTransient = true)
        } finally {
            conn.disconnect()
        }
    }
}
