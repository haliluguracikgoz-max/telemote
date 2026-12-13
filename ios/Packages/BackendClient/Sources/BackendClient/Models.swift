import Foundation

/// The signed-in account. `email` is personal data: show it in the UI, never log it (the textual
/// descriptions of this type leave it out).
public struct BackendUser: Codable, Hashable, Sendable, Identifiable {
    /// The backend user id (a UUID string); also the RevenueCat app user id.
    public var id: String
    /// The normalized (lower-case) address.
    public var email: String
    public var createdAt: Date?

    public init(id: String, email: String, createdAt: Date? = nil) {
        self.id = id
        self.email = email
        self.createdAt = createdAt
    }
}

extension BackendUser: CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public var description: String { "BackendUser(id: \(id), email: <redacted>)" }

    public var debugDescription: String { description }

    public var customMirror: Mirror {
        Mirror(self, children: ["id": id], displayStyle: .struct)
    }
}

/// The server's answer after it sent a sign-in code (`POST /v1/auth/email/start`).
public struct EmailCodeDelivery: Hashable, Sendable {
    /// Seconds before another code can be requested for this address.
    public var resendAfterSeconds: Int
    /// Seconds before the code expires.
    public var expiresInSeconds: Int
    /// Digits in the code.
    public var codeLength: Int

    public init(resendAfterSeconds: Int = 60, expiresInSeconds: Int = 600, codeLength: Int = 6) {
        self.resendAfterSeconds = resendAfterSeconds
        self.expiresInSeconds = expiresInSeconds
        self.codeLength = codeLength
    }
}

/// A successful code verification. The session is already stored when this is returned.
public struct SignInResult: Hashable, Sendable {
    public var user: BackendUser
    /// True only for the verification that created the account.
    public var isNewUser: Bool

    public init(user: BackendUser, isNewUser: Bool) {
        self.user = user
        self.isNewUser = isNewUser
    }
}

/// A session starting or ending, as reported by `BackendClient.sessionChanges()`.
public enum SessionChange: Hashable, Sendable {
    case signedIn(BackendUser)
    case signedOut(SignOutReason)
}

/// Why a session ended.
public enum SignOutReason: Hashable, Sendable {
    /// The user signed out.
    case userInitiated
    /// The server no longer accepts the session (expired, revoked, or the account is gone).
    case sessionExpired
    /// The user deleted the account.
    case accountDeleted
}
