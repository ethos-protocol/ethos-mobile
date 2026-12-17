import XCTest
@testable import EthosProtocol

final class DuplicateVaultLoggerTests: XCTestCase {
    func testEveryAppendKeepsAtMostTheLatest200Events() throws {
        let logger = DuplicateVaultLogger.shared
        let key = "com.ethosprotocol.duplicate_vault_events"
        let defaults = UserDefaults.standard
        let original = defaults.data(forKey: key)
        defer { defaults.set(original, forKey: key) }
        logger.clearEvents()

        let cap = 200
        for count in 1...(cap + 5) {
            logger.logDeduplication(count: count)
            let data = try XCTUnwrap(defaults.data(forKey: key))
            let stored = try JSONDecoder().decode([DuplicateVaultLogger.DuplicateVaultEvent].self, from: data)
            XCTAssertEqual(stored.count, min(count, cap), "After append \(count)")
        }
        XCTAssertEqual(logger.getEvents().map(\.count), Array(6...(cap + 5)))
    }
}
