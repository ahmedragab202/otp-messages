package org.fossify.messages.forwarding

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reliable offline-queued email sender backed by WorkManager.
 * Enforces OTP TTL (maxAgeMinutes) so expired codes are never emailed hours later.
 */
class EmailForwardWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val logId = inputData.getString(KEY_LOG_ID) ?: return@withContext Result.failure()
        val entry = ForwardingStore.findLog(applicationContext, logId)
            ?: return@withContext Result.failure()

        // Enforce OTP expiry TTL
        if (entry.maxAgeMinutes > 0) {
            val ageMs = System.currentTimeMillis() - entry.timestampMs
            if (ageMs > entry.maxAgeMinutes * 60_000L) {
                ForwardingStore.updateLog(applicationContext, logId) {
                    it.copy(
                        status = ForwardLogStatus.EXPIRED_DROPPED,
                        errorDetail = "Dropped: older than ${entry.maxAgeMinutes} min TTL"
                    )
                }
                return@withContext Result.success()
            }
        }

        val state = ForwardingStore.load(applicationContext)
        val account = state.senderAccounts.firstOrNull { it.id == entry.senderAccountId }
        if (account == null) {
            ForwardingStore.updateLog(applicationContext, logId) {
                it.copy(
                    status = ForwardLogStatus.FAILED,
                    errorDetail = "Sender email account no longer exists"
                )
            }
            return@withContext Result.failure()
        }

        return@withContext try {
            EmailSender.send(
                context = applicationContext,
                account = account,
                toEmails = entry.toEmails,
                ccEmails = entry.ccEmails,
                subject = entry.subject,
                bodyText = entry.payloadText
            )
            ForwardingStore.updateLog(applicationContext, logId) {
                it.copy(status = ForwardLogStatus.SENT, errorDetail = "")
            }
            Result.success()
        } catch (e: EmailSender.SendException) {
            if (e.isTransient && runAttemptCount < MAX_RETRIES) {
                ForwardingStore.updateLog(applicationContext, logId) {
                    it.copy(
                        status = ForwardLogStatus.QUEUED,
                        errorDetail = "Retry ${runAttemptCount + 1}/$MAX_RETRIES: ${e.message}"
                    )
                }
                Result.retry()
            } else {
                ForwardingStore.updateLog(applicationContext, logId) {
                    it.copy(
                        status = ForwardLogStatus.FAILED,
                        errorDetail = e.message ?: "Send failed"
                    )
                }
                Result.failure()
            }
        } catch (e: Exception) {
            ForwardingStore.updateLog(applicationContext, logId) {
                it.copy(
                    status = ForwardLogStatus.FAILED,
                    errorDetail = e.message ?: "Unexpected error"
                )
            }
            Result.failure()
        }
    }

    companion object {
        const val KEY_LOG_ID = "log_id"
        private const val MAX_RETRIES = 3
    }
}
