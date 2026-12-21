package org.fossify.messages.forwarding.ui

import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.card.MaterialCardView
import org.fossify.commons.extensions.updateTextColors
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.messages.activities.SimpleActivity
import org.fossify.messages.databinding.ActivityFilterTesterBinding
import org.fossify.messages.forwarding.ForwardingEngine
import org.fossify.messages.forwarding.ForwardingStore
import org.fossify.messages.forwarding.OtpClassifier
import org.fossify.messages.forwarding.SimInfoHelper

class FilterTesterActivity : SimpleActivity() {
    private val binding by viewBinding(ActivityFilterTesterBinding::inflate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        setupEdgeToEdge(padBottomImeAndSystem = listOf(binding.testerScroll))
        setupMaterialScrollListener(binding.testerScroll, binding.testerAppbar)
        setupTopAppBar(binding.testerAppbar, NavigationIcon.Arrow)

        val simOptions = listOf(
            -1 to "All SIMs",
            1 to SimInfoHelper.formatSlotFilter(this, 1),
            0 to SimInfoHelper.formatSlotFilter(this, 0)
        )
        binding.spDryRunSim.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            simOptions.map { it.second }
        )

        binding.btnRunSingleTest.setOnClickListener {
            val sender = binding.etTestSender.text?.toString().orEmpty()
            val body = binding.etTestBody.text?.toString().orEmpty()
            val res = OtpClassifier.classify(sender, body)
            val matchedRules = ForwardingStore.load(this).rules.filter { rule ->
                ForwardingEngine.ruleMatches(rule, rule.simSlotFilter.coerceAtLeast(0), sender, body, res, false)
            }
            binding.tvSingleResult.text = buildString {
                appendLine("MatchKind: ${res.matchKind}")
                appendLine("isOtp: ${res.isOtp}   score: ${res.score}")
                appendLine("Extracted Code: ${res.extractedCode ?: "(none)"}")
                appendLine("Ad Sender: ${res.isAdSender}")
                appendLine("Reason: ${res.reason}")
                appendLine("Matching Rules: ${if (matchedRules.isEmpty()) "(none)" else matchedRules.joinToString { it.name }}")
            }
        }

        binding.btnDryRunInbox.setOnClickListener {
            val slotFilter = simOptions[binding.spDryRunSim.selectedItemPosition].first
            runDryRun(slotFilter)
        }

        updateTextColors(binding.testerScroll)
    }

    private fun runDryRun(slotFilter: Int) {
        val container = binding.llDryRunResults
        container.removeAllViews()
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }

        val targetSubId = if (slotFilter >= 0) {
            SimInfoHelper.getActiveSims(this).firstOrNull { it.slotIndex == slotFilter }?.subscriptionId
        } else {
            null
        }

        val rows = mutableListOf<Triple<String, String, Int>>()
        runCatching {
            val selection = if (targetSubId != null) "sub_id = ?" else null
            val args = if (targetSubId != null) arrayOf(targetSubId.toString()) else null
            contentResolver.query(
                Uri.parse("content://sms/inbox"),
                arrayOf("address", "body", "sub_id"),
                selection, args, "date DESC LIMIT 50"
            )?.use { c ->
                while (c.moveToNext()) {
                    rows.add(Triple(c.getString(0).orEmpty(), c.getString(1).orEmpty(), c.getInt(2)))
                }
            }
        }.onFailure { err ->
            container.addView(TextView(this).apply {
                text = "Cannot read inbox: ${err.message}"
                textSize = 13f
            })
            return
        }

        val otpHits = rows.count { OtpClassifier.classify(it.first, it.second).isOtp }
        container.addView(TextView(this).apply {
            text = "Scanned ${rows.size} SMS -> $otpHits detected as OTP (dry-run only)"
            textSize = 13.5f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, dp(8))
        })

        for ((sender, body, subId) in rows) {
            val res = OtpClassifier.classify(sender, body)
            val card = MaterialCardView(this).apply {
                radius = dp(8).toFloat()
                cardElevation = dp(1).toFloat()
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }
            val tv = TextView(this).apply {
                val tag = if (res.isOtp) "[OTP: ${res.extractedCode}]" else if (res.matchKind.name == "PASSWORD_RESET_LINK") "[RESET LINK]" else "[SKIP]"
                val preview = OtpClassifier.maskBody(body, res.extractedCode)
                text = "$tag  $sender  (sub=$subId, score=${res.score}, ${res.reason})\n$preview"
                textSize = 12f
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }
            card.addView(tv)
            container.addView(card)
        }
        updateTextColors(container)
    }
}
