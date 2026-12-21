package org.fossify.messages.forwarding.ui

import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import org.fossify.commons.extensions.updateTextColors
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.messages.activities.SimpleActivity
import org.fossify.messages.databinding.ActivityForwardingListBinding
import org.fossify.messages.forwarding.ForwardingStore
import org.fossify.messages.forwarding.SimInfoHelper

class ForwardingRulesActivity : SimpleActivity() {
    private val binding by viewBinding(ActivityForwardingListBinding::inflate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        binding.listToolbar.title = "Forwarding Rules"
        setupEdgeToEdge(padBottomImeAndSystem = listOf(binding.listScroll))
        setupMaterialScrollListener(binding.listScroll, binding.listAppbar)

        binding.listFab.setOnClickListener {
            startActivity(Intent(this, RuleEditorActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        setupTopAppBar(binding.listAppbar, NavigationIcon.Arrow)
        renderRules()
        updateTextColors(binding.listContainer)
    }

    private fun renderRules() {
        val container = binding.listContainer
        container.removeAllViews()
        val state = ForwardingStore.load(this)
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }

        if (state.rules.isEmpty()) {
            val empty = TextView(this).apply {
                text = "No forwarding rules yet. Tap the button below to create one."
                textSize = 14f
                setPadding(dp(4), dp(24), dp(4), dp(24))
            }
            container.addView(empty)
            return
        }

        for (rule in state.rules) {
            val card = MaterialCardView(this).apply {
                radius = dp(12).toFloat()
                cardElevation = dp(1).toFloat()
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
                setOnClickListener {
                    startActivity(
                        Intent(this@ForwardingRulesActivity, RuleEditorActivity::class.java)
                            .putExtra(RuleEditorActivity.EXTRA_RULE_ID, rule.id)
                    )
                }
            }
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            val sw = MaterialSwitch(this).apply {
                text = rule.name
                textSize = 15f
                isChecked = rule.enabled
                setOnCheckedChangeListener { _, checked ->
                    ForwardingStore.upsertRule(this@ForwardingRulesActivity, rule.copy(enabled = checked))
                }
            }
            val channels = buildList {
                if (rule.forwardViaEmail) add("Email")
                if (rule.forwardViaSms) add("SMS")
            }.joinToString("+").ifBlank { "No channel" }

            val meta = TextView(this).apply {
                text = "${SimInfoHelper.formatSlotFilter(this@ForwardingRulesActivity, rule.simSlotFilter)}  •  ${rule.filterMode.label}\n${rule.sendMode.label}  •  $channels  •  ${rule.payloadFormat.label}"
                textSize = 12.5f
                setPadding(0, dp(4), 0, 0)
            }
            inner.addView(sw)
            inner.addView(meta)
            card.addView(inner)
            container.addView(card)
        }
    }
}
