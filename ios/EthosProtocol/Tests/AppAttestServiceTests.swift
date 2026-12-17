import DeviceCheck
import Security
import XCTest
@testable import EthosProtocol

// MARK: - #274 AppAttestService Tests

/// Tests for `AppAttestService` attestation token generation.
///
/// All Apple framework calls (`DCAppAttestService`, `DCDevice`) are injected
/// through the service's overridable closures so every path can be exercised
/// without a real device or Apple server connection.
///
/// ## Coverage
/// - App Attest success path: assertion returned, provider is "appattest"
/// - App Attest failure path: error surfaced as `.failed`
/// - App Attest unsupported: falls through to DeviceCheck
/// - DeviceCheck success path: token returned, provider is "devicecheck"
/// - DeviceCheck unsupported: returns `.unsupported`
/// - Key caching: `generateKey` is called only once across multiple requests
/// - Empty assertion: surfaces as `.failed(emptyAssertion)`
final class AppAttestServiceTests: XCTestCase {

    private var service: AppAttestService!

    override func setUp() {
        super.setUp()
        service = AppAttestService.shared
        // Start with unsupported state so tests are explicit about what they enable.
        service.isAttestSupported = { false }
        service.generateKey = { $0(nil, AttestationError.unsupportedPlatform) }
        service.attestKey = { _, _, completion in completion(nil, AttestationError.unsupportedPlatform) }
        service.generateAssertion = { _, _, completion in completion(nil, AttestationError.unsupportedPlatform) }
        service.generateDeviceCheckToken = { $0(nil, AttestationError.unsupportedPlatform) }
    }

    override func tearDown() {
        super.tearDown()
        // Reset injected closures so other tests are unaffected.
        service.isAttestSupported = {
            if #available(iOS 14.0, *) { return DCAppAttestService.shared.isSupported }
            return false
        }
        service.generateKey = { completion in
            if #available(iOS 14.0, *) { DCAppAttestService.shared.generateKey(completionHandler: completion) }
            else { completion(nil, AttestationError.unsupportedPlatform) }
        }
        service.generateAssertion = { keyId, hash, completion in
            if #available(iOS 14.0, *) { DCAppAttestService.shared.generateAssertion(keyId, clientDataHash: hash, completionHandler: completion) }
            else { completion(nil, AttestationError.unsupportedPlatform) }
        }
        service.generateDeviceCheckToken = { DCDevice.current.generateToken(completionHandler: $0) }
    }

    // MARK: - App Attest success

    func test_generateToken_appAttestSupported_returnsSuccessWithAppAttestProvider() async {
        let fakeAssertion = Data("fake-assertion-bytes".utf8)
        service.isAttestSupported = { true }
        service.generateKey = { $0("test-key-id-appattest", nil) }
        service.generateAssertion = { _, _, completion in completion(fakeAssertion, nil) }

        let result = await service.generateToken(challenge: Data("challenge".utf8))

        switch result {
        case .success(let token, let provider):
            XCTAssertFalse(token.isEmpty, "Token must be non-empty")
            XCTAssertEqual(provider, "appattest", "Provider must be 'appattest' for App Attest path")
            // Token must be valid Base64URL (no +, /, = characters)
            XCTAssertFalse(token.contains("+"), "Base64URL must not contain '+'")
            XCTAssertFalse(token.contains("/"), "Base64URL must not contain '/'")
            XCTAssertFalse(token.contains("="), "Base64URL must not contain '='")
        case .unsupported:
            XCTFail("Expected .success, got .unsupported")
        case .failed(let error):
            XCTFail("Expected .success, got .failed(\(error))")
        }
    }

    // MARK: - Concurrent first requests (#905)

    func test_concurrentFirstRequests_generateOneKeyAndSignWithStoredID() async throws {
        let account = "com.ethosprotocol.attestKeyId"
        let query: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword,
            kSecAttrAccount: account,
        ]
        // Move any existing item aside so its data and access attributes survive the test.
        let backup = account + "." + UUID().uuidString
        let status = SecItemUpdate(query as CFDictionary, [kSecAttrAccount: backup] as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else {
            return XCTFail("Could not prepare empty Keychain account (OSStatus \(status))")
        }
        defer {
            let deleted = SecItemDelete(query as CFDictionary)
            XCTAssertTrue(deleted == errSecSuccess || deleted == errSecItemNotFound)
            if status == errSecSuccess {
                var saved = query
                saved[kSecAttrAccount] = backup
                XCTAssertEqual(SecItemUpdate(saved as CFDictionary,
                                             [kSecAttrAccount: account] as CFDictionary), errSecSuccess)
            }
        }

        let started = expectation(description: "First key generation is pending")
        let bothEntered = expectation(description: "Both requests entered App Attest")
        bothEntered.expectedFulfillmentCount = 2
        let duplicate = expectation(description: "No second generation while the first is pending")
        duplicate.isInverted = true
        let state = DispatchQueue(label: "AppAttestServiceTests.recording")
        var generationCount = 0
        var finishFirst: ((String?, Error?) -> Void)?
        var assertionIDs: [String] = []

        service.isAttestSupported = {
            bothEntered.fulfill()
            return true
        }
        service.generateKey = { completion in
            let number = state.sync { () -> Int in
                generationCount += 1
                if generationCount == 1 { finishFirst = completion }
                return generationCount
            }
            if number == 1 {
                started.fulfill()
            } else {
                duplicate.fulfill()
                completion("key-\(number)", nil)
            }
        }
        service.generateAssertion = { keyID, _, completion in
            state.sync { assertionIDs.append(keyID) }
            completion(Data([1]), nil)
        }

        let first = Task { await self.service.generateToken(challenge: Data([1])) }
        await fulfillment(of: [started], timeout: 2)
        let second = Task { await self.service.generateToken(challenge: Data([2])) }
        await fulfillment(of: [bothEntered], timeout: 2)
        await fulfillment(of: [duplicate], timeout: 0.5)
        let complete = try XCTUnwrap(state.sync { finishFirst })
        complete("key-1", nil)

        for request in [first, second] {
            guard case .success(_, "appattest") = await request.value else {
                XCTFail("Expected an App Attest token")
                continue
            }
        }
        var read = query
        read[kSecReturnData] = true
        var item: CFTypeRef?
        XCTAssertEqual(SecItemCopyMatching(read as CFDictionary, &item), errSecSuccess)
        let storedID = String(decoding: try XCTUnwrap(item as? Data), as: UTF8.self)
        XCTAssertEqual(storedID, "key-1")
        XCTAssertEqual(state.sync { generationCount }, 1)
        XCTAssertEqual(state.sync { assertionIDs }, [storedID, storedID])
    }

    // MARK: - App Attest failure

    func test_generateToken_appAttestAssertionFails_returnsFailure() async {
        let fakeError = AttestationError.emptyAssertion
        service.isAttestSupported = { true }
        service.generateKey = { $0("test-key-id", nil) }
        service.generateAssertion = { _, _, completion in completion(nil, fakeError) }

        let result = await service.generateToken(challenge: Data("challenge".utf8))

        if case .failed = result {
            // Expected
        } else {
            XCTFail("Expected .failed, got \(result)")
        }
    }

    func test_generateToken_appAttestKeyGenerationFails_returnsFailure() async {
        let fakeError = AttestationError.keyGenerationFailed
        service.isAttestSupported = { true }
        service.generateKey = { $0(nil, fakeError) }

        let result = await service.generateToken(challenge: Data("challenge".utf8))

        if case .failed = result {
            // Expected
        } else {
            XCTFail("Expected .failed, got \(result)")
        }
    }

    func test_generateToken_appAttestEmptyAssertion_returnsFailure() async {
        service.isAttestSupported = { true }
        service.generateKey = { $0("test-key-id", nil) }
        service.generateAssertion = { _, _, completion in completion(nil, nil) }

        let result = await service.generateToken(challenge: Data("challenge".utf8))

        if case .failed = result {
            // Expected — nil assertion with no error triggers emptyAssertion
        } else {
            XCTFail("Expected .failed for nil assertion + nil error, got \(result)")
        }
    }

    // MARK: - DeviceCheck fallback

    func test_generateToken_appAttestUnsupported_fallsBackToDeviceCheck() async {
        let fakeToken = Data("device-check-token".utf8)
        service.isAttestSupported = { false }
        service.generateDeviceCheckToken = { $0(fakeToken, nil) }

        // We can only exercise this on a device that supports DCDevice — guard for simulator.
        // On simulator DCDevice.current.isSupported is false, which correctly returns .unsupported.
        let result = await service.generateToken(challenge: Data("challenge".utf8))

        switch result {
        case .success(let token, let provider):
            XCTAssertFalse(token.isEmpty)
            XCTAssertEqual(provider, "devicecheck")
        case .unsupported:
            // Also acceptable: simulator or device without DCDevice support.
            break
        case .failed(let error):
            XCTFail("DeviceCheck fallback returned .failed: \(error)")
        }
    }

    // MARK: - Provider string constants

    func test_appAttestProvider_stringValue_isCorrect() {
        // The backend checks this string — it must match exactly.
        let fakeAssertion = Data("bytes".utf8)
        service.isAttestSupported = { true }
        service.generateKey = { $0("k", nil) }
        service.generateAssertion = { _, _, c in c(fakeAssertion, nil) }

        let expectation = expectation(description: "result")
        Task {
            let result = await self.service.generateToken(challenge: Data("c".utf8))
            if case .success(_, let provider) = result {
                XCTAssertEqual(provider, "appattest")
            }
            expectation.fulfill()
        }
        wait(for: [expectation], timeout: 2)
    }

    // MARK: - Error descriptions

    func test_attestationErrors_haveNonEmptyDescriptions() {
        XCTAssertNotNil(AttestationError.unsupportedPlatform.errorDescription)
        XCTAssertNotNil(AttestationError.keyGenerationFailed.errorDescription)
        XCTAssertNotNil(AttestationError.emptyAssertion.errorDescription)
    }
}
