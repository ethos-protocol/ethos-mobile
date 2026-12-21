# Telemetry Polling Worker

**Domain:** External telemetry ingestion for cooperative generation-credit accounting.  Generation
credits are assigned to cooperative members through the Ethos vault system; this worker supplies
the raw per-provider generation data the backend needs to make those assignments.

---

## Architecture

```
TelemetryProviderRegistry
        │  register(TelemetryProvider)
        ▼
TelemetryPollingWorker  (WorkManager CoroutineWorker, periodic)
    │
    ├─ per-provider loop
    │      ├─ hasTerminalFailure?  → skip
    │      ├─ consumeBudget?       → skip / decrement
    │      ├─ provider.poll(cursor)
    │      │      ├─ OK            → writeCursor, recordSuccess
    │      │      ├─ isDuplicate   → advanceCursor, recordDuplicatePoll
    │      │      ├─ RETRYABLE     → backoff + jitter, retry ≤ maxRetries
    │      │      └─ TERMINAL      → recordTerminalFailure, skip forever
    │      └─ persist diagnostics
    └─ recordNextRun
```

Each external data source is wrapped in a `TelemetryProvider` adapter that is completely
isolated: credentials, endpoint, and response parsing live exclusively inside the adapter.
The worker is provider-agnostic.

---

## Adding a new provider

1. Create a class that implements `TelemetryProvider`:
   ```kotlin
   class AcmeEnergyProvider(private val credentials: AcmeCredentials) : TelemetryProvider {
       override val config = TelemetryProviderConfig(
           providerId    = "acme-energy",
           intervalSeconds      = 900,       // poll every 15 minutes
           requestBudgetPerDay  = 96,        // ≤ budget (96 calls/day)
           timeoutSeconds       = 20,
           maxRetries           = 3
       )

       override suspend fun poll(cursor: String?): TelemetryPollResult {
           // Fetch from the Acme endpoint, translate to TelemetryRecord.
           // Throw TelemetryPollException(TERMINAL, ...) for 401/403.
           // Throw TelemetryPollException(RETRYABLE, ...) for 5xx / timeouts.
       }
   }
   ```

2. Register it at application start-up (e.g. in `EthosProtocolApplication.onCreate`):
   ```kotlin
   TelemetryProviderRegistry.register(AcmeEnergyProvider(credentials))
   ```

3. Ensure `intervalSeconds` and `requestBudgetPerDay` are consistent:
   ```kotlin
   // Compile-time guard — throw in a test if isOverBudget() is true.
   check(!config.isOverBudget()) { "Provider ${config.providerId} exceeds daily budget" }
   ```

4. Schedule the worker once (idempotent):
   ```kotlin
   TelemetryPollingWorker.schedule(context)
   ```

---

## Per-provider configuration

| Field | Type | Minimum | Default | Notes |
|---|---|---|---|---|
| `providerId` | String | — | — | Stable key; used in prefs and logs; never shown to users |
| `intervalSeconds` | Long | 60 | — | How often to poll; enforced by the worker against the budget |
| `requestBudgetPerDay` | Int | 1 | — | Max API calls in a 24-hour sliding window |
| `timeoutSeconds` | Long | 1 | 30 | Per-request network timeout |
| `maxRetries` | Int | 0 | 3 | Retry limit for `RETRYABLE` errors within one scheduling cycle |

---

## Backoff and retry

Retryable failures use full-jitter exponential backoff (same formula as `RetryPolicy`):

```
capped  = min(30 000 ms, 500 ms × 2^(attempt−1))
actual  = random_uniform(0, capped)
```

The `RETRYABLE` / `TERMINAL` distinction is the caller's contract:

| Condition | Kind | Effect |
|---|---|---|
| Network timeout, 5xx | `RETRYABLE` | Backoff + retry up to `maxRetries`; then WorkManager retries |
| 401 / 403 / misconfiguration | `TERMINAL` | Recorded; provider skipped until `clearTerminalFailure()` |
| Any other exception | `RETRYABLE` | Same as above |

---

## Cursor / checkpoint

The last opaque cursor returned by each provider is persisted to `SharedPreferences` under
`cursor_<providerId>` before `last_success_<providerId>` is written.  This ordering means:

- If the process dies after writing the cursor but before writing success, the next run
  starts from the correct position and simply re-records success without re-fetching data.
- If the process dies before writing the cursor, the next run re-fetches the same page; the
  adapter should detect this via its own deduplication and return `isDuplicate = true`.

Cursors are cleared by calling `TelemetryPollingWorker(...).clearCursor(providerId)`.

---

## Operator diagnostics

`TelemetryPollingWorker.diagnostics(context)` returns a `TelemetryPollingDiagnostics`
snapshot that exposes, per provider:

| Field | Description |
|---|---|
| `lastSuccessAt` | ISO-8601 timestamp of the last successful poll |
| `lastFailureAt` | ISO-8601 timestamp of the last failure |
| `lastFailureCode` | HTTP / provider error code |
| `isTerminalFailure` | Whether the provider is in a terminal-failure state |
| `cursor` | Current checkpoint position |
| `budgetUsedToday` | Requests consumed against today's budget |
| `duplicatePollCount` | Lifetime count of duplicate-response events |
| `nextRunAt` | ISO-8601 estimated next invocation |

The snapshot is surfaced in the existing `DebugInfoScreen` for support and QA triage; it is
never shown to end users.

---

## Rollout and migration notes

This feature is a new, additive component with no changes to existing database schemas,
API contracts, or WorkManager work names.  No migration is required.

**Rollout checklist:**
1. Register at least one `TelemetryProvider` implementation — the worker is a no-op until
   then and does not schedule itself.
2. Call `TelemetryPollingWorker.schedule(context)` from `Application.onCreate()` once a
   provider is registered.
3. Verify `config.isOverBudget() == false` for every provider before shipping.
4. Confirm in logcat (`TelemetryPollingWorker` tag) that at least one successful poll
   is recorded before promoting to production.
5. Confirm `diagnostics(context)` returns a non-null snapshot with `lastSuccessAt` set.

**Recovery after terminal failure:**
A terminal failure means the provider has responded with an unrecoverable error (e.g. 401
after a credential rotation).  Resolve the root cause (update credentials, fix configuration),
then call `TelemetryPollingWorker(...).clearTerminalFailure(providerId)` — or restart the
app, which reconstructs the worker with a fresh context — to allow the next run to retry.

---

## Validation commands

The test file `android/app/src/test/java/com/ethosprotocol/TelemetryPollingWorkerTest.kt`
exercises the scenarios listed below.  Run from the repo root:

```bash
cd android
./gradlew :app:testDebugUnitTest --tests "com.ethosprotocol.TelemetryPollingWorkerTest" --info
```

| Test | Scenario |
|---|---|
| `returns success immediately when no providers are registered` | No-op when registry is empty |
| `returns retry when network is unavailable and does not consume budget` | Network gate |
| `successful poll persists cursor and last-success timestamp` | Happy path |
| `null next cursor does not overwrite an existing cursor` | Cursor durability |
| `terminal error sets terminal flag and does not retry` | Terminal classification |
| `provider with terminal failure is skipped on subsequent runs` | Skipping after terminal |
| `clearing terminal failure allows the provider to be polled again` | Manual recovery |
| `retryable errors trigger backoff sleep and succeed on the final attempt` | Retry + jitter |
| `retryable errors that exhaust retries return retry result` | Retry exhaustion |
| `duplicate poll response increments counter, advances cursor, and returns success` | Duplicate handling |
| `cursor persists across worker restarts and is delivered to the next poll` | Scheduler restart |
| `budget is consumed per poll and exhaustion defers the provider` | Throttling |
| `budget window resets after 24 hours allowing the provider to run again` | Budget window reset |
| `terminal failure on one provider does not prevent a successful provider from running` | Mixed outcomes |
| `backoff delays are always non-negative and bounded by MAX_BACKOFF_MS across seeds` | Jitter bounds |
| `isOverBudget detects a config whose poll rate exceeds the daily budget` | Config validation |
| `diagnostics returns null before the worker has ever run` | Diagnostics pre-condition |
| `diagnostics snapshot reflects last-success, next-run, and budget usage after a run` | Diagnostics post-run |
