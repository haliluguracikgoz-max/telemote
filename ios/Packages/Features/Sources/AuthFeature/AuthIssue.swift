import BackendClient
import Foundation

/// A problem to show on the sign-in or account screens. The app maps each case to localized text
/// (`L10n.Auth.Issue`); the server's English messages are never shown.
public enum AuthIssue: Hashable, Sendable {
    /// The address is not plausible.
    case invalidEmail
    /// A wrong code; `attemptsRemaining` when the server said how many tries are left.
    case invalidCode(attemptsRemaining: Int?)
    /// The code expired or was replaced: request a new one.
    case codeExpired
    /// Too many wrong codes: request a new one.
    case tooManyAttempts
    /// Too many requests: wait `retryAfterSeconds`.
    case rateLimited(retryAfterSeconds: Int)
    /// The server cannot send email right now.
    case emailUnavailable
    /// No connection.
    case offline
    /// The session ended on the server: sign in again.
    case sessionExpired
    /// Anything else went wrong on the server's side.
    case server

    /// The issue for an error from `AuthService`, or nil when there is nothing to show (the task
    /// was cancelled).
    public init?(_ error: any Error) {
        guard let error = error as? BackendError else {
            if error is CancellationError {
                return nil
            }
            self = .server
            return
        }
        switch error {
        case .invalidEmail:
            self = .invalidEmail
        case .invalidCode(let attemptsRemaining):
            self = .invalidCode(attemptsRemaining: attemptsRemaining)
        case .codeExpired:
            self = .codeExpired
        case .tooManyAttempts:
            self = .tooManyAttempts
        case .rateLimited(let retryAfterSeconds):
            self = .rateLimited(retryAfterSeconds: retryAfterSeconds)
        case .emailUnavailable:
            self = .emailUnavailable
        case .offline:
            self = .offline
        case .notSignedIn, .sessionExpired:
            self = .sessionExpired
        case .server, .payloadTooLarge, .invalidResponse, .invalidConfiguration:
            self = .server
        case .cancelled:
            return nil
        }
    }
}
