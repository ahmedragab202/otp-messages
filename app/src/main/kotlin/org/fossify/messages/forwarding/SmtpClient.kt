package org.fossify.messages.forwarding

import android.util.Base64
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Pure-Kotlin SMTPS (port 465) and STARTTLS (port 587) client supporting
 * UTF-8 Arabic/English subjects and bodies, multiple To/Cc recipients,
 * and AUTH LOGIN / AUTH PLAIN without heavy JavaMail dependencies.
 */
object SmtpClient {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 20_000

    class SmtpException(message: String, val isTransient: Boolean = false) : Exception(message)

    fun sendEmail(
        host: String,
        port: Int,
        useSsl: Boolean,
        username: String,
        password: String,
        fromEmail: String,
        toEmails: List<String>,
        ccEmails: List<String> = emptyList(),
        subject: String,
        bodyText: String
    ) {
        val cleanHost = host.trim()
        val allRecipients = (toEmails + ccEmails).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanHost.isEmpty()) throw SmtpException("SMTP host is empty")
        if (allRecipients.isEmpty()) throw SmtpException("No valid email recipients")

        val rawSocket = Socket()
        var activeSocket: Socket? = null
        try {
            rawSocket.connect(InetSocketAddress(cleanHost, port), CONNECT_TIMEOUT_MS)
            rawSocket.soTimeout = READ_TIMEOUT_MS

            activeSocket = if (useSsl) {
                (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(rawSocket, cleanHost, port, true)
                    .also { (it as SSLSocket).startHandshake() }
            } else {
                rawSocket
            }

            var reader = BufferedReader(InputStreamReader(activeSocket.getInputStream(), Charsets.UTF_8))
            var writer = BufferedWriter(OutputStreamWriter(activeSocket.getOutputStream(), Charsets.UTF_8))

            expectCode(reader, setOf(220), "Greeting")
            sendLine(writer, "EHLO otpmessages.local")
            var ehloLines = readResponse(reader, setOf(250), "EHLO")

            if (!useSsl) {
                val supportsStartTls = ehloLines.any { it.contains("STARTTLS", ignoreCase = true) }
                if (!supportsStartTls) {
                    throw SmtpException("Server $cleanHost:$port does not advertise STARTTLS")
                }
                sendLine(writer, "STARTTLS")
                expectCode(reader, setOf(220), "STARTTLS")
                val tlsSocket = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(activeSocket, cleanHost, port, true) as SSLSocket
                tlsSocket.soTimeout = READ_TIMEOUT_MS
                tlsSocket.startHandshake()
                activeSocket = tlsSocket
                reader = BufferedReader(InputStreamReader(tlsSocket.getInputStream(), Charsets.UTF_8))
                writer = BufferedWriter(OutputStreamWriter(tlsSocket.getOutputStream(), Charsets.UTF_8))
                sendLine(writer, "EHLO otpmessages.local")
                ehloLines = readResponse(reader, setOf(250), "EHLO (TLS)")
            }

            val authLine = ehloLines.firstOrNull { it.uppercase(Locale.ROOT).contains("AUTH ") }.orEmpty()
            if (authLine.uppercase(Locale.ROOT).contains("PLAIN")) {
                val token = Base64.encodeToString("\u0000$username\u0000$password".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                sendLine(writer, "AUTH PLAIN $token")
                expectCode(reader, setOf(235), "AUTH PLAIN")
            } else {
                sendLine(writer, "AUTH LOGIN")
                expectCode(reader, setOf(334), "AUTH LOGIN")
                sendLine(writer, Base64.encodeToString(username.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
                expectCode(reader, setOf(334), "AUTH username")
                sendLine(writer, Base64.encodeToString(password.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
                expectCode(reader, setOf(235), "AUTH password")
            }

            sendLine(writer, "MAIL FROM:<$fromEmail>")
            expectCode(reader, setOf(250), "MAIL FROM")

            for (rcpt in allRecipients) {
                sendLine(writer, "RCPT TO:<$rcpt>")
                expectCode(reader, setOf(250, 251), "RCPT TO $rcpt")
            }

            sendLine(writer, "DATA")
            expectCode(reader, setOf(354), "DATA")

            val mime = buildRfc2822Message(
                fromEmail = fromEmail,
                toEmails = toEmails.map { it.trim() }.filter { it.isNotEmpty() },
                ccEmails = ccEmails.map { it.trim() }.filter { it.isNotEmpty() },
                subject = subject,
                bodyText = bodyText
            )
            // Dot-stuff lines beginning with '.'
            val stuffed = mime.replace("\r\n.", "\r\n..")
            writer.write(stuffed)
            if (!stuffed.endsWith("\r\n")) writer.write("\r\n")
            writer.write(".\r\n")
            writer.flush()
            expectCode(reader, setOf(250), "Message body")

            runCatching { sendLine(writer, "QUIT") }
        } catch (e: SmtpException) {
            throw e
        } catch (e: Exception) {
            throw SmtpException(e.message ?: e.javaClass.simpleName, isTransient = true)
        } finally {
            runCatching { activeSocket?.close() }
            runCatching { rawSocket.close() }
        }
    }

    fun buildRfc2822Message(
        fromEmail: String,
        toEmails: List<String>,
        ccEmails: List<String>,
        subject: String,
        bodyText: String
    ): String {
        val dateStr = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US).format(Date())
        val encodedSubject = "=?UTF-8?B?${Base64.encodeToString(subject.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)}?="
        val bodyBase64 = Base64.encodeToString(bodyText.toByteArray(Charsets.UTF_8), Base64.CRLF)
        return buildString {
            append("From: <").append(fromEmail).append(">\r\n")
            if (toEmails.isNotEmpty()) {
                append("To: ").append(toEmails.joinToString(", ")).append("\r\n")
            }
            if (ccEmails.isNotEmpty()) {
                append("Cc: ").append(ccEmails.joinToString(", ")).append("\r\n")
            }
            append("Date: ").append(dateStr).append("\r\n")
            append("Subject: ").append(encodedSubject).append("\r\n")
            append("MIME-Version: 1.0\r\n")
            append("Content-Type: text/plain; charset=UTF-8\r\n")
            append("Content-Transfer-Encoding: base64\r\n")
            append("\r\n")
            append(bodyBase64)
            if (!bodyBase64.endsWith("\r\n")) append("\r\n")
        }
    }

    private fun sendLine(writer: BufferedWriter, line: String) {
        writer.write(line)
        writer.write("\r\n")
        writer.flush()
    }

    private fun expectCode(reader: BufferedReader, expected: Set<Int>, step: String) {
        readResponse(reader, expected, step)
    }

    private fun readResponse(reader: BufferedReader, expected: Set<Int>, step: String): List<String> {
        val lines = mutableListOf<String>()
        var code = -1
        while (true) {
            val line = reader.readLine() ?: throw SmtpException("Connection closed at $step", isTransient = true)
            lines.add(line)
            if (line.length >= 3 && line[0].isDigit() && line[1].isDigit() && line[2].isDigit()) {
                code = line.substring(0, 3).toInt()
                if (line.length == 3 || line[3] == ' ') break
            } else {
                break
            }
        }
        if (code !in expected) {
            val isTransient = code in 400..499
            throw SmtpException("$step failed ($code): ${lines.lastOrNull().orEmpty()}", isTransient = isTransient)
        }
        return lines
    }
}
