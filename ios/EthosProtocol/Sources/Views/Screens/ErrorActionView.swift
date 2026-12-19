import SwiftUI

// MARK: - Error Presentation

/// Renders an ErrorPresentation's message + recovery suggestion, plus a "Try
/// Again" button (when the error is retryable and a retry action is supplied)
/// and a "Contact Support" mail link (when the error warrants escalating).
struct ErrorActionView: View {
    let error: ErrorPresentation
    var retry: (() -> Void)?

    @State private var showingSupportPreview = false

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(error.message)
                .foregroundStyle(.red)
                .font(.caption)
            if let suggestion = error.recoverySuggestion {
                Text(suggestion)
                    .foregroundStyle(.secondary)
                    .font(.caption2)
            }
            HStack(spacing: 16) {
                if error.showsRetry, let retry {
                    Button("Try Again", action: retry)
                        .font(.caption.bold())
                }
                if error.showsContactSupport {
                    Button("Contact Support") {
                        showingSupportPreview = true
                    }
                    .font(.caption.bold())
                }
            }
        }
        .multilineTextAlignment(.leading)
        .sheet(isPresented: $showingSupportPreview) {
            SupportEmailPreviewView(errorMessage: error.message)
        }
    }
}

/// Shows the operator the exact (already-redacted) text that will be sent
/// before handing off to Mail, since the error text on screen can otherwise
/// carry server text, IDs, or token fragments the user would unknowingly
/// forward by email.
struct SupportEmailPreviewView: View {
    @Environment(\.dismiss) var dismiss
    let errorMessage: String

    private var redactedBody: String {
        SupportContact.redactedBody(errorMessage: errorMessage)
    }

    var body: some View {
        NavigationView {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    Text("This is exactly what will be sent to \(SupportContact.email):")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    Text(redactedBody)
                        .font(.caption.monospaced())
                        .textSelection(.enabled)
                        .padding(8)
                        .background(Color(.secondarySystemBackground))
                        .cornerRadius(8)
                }
                .padding()
            }
            .navigationTitle("Contact Support")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Link("Send", destination: SupportContact.mailURL(errorMessage: errorMessage))
                        .font(.body.bold())
                }
            }
        }
    }
}

enum SupportContact {
    static let email = "support@ethos-protocol.app"

    /// The error message run through `LogRedactor` so bearer tokens, nonces,
    /// and other sensitive fragments never reach an outgoing support email.
    static func redactedBody(errorMessage: String) -> String {
        "I ran into this error:\n\(LogRedactor.redactString(errorMessage))"
    }

    static func mailURL(errorMessage: String) -> URL {
        var components = URLComponents(string: "mailto:\(email)")!
        components.queryItems = [
            URLQueryItem(name: "subject", value: "Ethos-Protocol app issue"),
            URLQueryItem(name: "body", value: redactedBody(errorMessage: errorMessage))
        ]
        return components.url ?? URL(string: "mailto:\(email)")!
    }
}
