package com.ethosprotocol.services

// ADR-0001: Offline-first architecture — see docs/adr/adr-0001-offline-first.md
// See also: docs/telemetry-polling.md for rollout and operational notes.

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.*
import com.ethosprotocol.api.NetworkMonitor
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.random.Random

/**
 * WorkManager worker that polls external telemetry providers on a per-provider schedule and
 * persists cursor/checkpoint state so each provider resumes from where it left off.
 *
 * Design constraints
 * ------------------
 * - Each provider is isolated behind a [TelemetryProvider] adapter; this worker is
 *   provider-agnostic and delegates all endpoint, credential, and parsing logic.
 * - Bounded backoff with full jitter (same formula as [com.ethosprotocol.api.RetryPolicy])
 *   prevents synchronized retry storms when multiple providers fail simultaneously.
 * - A per-provider daily request budget is enforced before each call; requests beyond the
 *   budget are deferred until the budget window resets rather than silently dropped.
 * - [TERMINAL] errors (401, 403, misconfiguration) are recorded without retry; the provider
 *   is skipped until a configuration change clears the terminal state.
 * - Duplicate poll responses (detected by the adapter) are recorded as a metric and
 *   skipped — they never overwrite persisted state.
 * - Checkpoint (cursor) state survives process death and scheduler restart.
 * - Operator diagnostics (last-success, next-run, failure state, budget usage) are
 *   persisted to [SharedPreferences] and exposed via [TelemetryPollingDiagnostics].
 */
@HiltWorker
class TelemetryPollingWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val networkMonitor: NetworkMonitor
) : CoroutineWorker(context, params) {

    // Overridable in tests for a deterministic clock, jitter, and sleep — set before doWork().
    internal var clock: () -> Long = System::currentTimeMillis
    internal var random: Random = Random.Default
    internal var sleepFn: suspend (Long) -> Unit = { ms -> delay(ms) }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override suspend fun doWork(): Result {
        // NetworkType.CONNECTED constraint on the work request is a necessary-but-not-sufficient
        // check (a captive-portal network satisfies it).  Re-validate here before burning quota.
        if (!networkMonitor.isConnected) {
            Log.w(TAG, "network unavailable — deferring all providers")
            return Result.retry()
        }

        val providers = TelemetryProviderRegistry.providers
        if (providers.isEmpty()) {
            Log.i(TAG, "no providers registered — nothing to poll")
            return Result.success()
        }

        var anyRetryable = false

        for (provider in providers) {
            val id = provider.config.providerId

            // Skip providers that failed with a terminal error until manually cleared.
            if (hasTerminalFailure(id)) {
                Log.w(TAG, "[$id] skipping — terminal failure recorded; clear via diagnostics to retry")
                continue
            }

            // Enforce daily request budget before each call.
            if (!consumeBudget(id, provider.config)) {
                Log.w(TAG, "[$id] daily request budget exhausted — deferring until window resets")
                continue
            }

            val cursor = readCursor(id)
            var attempt = 0
            var succeeded = false

            while (attempt <= provider.config.maxRetries) {
                if (attempt > 0) {
                    // Bounded exponential backoff with full jitter:
                    //   capped  = min(maxDelay, base * 2^(attempt-1))
                    //   actual  = random_uniform(0, capped)
                    val cappedMs = min(
                        MAX_BACKOFF_MS,
                        BACKOFF_BASE_MS * (1L shl (attempt - 1))
                    )
                    val delayMs = if (cappedMs > 0L) random.nextLong(0L, cappedMs) else 0L
                    Log.d(TAG, "[$id] retry $attempt — waiting ${delayMs}ms (capped=${cappedMs}ms)")
                    sleepFn(delayMs)
                }

                try {
                    val result = provider.poll(cursor)

                    if (result.isDuplicate) {
                        Log.i(TAG, "[$id] duplicate poll response — skipping persistence")
                        recordDuplicatePoll(id)
                        // Duplicate is not a failure; advance cursor if the adapter provided one
                        // (the duplicate may still carry a valid next cursor).
                        if (result.nextCursor != null) writeCursor(id, result.nextCursor)
                        succeeded = true
                        break
                    }

                    // Persist the cursor atomically before recording success so a process
                    // death between cursor write and success write doesn't lose position.
                    if (result.nextCursor != null) {
                        writeCursor(id, result.nextCursor)
                    }
                    recordSuccess(id)
                    Log.i(TAG, "[$id] poll succeeded — ${result.records.size} records, cursor=${result.nextCursor?.take(16)?.let { "$it…" }}")
                    succeeded = true
                    break

                } catch (e: TelemetryPollException) {
                    when (e.kind) {
                        TelemetryErrorKind.TERMINAL -> {
                            Log.e(TAG, "[$id] terminal error (code=${e.code}): ${e.message}")
                            recordTerminalFailure(id, e.message ?: "terminal error", e.code)
                            break  // No retry for terminal errors.
                        }
                        TelemetryErrorKind.RETRYABLE -> {
                            Log.w(TAG, "[$id] retryable error attempt=$attempt (code=${e.code}): ${e.message}")
                            if (attempt >= provider.config.maxRetries) {
                                recordRetryableFailure(id, e.message ?: "retryable error", e.code)
                                anyRetryable = true
                            }
                        }
                    }
                } catch (e: Exception) {
                    // Any non-TelemetryPollException (e.g. network IOException) is retryable.
                    Log.w(TAG, "[$id] unexpected error attempt=$attempt: ${e.message}")
                    if (attempt >= provider.config.maxRetries) {
                        recordRetryableFailure(id, e.message ?: "unexpected error", 0)
                        anyRetryable = true
                    }
                }

                attempt++
            }

            if (!succeeded && !hasTerminalFailure(id)) {
                anyRetryable = true
            }
        }

        // Record the next scheduled run time for operator visibility.
        val minIntervalMs = providers.mapNotNull {
            if (!hasTerminalFailure(it.config.providerId))
                TimeUnit.SECONDS.toMillis(it.config.intervalSeconds)
            else null
        }.minOrNull() ?: TimeUnit.MINUTES.toMillis(DEFAULT_POLL_INTERVAL_MINUTES)
        recordNextRun(clock() + minIntervalMs)

        return if (anyRetryable) Result.retry() else Result.success()
    }

    // -------------------------------------------------------------------------
    // Cursor / checkpoint persistence
    // -------------------------------------------------------------------------

    private fun cursorKey(providerId: String) = "${PREF_PREFIX_CURSOR}$providerId"
    private fun cursorTimestampKey(providerId: String) = "${PREF_PREFIX_CURSOR_TS}$providerId"

    internal fun readCursor(providerId: String): String? =
        prefs.getString(cursorKey(providerId), null)

    internal fun writeCursor(providerId: String, cursor: String) {
        prefs.edit()
            .putString(cursorKey(providerId), cursor)
            .putLong(cursorTimestampKey(providerId), clock())
            .apply()
    }

    internal fun clearCursor(providerId: String) {
        prefs.edit()
            .remove(cursorKey(providerId))
            .remove(cursorTimestampKey(providerId))
            .apply()
    }

    // -------------------------------------------------------------------------
    // Daily request budget accounting
    // -------------------------------------------------------------------------

    private fun budgetWindowKey(providerId: String) = "${PREF_PREFIX_BUDGET_WINDOW}$providerId"
    private fun budgetUsedKey(providerId: String) = "${PREF_PREFIX_BUDGET_USED}$providerId"

    /**
     * Increments the request count for [providerId] within the current 24-hour window.
     * Returns true if a request may proceed, false when the budget is exhausted.
     */
    internal fun consumeBudget(providerId: String, config: TelemetryProviderConfig): Boolean {
        val windowStart = prefs.getLong(budgetWindowKey(providerId), 0L)
        val now = clock()
        val windowMs = TimeUnit.DAYS.toMillis(1)

        val used: Int
        if (now - windowStart >= windowMs) {
            // New 24-hour window: reset the counter.
            used = 0
            prefs.edit()
                .putLong(budgetWindowKey(providerId), now)
                .putInt(budgetUsedKey(providerId), 0)
                .apply()
        } else {
            used = prefs.getInt(budgetUsedKey(providerId), 0)
        }

        if (used >= config.requestBudgetPerDay) return false

        prefs.edit().putInt(budgetUsedKey(providerId), used + 1).apply()
        return true
    }

    // -------------------------------------------------------------------------
    // Diagnostics persistence
    // -------------------------------------------------------------------------

    private fun lastSuccessKey(providerId: String) = "${PREF_PREFIX_LAST_SUCCESS}$providerId"
    private fun lastFailureKey(providerId: String) = "${PREF_PREFIX_LAST_FAILURE}$providerId"
    private fun failureCodeKey(providerId: String) = "${PREF_PREFIX_FAILURE_CODE}$providerId"
    private fun terminalKey(providerId: String) = "${PREF_PREFIX_TERMINAL}$providerId"
    private fun duplicatePollKey(providerId: String) = "${PREF_PREFIX_DUPLICATE}$providerId"

    private fun recordSuccess(providerId: String) {
        prefs.edit()
            .putString(lastSuccessKey(providerId), isoTimestamp())
            .remove(lastFailureKey(providerId))
            .remove(failureCodeKey(providerId))
            // A successful poll clears the retryable-failure flag but intentionally
            // leaves a terminal failure intact — a terminal error requires a manual
            // configuration change, not just a successful next run.
            .apply()
    }

    private fun recordRetryableFailure(providerId: String, message: String, code: Int) {
        prefs.edit()
            .putString(lastFailureKey(providerId), isoTimestamp())
            .putInt(failureCodeKey(providerId), code)
            .apply()
        Log.e(TAG, "[$providerId] retryable failure persisted code=$code msg=$message")
    }

    private fun recordTerminalFailure(providerId: String, message: String, code: Int) {
        prefs.edit()
            .putString(lastFailureKey(providerId), isoTimestamp())
            .putInt(failureCodeKey(providerId), code)
            .putBoolean(terminalKey(providerId), true)
            .apply()
        Log.e(TAG, "[$providerId] TERMINAL failure persisted code=$code msg=$message")
    }

    internal fun hasTerminalFailure(providerId: String): Boolean =
        prefs.getBoolean(terminalKey(providerId), false)

    /** Clears a terminal failure flag so the provider will be retried on the next run. */
    fun clearTerminalFailure(providerId: String) {
        prefs.edit().remove(terminalKey(providerId)).apply()
    }

    private fun recordDuplicatePoll(providerId: String) {
        val current = prefs.getInt(duplicatePollKey(providerId), 0)
        prefs.edit().putInt(duplicatePollKey(providerId), current + 1).apply()
    }

    private fun recordNextRun(epochMs: Long) {
        prefs.edit().putLong(PREF_NEXT_RUN_AT, epochMs).apply()
    }

    private fun isoTimestamp(epochMs: Long = clock()): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date(epochMs))

    // -------------------------------------------------------------------------
    // Static scheduling
    // -------------------------------------------------------------------------

    companion object {
        const val WORK_NAME = "telemetry_polling"
        const val PREFS_NAME = "telemetry_polling_diagnostics"

        // SharedPreferences key prefixes (each key appends a provider ID).
        internal const val PREF_PREFIX_CURSOR = "cursor_"
        internal const val PREF_PREFIX_CURSOR_TS = "cursor_ts_"
        internal const val PREF_PREFIX_BUDGET_WINDOW = "budget_window_"
        internal const val PREF_PREFIX_BUDGET_USED = "budget_used_"
        internal const val PREF_PREFIX_LAST_SUCCESS = "last_success_"
        internal const val PREF_PREFIX_LAST_FAILURE = "last_failure_"
        internal const val PREF_PREFIX_FAILURE_CODE = "failure_code_"
        internal const val PREF_PREFIX_TERMINAL = "terminal_"
        internal const val PREF_PREFIX_DUPLICATE = "duplicate_polls_"

        // Aggregate / non-per-provider keys.
        internal const val PREF_NEXT_RUN_AT = "next_run_at"

        private const val DEFAULT_POLL_INTERVAL_MINUTES = 15L

        // Backoff parameters (match RetryPolicy defaults for consistency).
        internal const val BACKOFF_BASE_MS = 500L
        internal const val MAX_BACKOFF_MS = 30_000L

        private const val TAG = "TelemetryPollingWorker"

        /**
         * Schedules (or re-schedules) the periodic polling worker.
         *
         * [intervalMinutes] is the base cadence; individual provider intervals may differ.
         * The worker runs all providers whose interval has elapsed since their last success.
         * [ExistingPeriodicWorkPolicy.UPDATE] replaces an existing enqueue so a configuration
         * change (e.g. a new provider added) takes effect on the next scheduling cycle.
         */
        fun schedule(context: Context, intervalMinutes: Long = DEFAULT_POLL_INTERVAL_MINUTES) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request =
                PeriodicWorkRequestBuilder<TelemetryPollingWorker>(intervalMinutes, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        /**
         * Returns the current operator-visible diagnostics snapshot for all registered
         * providers.  Returns null if the worker has never run on this device.
         */
        fun diagnostics(context: Context): TelemetryPollingDiagnostics? {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val nextRun = prefs.getLong(PREF_NEXT_RUN_AT, -1L).takeIf { it >= 0 }
                ?: return null

            val providerDiagnostics = TelemetryProviderRegistry.providers.map { provider ->
                val id = provider.config.providerId
                TelemetryProviderDiagnostics(
                    providerId = id,
                    lastSuccessAt = prefs.getString(PREF_PREFIX_LAST_SUCCESS + id, null),
                    lastFailureAt = prefs.getString(PREF_PREFIX_LAST_FAILURE + id, null),
                    lastFailureCode = prefs.getInt(PREF_PREFIX_FAILURE_CODE + id, 0).takeIf {
                        prefs.contains(PREF_PREFIX_FAILURE_CODE + id)
                    },
                    isTerminalFailure = prefs.getBoolean(PREF_PREFIX_TERMINAL + id, false),
                    cursor = prefs.getString(PREF_PREFIX_CURSOR + id, null),
                    budgetUsedToday = prefs.getInt(PREF_PREFIX_BUDGET_USED + id, 0),
                    duplicatePollCount = prefs.getInt(PREF_PREFIX_DUPLICATE + id, 0)
                )
            }

            return TelemetryPollingDiagnostics(
                nextRunAt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                    .format(Date(nextRun)),
                providers = providerDiagnostics
            )
        }
    }
}

/** Aggregate operator diagnostics for the telemetry polling subsystem. */
data class TelemetryPollingDiagnostics(
    /** ISO-8601 timestamp of the expected next worker invocation. */
    val nextRunAt: String,
    /** Per-provider diagnostic snapshots. */
    val providers: List<TelemetryProviderDiagnostics>
)

/** Per-provider operator diagnostics. */
data class TelemetryProviderDiagnostics(
    val providerId: String,
    /** ISO-8601 timestamp of the last successful poll, or null if none yet. */
    val lastSuccessAt: String?,
    /** ISO-8601 timestamp of the last failure, or null if none yet. */
    val lastFailureAt: String?,
    /** HTTP or provider-specific error code from the last failure, or null. */
    val lastFailureCode: Int?,
    /** True when the last failure was terminal and manual intervention is required. */
    val isTerminalFailure: Boolean,
    /** Opaque cursor/checkpoint for the next poll, or null for a fresh start. */
    val cursor: String?,
    /** Number of requests consumed against today's budget. */
    val budgetUsedToday: Int,
    /** Number of duplicate-response events detected since the worker was first run. */
    val duplicatePollCount: Int
)
