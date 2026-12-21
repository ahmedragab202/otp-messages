package org.fossify.messages.forwarding.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.ContactsContract
import android.view.View
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import org.fossify.commons.extensions.updateTextColors
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.messages.activities.SimpleActivity
import org.fossify.messages.databinding.ActivityRuleEditorBinding
import org.fossify.messages.forwarding.FilterMode
import org.fossify.messages.forwarding.ForwardingRule
import org.fossify.messages.forwarding.ForwardingStore
import org.fossify.messages.forwarding.PayloadFormat
import org.fossify.messages.forwarding.SendMode
import org.fossify.messages.forwarding.SimInfoHelper

class RuleEditorActivity : SimpleActivity() {
    private val binding by viewBinding(ActivityRuleEditorBinding::inflate)
    private var editingRule: ForwardingRule? = null
    private val groupCheckboxes = mutableListOf<Pair<String, CheckBox>>()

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
                        appendCsv(binding.etToEmails, c.getString(0).orEmpty())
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
                        appendCsv(binding.etSmsNumbers, c.getString(0).orEmpty())
                    }
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        setupEdgeToEdge(padBottomImeAndSystem = listOf(binding.ruleScroll))
        setupMaterialScrollListener(binding.ruleScroll, binding.ruleAppbar)
        setupTopAppBar(binding.ruleAppbar, NavigationIcon.Arrow)

        val ruleId = intent.getStringExtra(EXTRA_RULE_ID)
        val state = ForwardingStore.load(this)
        editingRule = state.rules.firstOrNull { it.id == ruleId }
        val r = editingRule ?: ForwardingRule(
            id = ForwardingStore.newId("rule"),
            name = "New OTP Rule",
            enabled = true,
            simSlotFilter = 1
        )

        val triggerSimOpts = listOf(
            -1 to "Any SIM",
            0 to SimInfoHelper.formatSlotFilter(this, 0),
            1 to SimInfoHelper.formatSlotFilter(this, 1)
        )
        val outboundSimOpts = listOf(
            -1 to "Default SMS SIM",
            0 to SimInfoHelper.formatSlotFilter(this, 0),
            1 to SimInfoHelper.formatSlotFilter(this, 1)
        )
        val filterModes = FilterMode.entries
        val sendModes = SendMode.entries
        val payloadModes = PayloadFormat.entries
        val accounts = state.senderAccounts

        binding.spTriggerSim.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, triggerSimOpts.map { it.second })
        binding.spOutboundSim.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, outboundSimOpts.map { it.second })
        binding.spFilterMode.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, filterModes.map { it.label })
        binding.spSendMode.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, sendModes.map { it.label })
        binding.spPayloadFormat.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, payloadModes.map { it.label })

        val acctLabels = if (accounts.isEmpty()) listOf("(Add an Email Sender Account first)") else accounts.map { "${it.displayName} <${it.email}>" }
        binding.spSenderAccount.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, acctLabels)

        binding.etRuleName.setText(r.name)
        binding.swRuleEnabled.isChecked = r.enabled
        binding.spTriggerSim.setSelection(triggerSimOpts.indexOfFirst { it.first == r.simSlotFilter }.coerceAtLeast(0))
        binding.spOutboundSim.setSelection(outboundSimOpts.indexOfFirst { it.first == r.outboundSmsSimSlot }.coerceAtLeast(0))
        binding.spFilterMode.setSelection(filterModes.indexOf(r.filterMode).coerceAtLeast(0))
        binding.swBlockAd.isChecked = r.blockAdSenders
        binding.swIgnoreContacts.isChecked = r.ignoreSavedContacts
        binding.etAllowlist.setText(r.senderAllowlist.joinToString(", "))
        binding.etDenylist.setText(r.senderDenylist.joinToString(", "))
        binding.etCustomRegex.setText(r.customRegex)
        binding.spSendMode.setSelection(sendModes.indexOf(r.sendMode).coerceAtLeast(0))
        binding.spPayloadFormat.setSelection(payloadModes.indexOf(r.payloadFormat).coerceAtLeast(0))
        binding.swViaEmail.isChecked = r.forwardViaEmail
        if (accounts.isNotEmpty()) {
            binding.spSenderAccount.setSelection(accounts.indexOfFirst { it.id == r.senderAccountId }.coerceAtLeast(0))
        }
        binding.etToEmails.setText(r.emailRecipients.joinToString(", "))
        binding.etCcEmails.setText(r.ccRecipients.joinToString(", "))
        binding.etTtlMinutes.setText(r.maxAgeMinutes.toString())
        binding.swViaSms.isChecked = r.forwardViaSms
        binding.etSmsNumbers.setText(r.smsRecipients.joinToString(", "))

        groupCheckboxes.clear()
        binding.llGroupsContainer.removeAllViews()
        for (group in state.recipientGroups) {
            val cb = CheckBox(this).apply {
                text = "${group.name} (${group.emails.size} email, ${group.phoneNumbers.size} SMS)"
                isChecked = group.id in r.recipientGroupIds
            }
            groupCheckboxes.add(group.id to cb)
            binding.llGroupsContainer.addView(cb)
        }

        binding.btnPickEmailContact.setOnClickListener {
            pickEmailLauncher.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Email.CONTENT_URI))
        }
        binding.btnPickPhoneContact.setOnClickListener {
            pickPhoneLauncher.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI))
        }

        binding.btnSaveRule.setOnClickListener {
            val selectedAcctId = accounts.getOrNull(binding.spSenderAccount.selectedItemPosition)?.id.orEmpty()
            val updated = r.copy(
                name = binding.etRuleName.text?.toString()?.trim().orEmpty().ifBlank { "OTP Rule" },
                enabled = binding.swRuleEnabled.isChecked,
                simSlotFilter = triggerSimOpts[binding.spTriggerSim.selectedItemPosition].first,
                filterMode = filterModes[binding.spFilterMode.selectedItemPosition],
                blockAdSenders = binding.swBlockAd.isChecked,
                ignoreSavedContacts = binding.swIgnoreContacts.isChecked,
                senderAllowlist = parseCsv(binding.etAllowlist.text?.toString().orEmpty()),
                senderDenylist = parseCsv(binding.etDenylist.text?.toString().orEmpty()),
                customRegex = binding.etCustomRegex.text?.toString()?.trim().orEmpty(),
                sendMode = sendModes[binding.spSendMode.selectedItemPosition],
                payloadFormat = payloadModes[binding.spPayloadFormat.selectedItemPosition],
                forwardViaEmail = binding.swViaEmail.isChecked,
                senderAccountId = selectedAcctId,
                emailRecipients = parseCsv(binding.etToEmails.text?.toString().orEmpty()),
                ccRecipients = parseCsv(binding.etCcEmails.text?.toString().orEmpty()),
                maxAgeMinutes = binding.etTtlMinutes.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: 10,
                forwardViaSms = binding.swViaSms.isChecked,
                outboundSmsSimSlot = outboundSimOpts[binding.spOutboundSim.selectedItemPosition].first,
                smsRecipients = parseCsv(binding.etSmsNumbers.text?.toString().orEmpty()),
                recipientGroupIds = groupCheckboxes.filter { it.second.isChecked }.map { it.first }
            )
            ForwardingStore.upsertRule(this, updated)
            Toast.makeText(this, "Rule saved", Toast.LENGTH_SHORT).show()
            finish()
        }

        binding.btnDeleteRule.visibility = if (editingRule != null) View.VISIBLE else View.GONE
        binding.btnDeleteRule.setOnClickListener {
            editingRule?.let { ForwardingStore.deleteRule(this, it.id) }
            Toast.makeText(this, "Rule deleted", Toast.LENGTH_SHORT).show()
            finish()
        }

        updateTextColors(binding.ruleScroll)
    }

    private fun parseCsv(raw: String): List<String> =
        raw.split(",", ";", "\n").map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    private fun appendCsv(target: android.widget.EditText, value: String) {
        if (value.isBlank()) return
        val existing = parseCsv(target.text?.toString().orEmpty())
        val merged = (existing + value.trim()).distinct()
        target.setText(merged.joinToString(", "))
    }

    companion object {
        const val EXTRA_RULE_ID = "extra_rule_id"
    }
}
