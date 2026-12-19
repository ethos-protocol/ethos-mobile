package com.ethosprotocol.services

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.ethosprotocol.security.LogRedactor
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Posts a check-in reminder that [NotificationHelper.scheduleCheckInReminder] timed against the
 * vault's TTL (#197). Scheduling lives in NotificationHelper; this worker only delivers.
 *
 * Also records the pending check-in so the in-app notification badge (#421) can surface a
 * count of reminders the user has not yet acted on.
 */
@HiltWorker
class CheckInReminderWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val notificationHelper: NotificationHelper,
    private val pendingCheckInStore: PendingCheckInStore
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val vaultId = inputData.getString(KEY_VAULT_ID)
        val title = inputData.getString(KEY_TITLE)
        val body = inputData.getString(KEY_BODY)
        // #931: a bad enqueue (any required input missing) used to return success(), which
        // made a dropped reminder indistinguishable from one that actually fired. Only the
        // key names — never the input values — are logged, but they're still passed through
        // LogRedactor to stay consistent with every other diagnostic log line in this app.
        if (vaultId == null || title == null || body == null) {
            val missingKeys = listOfNotNull(
                KEY_VAULT_ID.takeIf { vaultId == null },
                KEY_TITLE.takeIf { title == null },
                KEY_BODY.takeIf { body == null }
            )
            Log.w(
                TAG,
                LogRedactor.redactString("CheckInReminderWorker dropped: missing input $missingKeys")
            )
            return Result.failure()
        }
        pendingCheckInStore.add(vaultId)
        notificationHelper.show(title, body, vaultId)
        return Result.success()
    }

    companion object {
        const val KEY_VAULT_ID = "vault_id"
        const val KEY_TITLE = "title"
        const val KEY_BODY = "body"
        private const val TAG = "CheckInReminderWorker"
    }
}
