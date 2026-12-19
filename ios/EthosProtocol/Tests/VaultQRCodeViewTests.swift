import XCTest
@testable import EthosProtocol

/// #945 — the invite URL built from a vault ID must percent-encode the ID as a
/// single path segment (reserved characters must never be interpreted as extra
/// path/query structure), and must never force-unwrap.
final class VaultQRCodeViewTests: XCTestCase {

    func testInvitationURL_withPlainId_buildsExpectedURL() {
        let url = VaultQRCodeView.invitationURL(forVaultId: "abc123")

        XCTAssertEqual(url?.absoluteString, "https://ethos-protocol.app/vaults/abc123/invite")
    }

    func testInvitationURL_withReservedCharacters_percentEncodesThemAndStaysOnePathSegment() {
        let maliciousId = "abc/../../evil?x=1#frag"

        let url = VaultQRCodeView.invitationURL(forVaultId: maliciousId)

        XCTAssertNotNil(url, "A reserved-character ID must still produce a valid URL, never nil")
        guard let url else { return }

        // Inspect the raw percent-encoded path (not the decoded `.path`/`.pathComponents`,
        // which would re-decode "%2F" back into "/" and make the single encoded segment
        // look like several). Splitting the *encoded* string on "/" must yield exactly
        // three real path segments: "vaults", the encoded id, "invite".
        guard let components = URLComponents(url: url, resolvingAgainstBaseURL: false) else {
            return XCTFail("Expected a parseable URL")
        }
        let encodedSegments = components.percentEncodedPath
            .split(separator: "/", omittingEmptySubsequences: true)
            .map(String.init)
        XCTAssertEqual(encodedSegments.count, 3,
                       "Reserved characters in the vault ID must not introduce extra real path segments")
        XCTAssertEqual(encodedSegments.first, "vaults")
        XCTAssertEqual(encodedSegments.last, "invite")
        XCTAssertEqual(encodedSegments[1].removingPercentEncoding, maliciousId,
                       "The encoded middle segment must decode back to exactly the original vault ID")

        XCTAssertNil(components.query, "Reserved '?' inside the vault ID must not be parsed as a query string")
        XCTAssertNil(components.fragment, "Reserved '#' inside the vault ID must not be parsed as a fragment")
        XCTAssertFalse(url.absoluteString.contains("abc/../../evil"),
                       "The raw, unencoded ID must not appear verbatim in the URL")
    }

    func testInvitationURL_withPercentCharacter_doesNotDoubleEncodeOrBreak() {
        let idWithPercent = "100%done"

        let url = VaultQRCodeView.invitationURL(forVaultId: idWithPercent)

        XCTAssertNotNil(url, "A literal '%' in the vault ID must not prevent building a valid URL")
        guard let url, let components = URLComponents(url: url, resolvingAgainstBaseURL: false) else {
            return XCTFail("Expected a parseable URL")
        }
        let encodedSegments = components.percentEncodedPath
            .split(separator: "/", omittingEmptySubsequences: true)
            .map(String.init)
        XCTAssertEqual(encodedSegments.count, 3)
        XCTAssertEqual(encodedSegments[1].removingPercentEncoding, idWithPercent,
                       "A literal '%' must be encoded exactly once, decoding back to the original ID")
    }
}
