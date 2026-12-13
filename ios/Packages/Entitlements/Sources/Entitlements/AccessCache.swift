import Foundation
import Synchronization

/// What the access service keeps between launches for one account, so that the first frame after a
/// cold start (and every launch without internet) already knows the access state.
public struct AccessSnapshot: Codable, Hashable, Sendable {
    /// The backend user id the values belong to.
    public var userID: String
    public var freeWindow: FreeWindow?
    public var premium: PremiumStatus?
    public var serverClock: ServerClock

    public init(
        userID: String,
        freeWindow: FreeWindow? = nil,
        premium: PremiumStatus? = nil,
        serverClock: ServerClock = ServerClock()
    ) {
        self.userID = userID
        self.freeWindow = freeWindow
        self.premium = premium
        self.serverClock = serverClock
    }
}

/// Keeps the last `AccessSnapshot`. Calls are synchronous (read at launch without waiting) and
/// must be safe from any thread. The snapshot holds no secrets: an email, token or code never goes
/// into it.
public protocol AccessCacheStoring: Sendable {
    /// The stored snapshot, or nil when there is none.
    func load() throws -> AccessSnapshot?
    /// Replaces the stored snapshot.
    func save(_ snapshot: AccessSnapshot) throws
    /// Removes the stored snapshot (no error when there is none).
    func clear() throws
}

/// An access cache in memory, for tests, previews and UI tests.
public final class InMemoryAccessCache: AccessCacheStoring {
    private let storage: Mutex<AccessSnapshot?>

    public init(_ snapshot: AccessSnapshot? = nil) {
        storage = Mutex(snapshot)
    }

    public func load() throws -> AccessSnapshot? {
        storage.withLock { $0 }
    }

    public func save(_ snapshot: AccessSnapshot) throws {
        storage.withLock { $0 = snapshot }
    }

    public func clear() throws {
        storage.withLock { $0 = nil }
    }
}

/// An access cache in one JSON file. The app chooses the location (its Application Support or App
/// Group container); the folder is created when needed and every write replaces the file atomically.
public struct FileAccessCache: AccessCacheStoring {
    public let fileURL: URL

    public init(fileURL: URL) {
        self.fileURL = fileURL
    }

    public func load() throws -> AccessSnapshot? {
        guard FileManager.default.fileExists(atPath: fileURL.path) else { return nil }
        let data = try Data(contentsOf: fileURL)
        return try AccessSnapshotCoding.decode(data)
    }

    public func save(_ snapshot: AccessSnapshot) throws {
        let data = try AccessSnapshotCoding.encode(snapshot)
        try FileManager.default.createDirectory(
            at: fileURL.deletingLastPathComponent(),
            withIntermediateDirectories: true
        )
        try data.write(to: fileURL, options: [.atomic])
    }

    public func clear() throws {
        guard FileManager.default.fileExists(atPath: fileURL.path) else { return }
        try FileManager.default.removeItem(at: fileURL)
    }
}

/// How snapshots are serialized (JSON, dates as seconds since 1970, sorted keys).
enum AccessSnapshotCoding {
    /// Snapshots larger than this are rejected as corrupt.
    static let maximumSize = 64 * 1_024

    static func encode(_ snapshot: AccessSnapshot) throws -> Data {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .secondsSince1970
        encoder.outputFormatting = [.sortedKeys]
        return try encoder.encode(snapshot)
    }

    static func decode(_ data: Data) throws -> AccessSnapshot {
        guard data.count <= maximumSize else {
            throw DecodingError.dataCorrupted(
                DecodingError.Context(codingPath: [], debugDescription: "Access snapshot too large")
            )
        }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .secondsSince1970
        return try decoder.decode(AccessSnapshot.self, from: data)
    }
}
