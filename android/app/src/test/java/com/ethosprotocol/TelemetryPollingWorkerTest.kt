package com.ethosprotocol

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.ethosprotocol.api.NetworkMonitor
import com.ethosprotocol.services.TelemetryErrorKind
import com.ethosprotocol.services.TelemetryPollException
import com.ethosprotocol.services.TelemetryPollResult
import com.ethosprotocol.services.TelemetryPollingWorker
import com.ethosprotocol.services.TelemetryProvider
import com.ethosprotocol.services.TelemetryProviderConfig
import com.ethosprotocol.services.TelemetryProviderRegistry
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

/**
 * [WorkerFactory] that injects test doubles into [TelemetryPollingWorker], bypassing the
 * Hilt/AssistedInject wiring that is unavailable in plain JVM unit tests.
 */
private class TelemetryPollingWorkerTestFactory(
    private val networkMonitor: NetworkMonitor
) : WorkerFactory() {
    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters
    ): ListenableWorker? = if (workerClassName == TelemetryPollingWorker::class.java.name) {
        TelemetryPollingWorker(appContext, workerParameters, networkMonitor)
    } else null
}

/**
 * Unit tests for [TelemetryPollingWorker].
 *
 * Covers:
 *  1. No-provider case — early return without crash
 *  2. Network-unavailable case — defer without consuming budget
 *  3. Happy path — cursor and last-success timestamp persisted
 *  4. Terminal error — flag set, provider skipped on subsequent runs, cleared manually
 *  5. Retryable errors — bounded backoff + jitter, eventual success, failure exhaustion
 *  6. Duplicate poll response — counter incremented, cursor advanced, success returned
 *  7. Scheduler restart — cursor survives process death and is passed on next poll
 *  8. Daily request budget — exhaustion defers provider, 24-hour window resets budget
 *  9. Mixed provider outcomes — terminal does not block a concurrent successful provider
 * 10. Backoff delays are always non-negative and bounded across random seeds
 * 11. Config validation helpers — isOverBudget detection
 * 12. Diagnostics snapshot — null before first run, populated after
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class TelemetryPollingWorkerTest {

    private val params: WorkerParameters = mockk(relaxed = true)
    private val networkMonitor: NetworkMonitor = mockk()

    // Deterministic clock — tests advance this to simulate elapsed time.
    private var nowMs = 1_000_000L

    // All sleep calls are captured here instead of actually sleeping.
    private val delays = mutableListOf<Long>()

    // Seeded Random so jitter tests are deterministic.
    private val seededRandom = Random(42L)

    @Before
    fun setUp() {
        every { networkMonitor.isConnected } returns true
        TelemetryProviderRegistry.clear()
        realPrefs().edit().clear().commit()
        delays.clear()
    }

    @After
    fun tearDown() {
        TelemetryProviderRegistry.clear()
        realPrefs().edit().clear().commit()
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun realPrefs() =
        ctx().getSharedPreferences(TelemetryPollingWorker.PREFS_NAME, Context.MODE_PRIVATE)

    private fun ctx(): Context = ApplicationProvider.getApplicationContext()

    private fun buildWorker(
        overrideNow: (() -> Long)? = null,
        overrideRandom: Random = seededRandom,
        captureDelays: MutableList<Long> = delays
    ): TelemetryPollingWorker {
        val factory = TelemetryPollingWorkerTestFactory(networkMonitor)
        val worker = TestListenableWorkerBuilder<TelemetryPollingWorker>(ctx())
            .setWorkerFactory(factory)
            .build()
        worker.clock = overrideNow ?: { nowMs }
        worker.random = overrideRandom
        worker.sleepFn = { ms -> captureDelays.add(ms) }
        return worker
    }

    private fun config(
        id: String = "test-provider",
        intervalSeconds: Long = 300L,
        budget: Int = 100,
        maxRetries: Int = 2
    ) = TelemetryProviderConfig(
        providerId = id,
        intervalSeconds = intervalSeconds,
        requestBudgetPerDay = budget,
        maxRetries = maxRetries
    )

    private fun successProvider(
        id: String = "ok",
        nextCursor: String? = "cursor-1"
    ): TelemetryProvider = object : TelemetryProvider {
        override val config = config(id)
        override suspend fun poll(cursor: String?) =
            TelemetryPollResult(emptyList(), nextCursor = nextCursor)
    }

    // -------------------------------------------------------------------------
    // 1. No providers registered
    // -------------------------------------------------------------------------

    @Test
    fun `returns success immediately when no providers are registered`() = runTest {
        val result = buildWorker().doWork()
        assertEquals(ListenableWorker.Result.success(), result)
    }

    // -------------------------------------------------------------------------
    // 2. Network unavailable — defer without consuming budget
    // -------------------------------------------------------------------------

    @Test
    fun `returns retry when network is unavailable and does not consume budget`() = runTest {
        every { networkMonitor.isConnected } returns false
        TelemetryProviderRegistry.register(successProvider(id = "ok"))
        val w = buildWorker()

        val result = w.doWork()

        assertEquals(ListenableWorker.Result.retry(), result)
        val budgetUsed = realPrefs().getInt(
            TelemetryPollingWorker.PREF_PREFIX_BUDGET_USED + "ok", -1
        )
        // Budget should be untouched (0 is the default; we expect -1 means key was never written).
        assertTrue(
            "budget must not be consumed when network is unavailable",
            budgetUsed <= 0
        )
    }

    // -------------------------------------------------------------------------
    // 3. Happy path — cursor and last-success timestamp persisted
    // -------------------------------------------------------------------------

    @Test
    fun `successful poll persists cursor and last-success timestamp`() = runTest {
        TelemetryProviderRegistry.register(successProvider(id = "happy", nextCursor = "cursor-after"))
        val w = buildWorker()

        val result = w.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        val prefs = realPrefs()
        assertEquals(
            "cursor-after",
            prefs.getString(TelemetryPollingWorker.PREF_PREFIX_CURSOR + "happy", null)
        )
        assertNotNull(prefs.getString(TelemetryPollingWorker.PREF_PREFIX_LAST_SUCCESS + "happy", null))
        assertNull(prefs.getString(TelemetryPollingWorker.PREF_PREFIX_LAST_FAILURE + "happy", null))
    }

    @Test
    fun `null next cursor does not overwrite an existing cursor`() = runTest {
        // Persist an initial cursor, then run a poll that returns null next cursor.
        val w = buildWorker()
        w.writeCursor("no-cursor-advance", "existing-cursor")

        val provider = object : TelemetryProvider {
            override val config = config("no-cursor-advance")
            override suspend fun poll(cursor: String?) =
                TelemetryPollResult(emptyList(), nextCursor = null)
        }
        TelemetryProviderRegistry.register(provider)
        w.doWork()

        // The cursor from the previous run must still be there.
        assertEquals(
            "existing-cursor",
            realPrefs().getString(TelemetryPollingWorker.PREF_PREFIX_CURSOR + "no-cursor-advance", null)
        )
    }

    // -------------------------------------------------------------------------
    // 4. Terminal error
    // -------------------------------------------------------------------------

    @Test
    fun `terminal error sets terminal flag and does not retry`() = runTest {
        TelemetryProviderRegistry.register(object : TelemetryProvider {
            override val config = config("term403")
            override suspend fun poll(cursor: String?) =
                throw TelemetryPollException(TelemetryErrorKind.TERMINAL, "forbidden", 403)
        })
        val w = buildWorker()

        w.doWork()

        assertTrue(w.hasTerminalFailure("term403"))
        assertEquals(
            403,
            realPrefs().getInt(TelemetryPollingWorker.PREF_PREFIX_FAILURE_CODE + "term403", 0)
        )
    }

    @Test
    fun `provider with terminal failure is skipped on subsequent runs without calling poll`() = runTest {
        var pollCount = 0
        TelemetryProviderRegistry.register(object : TelemetryProvider {
            override val config = config("skipper")
            override suspend fun poll(cursor: String?): TelemetryPollResult {
                pollCount++
                throw TelemetryPollException(TelemetryErrorKind.TERMINAL, "gone", 410)
            }
        })
        val w = buildWorker()

        w.doWork()
        assertEquals(1, pollCount)

        // Second run: provider should be skipped entirely.
        w.doWork()
        assertEquals(1, pollCount)
    }

    @Test
    fun `clearing terminal failure allows the provider to be polled again`() = runTest {
        var pollCount = 0
        TelemetryProviderRegistry.register(object : TelemetryProvider {
            override val config = config("clear-me")
            override suspend fun poll(cursor: String?): TelemetryPollResult {
                pollCount++
                if (pollCount == 1)
                    throw TelemetryPollException(TelemetryErrorKind.TERMINAL, "oops", 403)
                return TelemetryPollResult(emptyList())
            }
        })
        val w = buildWorker()

        w.doWork()
        assertTrue(w.hasTerminalFailure("clear-me"))

        w.clearTerminalFailure("clear-me")
        assertFalse(w.hasTerminalFailure("clear-me"))

        w.doWork()
        assertEquals(2, pollCount)
        assertFalse(w.hasTerminalFailure("clear-me"))
    }

    // -------------------------------------------------------------------------
    // 5. Retryable errors — bounded backoff, eventual success, exhaustion
    // -------------------------------------------------------------------------

    @Test
    fun `retryable errors trigger backoff sleep and succeed on the final attempt`() = runTest {
        var attempts = 0
        TelemetryProviderRegistry.register(object : TelemetryProvider {
            override val config = config("retry-ok", maxRetries = 3)
            override suspend fun poll(cursor: String?): TelemetryPollResult {
                attempts++
                if (attempts < 3) throw TelemetryPollException(TelemetryErrorKind.RETRYABLE, "flap", 503)
                return TelemetryPollResult(emptyList(), nextCursor = "recovered-cursor")
            }
        })
        val w = buildWorker()

        val result = w.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        // Two sleeps before attempts 1 and 2.
        assertEquals(2, delays.size)
        delays.forEach { delay ->
            assertTrue("delay $delay must be >= 0", delay >= 0L)
            assertTrue(
                "delay $delay must be < ${TelemetryPollingWorker.MAX_BACKOFF_MS}",
                delay < TelemetryPollingWorker.MAX_BACKOFF_MS
            )
        }
        assertEquals(
            "recovered-cursor",
            realPrefs().getString(TelemetryPollingWorker.PREF_PREFIX_CURSOR + "retry-ok", null)
        )
    }

    @Test
    fun `retryable errors that exhaust retries return retry result and persist failure info`() =
        runTest {
            TelemetryProviderRegistry.register(object : TelemetryProvider {
                override val config = config("exhausted", maxRetries = 1)
                override suspend fun poll(cursor: String?) =
                    throw TelemetryPollException(TelemetryErrorKind.RETRYABLE, "flap", 500)
            })

            val result = buildWorker().doWork()

            assertEquals(ListenableWorker.Result.retry(), result)
            assertNotNull(
                realPrefs().getString(TelemetryPollingWorker.PREF_PREFIX_LAST_FAILURE + "exhausted", null)
            )
            // A retryable exhaustion must NOT be treated as a terminal failure.
            assertFalse(
                realPrefs().getBoolean(TelemetryPollingWorker.PREF_PREFIX_TERMINAL + "exhausted", false)
            )
        }

    // -------------------------------------------------------------------------
    // 6. Duplicate poll response
    // -------------------------------------------------------------------------

    @Test
    fun `duplicate poll response increments counter, advances cursor, and returns success`() = runTest {
        TelemetryProviderRegistry.register(object : TelemetryProvider {
            override val config = config("dup-test")
            override suspend fun poll(cursor: String?) =
                TelemetryPollResult(emptyList(), nextCursor = "new-cursor", isDuplicate = true)
        })
        val w = buildWorker()

        val result = w.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        val prefs = realPrefs()
        assertEquals(1, prefs.getInt(TelemetryPollingWorker.PREF_PREFIX_DUPLICATE + "dup-test", 0))
        // Cursor is updated even on a duplicate so the next poll starts at the right position.
        assertEquals(
            "new-cursor",
            prefs.getString(TelemetryPollingWorker.PREF_PREFIX_CURSOR + "dup-test", null)
        )
    }

    // -------------------------------------------------------------------------
    // 7. Scheduler restart — cursor survives process death
    // -------------------------------------------------------------------------

    @Test
    fun `cursor persists across worker restarts and is delivered to the next poll`() = runTest {
        val receivedCursors = mutableListOf<String?>()
        TelemetryProviderRegistry.register(object : TelemetryProvider {
            override val config = config("persist-me")
            var run = 0
            override suspend fun poll(cursor: String?): TelemetryPollResult {
                receivedCursors.add(cursor)
                run++
                return TelemetryPollResult(emptyList(), nextCursor = "cursor-run-$run")
            }
        })

        // First run.
        buildWorker().doWork()

        // Simulate a process restart — build a fresh worker that re-reads prefs from disk.
        buildWorker().doWork()

        assertEquals(2, receivedCursors.size)
        assertNull(receivedCursors[0])                // First run: no prior cursor.
        assertEquals("cursor-run-1", receivedCursors[1])  // Second run: picks up w1's cursor.
    }

    // -------------------------------------------------------------------------
    // 8. Daily request budget
    // -------------------------------------------------------------------------

    @Test
    fun `budget is consumed per poll and exhaustion defers the provider`() = runTest {
        var pollCount = 0
        TelemetryProviderRegistry.register(object : TelemetryProvider {
            override val config = TelemetryProviderConfig(
                providerId = "budgeted",
                intervalSeconds = 60L,
                requestBudgetPerDay = 2
            )
            override suspend fun poll(cursor: String?) =
                TelemetryPollResult(emptyList()).also { pollCount++ }
        })
        val w = buildWorker()

        w.doWork(); assertEquals(1, pollCount)   // budget = 1/2
        w.doWork(); assertEquals(2, pollCount)   // budget = 2/2
        w.doWork(); assertEquals(2, pollCount)   // budget exhausted — skipped
    }

    @Test
    fun `budget window resets after 24 hours allowing the provider to run again`() = runTest {
        var pollCount = 0
        TelemetryProviderRegistry.register(object : TelemetryProvider {
            override val config = TelemetryProviderConfig(
                providerId = "window-reset",
                intervalSeconds = 60L,
                requestBudgetPerDay = 1
            )
            override suspend fun poll(cursor: String?) =
                TelemetryPollResult(emptyList()).also { pollCount++ }
        })
        val w = buildWorker()

        w.doWork(); assertEquals(1, pollCount)   // budget = 1/1
        w.doWork(); assertEquals(1, pollCount)   // budget exhausted

        // Advance clock past the 24-hour window.
        nowMs += 25L * 60 * 60 * 1000
        w.doWork(); assertEquals(2, pollCount)   // budget reset, runs again
    }

    // -------------------------------------------------------------------------
    // 9. Mixed provider outcomes
    // -------------------------------------------------------------------------

    @Test
    fun `terminal failure on one provider does not prevent a successful provider from running`() =
        runTest {
            TelemetryProviderRegistry.register(object : TelemetryProvider {
                override val config = config("term-mixed")
                override suspend fun poll(cursor: String?) =
                    throw TelemetryPollException(TelemetryErrorKind.TERMINAL, "gone", 410)
            })
            TelemetryProviderRegistry.register(successProvider(id = "ok-mixed", nextCursor = "cx"))

            val result = buildWorker().doWork()

            // Terminal flag set for the first provider.
            assertTrue(
                realPrefs().getBoolean(TelemetryPollingWorker.PREF_PREFIX_TERMINAL + "term-mixed", false)
            )
            // Successful provider's cursor persisted.
            assertEquals(
                "cx",
                realPrefs().getString(TelemetryPollingWorker.PREF_PREFIX_CURSOR + "ok-mixed", null)
            )
            // No unresolved retryable failures → success overall.
            assertEquals(ListenableWorker.Result.success(), result)
        }

    // -------------------------------------------------------------------------
    // 10. Backoff delays are bounded and non-negative across random seeds
    // -------------------------------------------------------------------------

    @Test
    fun `backoff delays are always non-negative and bounded by MAX_BACKOFF_MS across seeds`() =
        runTest {
            for (seed in 0 until 100) {
                val capturedDelays = mutableListOf<Long>()
                realPrefs().edit().clear().commit()
                TelemetryProviderRegistry.clear()

                TelemetryProviderRegistry.register(object : TelemetryProvider {
                    override val config = config("bounded-$seed", maxRetries = 4)
                    var attempts = 0
                    override suspend fun poll(cursor: String?): TelemetryPollResult {
                        attempts++
                        if (attempts < 4)
                            throw TelemetryPollException(TelemetryErrorKind.RETRYABLE, "flap", 503)
                        return TelemetryPollResult(emptyList())
                    }
                })

                buildWorker(overrideRandom = Random(seed.toLong()), captureDelays = capturedDelays).doWork()

                capturedDelays.forEach { delay ->
                    assertTrue("seed=$seed delay=$delay must be >= 0", delay >= 0L)
                    assertTrue(
                        "seed=$seed delay=$delay must be < MAX_BACKOFF_MS",
                        delay < TelemetryPollingWorker.MAX_BACKOFF_MS
                    )
                }
            }
        }

    // -------------------------------------------------------------------------
    // 11. Config validation
    // -------------------------------------------------------------------------

    @Test
    fun `isOverBudget detects a config whose poll rate exceeds the daily budget`() {
        // 1 request/day, polling every 60 s = 1440 calls/day > budget of 1.
        val cfg = TelemetryProviderConfig(
            providerId = "tight",
            intervalSeconds = 60L,
            requestBudgetPerDay = 1
        )
        assertTrue(cfg.isOverBudget())
    }

    @Test
    fun `isOverBudget returns false for a cadence within the daily budget`() {
        // 100 requests/day, polling every 15 min = 96 calls/day ≤ budget of 100.
        val cfg = TelemetryProviderConfig(
            providerId = "fine",
            intervalSeconds = 900L,
            requestBudgetPerDay = 100
        )
        assertFalse(cfg.isOverBudget())
    }

    // -------------------------------------------------------------------------
    // 12. Diagnostics snapshot
    // -------------------------------------------------------------------------

    @Test
    fun `diagnostics returns null before the worker has ever run`() {
        val ctx = ctx()
        ctx.getSharedPreferences(TelemetryPollingWorker.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        assertNull(TelemetryPollingWorker.diagnostics(ctx))
    }

    @Test
    fun `diagnostics snapshot reflects last-success, next-run, and budget usage after a run`() =
        runTest {
            TelemetryProviderRegistry.register(successProvider(id = "diag-provider"))
            val w = buildWorker()

            w.doWork()

            val diag = TelemetryPollingWorker.diagnostics(ctx())
            assertNotNull(diag)
            assertNotNull(diag!!.nextRunAt)
            val pd = diag.providers.firstOrNull { it.providerId == "diag-provider" }
            assertNotNull(pd)
            assertNotNull(pd!!.lastSuccessAt)
            assertNull(pd.lastFailureAt)
            assertFalse(pd.isTerminalFailure)
            assertEquals(1, pd.budgetUsedToday)
        }
}
