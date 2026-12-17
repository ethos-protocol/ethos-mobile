@_exported import Security
import XCTest

// The private load/save extension in AppAttestService.swift resolves these
// instance methods before the Security globals. No device Keychain is touched.
final class KeychainService {
    static let shared = KeychainService()
    var addedValues: [Data] = []

    func SecItemCopyMatching(_ query: CFDictionary, _ result: UnsafeMutablePointer<CFTypeRef?>?) -> OSStatus {
        errSecItemNotFound
    }

    func SecItemUpdate(_ query: CFDictionary, _ attributes: CFDictionary) -> OSStatus {
        errSecItemNotFound
    }

    func SecItemAdd(_ query: CFDictionary, _ result: UnsafeMutablePointer<CFTypeRef?>?) -> OSStatus {
        if let data = (query as NSDictionary)[kSecValueData] as? Data {
            addedValues.append(data)
        }
        return errSecInteractionNotAllowed
    }
}

final class AppAttestPersistenceTests: XCTestCase {
    func testFailedKeychainAddPreventsAssertionAndToken() async {
        let service = AppAttestService.shared
        let supported = service.isAttestSupported
        let generate = service.generateKey
        let assertKey = service.generateAssertion
        defer {
            service.isAttestSupported = supported
            service.generateKey = generate
            service.generateAssertion = assertKey
            KeychainService.shared.addedValues.removeAll()
        }

        let keyID = "unpersisted-test-key"
        service.isAttestSupported = { true }
        service.generateKey = { $0(keyID, nil) }
        service.generateAssertion = { _, _, complete in
            XCTFail("An unsaved key must never be used to sign a challenge")
            complete(Data([1]), nil)
        }

        let result = await service.generateToken(challenge: Data("challenge".utf8))

        XCTAssertEqual(KeychainService.shared.addedValues, [Data(keyID.utf8)])
        guard case .failed = result else {
            return XCTFail("A rejected Keychain write must fail token generation")
        }
    }
}
