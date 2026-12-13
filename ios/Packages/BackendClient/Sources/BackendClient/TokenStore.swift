import Foundation
import Synchronization

/// The signed-in session as a `TokenStore` keeps it: both tokens, their expiry times, the user,
/// and the server clock as the last response reported it (so the free window works offline at
/// launch). Tokens are secrets, so the textual descriptions of this type never contain them.
public struct StoredSession: Codable, Hashable, Sendable {
    public var accessToken: String
    public var refreshToken: String
    public var accessTokenExpiresAt: Date
    public var refreshTokenExpiresAt: Date
    public var user: BackendUser
    /// Nil until a response with `serverTime` arrived.
    public var serverTime: ServerTimeObservation?

    public init(
        accessToken: String,
        refreshToken: String,
        accessTokenExpiresAt: Date,
        refreshTokenExpiresAt: Date,
        user: BackendUser,
        serverTime: ServerTimeObservation? = nil
    ) {
        self.accessToken = accessToken
        self.refreshToken = refreshToken
        self.accessTokenExpiresAt = accessTokenExpiresAt
        self.refreshTokenExpiresAt = refreshTokenExpiresAt
        self.user = user
        self.serverTime = serverTime
    }
}

extension StoredSession: CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public var description: String { "StoredSession(user: \(user.id), tokens: <redacted>)" }

    public var debugDescription: String { description }

    public var customMirror: Mirror {
        Mirror(self, children: ["user": user], displayStyle: .struct)
    }
}

/// Keeps the session. Calls are synchronous so the app can restore the session at launch without
/// waiting for anything; implementations must be safe to call from any thread. The app uses
/// `KeychainTokenStore`; nothing else may persist emails, codes or tokens.
public protocol TokenStore: Sendable {
    /// The stored session, or nil when there is none.
    func load() throws -> StoredSession?
    /// Replaces the stored session.
    func save(_ session: StoredSession) throws
    /// Removes the stored session (no error when there is none).
    func clear() throws
}

/// Failures of a token store.
public enum TokenStoreError: Error, Hashable, Sendable {
    /// The Keychain answered with this `OSStatus`.
    case keychain(status: Int32)
}

/// A token store in memory, for tests, previews and UI tests.
public final class InMemoryTokenStore: TokenStore {
    private let storage: Mutex<StoredSession?>

    public init(_ session: StoredSession? = nil) {
        storage = Mutex(session)
    }

    public func load() throws -> StoredSession? {
        storage.withLock { $0 }
    }

    public func save(_ session: StoredSession) throws {
        storage.withLock { $0 = session }
    }

    public func clear() throws {
        storage.withLock { $0 = nil }
    }
}

/// How sessions are serialized inside a token store (JSON, dates as seconds since 1970).
enum StoredSessionCoding {
    static func encode(_ session: StoredSession) throws -> Data {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .secondsSince1970
        encoder.outputFormatting = [.sortedKeys]
        return try encoder.encode(session)
    }

    static func decode(_ data: Data) throws -> StoredSession {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .secondsSince1970
        return try decoder.decode(StoredSession.self, from: data)
    }
}
