import XCTest
@testable import EthosProtocol

/// Tests for #1014 — VaultQRScannerView.handleScannedPayload
///
/// The QR scanner view parses scanned strings through UniversalLinkRouter and
/// either sets pendingDeepLink on the vault store or shows an error message.
/// These tests cover the three observable outcomes of handleScannedPayload:
///   1. A valid vault link sets pendingDeepLink on the store
///   2. A non-URL payload sets the error message
///   3. A foreign URL (unrecognised by UniversalLinkRouter) sets the error message
///   4. An empty scan does not crash
final class VaultQRScannerViewTests: XCTestCase {

    // MARK: - Valid vault link sets pendingDeepLink

    func testHandleScannedPayload_validVaultInvitationLink_setsPendingDeepLink() {
        let store = VaultStore()
        var view = VaultQRScannerView()
        view._vaultStore = EnvironmentObject(store)

        let payload = "https://ethos-protocol.app/vaults/vault-abc-123/invite"
        view.handleScannedPayload(payload)

        XCTAssertNotNil(store.pendingDeepLink,
            "A valid vault invitation link should set pendingDeepLink on the vault store")
        if case .vaultInvitation(let vaultID) = store.pendingDeepLink {
            XCTAssertEqual(vaultID, "vault-abc-123")
        } else {
            XCTFail("Expected .vaultInvitation, got \(String(describing: store.pendingDeepLink))")
        }
    }

    func testHandleScannedPayload_validVaultActionLink_setsPendingDeepLink() {
        let store = VaultStore()
        var view = VaultQRScannerView()
        view._vaultStore = EnvironmentObject(store)

        let payload = "ethosprotocol://vault/vault-abc-123/check-in"
        view.handleScannedPayload(payload)

        XCTAssertNotNil(store.pendingDeepLink,
            "A valid vault action link should set pendingDeepLink on the vault store")
        if case .vaultAction(let vaultID, let action) = store.pendingDeepLink {
            XCTAssertEqual(vaultID, "vault-abc-123")
            XCTAssertEqual(action, .checkIn)
        } else {
            XCTFail("Expected .vaultAction, got \(String(describing: store.pendingDeepLink))")
        }
    }

    // MARK: - Non-URL shows error

    func testHandleScannedPayload_nonURL_showsError() {
        var view = VaultQRScannerView()

        view.handleScannedPayload("not a url at all")

        XCTAssertEqual(view.errorMessage,
            "This QR code isn't a recognized vault sharing link.",
            "A non-URL payload should set the error message")
    }

    // MARK: - Foreign URL shows error

    func testHandleScannedPayload_foreignURL_showsError() {
        var view = VaultQRScannerView()

        view.handleScannedPayload("https://example.com/some/foreign/path")

        XCTAssertEqual(view.errorMessage,
            "This QR code isn't a recognized vault sharing link.",
            "A foreign URL (not recognised by UniversalLinkRouter) should set the error message")
    }

    // MARK: - Empty scan does not crash

    func testHandleScannedPayload_emptyScan_doesNotCrash() {
        var view = VaultQRScannerView()

        // An empty string is not a valid URL — handleScannedPayload should set
        // the error message without crashing.
        view.handleScannedPayload("")

        XCTAssertEqual(view.errorMessage,
            "This QR code isn't a recognized vault sharing link.",
            "An empty scan should set the error message without crashing")
    }
}
