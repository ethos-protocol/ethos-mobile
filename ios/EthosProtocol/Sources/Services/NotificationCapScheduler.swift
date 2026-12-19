import UserNotifications
import Foundation

/// #942: iOS caps the number of pending local notification requests per app at 64
/// (`UNUserNotificationCenter`'s documented limit). `center.add(request)` silently
/// drops any request past that cap with no error and no signal to the caller, so a
/// device with enough vaults to generate more than 64 combined vault-expiry and
/// check-in requests was quietly losing its least-recently-scheduled ones — while
/// `NotificationDeliveryLog` kept recording every one of them as `.scheduled`.
///
/// Both `VaultExpiryNotificationService` and `NotificationService` route their
/// local-notification scheduling through this single actor so the cap is enforced
/// against the *global* set of pending requests across every vault, not just the
/// batch a single call is trying to add. A serial actor also keeps two overlapping
/// scheduling calls (e.g. looping over many vaults) from racing on the same read of
/// `pendingNotificationRequests()`.
actor NotificationCapScheduler {
    static let shared = NotificationCapScheduler()

    /// `UNUserNotificationCenter`'s real per-app limit on pending local requests.
    static let maxPendingRequests = 64

    /// One request this call wants scheduled, plus the metadata needed to log its
    /// outcome — kept separate from `UNNotificationRequest` itself, which carries no
    /// vault ID or event-type string of its own.
    struct Candidate {
        let request: UNNotificationRequest
        let eventType: String
        let vaultID: String
    }

    private init() {}

    /// Schedules `candidates`, keeping only the nearest-firing `maxPendingRequests`
    /// requests across `candidates` and whatever is already pending. Already-pending
    /// requests bumped out by a more urgent candidate are cancelled; candidates that
    /// don't make the cut are never added and are logged as `.failed` instead of
    /// `.scheduled`. A request that errors on `add` is also logged as `.failed`.
    func schedule(_ candidates: [Candidate], center: UNUserNotificationCenter = .current()) async {
        guard !candidates.isEmpty else { return }

        let pending = await center.pendingNotificationRequests()
        let newIdentifiers = Set(candidates.map(\.request.identifier))
        // Requests this call is about to replace (same identifier) shouldn't count
        // twice against the cap or be "evicted" only to be re-added below.
        let survivingPending = pending.filter { !newIdentifiers.contains($0.identifier) }

        func fireDate(_ trigger: UNNotificationTrigger?) -> Date {
            trigger?.nextTriggerDate() ?? .distantFuture
        }

        var ranked: [(identifier: String, date: Date)] =
            survivingPending.map { ($0.identifier, fireDate($0.trigger)) }
        ranked += candidates.map { ($0.request.identifier, fireDate($0.request.trigger)) }
        ranked.sort { $0.date < $1.date }

        let kept = Set(ranked.prefix(Self.maxPendingRequests).map(\.identifier))

        let evicted = survivingPending.map(\.identifier).filter { !kept.contains($0) }
        if !evicted.isEmpty {
            center.removePendingNotificationRequests(withIdentifiers: evicted)
        }

        for candidate in candidates {
            guard kept.contains(candidate.request.identifier) else {
                NotificationDeliveryLog.shared.record(
                    kind: .failed, source: .local,
                    eventType: candidate.eventType, vaultID: candidate.vaultID)
                continue
            }
            do {
                try await center.add(candidate.request)
                NotificationDeliveryLog.shared.record(
                    kind: .scheduled, source: .local,
                    eventType: candidate.eventType, vaultID: candidate.vaultID)
            } catch {
                NotificationDeliveryLog.shared.record(
                    kind: .failed, source: .local,
                    eventType: candidate.eventType, vaultID: candidate.vaultID)
            }
        }
    }
}
