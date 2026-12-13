import Foundation

/// The signed-in account. `email` is personal data: show it in the UI, never log it (the textual
/// descriptions of this type leave it out).
public struct BackendUser: Codable, Hashable, Sendable, Identifiable {
    /// The backend user id (a UUID string); also the RevenueCat app user id.
    public var id: String
    /// The normalized (lower-case) address.
    public var email: String
    public var createdAt: Date?
    /// The account's first successful sign-in (ADR 0002); set once by the server.
    public var firstLoginAt: Date?
    /// The end of the account's free window (ADR 0002); equal to `firstLoginAt` when there is
    /// none. It is server time: compare it with `ServerTimeObservation`, not the device clock.
    public var trialEndsAt: Date?

    public init(
        id: String,
        email: String,
        createdAt: Date? = nil,
        firstLoginAt: Date? = nil,
        trialEndsAt: Date? = nil
    ) {
        self.id = id
        self.email = email
        self.createdAt = createdAt
        self.firstLoginAt = firstLoginAt
        self.trialEndsAt = trialEndsAt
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

/// The server's clock as one response reported it (`serverTime` in verify, refresh and
/// `GET /v1/me`), with the device time the response arrived. The free window is measured in
/// server time (ADR 0002): a device time plus `offset`.
public struct ServerTimeObservation: Codable, Hashable, Sendable {
    /// The server clock when the response was made.
    public var serverTime: Date
    /// The device clock when the response arrived.
    public var receivedAt: Date

    public init(serverTime: Date, receivedAt: Date) {
        self.serverTime = serverTime
        self.receivedAt = receivedAt
    }

    /// `serverTime - receivedAt`: add it to a device time to estimate the server time.
    public var offset: TimeInterval { serverTime.timeIntervalSince(receivedAt) }
}

/// Session events, as reported by `BackendClient.sessionChanges()`.
public enum SessionChange: Hashable, Sendable {
    /// A session started (a code was verified).
    case signedIn(BackendUser)
    /// A response for the current session arrived (verify, refresh, `GET /v1/me`): the user as the
    /// server knows it now, free window included, and the server clock.
    case synced(BackendUser, ServerTimeObservation)
    /// The session ended.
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
