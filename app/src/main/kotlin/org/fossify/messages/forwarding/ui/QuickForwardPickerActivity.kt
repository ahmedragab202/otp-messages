package org.fossify.messages.forwarding.ui

import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.fossify.messages.forwarding.ForwardingActionReceiver
import org.fossify.messages.forwarding.ForwardingEngine
import org.fossify.messages.forwarding.ForwardingStore

/**
 * Dialog activity launched from Manual Approval notifications ("Pick To")
 * or Forwarding History so the user can choose one or multiple receivers on the fly.
 */
class QuickForwardPickerActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val logId = intent.getStringExtra(ForwardingActionReceiver.EXTRA_LOG_ID).orEmpty()
        val notifId = intent.getIntExtra(ForwardingActionReceiver.EXTRA_NOTIF_ID, -1)
        val entry = ForwardingStore.findLog(this, logId)
        if (entry == null) {
            Toast.makeText(this, "Entry not found", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val state = ForwardingStore.load(this)
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        layout.addView(TextView(this).apply {
            text = "From: ${entry.sender} (${entry.simLabel})\n${entry.maskedPreview}"
            textSize = 12.5f
            setPadding(0, 0, 0, dp(8))
        })

        val emailBoxes = mutableListOf<Pair<String, CheckBox>>()
        val phoneBoxes = mutableListOf<Pair<String, CheckBox>>()

        val candidateEmails = (entry.toEmails + state.recipientGroups.flatMap { it.emails }).distinct()
        val candidatePhones = (entry.smsNumbers + state.recipientGroups.flatMap { it.phoneNumbers }).distinct()

        for (email in candidateEmails) {
            val cb = CheckBox(this).apply {
                text = "Email: $email"
                isChecked = email in entry.toEmails
            }
            emailBoxes.add(email to cb)
            layout.addView(cb)
        }
        for (phone in candidatePhones) {
            val cb = CheckBox(this).apply {
                text = "SMS: $phone"
                isChecked = phone in entry.smsNumbers
            }
            phoneBoxes.add(phone to cb)
            layout.addView(cb)
        }

        val etExtraEmail = EditText(this).apply { hint = "Extra email (comma-separated, optional)" }
        val etExtraPhone = EditText(this).apply { hint = "Extra SMS number (optional)" }
        layout.addView(etExtraEmail)
        layout.addView(etExtraPhone)

        AlertDialog.Builder(this)
            .setTitle("Pick Receivers & Forward")
            .setView(layout)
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
                val senderAccountId = entry.senderAccountId.ifBlank {
                    state.senderAccounts.firstOrNull()?.id.orEmpty()
                }
                val updated = entry.copy(
                    toEmails = toEmails,
                    smsNumbers = smsNumbers,
                    senderAccountId = senderAccountId,
                    destinations = (toEmails + smsNumbers).joinToString(" | ")
                )
                ForwardingStore.updateLog(this, entry.id) { updated }
                ForwardingEngine.executeForward(
                    context = this,
                    entry = updated,
                    sendEmail = toEmails.isNotEmpty() && senderAccountId.isNotBlank(),
                    sendSms = smsNumbers.isNotEmpty()
                )
                if (notifId != -1) {
                    (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(notifId)
                }
                Toast.makeText(this, "Forwarding to ${updated.destinations}", Toast.LENGTH_SHORT).show()
                finish()
            }
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun parseCsv(raw: String): List<String> =
        raw.split(",", ";", "\n").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
}
