import LocalAuthentication
import Foundation
import UIKit

/// Abstraction over biometric / device-passcode authentication.
/// Conformed to by `BiometricService` for production and by test doubles in unit tests.
protocol BiometricAuthenticating: AnyObject {
    func authenticate(reason: String) async throws
}

final class BiometricService: BiometricAuthenticating {
    static let shared = BiometricService()
    private init() {}

    enum BiometricError: LocalizedError {
        case authenticationFailed
        case userCancelled
        case notAvailable
        case biometricUnavailable
        /// No biometric is enrolled on the device (Face ID not set up, no Touch ID fingers registered).
        case notEnrolled

        var errorDescription: String? {
            switch self {
            case .authenticationFailed: return "Biometric authentication failed. Please try again."
            case .userCancelled:        return "Authentication was cancelled."
            case .notAvailable:         return "No authentication method is available on this device."
            case .biometricUnavailable: return "Biometric authentication is not available. Please use PIN."
            case .notEnrolled:          return "No biometric is enrolled on this device. Set up Face ID or Touch ID in Settings to use this feature."
            }
        }
    }

    /// Opens the system Settings app so the user can enrol a biometric.
    /// A no-op if the Settings URL can't be opened (e.g. from an extension).
    func openEnrollmentSettings() {
        guard let url = URL(string: UIApplication.openSettingsURLString) else { return }
        Task { @MainActor in
            await UIApplication.shared.open(url)
        }
    }

    /// Authenticates with Face ID or Touch ID, falling back to device passcode if biometry is unavailable.
    func authenticate(reason: String) async throws {
        let context = LAContext()
        var biometryError: NSError?

        // Check whether biometrics are specifically unenrolled (#971): canEvaluatePolicy returns
        // false with LAError.biometryNotEnrolled, which we surface separately so the UI can offer
        // a path to the system enrolment screen rather than the generic "not available" message.
        let biometryCapable = context.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: &biometryError)
        if !biometryCapable,
           let laError = biometryError,
           laError.code == LAError.biometryNotEnrolled.rawValue {
            throw BiometricError.notEnrolled
        }

        let policy: LAPolicy = biometryCapable
            ? .deviceOwnerAuthenticationWithBiometrics
            : .deviceOwnerAuthentication

        guard context.canEvaluatePolicy(policy, error: &biometryError) else {
            throw BiometricError.notAvailable
        }

        do {
            let success = try await context.evaluatePolicy(policy, localizedReason: reason)
            if !success { throw BiometricError.authenticationFailed }
        } catch let error as LAError {
            switch error.code {
            case .userCancel, .userFallback, .appCancel, .systemCancel:
                throw BiometricError.userCancelled
            case .biometryNotEnrolled:
                throw BiometricError.notEnrolled
            default:
                throw BiometricError.authenticationFailed
            }
        }
    }
}
