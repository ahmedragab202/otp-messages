package org.fossify.messages.forwarding

import kotlinx.serialization.Serializable

@Serializable
enum class EmailProvider(val label: String) {
    GMAIL_DEVICE_ACCOUNT("Gmail (Device Google Account)"),
    GMAIL_OAUTH("Gmail (OAuth2)"),
    GMAIL_APP_PASSWORD("Gmail (App Password)"),
    MICROSOFT_OAUTH("Outlook / Hotmail (OAuth2)"),
    YAHOO_APP_PASSWORD("Yahoo Mail (App Password)"),
    CUSTOM_SMTP("Custom SMTP")
}

@Serializable
data class EmailSenderAccount(
    val id: String,
    val displayName: String,
    val email: String,
    val provider: EmailProvider,
    val smtpHost: String = "",
    val smtpPort: Int = 465,
    val useSsl: Boolean = true,
    val username: String = "",
    val password: String = "",
    val oauthClientId: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val tokenExpiryMs: Long = 0L
)

@Serializable
data class RecipientGroup(
    val id: String,
    val name: String,
    val emails: List<String> = emptyList(),
    val ccEmails: List<String> = emptyList(),
    val phoneNumbers: List<String> = emptyList()
)

@Serializable
enum class FilterMode(val label: String) {
    OTP_ONLY("OTP Only (EN + AR)"),
    OTP_AND_RESET_LINKS("OTP + Password Reset Links"),
    SENDER_ALLOWLIST_ONLY("Sender Allowlist Only"),
    CUSTOM_REGEX("Custom Regex"),
    ALL_ON_SIM("All Messages on Selected SIM")
}

@Serializable
enum class SendMode(val label: String) {
    AUTO("Auto Forward"),
    MANUAL("Manual Approval")
}

@Serializable
enum class PayloadFormat(val label: String) {
    OTP_AND_SENDER_ONLY("OTP + Sender Only (Privacy Safe)"),
    FULL_MESSAGE("Full SMS Message")
}

@Serializable
data class ForwardingRule(
    val id: String,
    val name: String,
    val enabled: Boolean = false,
    /** -1 = Any SIM, 0 = SIM 1, 1 = SIM 2 */
    val simSlotFilter: Int = 1,
    val filterMode: FilterMode = FilterMode.OTP_ONLY,
    val senderAllowlist: List<String> = emptyList(),
    val senderDenylist: List<String> = emptyList(),
    val customRegex: String = "",
    val blockAdSenders: Boolean = true,
    val ignoreSavedContacts: Boolean = false,
    val sendMode: SendMode = SendMode.MANUAL,
    val payloadFormat: PayloadFormat = PayloadFormat.OTP_AND_SENDER_ONLY,
    val forwardViaSms: Boolean = false,
    /** -1 = Default SMS SIM, 0 = SIM 1, 1 = SIM 2 */
    val outboundSmsSimSlot: Int = -1,
    val smsRecipients: List<String> = emptyList(),
    val forwardViaEmail: Boolean = true,
    val senderAccountId: String = "",
    val emailRecipients: List<String> = emptyList(),
    val ccRecipients: List<String> = emptyList(),
    val recipientGroupIds: List<String> = emptyList(),
    val maxAgeMinutes: Int = 10
)

@Serializable
data class AutoCopyConfig(
    val enabled: Boolean = true,
    /** -1 = Both SIMs, 0 = SIM 1, 1 = SIM 2 */
    val simSlotFilter: Int = -1,
    val markSensitive: Boolean = false,
    val autoClearSeconds: Int = 60,
    val showToast: Boolean = true
)

@Serializable
enum class ForwardLogStatus {
    SENT,
    QUEUED,
    PENDING_MANUAL,
    FAILED,
    EXPIRED_DROPPED,
    IGNORED,
    AUTO_COPIED
}

@Serializable
data class ForwardLogEntry(
    val id: String,
    val timestampMs: Long,
    val messageId: Long = -1L,
    val simLabel: String = "",
    val sender: String,
    val ruleId: String = "",
    val ruleName: String = "",
    /** "SMS", "EMAIL", "SMS+EMAIL", "CLIPBOARD" */
    val channel: String = "",
    val destinations: String = "",
    val maskedPreview: String = "",
    val extractedCode: String? = null,
    val fullBody: String = "",
    val status: ForwardLogStatus = ForwardLogStatus.PENDING_MANUAL,
    val errorDetail: String = "",
    val maxAgeMinutes: Int = 10,
    val senderAccountId: String = "",
    val toEmails: List<String> = emptyList(),
    val ccEmails: List<String> = emptyList(),
    val smsNumbers: List<String> = emptyList(),
    val outboundSmsSimSlot: Int = -1,
    val subject: String = "",
    val payloadText: String = ""
)

@Serializable
data class ForwardingState(
    val rules: List<ForwardingRule> = emptyList(),
    val senderAccounts: List<EmailSenderAccount> = emptyList(),
    val recipientGroups: List<RecipientGroup> = emptyList(),
    val autoCopyConfig: AutoCopyConfig = AutoCopyConfig(),
    val logs: List<ForwardLogEntry> = emptyList()
)

@Serializable
data class RulesExportBundle(
    val version: Int = 1,
    val rules: List<ForwardingRule> = emptyList(),
    val recipientGroups: List<RecipientGroup> = emptyList(),
    val autoCopyConfig: AutoCopyConfig = AutoCopyConfig()
)
