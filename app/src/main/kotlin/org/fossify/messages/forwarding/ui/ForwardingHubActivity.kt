package org.fossify.messages.forwarding.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import org.fossify.commons.extensions.updateTextColors
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.messages.activities.SimpleActivity
import org.fossify.messages.databinding.ActivityForwardingHubBinding
import org.fossify.messages.forwarding.ForwardingStore
import org.fossify.messages.forwarding.SimInfoHelper

class ForwardingHubActivity : SimpleActivity() {
    private val binding by viewBinding(ActivityForwardingHubBinding::inflate)
    private var suppressSpinnerEvents = false

    private val clearOptions = listOf(
        0 to "Never auto-clear",
        30 to "30 seconds",
        60 to "60 seconds",
        120 to "2 minutes",
        300 to "5 minutes"
    )

    private val exportRulesLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri == null) return@registerForActivityResult
            runCatching {
                val json = ForwardingStore.exportRulesJson(this)
                contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                Toast.makeText(this, "Rules exported (credentials excluded)", Toast.LENGTH_LONG).show()
            }.onFailure {
                Toast.makeText(this, "Export failed: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }

    private val importRulesLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            runCatching {
                val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    ?: error("Unable to read file")
                val count = ForwardingStore.importRulesJson(this, raw)
                refreshSummary()
                Toast.makeText(this, "Imported $count rule(s)", Toast.LENGTH_LONG).show()
            }.onFailure {
                Toast.makeText(this, "Import failed: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        setupEdgeToEdge(padBottomImeAndSystem = listOf(binding.fwdScroll))
        setupMaterialScrollListener(binding.fwdScroll, binding.fwdAppbar)
        wireButtons()
    }

    override fun onResume() {
        super.onResume()
        setupTopAppBar(binding.fwdAppbar, NavigationIcon.Arrow)
        refreshSummary()
        updateTextColors(binding.fwdContainer)
    }

    private fun refreshSummary() {
        val sims = SimInfoHelper.getActiveSims(this)
        binding.tvSimSummary.text = if (sims.isEmpty()) {
            "Grant Phone permission or insert SIM to display active carriers."
        } else {
            sims.joinToString("\n") { info ->
                val num = if (info.ownNumber.isNotBlank()) "  •  ${info.ownNumber}" else ""
                "${info.label}  [subId=${info.subscriptionId}]$num"
            }
        }

        val state = ForwardingStore.load(this)
        val activeRules = state.rules.count { it.enabled }
        binding.btnRules.text = "Forwarding Rules ($activeRules/${state.rules.size} active)"
        binding.btnEmailAccounts.text = "Email Sender Accounts (${state.senderAccounts.size})"
        binding.btnGroups.text = "Recipient Groups (${state.recipientGroups.size})"
        binding.btnLogs.text = "Forwarding History & Retry (${state.logs.size})"

        suppressSpinnerEvents = true
        val cfg = state.autoCopyConfig
        binding.swAutocopyEnabled.isChecked = cfg.enabled
        binding.swAutocopySensitive.isChecked = cfg.markSensitive
        binding.swAutocopyToast.isChecked = cfg.showToast

        val simOptions = listOf(
            -1 to "Both / Any SIM",
            0 to SimInfoHelper.formatSlotFilter(this, 0),
            1 to SimInfoHelper.formatSlotFilter(this, 1)
        )
        binding.spAutocopySim.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            simOptions.map { it.second }
        )
        binding.spAutocopySim.setSelection(simOptions.indexOfFirst { it.first == cfg.simSlotFilter }.coerceAtLeast(0))

        binding.spAutocopyClear.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            clearOptions.map { it.second }
        )
        binding.spAutocopyClear.setSelection(clearOptions.indexOfFirst { it.first == cfg.autoClearSeconds }.coerceAtLeast(2))
        suppressSpinnerEvents = false

        val saveAutoCopy = {
            if (!suppressSpinnerEvents) {
                val simIdx = binding.spAutocopySim.selectedItemPosition.coerceIn(0, simOptions.lastIndex)
                val clrIdx = binding.spAutocopyClear.selectedItemPosition.coerceIn(0, clearOptions.lastIndex)
                ForwardingStore.saveAutoCopyConfig(
                    this,
                    cfg.copy(
                        enabled = binding.swAutocopyEnabled.isChecked,
                        simSlotFilter = simOptions[simIdx].first,
                        markSensitive = binding.swAutocopySensitive.isChecked,
                        autoClearSeconds = clearOptions[clrIdx].first,
                        showToast = binding.swAutocopyToast.isChecked
                    )
                )
            }
        }

        binding.swAutocopyEnabled.setOnCheckedChangeListener { _, _ -> saveAutoCopy() }
        binding.swAutocopySensitive.setOnCheckedChangeListener { _, _ -> saveAutoCopy() }
        binding.swAutocopyToast.setOnCheckedChangeListener { _, _ -> saveAutoCopy() }

        val spinnerListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = saveAutoCopy()
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        binding.spAutocopySim.onItemSelectedListener = spinnerListener
        binding.spAutocopyClear.onItemSelectedListener = spinnerListener
    }

    private fun wireButtons() {
        binding.btnRules.setOnClickListener {
            startActivity(Intent(this, ForwardingRulesActivity::class.java))
        }
        binding.btnEmailAccounts.setOnClickListener {
            startActivity(Intent(this, EmailAccountsActivity::class.java))
        }
        binding.btnGroups.setOnClickListener {
            startActivity(Intent(this, RecipientGroupsActivity::class.java))
        }
        binding.btnTester.setOnClickListener {
            startActivity(Intent(this, FilterTesterActivity::class.java))
        }
        binding.btnLogs.setOnClickListener {
            startActivity(Intent(this, ForwardingLogActivity::class.java))
        }
        binding.btnExportRules.setOnClickListener {
            exportRulesLauncher.launch("otp-messages-rules.json")
        }
        binding.btnImportRules.setOnClickListener {
            importRulesLauncher.launch(arrayOf("application/json", "*/*"))
        }
    }
}
