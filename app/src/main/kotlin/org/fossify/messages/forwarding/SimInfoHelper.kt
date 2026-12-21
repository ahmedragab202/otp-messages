package org.fossify.messages.forwarding

import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SubscriptionManager

data class ActiveSimInfo(
    val slotIndex: Int,
    val subscriptionId: Int,
    val displayName: String,
    val carrierName: String,
    val ownNumber: String
) {
    val label: String
        get() {
            val name = displayName.ifBlank { carrierName }.ifBlank { "SIM" }
            return "SIM ${slotIndex + 1} ($name)"
        }
}

object SimInfoHelper {

    fun extractSubscriptionId(intent: Intent): Int {
        val extras = intent.extras ?: return -1
        val keys = listOf(
            "subscription",
            "android.telephony.extra.SUBSCRIPTION_INDEX",
            "simId",
            "sub_id"
        )
        for (key in keys) {
            val value = extras.getInt(key, -1)
            if (value >= 0) return value
        }
        // Fallback: some OEMs pass slot index directly
        val slot = extras.getInt("slot", -1)
        if (slot >= 0) return -100 - slot // sentinel for slot fallback
        return -1
    }

    fun getActiveSims(context: Context): List<ActiveSimInfo> {
        return try {
            val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                ?: return emptyList()
            val list = sm.activeSubscriptionInfoList ?: return emptyList()
            list.sortedBy { it.simSlotIndex }.map { info ->
                val number = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        sm.getPhoneNumber(info.subscriptionId)
                    } else {
                        @Suppress("DEPRECATION")
                        info.number.orEmpty()
                    }
                }.getOrDefault("")
                ActiveSimInfo(
                    slotIndex = info.simSlotIndex,
                    subscriptionId = info.subscriptionId,
                    displayName = info.displayName?.toString().orEmpty(),
                    carrierName = info.carrierName?.toString().orEmpty(),
                    ownNumber = number
                )
            }
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    fun resolveIncomingSim(context: Context, rawSubId: Int): ActiveSimInfo? {
        val sims = getActiveSims(context)
        if (rawSubId <= -100) {
            val slot = -(rawSubId + 100)
            return sims.firstOrNull { it.slotIndex == slot }
        }
        return if (rawSubId >= 0) {
            sims.firstOrNull { it.subscriptionId == rawSubId }
        } else {
            null
        }
    }

    fun resolveSubscriptionIdForSlot(context: Context, slotIndex: Int): Int {
        if (slotIndex < 0) return SubscriptionManager.getDefaultSmsSubscriptionId()
        return getActiveSims(context).firstOrNull { it.slotIndex == slotIndex }?.subscriptionId
            ?: SubscriptionManager.getDefaultSmsSubscriptionId()
    }

    fun formatSlotFilter(context: Context, slotFilter: Int): String {
        if (slotFilter < 0) return "Any SIM"
        val match = getActiveSims(context).firstOrNull { it.slotIndex == slotFilter }
        return match?.label ?: "SIM ${slotFilter + 1}"
    }

    fun normalizePhoneDigits(phone: String): String {
        val digits = OtpClassifier.normalizeDigits(phone).filter { it.isDigit() }
        return if (digits.length > 9) digits.takeLast(9) else digits
    }
}
