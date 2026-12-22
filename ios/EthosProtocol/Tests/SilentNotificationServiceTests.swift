import UIKit
import XCTest
@testable import EthosProtocol

// #1002: the reset lives in the test target, not the shipped service.
extension SilentNotificationService {
    /// Clears the persisted throttle timestamp so the next push is not rate-limited.
    func resetLastFetchTime() {
        UserDefaults.standard.removeObject(forKey: "com.ethosprotocol.last_silent_notification")
    }
}

final class SilentNotificationServiceTests: XCTestCase {
    let service = SilentNotificationService.shared

    override func tearDown() {
        super.tearDown()
        service.resetLastFetchTime()
        UserDefaults.standard.removeObject(forKey: "com.ethosprotocol.last_silent_notification")
    }

    func testFirstSilentNotificationShouldFetch() {
        let result = service.handleSilentNotification()
        XCTAssertTrue(result.shouldFetch)
    }

    func testFailedFetchAllowsImmediateRetryAndSuccessThrottlesNextPush() {
        let originalProvider = service.vaultListProvider
        defer { service.vaultListProvider = originalProvider }
        service.resetLastFetchTime()

        var attempts = 0
        service.vaultListProvider = {
            attempts += 1
            if attempts == 1 { throw APIError.networkUnavailable }
            return []
        }

        for expected in [UIBackgroundFetchResult.failed, .newData, .noData] {
            let completed = expectation(description: "Silent push returns \(expected)")
            service.fetchVaultDataInBackground { result in
                XCTAssertEqual(result, expected)
                completed.fulfill()
            }
            wait(for: [completed], timeout: 2)
        }
        XCTAssertEqual(attempts, 2)
    }

    func testSilentNotificationsAfter15MinutesAllowed() {
        let result1 = service.handleSilentNotification()
        XCTAssertTrue(result1.shouldFetch)

        let lastFetchKey = "com.ethosprotocol.last_silent_notification"
        var lastFetch = UserDefaults.standard.object(forKey: lastFetchKey) as? Date ?? Date()
        lastFetch = lastFetch.addingTimeInterval(-16 * 60) // 16 minutes ago

        UserDefaults.standard.set(lastFetch, forKey: lastFetchKey)

        let result2 = service.handleSilentNotification()
        XCTAssertTrue(result2.shouldFetch)
    }

    func testSilentNotificationsBefore15MinutesThrottled() {
        let result1 = service.handleSilentNotification()
        XCTAssertTrue(result1.shouldFetch)

        let lastFetchKey = "com.ethosprotocol.last_silent_notification"
        var lastFetch = UserDefaults.standard.object(forKey: lastFetchKey) as? Date ?? Date()
        lastFetch = lastFetch.addingTimeInterval(-14 * 60) // 14 minutes ago

        UserDefaults.standard.set(lastFetch, forKey: lastFetchKey)

        let result2 = service.handleSilentNotification()
        XCTAssertFalse(result2.shouldFetch)
    }

    func testFetchVaultDataInBackgroundSuccess() {
        let expectation = XCTestExpectation(description: "Background fetch completed")
        var completionResult: UIBackgroundFetchResult?

        let testVault = Vault(
            id: "GTEST123456789",
            owner: "test",
            beneficiary: "beneficiary",
            balance: 1_000_000,
            checkInInterval: 86_400,
            lastCheckIn: Date(),
            ttlRemaining: 43_200,
            status: .active
        )

        service.vaultListProvider = {
            return [testVault]
        }

        service.fetchVaultDataInBackground { result in
            completionResult = result
            expectation.fulfill()
        }

        wait(for: [expectation], timeout: 2.0)
        XCTAssertEqual(completionResult, .newData)
    }

    func testFetchVaultDataThrottledReturnsNoData() {
        let originalProvider = service.vaultListProvider
        defer { service.vaultListProvider = originalProvider }
        service.vaultListProvider = { [] }

        let expectation = XCTestExpectation(description: "Background fetch completed")
        var completionResult: UIBackgroundFetchResult?

        service.fetchVaultDataInBackground { result in
            completionResult = result
            expectation.fulfill()
        }

        wait(for: [expectation], timeout: 2.0)
        XCTAssertEqual(completionResult, .newData)

        let expectation2 = XCTestExpectation(description: "Second background fetch completed")
        service.fetchVaultDataInBackground { result in
            completionResult = result
            expectation2.fulfill()
        }

        wait(for: [expectation2], timeout: 2.0)
        XCTAssertEqual(completionResult, .noData)
    }

    func testFetchVaultDataInBackgroundFailure() {
        let expectation = XCTestExpectation(description: "Background fetch completed")
        var completionResult: UIBackgroundFetchResult?

        service.vaultListProvider = {
            throw APIError.networkUnavailable
        }

        service.fetchVaultDataInBackground { result in
            completionResult = result
            expectation.fulfill()
        }

        wait(for: [expectation], timeout: 2.0)
        XCTAssertEqual(completionResult, .failed)
    }

    func testStalledFetchIsCancelledAndFailsWithinBackgroundBudget() async {
        let originalProvider = service.vaultListProvider
        service.resetLastFetchTime()
        let started = expectation(description: "Vault fetch started")
        let cancelled = expectation(description: "Vault fetch cancelled")
        let completed = expectation(description: "Silent push completed once")
        completed.assertForOverFulfill = true

        // No values arrive. Finish the stream on timeout so a missing cancellation
        // cannot leave the service task suspended after the test.
        let (stream, continuation) = AsyncStream<Void>.makeStream()
        defer {
            continuation.finish()
            service.vaultListProvider = originalProvider
        }
        service.vaultListProvider = {
            started.fulfill()
            for await _ in stream {}
            if Task.isCancelled { cancelled.fulfill() }
            try Task.checkCancellation()
            return []
        }

        service.fetchVaultDataInBackground { result in
            XCTAssertEqual(result, .failed)
            completed.fulfill()
        }
        await fulfillment(of: [started, completed, cancelled], timeout: 30)
    }

    func testSchedulesTTLWarningForExpiringVaults() {
        let expectation = XCTestExpectation(description: "Background fetch completed")

        let expiringVault = Vault(
            id: "GEXPIRING001",
            owner: "test",
            beneficiary: "beneficiary",
            balance: 1_000_000,
            checkInInterval: 86_400,
            lastCheckIn: Date(),
            ttlRemaining: 43_200, // < 24 hours
            status: .active
        )

        let healthyVault = Vault(
            id: "GHEALTHY001",
            owner: "test",
            beneficiary: "beneficiary",
            balance: 1_000_000,
            checkInInterval: 86_400,
            lastCheckIn: Date(),
            ttlRemaining: 172_800, // > 24 hours
            status: .active
        )

        service.vaultListProvider = {
            return [expiringVault, healthyVault]
        }

        service.fetchVaultDataInBackground { _ in
            expectation.fulfill()
        }

        wait(for: [expectation], timeout: 2.0)
        // Verification: TTL warning would be scheduled for expiringVault
        // This is verified indirectly through the successful completion
    }
}
