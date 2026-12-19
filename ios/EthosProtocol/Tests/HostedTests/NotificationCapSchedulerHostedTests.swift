import XCTest
import UserNotifications
@testable import EthosProtocol

// #942: a device with enough vaults can generate more local-notification requests
// than iOS's 64-pending-request cap. These run in the hosted EthosProtocolTests
// target, which has a real UNUserNotificationCenter — see the other hosted tests in
// this directory for why (the bare SPM bundle has no app host process).
final class NotificationCapSchedulerHostedTests: XCTestCase {

    override func tearDown() {
        UNUserNotificationCenter.current().removeAllPendingNotificationRequests()
        super.tearDown()
    }

    func test_thirtyVaultAccount_keepsOnlyNearestExpiriesWithinCap() async throws {
        try XCTSkipIf(ProcessInfo.processInfo.environment["CI"] != nil,
                      "Notification authorization cannot be granted in this CI environment")

        UNUserNotificationCenter.current().removeAllPendingNotificationRequests()

        let vaultCount = 30
        let vaultIDs = (0..<vaultCount).map { "cap-test-vault-\($0)-\(UUID().uuidString)" }

        // Each vault gets 3 expiry reminders (1/3/7 days before) instead of the
        // default single one, so 30 vaults generate 90 requests — well past the
        // 64-request cap — and ttlRemaining is staggered per vault so every one of
        // the 90 fire times is distinct and independently reproducible below.
        var expected: [(identifier: String, fireInSeconds: Int)] = []
        for (index, vaultID) in vaultIDs.enumerated() {
            let prefs = VaultNotificationPreferences(vaultID: vaultID, notificationDays: [1, 3, 7])
            prefs.save()
            let ttlRemaining = UInt64(700_000 + index * 41)

            await VaultExpiryNotificationService.shared.scheduleVaultExpiryNotifications(
                vaultID: vaultID, vaultName: vaultID, ttlRemaining: ttlRemaining)

            for (dayIndex, days) in [7, 3, 1].enumerated() {
                let secondsBefore = UInt64(days * 86_400)
                guard secondsBefore <= ttlRemaining else { continue }
                let fireInSeconds = Int(ttlRemaining) - Int(secondsBefore)
                guard fireInSeconds > 0 else { continue }
                expected.append((identifier: "vault-expiry-\(vaultID)-\(dayIndex)", fireInSeconds: fireInSeconds))
            }
        }

        XCTAssertEqual(expected.count, vaultCount * 3, "Test setup should generate exactly 90 candidate requests")

        let expectedKept = Set(
            expected.sorted { $0.fireInSeconds < $1.fireInSeconds }
                .prefix(NotificationCapScheduler.maxPendingRequests)
                .map(\.identifier)
        )

        let pending = await UNUserNotificationCenter.current().pendingNotificationRequests()
        let ourPending = pending.filter { $0.identifier.hasPrefix("vault-expiry-cap-test-vault-") }

        XCTAssertEqual(ourPending.count, NotificationCapScheduler.maxPendingRequests,
                       "Pending requests from this test must be clamped to the 64-request cap")
        XCTAssertEqual(Set(ourPending.map(\.identifier)), expectedKept,
                       "Only the nearest-firing 64 of the 90 generated requests should remain pending")

        for vaultID in vaultIDs {
            VaultNotificationPreferences.delete(for: vaultID)
        }
    }
}
