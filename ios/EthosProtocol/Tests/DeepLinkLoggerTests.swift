import XCTest
@testable import EthosProtocol

final class DeepLinkLoggerTests: XCTestCase {
    func testOverflowKeepsMostRecentEventsInOrder() {
        let logger = DeepLinkLogger.shared
        logger.clearLog()
        defer { logger.clearLog() }

        // Discover the limit through the public API without fixing a product capacity.
        for _ in 0..<10_000 {
            logger.log(event: .vaultInvitation)
        }
        let capacity = logger.getEventCount()
        guard (1..<10_000).contains(capacity) else {
            return XCTFail("Expected a bounded, nonempty log after 10,000 events, got \(capacity)")
        }

        // Replace every old entry and wrap past the start of the buffer again.
        let pattern: [DeepLinkLogger.DeepLinkEvent] = [.vaultActionCheckIn, .vaultActionWithdraw, .recoveryLink]
        let events = (0...capacity).map { pattern[$0 % pattern.count] }
        for event in events {
            logger.log(event: event)
        }

        XCTAssertEqual(logger.getEventCount(), capacity)
        XCTAssertEqual(logger.getLoggedEvents().map(\.event), Array(events.suffix(capacity)))
    }
}
