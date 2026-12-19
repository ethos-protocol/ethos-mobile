import XCTest
@testable import EthosProtocol

final class SupportContactTests: XCTestCase {

    /// The mail URL body must never carry a raw bearer token or nonce value
    /// from the on-screen error message, since the user would otherwise
    /// forward it unknowingly to support@ethos-protocol.app.
    func testMailURLRedactsBearerTokenAndNonce() {
        let errorMessage = "Request failed. Authorization: Bearer abc123.def456.ghi789 x-nonce: a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2"

        let url = SupportContact.mailURL(errorMessage: errorMessage)
        let body = URLComponents(url: url, resolvingAgainstBaseURL: false)?
            .queryItems?
            .first(where: { $0.name == "body" })?
            .value ?? ""

        XCTAssertFalse(body.contains("abc123"), "Raw bearer token must not appear in the mail body")
        XCTAssertFalse(body.contains("def456"), "Raw bearer token segment must not appear in the mail body")
        XCTAssertFalse(body.contains("a1b2c3d4e5f6"), "Raw nonce value must not appear in the mail body")
        XCTAssertTrue(body.contains("Bearer [REDACTED]"), "Body should contain the redaction placeholder")
    }

    /// `redactedBody` is what the preview UI shows the user before send, so it
    /// must match the text actually embedded in the mail URL.
    func testRedactedBodyMatchesMailURLBody() {
        let errorMessage = "token=supersecretacceptancetoken failed"

        let previewBody = SupportContact.redactedBody(errorMessage: errorMessage)
        let url = SupportContact.mailURL(errorMessage: errorMessage)
        let urlBody = URLComponents(url: url, resolvingAgainstBaseURL: false)?
            .queryItems?
            .first(where: { $0.name == "body" })?
            .value ?? ""

        XCTAssertEqual(previewBody, urlBody, "The previewed text must be exactly what gets sent")
        XCTAssertFalse(previewBody.contains("supersecretacceptancetoken"))
    }
}
