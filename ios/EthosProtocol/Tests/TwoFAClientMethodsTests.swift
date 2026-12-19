import XCTest
@testable import EthosProtocol

// MARK: - #974 2FA client methods tests

/// Verifies that APIClient.clear2FASession and APIClient.getBackupCodesStatus
/// call the correct endpoints and decode their responses correctly.
final class TwoFAClientMethodsTests: XCTestCase {

    var client: APIClient!

    override func setUpWithError() throws {
        super.setUp()
        MockURLProtocol.reset()
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [MockURLProtocol.self]
        client = APIClient.makeTestInstance(session: URLSession(configuration: config))
    }

    override func tearDownWithError() throws {
        MockURLProtocol.reset()
        super.tearDown()
    }

    private func mockResponse(for url: String, status: Int = 200, body: Data) {
        let response = HTTPURLResponse(
            url: URL(string: url)!, statusCode: status,
            httpVersion: "HTTP/1.1", headerFields: nil)!
        MockURLProtocol.mockResponses[url] = (data: body, response: response)
    }

    // MARK: - clear2FASession

    func test_clear2FASession_postsToCorrectEndpoint() async throws {
        let url = "https://api.ethos-protocol.app/v1/vaults/v1/2fa/session/clear"
        mockResponse(for: url, body: Data("{}".utf8))

        try await client.clear2FASession(vaultID: "v1")

        XCTAssertTrue(
            MockURLProtocol.requestedURLs.contains { $0.absoluteString == url },
            "clear2FASession must POST to /vaults/{id}/2fa/session/clear"
        )
    }

    func test_clear2FASession_usesPostMethod() async throws {
        let url = "https://api.ethos-protocol.app/v1/vaults/v2/2fa/session/clear"
        mockResponse(for: url, body: Data("{}".utf8))

        try await client.clear2FASession(vaultID: "v2")

        let request = MockURLProtocol.capturedRequests.last {
            $0.url?.absoluteString == url
        }
        XCTAssertEqual(request?.httpMethod, "POST",
            "clear2FASession must use the POST verb")
    }

    func test_clear2FASession_serverError_throws() async {
        let url = "https://api.ethos-protocol.app/v1/vaults/v3/2fa/session/clear"
        mockResponse(for: url, status: 500, body: Data(#"{"error": "internal error"}"#.utf8))

        do {
            try await client.clear2FASession(vaultID: "v3")
            XCTFail("Expected clear2FASession to throw on 500")
        } catch {
            // expected
        }
    }

    func test_clear2FASession_percentEncodesVaultID() async throws {
        let hostileID = "vault/evil"
        let encoded = "vault%2Fevil"
        let url = "https://api.ethos-protocol.app/v1/vaults/\(encoded)/2fa/session/clear"
        mockResponse(for: url, body: Data("{}".utf8))

        try await client.clear2FASession(vaultID: hostileID)

        XCTAssertTrue(
            MockURLProtocol.requestedURLs.contains { $0.absoluteString == url },
            "Vault ID must be percent-encoded in the clear-session URL"
        )
    }

    // MARK: - getBackupCodesStatus

    func test_getBackupCodesStatus_getsFromCorrectEndpoint() async throws {
        let url = "https://api.ethos-protocol.app/v1/vaults/v4/2fa/backup-codes/status"
        let body = #"{"generated": true, "remaining_count": 5}"#.data(using: .utf8)!
        mockResponse(for: url, body: body)

        let status = try await client.getBackupCodesStatus(vaultID: "v4")

        XCTAssertTrue(
            MockURLProtocol.requestedURLs.contains { $0.absoluteString == url },
            "getBackupCodesStatus must GET /vaults/{id}/2fa/backup-codes/status"
        )
        XCTAssertTrue(status.generated)
        XCTAssertEqual(status.remainingCount, 5)
    }

    func test_getBackupCodesStatus_usesGetMethod() async throws {
        let url = "https://api.ethos-protocol.app/v1/vaults/v5/2fa/backup-codes/status"
        let body = #"{"generated": false, "remaining_count": 0}"#.data(using: .utf8)!
        mockResponse(for: url, body: body)

        _ = try await client.getBackupCodesStatus(vaultID: "v5")

        let request = MockURLProtocol.capturedRequests.last {
            $0.url?.absoluteString == url
        }
        XCTAssertEqual(request?.httpMethod, "GET",
            "getBackupCodesStatus must use the GET verb")
    }

    func test_getBackupCodesStatus_notGenerated_decodesCorrectly() async throws {
        let url = "https://api.ethos-protocol.app/v1/vaults/v6/2fa/backup-codes/status"
        let body = #"{"generated": false, "remaining_count": 0}"#.data(using: .utf8)!
        mockResponse(for: url, body: body)

        let status = try await client.getBackupCodesStatus(vaultID: "v6")

        XCTAssertFalse(status.generated,
            "generated=false must decode correctly")
        XCTAssertEqual(status.remainingCount, 0)
    }

    func test_getBackupCodesStatus_allCodesUsed_decodesRemainingCountZero() async throws {
        let url = "https://api.ethos-protocol.app/v1/vaults/v7/2fa/backup-codes/status"
        let body = #"{"generated": true, "remaining_count": 0}"#.data(using: .utf8)!
        mockResponse(for: url, body: body)

        let status = try await client.getBackupCodesStatus(vaultID: "v7")

        XCTAssertTrue(status.generated, "generated=true even when all codes are used")
        XCTAssertEqual(status.remainingCount, 0,
            "remaining_count=0 means codes were generated but all have been consumed")
    }

    func test_getBackupCodesStatus_serverError_throws() async {
        let url = "https://api.ethos-protocol.app/v1/vaults/v8/2fa/backup-codes/status"
        mockResponse(for: url, status: 404, body: Data(#"{"error": "not found"}"#.utf8))

        do {
            _ = try await client.getBackupCodesStatus(vaultID: "v8")
            XCTFail("Expected getBackupCodesStatus to throw on 404")
        } catch {
            // expected
        }
    }

    func test_getBackupCodesStatus_percentEncodesVaultID() async throws {
        let hostileID = "vault?x=1"
        let encoded = "vault%3Fx=1"
        let url = "https://api.ethos-protocol.app/v1/vaults/\(encoded)/2fa/backup-codes/status"
        let body = #"{"generated": true, "remaining_count": 8}"#.data(using: .utf8)!
        mockResponse(for: url, body: body)

        _ = try await client.getBackupCodesStatus(vaultID: hostileID)

        XCTAssertTrue(
            MockURLProtocol.requestedURLs.contains { $0.absoluteString == url },
            "Vault ID must be percent-encoded in the backup-codes-status URL"
        )
    }
}
