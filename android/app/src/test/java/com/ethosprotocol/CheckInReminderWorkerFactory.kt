package com.ethosprotocol

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import com.ethosprotocol.services.CheckInReminderWorker
import com.ethosprotocol.services.NotificationHelper
import com.ethosprotocol.services.PendingCheckInStore

/**
 * A [WorkerFactory] that injects test doubles (mocks) into [CheckInReminderWorker],
 * bypassing the Hilt/AssistedInject wiring that is not available in plain JVM unit tests.
 * Mirrors [CheckInSyncWorkerFactory].
 */
class CheckInReminderWorkerFactory(
    private val notificationHelper: NotificationHelper,
    private val pendingCheckInStore: PendingCheckInStore
) : WorkerFactory() {

    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters
    ): ListenableWorker? {
        return if (workerClassName == CheckInReminderWorker::class.java.name) {
            CheckInReminderWorker(appContext, workerParameters, notificationHelper, pendingCheckInStore)
        } else {
            null
        }
    }
}
