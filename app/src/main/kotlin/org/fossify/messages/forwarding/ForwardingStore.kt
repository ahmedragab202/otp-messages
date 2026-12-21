package org.fossify.messages.forwarding

import android.content.Context
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * Thread-safe encrypted repository for all forwarding rules, OAuth/SMTP sender accounts,
 * recipient groups, auto-copy settings, and forwarding history.
 */
object ForwardingStore {
    private const val VAULT_FILE = "forwarding_vault.enc"
    private const val MAX_LOGS = 250

    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    @Volatile
    private var cachedState: ForwardingState? = null

    private fun vaultFile(context: Context): File =
        File(context.applicationContext.filesDir, VAULT_FILE)

    fun load(context: Context): ForwardingState {
        synchronized(lock) {
            cachedState?.let { return it }
            val file = vaultFile(context)
            val loaded = if (file.exists()) {
                runCatching {
                    val decoded = CryptoVault.decrypt(file.readText(Charsets.UTF_8))
                    json.decodeFromString<ForwardingState>(decoded)
                }.getOrNull()
            } else {
                null
            }
            val state = loaded ?: seedDefaults().also { saveInternal(context, it) }
            cachedState = state
            return state
        }
    }

    private fun seedDefaults(): ForwardingState {
        val starterRule = ForwardingRule(
            id = "default_sim2_it",
            name = "SIM 2 -> Team (OTP Only)",
            enabled = false,
            simSlotFilter = 1,
            filterMode = FilterMode.OTP_ONLY,
            blockAdSenders = true,
            ignoreSavedContacts = false,
            sendMode = SendMode.MANUAL,
            payloadFormat = PayloadFormat.OTP_AND_SENDER_ONLY,
            forwardViaSms = false,
            forwardViaEmail = true,
            maxAgeMinutes = 10
        )
        val starterGroup = RecipientGroup(
            id = "group_it_team",
            name = "IT Team",
            emails = emptyList(),
            ccEmails = emptyList(),
            phoneNumbers = emptyList()
        )
        return ForwardingState(
            rules = listOf(starterRule),
            recipientGroups = listOf(starterGroup),
            autoCopyConfig = AutoCopyConfig(
                enabled = true,
                simSlotFilter = -1,
                markSensitive = false,
                autoClearSeconds = 60,
                showToast = true
            )
        )
    }

    private fun saveInternal(context: Context, state: ForwardingState) {
        val trimmed = if (state.logs.size > MAX_LOGS) {
            state.copy(logs = state.logs.sortedByDescending { it.timestampMs }.take(MAX_LOGS))
        } else {
            state
        }
        val payload = json.encodeToString(trimmed)
        val encrypted = CryptoVault.encrypt(payload)
        val target = vaultFile(context)
        val tmp = File(target.parentFile, "$VAULT_FILE.tmp")
        tmp.writeText(encrypted, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(encrypted, Charsets.UTF_8)
            tmp.delete()
        }
        cachedState = trimmed
    }

    fun update(context: Context, transform: (ForwardingState) -> ForwardingState): ForwardingState {
        synchronized(lock) {
            val updated = transform(load(context))
            saveInternal(context, updated)
            return updated
        }
    }

    fun upsertRule(context: Context, rule: ForwardingRule) {
        update(context) { state ->
            val exists = state.rules.any { it.id == rule.id }
            val next = if (exists) state.rules.map { if (it.id == rule.id) rule else it }
            else state.rules + rule
            state.copy(rules = next)
        }
    }

    fun deleteRule(context: Context, ruleId: String) {
        update(context) { state ->
            state.copy(rules = state.rules.filterNot { it.id == ruleId })
        }
    }

    fun upsertSenderAccount(context: Context, account: EmailSenderAccount) {
        update(context) { state ->
            val exists = state.senderAccounts.any { it.id == account.id }
            val next = if (exists) state.senderAccounts.map { if (it.id == account.id) account else it }
            else state.senderAccounts + account
            state.copy(senderAccounts = next)
        }
    }

    fun deleteSenderAccount(context: Context, accountId: String) {
        update(context) { state ->
            state.copy(senderAccounts = state.senderAccounts.filterNot { it.id == accountId })
        }
    }

    fun upsertGroup(context: Context, group: RecipientGroup) {
        update(context) { state ->
            val exists = state.recipientGroups.any { it.id == group.id }
            val next = if (exists) state.recipientGroups.map { if (it.id == group.id) group else it }
            else state.recipientGroups + group
            state.copy(recipientGroups = next)
        }
    }

    fun deleteGroup(context: Context, groupId: String) {
        update(context) { state ->
            state.copy(recipientGroups = state.recipientGroups.filterNot { it.id == groupId })
        }
    }

    fun saveAutoCopyConfig(context: Context, config: AutoCopyConfig) {
        update(context) { it.copy(autoCopyConfig = config) }
    }

    fun appendLog(context: Context, entry: ForwardLogEntry) {
        update(context) { state ->
            state.copy(logs = listOf(entry) + state.logs)
        }
    }

    fun updateLog(context: Context, logId: String, transform: (ForwardLogEntry) -> ForwardLogEntry) {
        update(context) { state ->
            state.copy(logs = state.logs.map { if (it.id == logId) transform(it) else it })
        }
    }

    fun clearLogs(context: Context) {
        update(context) { it.copy(logs = emptyList()) }
    }

    fun findLog(context: Context, logId: String): ForwardLogEntry? {
        return load(context).logs.firstOrNull { it.id == logId }
    }

    fun exportRulesJson(context: Context): String {
        val state = load(context)
        // Explicitly excludes senderAccounts so credentials/tokens are NEVER exported!
        val bundle = RulesExportBundle(
            version = 1,
            rules = state.rules,
            recipientGroups = state.recipientGroups,
            autoCopyConfig = state.autoCopyConfig
        )
        return json.encodeToString(bundle)
    }

    fun importRulesJson(context: Context, rawJson: String): Int {
        val bundle = json.decodeFromString<RulesExportBundle>(rawJson)
        update(context) { state ->
            val mergedGroups = (state.recipientGroups.associateBy { it.id } +
                bundle.recipientGroups.associateBy { it.id }).values.toList()
            val mergedRules = (state.rules.associateBy { it.id } +
                bundle.rules.associateBy { it.id }).values.toList()
            state.copy(
                rules = mergedRules,
                recipientGroups = mergedGroups,
                autoCopyConfig = bundle.autoCopyConfig
            )
        }
        return bundle.rules.size
    }

    fun newId(prefix: String = "id"): String =
        "${prefix}_${UUID.randomUUID().toString().take(8)}"
}
