import Foundation

/// Everything a `BackendClient` call throws. Features map each case to localized text by case,
/// never by the server's English `message` (docs/API.md).
public enum BackendError: Error, Hashable, Sendable {
    /// `400 invalid_email`: the address is not plausible.
    case invalidEmail
    /// `400 invalid_code`: a wrong code. `attemptsRemaining` (1 to 4) when the server sends it.
    case invalidCode(attemptsRemaining: Int?)
    /// `410 code_expired`: the code expired, was used, was replaced by a newer one, or was never
    /// requested. Ask for a new code.
    case codeExpired
    /// `429 too_many_attempts`: the fifth wrong code burned it. Ask for a new code.
    case tooManyAttempts
    /// `429 rate_limited`: wait `retryAfterSeconds` (at least 1) before trying again.
    case rateLimited(retryAfterSeconds: Int)
    /// `503 email_unavailable`: the server cannot send email right now; try again later.
    case emailUnavailable
    /// No session is stored: sign in first.
    case notSignedIn
    /// The server ended the session (refresh token unknown, expired, revoked or reused, or the
    /// account is gone). The local session is cleared; sign in again.
    case sessionExpired
    /// The request did not complete: no connection, a timeout, or a DNS or TLS failure.
    case offline
    /// The server answered with an error the app cannot fix (5xx, or an unexpected status).
    case server(status: Int)
    /// `413`, or not sent for that reason: the request is over the endpoint's limit (events: 100
    /// events or 256 KiB; diagnostics: 1 MiB). It will never fit: drop it.
    case payloadTooLarge
    /// The answer could not be read (malformed or oversized body).
    case invalidResponse
    /// The request could not be built (a base URL that does not form valid endpoint URLs).
    case invalidConfiguration
    /// The calling task was cancelled.
    case cancelled
}

extension BackendError {
    /// True when the same request may succeed later as it is: there was no connection, the task
    /// was cancelled, the server limited the rate (wait `retryAfterSeconds`), or the server failed
    /// (5xx). Queued uploads (events, diagnostics) keep their data for these errors.
    public var isRetryable: Bool {
        switch self {
        case .offline, .cancelled, .rateLimited, .emailUnavailable:
            true
        case .server(let status):
            (500...599).contains(status)
        default:
            false
        }
    }
}
