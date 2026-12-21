package org.fossify.messages.forwarding.ui

import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.fossify.messages.forwarding.ForwardLogEntry
import org.fossify.messages.forwarding.ForwardLogStatus
import org.fossify.messages.forwarding.ForwardingActionReceiver
import org.fossify.messages.forwarding.ForwardingEngine
import org.fossify.messages.forwarding.ForwardingStore
import org.fossify.messages.forwarding.OtpClassifier
import org.fossify.messages.forwarding.SimInfoHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dialog activity for picking one or multiple Email/SMS recipients and a sender account.
 * Supports two launch modes:
 *  1. Log Entry mode (`ForwardingActionReceiver.EXTRA_LOG_ID`) — from manual approval notifications or history.
 *  2. Direct Message mode (`EXTRA_DIRECT_*`) — from the in-thread Forward action on any SMS/MMS message.
 */
class QuickForwardPickerActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val state = ForwardingStore.load(this)
        val logId = intent.getStringExtra(ForwardingActionReceiver.EXTRA_LOG_ID).orEmpty()
        val notifId = intent.getIntExtra(ForwardingActionReceiver.EXTRA_NOTIF_ID, -1)
        val isDirectMode = logId.isBlank() && intent.hasExtra(EXTRA_DIRECT_BODY)

        val existingEntry: ForwardLogEntry? = if (!isDirectMode) {
            ForwardingStore.findLog(this, logId)
        } else {
            null
        }

        if (!isDirectMode && existingEntry == null) {
            Toast.makeText(this, "Entry not found", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val directBody = intent.getStringExtra(EXTRA_DIRECT_BODY).orEmpty()
        val directSender = intent.getStringExtra(EXTRA_DIRECT_SENDER).orEmpty()
        val directSenderName = intent.getStringExtra(EXTRA_DIRECT_SENDER_NAME).orEmpty()
        val directSubId = intent.getIntExtra(EXTRA_DIRECT_SUB_ID, -1)
        val directTimestampMs = intent.getLongExtra(EXTRA_DIRECT_TIMESTAMP_MS, System.currentTimeMillis())
        val directMessageId = intent.getLongExtra(EXTRA_DIRECT_MESSAGE_ID, -1L)

        val resolvedSim = if (isDirectMode) SimInfoHelper.resolveIncomingSim(this, directSubId) else null
        val displaySimLabel = if (isDirectMode) {
            resolvedSim?.label ?: if (directSubId >= 0) "sub:$directSubId" else "SMS"
        } else {
            existingEntry!!.simLabel
        }
        val displaySender = if (isDirectMode) directSender.ifBlank { "Unknown" } else existingEntry!!.sender
        val displayBody = if (isDirectMode) directBody else existingEntry!!.fullBody
        val classification = OtpClassifier.classify(displaySender, displayBody)
        val displayPreview = if (isDirectMode) {
            OtpClassifier.maskBody(directBody, classification.extractedCode)
        } else {
            existingEntry!!.maskedPreview
        }

        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }
        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        scroll.addView(layout)

        val otpBadge = if (!classification.extractedCode.isNullOrBlank()) {
            "\nDetected OTP: ${classification.extractedCode}"
        } else {
            ""
        }
        layout.addView(TextView(this).apply {
            text = "From: $displaySender ($displaySimLabel)$otpBadge\n$displayPreview"
            textSize = 12.5f
            setPadding(0, 0, 0, dp(10))
        })

        // Sender email account selector
        val senderAccounts = state.senderAccounts
        layout.addView(TextView(this).apply {
            text = "Sender Email Account"
            textSize = 12f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        val spSender = Spinner(this).apply {
            val labels = if (senderAccounts.isEmpty()) {
                listOf("(No email sender configured)")
            } else {
                senderAccounts.map { "${it.displayName} <${it.email}>" }
            }
            adapter = ArrayAdapter(
                this@QuickForwardPickerActivity,
                android.R.layout.simple_spinner_dropdown_item,
                labels
            )
            if (senderAccounts.isNotEmpty() && existingEntry != null) {
                val idx = senderAccounts.indexOfFirst { it.id == existingEntry.senderAccountId }
                if (idx >= 0) setSelection(idx)
            }
        }
        layout.addView(spSender)

        val cbOtpOnly = if (isDirectMode && !classification.extractedCode.isNullOrBlank()) {
            CheckBox(this).apply {
                text = "Send OTP + Sender only (unchecked = Full SMS)"
                isChecked = false
            }.also { layout.addView(it) }
        } else {
            null
        }

        val emailBoxes = mutableListOf<Pair<String, CheckBox>>()
        val phoneBoxes = mutableListOf<Pair<String, CheckBox>>()

        val precheckedEmails = existingEntry?.toEmails?.toSet().orEmpty()
        val precheckedPhones = existingEntry?.smsNumbers?.toSet().orEmpty()

        val candidateEmails = buildList {
            existingEntry?.toEmails?.let { addAll(it) }
            addAll(state.rules.flatMap { it.emailRecipients })
            addAll(state.recipientGroups.flatMap { it.emails })
        }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

        val candidatePhones = buildList {
            existingEntry?.smsNumbers?.let { addAll(it) }
            addAll(state.rules.flatMap { it.smsRecipients })
            addAll(state.recipientGroups.flatMap { it.phoneNumbers })
        }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

        if (candidateEmails.isNotEmpty() || candidatePhones.isNotEmpty()) {
            layout.addView(TextView(this).apply {
                text = "Saved Recipients"
                textSize = 12f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, dp(8), 0, dp(2))
            })
        }

        for (email in candidateEmails) {
            val cb = CheckBox(this).apply {
                text = "Email: $email"
                isChecked = !isDirectMode && email in precheckedEmails
            }
            emailBoxes.add(email to cb)
            layout.addView(cb)
        }
        for (phone in candidatePhones) {
            val cb = CheckBox(this).apply {
                text = "SMS: $phone"
                isChecked = !isDirectMode && phone in precheckedPhones
            }
            phoneBoxes.add(phone to cb)
            layout.addView(cb)
        }

        val etExtraEmail = EditText(this).apply {
            hint = "Extra email (comma-separated, optional)"
            inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        val etExtraPhone = EditText(this).apply {
            hint = "Extra SMS number (optional)"
            inputType = InputType.TYPE_CLASS_PHONE
        }
        layout.addView(etExtraEmail)
        layout.addView(etExtraPhone)

        AlertDialog.Builder(this)
            .setTitle(if (isDirectMode) "Forward via Email / SMS" else "Pick Receivers & Forward")
            .setView(scroll)
            .setPositiveButton("Send Now") { _, _ ->
                val toEmails = (emailBoxes.filter { it.second.isChecked }.map { it.first } +
                    parseCsv(etExtraEmail.text.toString())).distinct()
                val smsNumbers = (phoneBoxes.filter { it.second.isChecked }.map { it.first } +
                    parseCsv(etExtraPhone.text.toString())).distinct()

                if (toEmails.isEmpty() && smsNumbers.isEmpty()) {
                    Toast.makeText(this, "Pick at least one recipient", Toast.LENGTH_SHORT).show()
                    finish()
                    return@setPositiveButton
                }
                val selectedSenderAcctId = if (senderAccounts.isNotEmpty()) {
                    senderAccounts[spSender.selectedItemPosition.coerceIn(0, senderAccounts.lastIndex)].id
                } else {
                    ""
                }
                if (toEmails.isNotEmpty() && selectedSenderAcctId.isBlank()) {
                    Toast.makeText(this, "Add an Email Sender Account in Settings first", Toast.LENGTH_LONG).show()
                    finish()
                    return@setPositiveButton
                }

                val sendEmail = toEmails.isNotEmpty() && selectedSenderAcctId.isNotBlank()
                val sendSms = smsNumbers.isNotEmpty()
                val channelLabel = when {
                    sendEmail && sendSms -> "SMS+EMAIL"
                    sendEmail -> "EMAIL"
                    else -> "SMS"
                }

                val entryToSend = if (isDirectMode) {
                    val timeStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(directTimestampMs))
                    val fromDisplay = if (directSenderName.isNotBlank() && directSenderName != displaySender) {
                        "$directSenderName ($displaySender)"
                    } else {
                        displaySender
                    }
                    val payloadText = if (cbOtpOnly?.isChecked == true && !classification.extractedCode.isNullOrBlank()) {
                        "Sender: $fromDisplay\nOTP Code: ${classification.extractedCode}\nSIM: $displaySimLabel\nTime: $timeStr"
                    } else {
                        "Sender: $fromDisplay\nSIM: $displaySimLabel\nTime: $timeStr\n\n$directBody"
                    }
                    ForwardLogEntry(
                        id = ForwardingStore.newId("fwd"),
                        timestampMs = System.currentTimeMillis(),
                        messageId = directMessageId,
                        simLabel = displaySimLabel,
                        sender = displaySender,
                        ruleName = "Manual In-Thread Forward",
                        channel = channelLabel,
                        destinations = (toEmails + smsNumbers).joinToString(" | "),
                        maskedPreview = displayPreview,
                        extractedCode = classification.extractedCode,
                        fullBody = directBody,
                        status = ForwardLogStatus.QUEUED,
                        maxAgeMinutes = 0,
                        senderAccountId = selectedSenderAcctId,
                        toEmails = toEmails,
                        smsNumbers = smsNumbers,
                        outboundSmsSimSlot = -1,
                        subject = ForwardingEngine.buildSubject(displaySender, displaySimLabel, classification),
                        payloadText = payloadText
                    ).also { ForwardingStore.appendLog(this, it) }
                } else {
                    existingEntry!!.copy(
                        toEmails = toEmails,
                        smsNumbers = smsNumbers,
                        senderAccountId = selectedSenderAcctId,
                        channel = channelLabel,
                        destinations = (toEmails + smsNumbers).joinToString(" | ")
                    ).also { updated -> ForwardingStore.updateLog(this, existingEntry.id) { updated } }
                }

                ForwardingEngine.executeForward(
                    context = this,
                    entry = entryToSend,
                    sendEmail = sendEmail,
                    sendSms = sendSms
                )
                if (notifId != -1) {
                    (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(notifId)
                }
                Toast.makeText(this, "Forwarding to ${entryToSend.destinations}", Toast.LENGTH_SHORT).show()
                finish()
            }
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun parseCsv(raw: String): List<String> =
        raw.split(",", ";", "\n").map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    companion object {
        const val EXTRA_DIRECT_MESSAGE_ID = "extra_direct_message_id"
        const val EXTRA_DIRECT_SENDER = "extra_direct_sender"
        const val EXTRA_DIRECT_SENDER_NAME = "extra_direct_sender_name"
        const val EXTRA_DIRECT_BODY = "extra_direct_body"
        const val EXTRA_DIRECT_SUB_ID = "extra_direct_sub_id"
        const val EXTRA_DIRECT_TIMESTAMP_MS = "extra_direct_timestamp_ms"
    }
}
