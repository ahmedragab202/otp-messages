package org.fossify.messages.forwarding

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.widget.Toast

/**
 * Copies detected OTP codes straight to Android's clipboard from the incoming
 * SMS_DELIVER trigger (AOSP allows OP_WRITE_CLIPBOARD without window focus).
 * Supports optional sensitive preview masking and timed auto-clear.
 */
object AutoCopyManager {
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastCopiedCode: String? = null

    @Volatile
    private var clearRunnable: Runnable? = null

    fun maybeAutoCopy(
        context: Context,
        simSlotIndex: Int,
        simLabel: String,
        sender: String,
        classification: ClassificationResult
    ): Boolean {
        if (!classification.isOtp || classification.extractedCode.isNullOrBlank()) return false
        val config = ForwardingStore.load(context).autoCopyConfig
        if (!config.enabled) return false
        if (config.simSlotFilter >= 0 && simSlotIndex >= 0 && config.simSlotFilter != simSlotIndex) {
            return false
        }
        if (config.simSlotFilter >= 0 && simSlotIndex < 0) {
            // SIM could not be determined; skip to respect explicit SIM gate
            return false
        }

        copyCode(
            context = context,
            code = classification.extractedCode,
            markSensitive = config.markSensitive,
            autoClearSeconds = config.autoClearSeconds,
            showToast = config.showToast
        )

        ForwardingStore.appendLog(
            context,
            ForwardLogEntry(
                id = ForwardingStore.newId("clip"),
                timestampMs = System.currentTimeMillis(),
                simLabel = simLabel,
                sender = sender,
                ruleName = "Auto-Copy OTP",
                channel = "CLIPBOARD",
                destinations = "Keyboard Clipboard",
                maskedPreview = OtpClassifier.maskCode(classification.extractedCode),
                extractedCode = classification.extractedCode,
                status = ForwardLogStatus.AUTO_COPIED
            )
        )
        return true
    }

    fun copyCode(
        context: Context,
        code: String,
        markSensitive: Boolean = false,
        autoClearSeconds: Int = 60,
        showToast: Boolean = true
    ) {
        val appContext = context.applicationContext
        mainHandler.post {
            runCatching {
                val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    ?: return@post
                val clip = ClipData.newPlainText("OTP Code", code)
                if (markSensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    clip.description.extras = PersistableBundle().apply {
                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    }
                }
                cm.setPrimaryClip(clip)
                lastCopiedCode = code
                if (showToast) {
                    val toastText = if (markSensitive) "OTP copied to clipboard" else "OTP copied: $code"
                    Toast.makeText(appContext, toastText, Toast.LENGTH_SHORT).show()
                }
                clearRunnable?.let { mainHandler.removeCallbacks(it) }
                if (autoClearSeconds > 0) {
                    val runnable = Runnable {
                        runCatching {
                            if (lastCopiedCode == code) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                    cm.clearPrimaryClip()
                                } else {
                                    cm.setPrimaryClip(ClipData.newPlainText("", ""))
                                }
                                lastCopiedCode = null
                            }
                        }
                    }
                    clearRunnable = runnable
                    mainHandler.postDelayed(runnable, autoClearSeconds * 1000L)
                }
            }
        }
    }
}
