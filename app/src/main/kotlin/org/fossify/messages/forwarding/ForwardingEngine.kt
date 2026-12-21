package org.fossify.messages.forwarding

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SmsManager
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import org.fossify.commons.extensions.getMyContactsCursor
import org.fossify.commons.helpers.ContactLookupResult
import org.fossify.commons.helpers.SimpleContactsHelper
import org.fossify.messages.R
import org.fossify.messages.forwarding.ui.ForwardingLogActivity
import org.fossify.messages.forwarding.ui.QuickForwardPickerActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

object ForwardingEngine {
    const val CHANNEL_MANUAL = "otp_forwarding_manual"
    private val recentDedupKeys = LinkedHashMap<String, Long>(64, 0.75f, true)

    data class ResolvedDestinations(
        val toEmails: List<String>,
        val ccEmails: List<String>,
        val smsNumbers: List<String>
    ) {
        fun describe(viaEmail: Boolean, viaSms: Boolean): String {
            val parts = mutableListOf<String>()
            if (viaEmail && (toEmails.isNotEmpty() || ccEmails.isNotEmpty())) {
                parts.add((toEmails + ccEmails).joinToString(", "))
            }
            if (viaSms && smsNumbers.isNotEmpty()) {
                parts.add(smsNumbers.joinToString(", "))
            }
            return parts.joinToString(" | ").ifBlank { "(none)" }
        }
    }

    fun onIncomingSms(
        context: Context,
        messageId: Long,
        address: String,
        senderName: String,
        body: String,
        rawSubId: Int,
        timestampMs: Long
    ) {
        val appContext = context.applicationContext
        val simInfo = SimInfoHelper.resolveIncomingSim(appContext, rawSubId)
        val simSlotIndex = simInfo?.slotIndex ?: -1
        val simLabel = simInfo?.label ?: if (rawSubId >= 0) "sub:$rawSubId" else "Unknown SIM"

        val classification = OtpClassifier.classify(address, body)

        // 1. Independent auto-copy trigger
        runCatching {
            AutoCopyManager.maybeAutoCopy(
                context = appContext,
                simSlotIndex = simSlotIndex,
                simLabel = simLabel,
                sender = address,
                classification = classification
            )
        }

        // 2. Evaluate forwarding rules
        val state = ForwardingStore.load(appContext)
        val enabledRules = state.rules.filter { it.enabled }
        if (enabledRules.isEmpty()) return

        val ownNumbers = SimInfoHelper.getActiveSims(appContext)
            .mapNotNull { it.ownNumber.takeIf(String::isNotBlank) }
            .map { SimInfoHelper.normalizePhoneDigits(it) }
            .filter { it.isNotEmpty() }
            .toSet()

        val isSavedContact: Boolean by lazy {
            runCatching {
                val cursor = appContext.getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
                SimpleContactsHelper(appContext).existsSync(address, cursor) != ContactLookupResult.NotFound
            }.getOrDefault(false)
        }

        for (rule in enabledRules) {
            if (!ruleMatches(rule, simSlotIndex, address, body, classification, isSavedContact)) continue

            // Deduplicate per (rule, messageId)
            val dedupKey = "${rule.id}:$messageId:${address}:${body.hashCode()}"
            if (isDuplicate(dedupKey, timestampMs)) continue

            val destinations = resolveDestinations(state, rule, address, ownNumbers)
            val hasEmail = rule.forwardViaEmail &&
                rule.senderAccountId.isNotBlank() &&
                (destinations.toEmails.isNotEmpty() || destinations.ccEmails.isNotEmpty())
            val hasSms = rule.forwardViaSms && destinations.smsNumbers.isNotEmpty()

            if (!hasEmail && !hasSms && rule.sendMode == SendMode.AUTO) {
                ForwardingStore.appendLog(
                    appContext,
                    ForwardLogEntry(
                        id = ForwardingStore.newId("log"),
                        timestampMs = timestampMs,
                        messageId = messageId,
                        simLabel = simLabel,
                        sender = address,
                        ruleId = rule.id,
                        ruleName = rule.name,
                        channel = "NONE",
                        destinations = "(no recipients or sender account)",
                        maskedPreview = OtpClassifier.maskBody(body, classification.extractedCode),
                        extractedCode = classification.extractedCode,
                        fullBody = body,
                        status = ForwardLogStatus.FAILED,
                        errorDetail = "Configure recipients & sender account in rule"
                    )
                )
                continue
            }

            val channelLabel = when {
                hasEmail && hasSms -> "SMS+EMAIL"
                hasEmail -> "EMAIL"
                hasSms -> "SMS"
                else -> "PENDING"
            }
            val subject = buildSubject(address, simLabel, classification)
            val payloadText = buildPayload(rule, address, senderName, simLabel, body, classification, timestampMs)
            val logId = ForwardingStore.newId("fwd")

            val entry = ForwardLogEntry(
                id = logId,
                timestampMs = timestampMs,
                messageId = messageId,
                simLabel = simLabel,
                sender = address,
                ruleId = rule.id,
                ruleName = rule.name,
                channel = channelLabel,
                destinations = destinations.describe(hasEmail, hasSms),
                maskedPreview = OtpClassifier.maskBody(body, classification.extractedCode),
                extractedCode = classification.extractedCode,
                fullBody = body,
                status = if (rule.sendMode == SendMode.AUTO) ForwardLogStatus.QUEUED else ForwardLogStatus.PENDING_MANUAL,
                maxAgeMinutes = rule.maxAgeMinutes,
                senderAccountId = rule.senderAccountId,
                toEmails = destinations.toEmails,
                ccEmails = destinations.ccEmails,
                smsNumbers = destinations.smsNumbers,
                outboundSmsSimSlot = rule.outboundSmsSimSlot,
                subject = subject,
                payloadText = payloadText
            )
            ForwardingStore.appendLog(appContext, entry)

            if (rule.sendMode == SendMode.AUTO) {
                executeForward(appContext, entry, sendEmail = hasEmail, sendSms = hasSms)
            } else {
                showManualApprovalNotification(appContext, entry)
            }
        }
    }

    fun ruleMatches(
        rule: ForwardingRule,
        simSlotIndex: Int,
        address: String,
        body: String,
        classification: ClassificationResult,
        isSavedContact: Boolean
    ): Boolean {
        if (rule.simSlotFilter >= 0 && rule.simSlotFilter != simSlotIndex) return false
        if (rule.blockAdSenders && classification.isAdSender) return false
        if (rule.ignoreSavedContacts && isSavedContact) return false

        val normalizedSender = address.trim().lowercase(Locale.ROOT)
        if (rule.senderDenylist.any { denied ->
                val d = denied.trim().lowercase(Locale.ROOT)
                d.isNotEmpty() && normalizedSender.contains(d)
            }
        ) {
            return false
        }

        val allowHit = rule.senderAllowlist.any { allowed ->
            val a = allowed.trim().lowercase(Locale.ROOT)
            a.isNotEmpty() && normalizedSender.contains(a)
        }

        return when (rule.filterMode) {
            FilterMode.OTP_ONLY -> classification.isOtp || (allowHit && classification.extractedCode != null)
            FilterMode.OTP_AND_RESET_LINKS ->
                classification.isOtp ||
                    classification.matchKind == MatchKind.PASSWORD_RESET_LINK ||
                    (allowHit && classification.extractedCode != null)
            FilterMode.SENDER_ALLOWLIST_ONLY -> allowHit
            FilterMode.CUSTOM_REGEX -> {
                if (rule.customRegex.isBlank()) false
                else runCatching {
                    Regex(rule.customRegex, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                        .containsMatchIn(body)
                }.getOrDefault(false)
            }
            FilterMode.ALL_ON_SIM -> true
        }
    }

    fun resolveDestinations(
        state: ForwardingState,
        rule: ForwardingRule,
        incomingSender: String,
        ownNumbers: Set<String>
    ): ResolvedDestinations {
        val groups = state.recipientGroups.filter { it.id in rule.recipientGroupIds }
        val toEmails = (rule.emailRecipients + groups.flatMap { it.emails })
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val ccEmails = (rule.ccRecipients + groups.flatMap { it.ccEmails })
            .map { it.trim() }.filter { it.isNotEmpty() && it !in toEmails }.distinct()

        val incomingNorm = SimInfoHelper.normalizePhoneDigits(incomingSender)
        val rawSms = (rule.smsRecipients + groups.flatMap { it.phoneNumbers })
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        // Loop protection: never SMS-forward back to the incoming sender or our own SIM numbers
        val safeSms = rawSms.filter { target ->
            val norm = SimInfoHelper.normalizePhoneDigits(target)
            norm.isNotEmpty() && norm != incomingNorm && norm !in ownNumbers
        }
        return ResolvedDestinations(toEmails, ccEmails, safeSms)
    }

    fun executeForward(
        context: Context,
        entry: ForwardLogEntry,
        sendEmail: Boolean = entry.toEmails.isNotEmpty() || entry.ccEmails.isNotEmpty(),
        sendSms: Boolean = entry.smsNumbers.isNotEmpty()
    ) {
        val appContext = context.applicationContext
        var smsOk = true
        var smsError = ""

        if (sendSms && entry.smsNumbers.isNotEmpty()) {
            try {
                val subId = SimInfoHelper.resolveSubscriptionIdForSlot(appContext, entry.outboundSmsSimSlot)
                val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    appContext.getSystemService(SmsManager::class.java).createForSubscriptionId(subId)
                } else {
                    @Suppress("DEPRECATION")
                    SmsManager.getSmsManagerForSubscriptionId(subId)
                }
                val parts = smsManager.divideMessage(entry.payloadText)
                for (num in entry.smsNumbers) {
                    if (parts.size > 1) {
                        smsManager.sendMultipartTextMessage(num, null, parts, null, null)
                    } else {
                        smsManager.sendTextMessage(num, null, entry.payloadText, null, null)
                    }
                }
            } catch (e: Exception) {
                smsOk = false
                smsError = "SMS failed: ${e.message}"
            }
        }

        if (sendEmail && entry.senderAccountId.isNotBlank() && (entry.toEmails.isNotEmpty() || entry.ccEmails.isNotEmpty())) {
            ForwardingStore.updateLog(appContext, entry.id) {
                it.copy(
                    status = ForwardLogStatus.QUEUED,
                    errorDetail = if (smsOk) "" else smsError
                )
            }
            val data = Data.Builder()
                .putString(EmailForwardWorker.KEY_LOG_ID, entry.id)
                .build()
            val request = OneTimeWorkRequestBuilder<EmailForwardWorker>()
                .setInputData(data)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(appContext).enqueue(request)
        } else {
            ForwardingStore.updateLog(appContext, entry.id) {
                it.copy(
                    status = if (smsOk) ForwardLogStatus.SENT else ForwardLogStatus.FAILED,
                    errorDetail = smsError
                )
            }
        }
    }

    fun buildSubject(address: String, simLabel: String, classification: ClassificationResult): String {
        return when {
            classification.isOtp && !classification.extractedCode.isNullOrBlank() ->
                "[OTP] ${address} ($simLabel): ${classification.extractedCode}"
            classification.matchKind == MatchKind.PASSWORD_RESET_LINK ->
                "[Password Reset] ${address} ($simLabel)"
            else ->
                "[SMS Forward] ${address} ($simLabel)"
        }
    }

    fun buildPayload(
        rule: ForwardingRule,
        address: String,
        senderName: String,
        simLabel: String,
        body: String,
        classification: ClassificationResult,
        timestampMs: Long
    ): String {
        val timeStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(timestampMs))
        val fromDisplay = if (senderName.isNotBlank() && senderName != address) "$senderName ($address)" else address
        return when (rule.payloadFormat) {
            PayloadFormat.OTP_AND_SENDER_ONLY -> {
                if (!classification.extractedCode.isNullOrBlank()) {
                    "Sender: $fromDisplay\nOTP Code: ${classification.extractedCode}\nSIM: $simLabel\nTime: $timeStr"
                } else {
                    "Sender: $fromDisplay\nSIM: $simLabel\nTime: $timeStr\n\n$body"
                }
            }
            PayloadFormat.FULL_MESSAGE -> {
                "Sender: $fromDisplay\nSIM: $simLabel\nTime: $timeStr\n\n$body"
            }
        }
    }

    fun ensureNotificationChannel(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_MANUAL) == null) {
            val ch = NotificationChannel(
                CHANNEL_MANUAL,
                "OTP Forwarding Approval",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Manual approval notifications to forward OTPs to IT"
            }
            nm.createNotificationChannel(ch)
        }
    }

    fun showManualApprovalNotification(context: Context, entry: ForwardLogEntry) {
        ensureNotificationChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val notifId = entry.id.hashCode()

        val forwardIntent = Intent(context, ForwardingActionReceiver::class.java).apply {
            action = ForwardingActionReceiver.ACTION_FORWARD_NOW
            putExtra(ForwardingActionReceiver.EXTRA_LOG_ID, entry.id)
            putExtra(ForwardingActionReceiver.EXTRA_NOTIF_ID, notifId)
        }
        val forwardPending = PendingIntent.getBroadcast(
            context, notifId + 1, forwardIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val ignoreIntent = Intent(context, ForwardingActionReceiver::class.java).apply {
            action = ForwardingActionReceiver.ACTION_IGNORE
            putExtra(ForwardingActionReceiver.EXTRA_LOG_ID, entry.id)
            putExtra(ForwardingActionReceiver.EXTRA_NOTIF_ID, notifId)
        }
        val ignorePending = PendingIntent.getBroadcast(
            context, notifId + 2, ignoreIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pickerIntent = Intent(context, QuickForwardPickerActivity::class.java).apply {
            putExtra(ForwardingActionReceiver.EXTRA_LOG_ID, entry.id)
            putExtra(ForwardingActionReceiver.EXTRA_NOTIF_ID, notifId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pickerPending = PendingIntent.getActivity(
            context, notifId + 3, pickerIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val contentIntent = PendingIntent.getActivity(
            context, notifId,
            Intent(context, ForwardingLogActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (!entry.extractedCode.isNullOrBlank()) {
            "Forward OTP from ${entry.sender}? (${entry.extractedCode})"
        } else {
            "Forward SMS from ${entry.sender}?"
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_MANUAL)
            .setSmallIcon(R.drawable.ic_send_vector)
            .setContentTitle(title)
            .setContentText("${entry.simLabel} -> ${entry.destinations}")
            .setStyle(NotificationCompat.BigTextStyle().bigText("${entry.simLabel} -> ${entry.destinations}\n${entry.maskedPreview}"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(false)
            .setContentIntent(contentIntent)
            .addAction(0, "Forward", forwardPending)
            .addAction(0, "Pick To", pickerPending)

        if (!entry.extractedCode.isNullOrBlank()) {
            val copyIntent = Intent(context, ForwardingActionReceiver::class.java).apply {
                action = ForwardingActionReceiver.ACTION_COPY_OTP
                putExtra(ForwardingActionReceiver.EXTRA_CODE, entry.extractedCode)
            }
            val copyPending = PendingIntent.getBroadcast(
                context, notifId + 4, copyIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "Copy", copyPending)
        } else {
            builder.addAction(0, "Ignore", ignorePending)
        }

        runCatching { nm.notify(notifId, builder.build()) }
    }

    @Synchronized
    private fun isDuplicate(key: String, nowMs: Long): Boolean {
        val last = recentDedupKeys[key]
        if (last != null && nowMs - last < 30_000L) return true
        recentDedupKeys[key] = nowMs
        if (recentDedupKeys.size > 64) {
            val firstKey = recentDedupKeys.keys.firstOrNull()
            if (firstKey != null) recentDedupKeys.remove(firstKey)
        }
        return false
    }
}
