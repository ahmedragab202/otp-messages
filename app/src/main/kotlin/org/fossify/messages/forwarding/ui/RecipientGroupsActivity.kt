package org.fossify.messages.forwarding.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.ContactsContract
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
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
import org.fossify.messages.forwarding.ForwardingStore
import org.fossify.messages.forwarding.RecipientGroup

class RecipientGroupsActivity : SimpleActivity() {
    private val binding by viewBinding(ActivityForwardingListBinding::inflate)
    private var pendingEmailTarget: EditText? = null
    private var pendingPhoneTarget: EditText? = null

    private val pickEmailLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            val uri = res.data?.data ?: return@registerForActivityResult
            runCatching {
                contentResolver.query(
                    uri,
                    arrayOf(ContactsContract.CommonDataKinds.Email.ADDRESS),
                    null, null, null
                )?.use { c ->
                    if (c.moveToFirst()) {
                        pendingEmailTarget?.let { appendCsv(it, c.getString(0).orEmpty()) }
                    }
                }
            }
        }

    private val pickPhoneLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            val uri = res.data?.data ?: return@registerForActivityResult
            runCatching {
                contentResolver.query(
                    uri,
                    arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                    null, null, null
                )?.use { c ->
                    if (c.moveToFirst()) {
                        pendingPhoneTarget?.let { appendCsv(it, c.getString(0).orEmpty()) }
                    }
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        binding.listToolbar.title = "Recipient Groups"
        setupEdgeToEdge(padBottomImeAndSystem = listOf(binding.listScroll))
        setupMaterialScrollListener(binding.listScroll, binding.listAppbar)

        binding.listFab.setOnClickListener { showGroupEditor(null) }
    }

    override fun onResume() {
        super.onResume()
        setupTopAppBar(binding.listAppbar, NavigationIcon.Arrow)
        renderGroups()
        updateTextColors(binding.listContainer)
    }

    private fun renderGroups() {
        val container = binding.listContainer
        container.removeAllViews()
        val groups = ForwardingStore.load(this).recipientGroups
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }

        if (groups.isEmpty()) {
            container.addView(TextView(this).apply {
                text = "No recipient groups yet. Tap below to create one (e.g. IT Team)."
                textSize = 14f
                setPadding(dp(4), dp(20), dp(4), dp(20))
            })
            return
        }

        for (group in groups) {
            val card = MaterialCardView(this).apply {
                radius = dp(12).toFloat()
                cardElevation = dp(1).toFloat()
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
                setOnClickListener { showGroupEditor(group) }
            }
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            inner.addView(TextView(this).apply {
                text = group.name
                textSize = 15f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            inner.addView(TextView(this).apply {
                val toText = if (group.emails.isNotEmpty()) "To: ${group.emails.joinToString(", ")}" else "To: (none)"
                val ccText = if (group.ccEmails.isNotEmpty()) "\nCC: ${group.ccEmails.joinToString(", ")}" else ""
                val smsText = if (group.phoneNumbers.isNotEmpty()) "\nSMS: ${group.phoneNumbers.joinToString(", ")}" else ""
                text = "$toText$ccText$smsText"
                textSize = 12.5f
                setPadding(0, dp(4), 0, 0)
            })
            card.addView(inner)
            container.addView(card)
        }
    }

    private fun showGroupEditor(existing: RecipientGroup?) {
        val g = existing ?: RecipientGroup(id = ForwardingStore.newId("grp"), name = "")
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val etName = EditText(this).apply {
            hint = "Group Name (e.g. IT Team)"
            setText(g.name)
        }
        val etEmails = EditText(this).apply {
            hint = "To Emails (comma-separated)"
            setText(g.emails.joinToString(", "))
        }
        val etCc = EditText(this).apply {
            hint = "CC Emails (comma-separated)"
            setText(g.ccEmails.joinToString(", "))
        }
        val etPhones = EditText(this).apply {
            hint = "SMS Phone Numbers (comma-separated)"
            setText(g.phoneNumbers.joinToString(", "))
        }
        val btnPickEmail = Button(this).apply {
            text = "+ Pick Email from Contacts"
            setOnClickListener {
                pendingEmailTarget = etEmails
                pickEmailLauncher.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Email.CONTENT_URI))
            }
        }
        val btnPickPhone = Button(this).apply {
            text = "+ Pick Phone from Contacts"
            setOnClickListener {
                pendingPhoneTarget = etPhones
                pickPhoneLauncher.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI))
            }
        }
        layout.addView(etName)
        layout.addView(etEmails)
        layout.addView(btnPickEmail)
        layout.addView(etCc)
        layout.addView(etPhones)
        layout.addView(btnPickPhone)

        val builder = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "New Recipient Group" else "Edit Group")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                val updated = g.copy(
                    name = etName.text.toString().trim().ifBlank { "Group" },
                    emails = parseCsv(etEmails.text.toString()),
                    ccEmails = parseCsv(etCc.text.toString()),
                    phoneNumbers = parseCsv(etPhones.text.toString())
                )
                ForwardingStore.upsertGroup(this, updated)
                renderGroups()
                Toast.makeText(this, "Saved ${updated.name}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
        if (existing != null) {
            builder.setNeutralButton("Delete") { _, _ ->
                ForwardingStore.deleteGroup(this, existing.id)
                renderGroups()
            }
        }
        builder.show()
    }

    private fun parseCsv(raw: String): List<String> =
        raw.split(",", ";", "\n").map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    private fun appendCsv(target: EditText, value: String) {
        if (value.isBlank()) return
        val merged = (parseCsv(target.text.toString()) + value.trim()).distinct()
        target.setText(merged.joinToString(", "))
    }
}
