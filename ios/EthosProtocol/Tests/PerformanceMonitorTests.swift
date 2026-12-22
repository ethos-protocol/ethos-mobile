import XCTest
@testable import EthosProtocol

final class PerformanceMonitorTests: XCTestCase {

    override func setUp() {
        super.setUp()
        PerformanceMonitor.shared.reset()
    }

    override func tearDown() {
        PerformanceMonitor.shared.reset()
        super.tearDown()
    }

    // MARK: - Empty window

    func test_summary_emptyWindow_allPercentilesAreZero() {
        let summary = PerformanceMonitor.shared.summary()

        XCTAssertEqual(summary.apiP50Ms, 0, "p50 must be 0 when no API calls have been recorded")
        XCTAssertEqual(summary.apiP95Ms, 0, "p95 must be 0 when no API calls have been recorded")
        XCTAssertEqual(summary.apiP99Ms, 0, "p99 must be 0 when no API calls have been recorded")
        XCTAssertEqual(summary.totalAPICalls, 0, "totalAPICalls must be 0 for an empty window")
        XCTAssertEqual(summary.slowAPICallCount, 0, "slowAPICallCount must be 0 for an empty window")
    }

    // MARK: - Single sample

    func test_summary_singleSample_allPercentilesEqualSampleValue() {
        PerformanceMonitor.shared.recordAPICall(
            path: "/test", method: "GET", durationMs: 42, statusCode: 200)

        let summary = PerformanceMonitor.shared.summary()

        XCTAssertEqual(summary.apiP50Ms, 42, "p50 must equal the single sample value")
        XCTAssertEqual(summary.apiP95Ms, 42, "p95 must equal the single sample value")
        XCTAssertEqual(summary.apiP99Ms, 42, "p99 must equal the single sample value")
        XCTAssertEqual(summary.totalAPICalls, 1, "totalAPICalls must be 1")
    }

    // MARK: - Known sample set

    func test_summary_knownSampleSet_percentilesMatchNearestRank() {
        // Five sorted samples: [100, 200, 300, 400, 500]
        // Nearest-rank index = ceil(p * n) - 1, clamped to [0, n-1]:
        //   p50 → ceil(0.50 * 5) - 1 = 2  → 300
        //   p95 → ceil(0.95 * 5) - 1 = 4  → 500
        //   p99 → ceil(0.99 * 5) - 1 = 4  → 500
        PerformanceMonitor.shared.recordAPICall(path: "/a", method: "GET", durationMs: 100, statusCode: 200)
        PerformanceMonitor.shared.recordAPICall(path: "/b", method: "GET", durationMs: 200, statusCode: 200)
        PerformanceMonitor.shared.recordAPICall(path: "/c", method: "GET", durationMs: 300, statusCode: 200)
        PerformanceMonitor.shared.recordAPICall(path: "/d", method: "GET", durationMs: 400, statusCode: 200)
        PerformanceMonitor.shared.recordAPICall(path: "/e", method: "GET", durationMs: 500, statusCode: 200)

        let summary = PerformanceMonitor.shared.summary()

        XCTAssertEqual(summary.apiP50Ms, 300, "p50 must be the middle value (300)")
        XCTAssertEqual(summary.apiP95Ms, 500, "p95 must be the max value (500)")
        XCTAssertEqual(summary.apiP99Ms, 500, "p99 must be the max value (500)")
        XCTAssertEqual(summary.totalAPICalls, 5, "totalAPICalls must be 5")
    }

    // MARK: - Slow call counting

    func test_summary_slowAPICallCount_countsCallsAboveThreshold() {
        // Default apiSlowThresholdMs is 2000.
        PerformanceMonitor.shared.recordAPICall(path: "/fast", method: "GET", durationMs: 100, statusCode: 200)
        PerformanceMonitor.shared.recordAPICall(path: "/slow1", method: "GET", durationMs: 3000, statusCode: 200)
        PerformanceMonitor.shared.recordAPICall(path: "/slow2", method: "GET", durationMs: 2500, statusCode: 200)

        let summary = PerformanceMonitor.shared.summary()

        XCTAssertEqual(summary.slowAPICallCount, 2, "slowAPICallCount must count only calls above 2000ms")
    }
}
