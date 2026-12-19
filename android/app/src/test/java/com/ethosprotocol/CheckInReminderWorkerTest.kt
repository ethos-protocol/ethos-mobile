package com.ethosprotocol

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.ethosprotocol.services.CheckInReminderWorker
import com.ethosprotocol.services.NotificationHelper
import com.ethosprotocol.services.PendingCheckInStore
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [CheckInReminderWorker]. #931: a bad enqueue (any of vault id/title/body
 * missing) must return [ListenableWorker.Result.failure], not success — success previously
 * made a dropped reminder indistinguishable from one that actually fired.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class CheckInReminderWorkerTest {

    private val notificationHelper: NotificationHelper = mockk(relaxed = true)
    private val pendingCheckInStore: PendingCheckInStore = mockk(relaxed = true)
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun buildWorker(data: androidx.work.Data): CheckInReminderWorker =
        TestListenableWorkerBuilder<CheckInReminderWorker>(context)
            .setInputData(data)
            .setWorkerFactory(CheckInReminderWorkerFactory(notificationHelper, pendingCheckInStore))
            .build()

    @Test
    fun `missing vault id returns failure and does not notify`() = runBlocking {
        val data = workDataOf(
            CheckInReminderWorker.KEY_TITLE to "Check in",
            CheckInReminderWorker.KEY_BODY to "Your vault needs attention"
        )

        val result = buildWorker(data).doWork()

        assertEquals(ListenableWorker.Result.failure(), result)
        verify(exactly = 0) { notificationHelper.show(any(), any(), any()) }
        verify(exactly = 0) { pendingCheckInStore.add(any()) }
    }

    @Test
    fun `missing title returns failure and does not notify`() = runBlocking {
        val data = workDataOf(
            CheckInReminderWorker.KEY_VAULT_ID to "v1",
            CheckInReminderWorker.KEY_BODY to "Your vault needs attention"
        )

        val result = buildWorker(data).doWork()

        assertEquals(ListenableWorker.Result.failure(), result)
        verify(exactly = 0) { notificationHelper.show(any(), any(), any()) }
        verify(exactly = 0) { pendingCheckInStore.add(any()) }
    }

    @Test
    fun `missing body returns failure and does not notify`() = runBlocking {
        val data = workDataOf(
            CheckInReminderWorker.KEY_VAULT_ID to "v1",
            CheckInReminderWorker.KEY_TITLE to "Check in"
        )

        val result = buildWorker(data).doWork()

        assertEquals(ListenableWorker.Result.failure(), result)
        verify(exactly = 0) { notificationHelper.show(any(), any(), any()) }
        verify(exactly = 0) { pendingCheckInStore.add(any()) }
    }

    @Test
    fun `all inputs present succeeds and notifies`() = runBlocking {
        val data = workDataOf(
            CheckInReminderWorker.KEY_VAULT_ID to "v1",
            CheckInReminderWorker.KEY_TITLE to "Check in",
            CheckInReminderWorker.KEY_BODY to "Your vault needs attention"
        )

        val result = buildWorker(data).doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        verify(exactly = 1) { notificationHelper.show("Check in", "Your vault needs attention", "v1") }
        verify(exactly = 1) { pendingCheckInStore.add("v1") }
    }
}
