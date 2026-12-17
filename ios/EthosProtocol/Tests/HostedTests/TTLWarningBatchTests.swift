import UserNotifications
import XCTest
@testable import EthosProtocol

final class TTLWarningBatchTests: XCTestCase {
    func testRelaunchAfterDeliveryExcludesStaleVaultsFromNextSummary() async throws {
        let center = UNUserNotificationCenter.current()
        let defaults = UserDefaults.standard
        let batchKey = "com.ethosprotocol.pending_ttl_warning_batch"
        let identifier = "ttl-warning-batch"
        let keys = [batchKey, "com.ethosprotocol.notification_preferences",
                    "com.ethosprotocol.notification_delivery_log"]
        let saved = keys.map { ($0, defaults.object(forKey: $0)) }
        defer {
            center.removePendingNotificationRequests(withIdentifiers: [identifier])
            for (key, value) in saved { defaults.set(value, forKey: key) }
        }

        let hour = Calendar.current.component(.hour, from: Date())
        var preferences = NotificationPreferences.default
        preferences.quietHoursEnabled = true
        preferences.quietHoursStart = (hour + 23) % 24
        preferences.quietHoursEnd = (hour + 2) % 24
        NotificationPreferences.current = preferences

        // Simulate relaunch after iOS delivered yesterday's summary while the
        // app was terminated. Only the legacy IDs survived, with no pending request.
        center.removePendingNotificationRequests(withIdentifiers: [identifier])
        defaults.set(["already-delivered"], forKey: batchKey)

        let currentVaults = ["current-first", "current-second"]
        for id in currentVaults {
            NotificationService.shared.scheduleTTLWarning(vaultID: id, ttlRemaining: 3_600)
        }

        // The simulator can persist the batch even without notification permission.
        XCTAssertEqual(Set(defaults.stringArray(forKey: batchKey) ?? []), Set(currentVaults))
        let settings = await center.notificationSettings()
        guard [.authorized, .provisional, .ephemeral].contains(settings.authorizationStatus) else { return }

        let requests = await center.pendingNotificationRequests()
        let summary = try XCTUnwrap(requests.first { $0.identifier == identifier })
        XCTAssertEqual(summary.content.body, "2 vaults have TTL warnings waiting.")
    }
}
