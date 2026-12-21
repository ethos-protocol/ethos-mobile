package com.ethosprotocol.services

// Cooperative-management product direction: generation credits are assigned to cooperative
// members via the Ethos vault system. This module polls external telemetry endpoints that
// supply the raw generation data the backend uses to assign those credits.

import android.util.Log
import java.util.concurrent.TimeUnit

/**
 * Classification of a poll-attempt error.
 *
 * [RETRYABLE] errors are transient (network blip, 5xx, timeout) — the worker backs off and
 * tries again.  [TERMINAL] errors are definitive (401, 403, malformed provider config) — the
 * worker records a permanent failure, skips this provider until a configuration change, and
 * never retries on its own.
 */
enum class TelemetryErrorKind { RETRYABLE, TERMINAL }

/**
 * Outcome returned by a single [TelemetryProvider.poll] call.
 *
 * @property records       The raw records fetched in this poll cycle.  An empty list is
 *                         valid — it means no new data since the last [cursor].
 * @property nextCursor    Opaque position token to pass on the next call.  Null means the
 *                         provider has no cursor concept and is polled from scratch each time.
 * @property isDuplicate   True when the provider returned data the client has already seen
 *                         (e.g. the cursor was reset and the first page was re-delivered).
 *                         The worker records a duplicate-poll metric and skips persistence.
 */
data class TelemetryPollResult(
    val records: List<TelemetryRecord>,
    val nextCursor: String? = null,
    val isDuplicate: Boolean = false
)

/**
 * A single telemetry record from an external provider.
 *
 * Fields are intentionally generic: each adapter transforms its provider-specific payload into
 * this shape before returning it to the worker, so the worker stays provider-agnostic.
 */
data class TelemetryRecord(
    /** Provider-issued unique identifier for this record (used for deduplication). */
    val id: String,
    /** ISO-8601 timestamp the data point was recorded at the source. */
    val timestamp: String,
    /** Raw key-value payload; callers must not assume any particular key set. */
    val payload: Map<String, String>
)

/**
 * Error thrown by [TelemetryProvider.poll] to signal a poll failure.
 *
 * @property kind   Whether the caller should retry ([RETRYABLE]) or give up ([TERMINAL]).
 * @property code   HTTP status code or provider-specific error code (0 when not applicable).
 * @property cause  Underlying exception, if any.
 */
class TelemetryPollException(
    val kind: TelemetryErrorKind,
    override val message: String,
    val code: Int = 0,
    override val cause: Throwable? = null
) : Exception(message, cause)

/**
 * Per-provider polling configuration.
 *
 * @property providerId          Stable, human-readable identifier (used as a key in
 *                               diagnostics, prefs, and logs — never shown to end users).
 * @property intervalSeconds     How often to poll this provider, in seconds.  The worker
 *                               enforces a minimum of [MIN_INTERVAL_SECONDS].
 * @property requestBudgetPerDay Maximum API calls the worker may make to this provider in a
 *                               24-hour window.  Requests beyond this budget are deferred.
 * @property timeoutSeconds      Per-request network timeout.
 * @property maxRetries          How many times a [RETRYABLE] failure may be retried within a
 *                               single scheduling cycle before the cycle is counted as failed.
 */
data class TelemetryProviderConfig(
    val providerId: String,
    val intervalSeconds: Long,
    val requestBudgetPerDay: Int,
    val timeoutSeconds: Long = DEFAULT_TIMEOUT_SECONDS,
    val maxRetries: Int = DEFAULT_MAX_RETRIES
) {
    init {
        require(providerId.isNotBlank()) { "providerId must not be blank" }
        require(intervalSeconds >= MIN_INTERVAL_SECONDS) {
            "intervalSeconds must be >= $MIN_INTERVAL_SECONDS (got $intervalSeconds)"
        }
        require(requestBudgetPerDay > 0) { "requestBudgetPerDay must be > 0" }
        require(timeoutSeconds > 0) { "timeoutSeconds must be > 0" }
        require(maxRetries >= 0) { "maxRetries must be >= 0" }
    }

    /** True when the daily budget would be exhausted by polling at [intervalSeconds]. */
    fun isOverBudget(): Boolean {
        val callsPerDay = TimeUnit.DAYS.toSeconds(1).toDouble() / intervalSeconds
        return callsPerDay > requestBudgetPerDay
    }

    companion object {
        const val MIN_INTERVAL_SECONDS = 60L        // 1-minute floor to avoid accidental hammering
        const val DEFAULT_TIMEOUT_SECONDS = 30L
        const val DEFAULT_MAX_RETRIES = 3
    }
}

/**
 * Typed adapter for a single external telemetry provider.
 *
 * Each provider is isolated behind this interface: credentials, endpoint, and
 * response-parsing logic are entirely encapsulated.  The worker interacts with every
 * provider through this contract only.
 *
 * Implementations must be thread-safe; the worker may call [poll] from a background thread.
 *
 * Usage: throw [TelemetryPollException] with the appropriate [TelemetryErrorKind] to
 * communicate failure.  Any other exception is treated as [RETRYABLE].
 */
interface TelemetryProvider {
    val config: TelemetryProviderConfig

    /**
     * Fetches one page of telemetry records starting after [cursor] (or from the
     * beginning when [cursor] is null).
     *
     * @throws TelemetryPollException on any error.
     */
    suspend fun poll(cursor: String?): TelemetryPollResult
}

/**
 * Registry of all known [TelemetryProvider] instances.
 *
 * Registrations are made at app start-up (from [com.ethosprotocol.di.AppModule]); the worker
 * reads the list at scheduling time.  The registry is intentionally separate from the DI
 * container so tests can build it directly without a full Hilt graph.
 */
object TelemetryProviderRegistry {
    private val _providers = mutableListOf<TelemetryProvider>()

    val providers: List<TelemetryProvider> get() = _providers.toList()

    /** Registers [provider]. Safe to call from multiple threads; the list is synchronized. */
    @Synchronized
    fun register(provider: TelemetryProvider) {
        val existing = _providers.indexOfFirst { it.config.providerId == provider.config.providerId }
        if (existing >= 0) {
            Log.w(TAG, "replacing existing registration for ${provider.config.providerId}")
            _providers[existing] = provider
        } else {
            _providers.add(provider)
        }
    }

    /** Removes all registered providers.  Used in tests to reset state between runs. */
    @Synchronized
    fun clear() {
        _providers.clear()
    }

    private const val TAG = "TelemetryProviderRegistry"
}
