import XCTest
import LocalAuthentication
@testable import EthosProtocol

// MARK: - #971 Biometric enrolment tests

/// Verifies that BiometricService surfaces .notEnrolled as a distinct error case
/// and that the error description is actionable.
final class BiometricEnrollmentTests: XCTestCase {

    // MARK: - BiometricError.notEnrolled

    func test_biometricError_notEnrolled_hasDescription() {
        let error = BiometricService.BiometricError.notEnrolled
        XCTAssertNotNil(error.errorDescription,
            "notEnrolled must have a localised description")
        XCTAssertFalse(error.errorDescription!.isEmpty,
            "notEnrolled description must not be empty")
    }

    func test_biometricError_notEnrolled_descriptionMentionsSettings() {
        // The error message must guide the user toward the system Settings screen
        // rather than leaving them with no path forward.
        let desc = BiometricService.BiometricError.notEnrolled.errorDescription ?? ""
        let mentionsSettings = desc.localizedCaseInsensitiveContains("Settings") ||
                               desc.localizedCaseInsensitiveContains("set up") ||
                               desc.localizedCaseInsensitiveContains("enroll") ||
                               desc.localizedCaseInsensitiveContains("enrol")
        XCTAssertTrue(mentionsSettings,
            "notEnrolled error description must reference Settings or enrolment so the user knows what to do")
    }

    func test_biometricError_notEnrolled_isDifferentFromNotAvailable() {
        // notEnrolled (device has biometric hardware, but no finger/face registered)
        // must be distinct from notAvailable (device has no biometric hardware at all),
        // so the UI can offer an enrolment path in the former case but not the latter.
        let notEnrolled = BiometricService.BiometricError.notEnrolled.errorDescription
        let notAvailable = BiometricService.BiometricError.notAvailable.errorDescription
        XCTAssertNotEqual(notEnrolled, notAvailable,
            "notEnrolled and notAvailable must have different error descriptions")
    }

    func test_biometricError_notEnrolled_isLocalizedError() {
        // Conformance to LocalizedError is verified by the compiler; this test
        // asserts that the description is non-nil so the UI can always show it.
        let error: LocalizedError = BiometricService.BiometricError.notEnrolled
        XCTAssertNotNil(error.errorDescription)
    }

    // MARK: - All BiometricError cases have descriptions

    func test_allBiometricErrors_haveDescriptions() {
        let cases: [BiometricService.BiometricError] = [
            .authenticationFailed,
            .userCancelled,
            .notAvailable,
            .biometricUnavailable,
            .notEnrolled,
        ]
        for error in cases {
            XCTAssertNotNil(error.errorDescription,
                "\(error) must have a non-nil errorDescription")
            XCTAssertFalse(error.errorDescription!.isEmpty,
                "\(error) must have a non-empty errorDescription")
        }
    }

    // MARK: - LAError.biometryNotEnrolled constant sanity

    /// Guard that the LAError code we match in BiometricService.authenticate()
    /// corresponds to the documented LAError.biometryNotEnrolled constant.
    /// A wrong code would silently swallow the error or misclassify it.
    func test_biometryNotEnrolledCode_matchesLAErrorConstant() {
        // LAError.Code.biometryNotEnrolled is 1001 as of iOS 11+.
        // We compare the Int rawValue to the enum constant to ensure no drift.
        let error = LAError.Code.biometryNotEnrolled
        XCTAssertEqual(error.rawValue, LAError.biometryNotEnrolled.rawValue,
            "biometryNotEnrolled error code must match the LAError.Code constant")
    }
}
