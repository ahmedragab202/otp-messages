package org.fossify.messages.forwarding

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast

class ForwardingActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val logId = intent.getStringExtra(EXTRA_LOG_ID).orEmpty()
        val notifId = intent.getIntExtra(EXTRA_NOTIF_ID, -1)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

        when (intent.action) {
            ACTION_FORWARD_NOW -> {
                val entry = ForwardingStore.findLog(context, logId) ?: return
                ForwardingEngine.executeForward(context, entry)
                if (notifId != -1) nm?.cancel(notifId)
                Toast.makeText(context, "Forwarding OTP from ${entry.sender}...", Toast.LENGTH_SHORT).show()
            }
            ACTION_IGNORE -> {
                if (logId.isNotBlank()) {
                    ForwardingStore.updateLog(context, logId) {
                        it.copy(status = ForwardLogStatus.IGNORED, errorDetail = "Ignored by user")
                    }
                }
                if (notifId != -1) nm?.cancel(notifId)
            }
            ACTION_COPY_OTP -> {
                val code = intent.getStringExtra(EXTRA_CODE).orEmpty()
                if (code.isNotBlank()) {
                    val cfg = ForwardingStore.load(context).autoCopyConfig
                    AutoCopyManager.copyCode(
                        context = context,
                        code = code,
                        markSensitive = cfg.markSensitive,
                        autoClearSeconds = cfg.autoClearSeconds,
                        showToast = true
                    )
                }
            }
        }
    }

    companion object {
        const val ACTION_FORWARD_NOW = "org.fossify.messages.otp.ACTION_FORWARD_NOW"
        const val ACTION_IGNORE = "org.fossify.messages.otp.ACTION_IGNORE"
        const val ACTION_COPY_OTP = "org.fossify.messages.otp.ACTION_COPY_OTP"
        const val EXTRA_LOG_ID = "extra_log_id"
        const val EXTRA_NOTIF_ID = "extra_notif_id"
        const val EXTRA_CODE = "extra_code"
    }
}
