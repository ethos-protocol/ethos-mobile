import BackgroundTasks
import XCTest
@testable import EthosProtocol

// Keep the real service dependencies in the linked CheckInSyncTask source.
// Only the scheduler is replaced in this test module.
typealias APIClient = EthosProtocol.APIClient
typealias APIError = EthosProtocol.APIError
typealias PendingCheckInStore = EthosProtocol.PendingCheckInStore
typealias NotificationService = EthosProtocol.NotificationService
typealias NotificationDeliveryLog = EthosProtocol.NotificationDeliveryLog
typealias LogRedactor = EthosProtocol.LogRedactor

final class BGTaskScheduler {
    static let shared = BGTaskScheduler()
    var submittedIDs: [String] = []

    func register(forTaskWithIdentifier identifier: String, using queue: DispatchQueue?,
                  launchHandler: @escaping (BGTask) -> Void) {
        XCTFail("Scheduling should not register a background task")
    }

    func submit(_ request: BGTaskRequest) throws {
        submittedIDs.append(request.identifier)
        throw NSError(domain: "BGTaskSchedulerErrorDomain", code: 2,
                      userInfo: [NSLocalizedDescriptionKey: "Too many pending requests"])
    }
}

final class CheckInSchedulingTests: XCTestCase {
    func testRejectedSubmissionRecordsLocalCheckInFailure() throws {
        let scheduler = BGTaskScheduler.shared
        let log = NotificationDeliveryLog.shared
        let key = "com.ethosprotocol.notification_delivery_log"
        let previous = UserDefaults.standard.data(forKey: key)
        defer {
            UserDefaults.standard.set(previous, forKey: key)
            scheduler.submittedIDs.removeAll()
        }
        log.clear()

        CheckInSyncTask.shared.scheduleSync()

        XCTAssertEqual(scheduler.submittedIDs, [CheckInSyncTask.taskIdentifier])
        let events = log.recentEvents()
        XCTAssertEqual(events.count, 1)
        let failure = try XCTUnwrap(events.first)
        XCTAssertEqual(failure.source, .local)
        XCTAssertEqual(failure.kind, .suppressed)
        XCTAssertEqual(failure.eventType, "check_in_sync_schedule_failed")
    }
}
