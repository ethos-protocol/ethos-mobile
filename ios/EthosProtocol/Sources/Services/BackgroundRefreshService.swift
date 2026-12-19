import BackgroundTasks
import Foundation
import os.log

// Protocol for testable refresh task lifecycle
protocol BackgroundRefreshTask {
    var expirationHandler: (() -> Void)? { get set }
    func setTaskCompleted(success: Bool)
}

extension BGAppRefreshTask: BackgroundRefreshTask {}

// Closure for injecting dependencies during testing
typealias VaultListProvider = () async throws -> [Vault]

// Requires "app.ethos-protocol.vault-ttl-refresh" in BGTaskSchedulerPermittedIdentifiers (Info.plist).
final class BackgroundRefreshService {
    static let shared = BackgroundRefreshService()
    static let taskIdentifier = "app.ethos-protocol.vault-ttl-refresh"

    // #204: see docs/background-task-scheduling.md — used to compare requested vs.
    // real-world observed cadence against CheckInSyncTask's separate scheduling pool.
    private static let log = OSLog(subsystem: "app.ethos-protocol", category: "background-scheduling")

    // Injected dependency for testing; defaults to APIClient.shared.listAllVaults()
    // — every page, not just the first (#21), so a TTL warning isn't missed for
    // an account with more vaults than fit on one page.
    var vaultListProvider: VaultListProvider = { try await APIClient.shared.listAllVaults() }

    // Injected dependency for testing: NotificationService.shared.scheduleTTLWarning()
    // calls UNUserNotificationCenter.current(), which raises
    // "bundleProxyForCurrentProcess is nil" in the bare, unhosted SPM test bundle —
    // this seam lets HandleRefreshTests no-op it instead of crashing.
    var scheduleTTLWarning: (String, UInt64) -> Void = { vaultID, ttlRemaining in
        NotificationService.shared.scheduleTTLWarning(vaultID: vaultID, ttlRemaining: ttlRemaining)
    }

    // Tracks whether scheduleAppRefresh was called (for testing). `internal` (not
    // `private(set)`): HandleRefreshTests resets this between runs via `@testable import`,
    // which — like `private init()` — a `private` setter would block from another file.
    var scheduleAppRefreshCallCount = 0

    // `internal` (not `private`): lets tests construct a BackgroundRefreshService via
    // `@testable import` instead of only exercising the shared singleton, mirroring
    // APIClient's testable init.
    init() {}

    func registerBackgroundTask() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.taskIdentifier, using: nil) { [weak self] task in
            // #776: a force-cast here crashed the handler if iOS delivered a different task type.
            guard let refreshTask = task as? BGAppRefreshTask else {
                task.setTaskCompleted(success: false)
                return
            }
            self?.handleRefresh(task: refreshTask)
        }
    }

    // Injected for testing: returns the most urgent TTL across the current vault list.
    // Defaults to nil (unknown), which causes computeBackgroundRefreshInterval to fall
    // back to 15 minutes (the same conservative default as the widget).
    var mostUrgentTTLProvider: (() -> UInt64?)? = nil

    func scheduleAppRefresh() {
        scheduleAppRefreshCallCount += 1
        let request = BGAppRefreshTaskRequest(identifier: Self.taskIdentifier)
        let interval = computeBackgroundRefreshInterval(ttlRemainingSecs: mostUrgentTTLProvider?())
        request.earliestBeginDate = Date(timeIntervalSinceNow: interval)
        do {
            try BGTaskScheduler.shared.submit(request)
        } catch {
            // #773: submit errors (e.g. TooManyScheduled, NotPermitted) previously vanished
            // silently, stopping the TTL refresh with no trace. Log the redacted message and
            // record the error code so the failure is visible in diagnostics.
            let code = (error as NSError).code
            os_log(.error, log: Self.log, "submit failed: code=%{public}d error=%{public}@",
                   code, LogRedactor.redactString(error.localizedDescription))
            PerformanceMonitor.shared.recordBackgroundSubmitFailure(code: code)
        }
        // #204: lets a multi-day Console.app trace compare requested vs. observed cadence.
        os_log(.info, log: Self.log, "scheduled: earliestBeginDate=+%.0fs", interval)
    }

    /// Cancels the pending BGAppRefreshTaskRequest (used on sign-out, so a stale
    /// background refresh doesn't run — and re-schedule itself — for a signed-out user).
    func cancelScheduledRefresh() {
        BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.taskIdentifier)
    }

    func handleRefresh(task: BackgroundRefreshTask) {
        Self.log.log("invoked")
        scheduleAppRefresh()

        // Register the expiration handler before kicking off the async work so there's no
        // window where the system could expire the task before we're able to cancel it.
        // `BackgroundRefreshTask` isn't class-constrained, so the compiler won't assign through
        // the immutable `task` parameter directly even though every real conformer
        // (BGAppRefreshTask, MockBackgroundRefreshTask) is a class — shadow it with a local
        // `var` for this one synchronous mutation. The `Task { ... }` closure below captures
        // the original `task` (never mutated) instead, so it doesn't need to capture a `var`
        // across a concurrency boundary.
        var mutableTask = task
        var refreshTask: Task<Void, Never>?
        mutableTask.expirationHandler = { refreshTask?.cancel() }

        refreshTask = Task {
            do {
                let vaults = try await vaultListProvider()
                for vault in vaults where vault.status == .active {
                    if let ttl = vault.ttlRemaining, ttl < 86_400 {
                        scheduleTTLWarning(vault.id, ttl)
                    }
                }
                task.setTaskCompleted(success: true)
            } catch {
                task.setTaskCompleted(success: false)
            }
        }
    }
}
