package org.fossify.messages.forwarding.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.card.MaterialCardView
import org.fossify.commons.extensions.updateTextColors
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.messages.activities.SimpleActivity
import org.fossify.messages.databinding.ActivityForwardingListBinding
import org.fossify.messages.forwarding.ForwardLogStatus
import org.fossify.messages.forwarding.ForwardingActionReceiver
import org.fossify.messages.forwarding.ForwardingEngine
import org.fossify.messages.forwarding.ForwardingStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ForwardingLogActivity : SimpleActivity() {
    private val binding by viewBinding(ActivityForwardingListBinding::inflate)
    private val dateFmt = SimpleDateFormat("MMM dd HH:mm:ss", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        binding.listToolbar.title = "Forwarding History"
        setupEdgeToEdge(padBottomImeAndSystem = listOf(binding.listScroll))
        setupMaterialScrollListener(binding.listScroll, binding.listAppbar)

        binding.listFab.visibility = View.GONE
    }

    override fun onResume() {
        super.onResume()
        setupTopAppBar(binding.listAppbar, NavigationIcon.Arrow)
        renderLogs()
        updateTextColors(binding.listContainer)
    }

    private fun renderLogs() {
        val container = binding.listContainer
        container.removeAllViews()
        val logs = ForwardingStore.load(this).logs
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }

        if (logs.isNotEmpty()) {
            container.addView(Button(this).apply {
                text = "Clear History (${logs.size})"
                setOnClickListener {
                    ForwardingStore.clearLogs(this@ForwardingLogActivity)
                    renderLogs()
                }
            })
        } else {
            container.addView(TextView(this).apply {
                text = "No forwarding or auto-copy events logged yet."
                textSize = 14f
                setPadding(dp(4), dp(20), dp(4), dp(20))
            })
            return
        }

        for (entry in logs) {
            val card = MaterialCardView(this).apply {
                radius = dp(10).toFloat()
                cardElevation = dp(1).toFloat()
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            val header = "${entry.status.name}  •  ${dateFmt.format(Date(entry.timestampMs))}  •  ${entry.channel}"
            val detail = buildString {
                appendLine("${entry.sender}  (${entry.simLabel})")
                if (entry.destinations.isNotBlank()) appendLine("To: ${entry.destinations}")
                if (entry.maskedPreview.isNotBlank()) appendLine(entry.maskedPreview)
                if (entry.errorDetail.isNotBlank()) append("Note: ${entry.errorDetail}")
            }.trimEnd()

            inner.addView(TextView(this).apply {
                text = header
                textSize = 12f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            inner.addView(TextView(this).apply {
                text = detail
                textSize = 12.5f
                setPadding(0, dp(3), 0, 0)
            })

            if (entry.status == ForwardLogStatus.PENDING_MANUAL || entry.status == ForwardLogStatus.FAILED) {
                val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                val sendBtn = Button(this).apply {
                    text = if (entry.status == ForwardLogStatus.FAILED) "Retry" else "Forward Now"
                    setOnClickListener {
                        ForwardingEngine.executeForward(this@ForwardingLogActivity, entry)
                        Toast.makeText(this@ForwardingLogActivity, "Queued...", Toast.LENGTH_SHORT).show()
                        renderLogs()
                    }
                }
                val pickBtn = Button(this).apply {
                    text = "Pick To"
                    setOnClickListener {
                        startActivity(
                            Intent(this@ForwardingLogActivity, QuickForwardPickerActivity::class.java)
                                .putExtra(ForwardingActionReceiver.EXTRA_LOG_ID, entry.id)
                        )
                    }
                }
                btnRow.addView(sendBtn)
                btnRow.addView(pickBtn)
                inner.addView(btnRow)
            }

            card.addView(inner)
            container.addView(card)
        }
    }
}
