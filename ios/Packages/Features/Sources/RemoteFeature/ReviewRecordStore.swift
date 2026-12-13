import Foundation

/// Keeps the `ReviewRecord` between launches.
@MainActor
public protocol ReviewRecordStore {
    func load() -> ReviewRecord
    func save(_ record: ReviewRecord)
}

/// Keeps the record in one small JSON file at a place the app chooses (its storage folder). The
/// folder is created when needed and every save replaces the file atomically. A missing, damaged
/// or oversized file reads as a fresh start: at worst the prompt waits for new days and commands,
/// and Apple's own yearly limit still applies.
@MainActor
public struct FileReviewRecordStore: ReviewRecordStore {
    public let fileURL: URL

    public init(fileURL: URL) {
        self.fileURL = fileURL
    }

    public func load() -> ReviewRecord {
        guard let data = try? Data(contentsOf: fileURL) else { return ReviewRecord() }
        return ReviewRecordCoding.decode(data) ?? ReviewRecord()
    }

    public func save(_ record: ReviewRecord) {
        guard let data = try? ReviewRecordCoding.encode(record) else { return }
        try? FileManager.default.createDirectory(
            at: fileURL.deletingLastPathComponent(),
            withIntermediateDirectories: true
        )
        try? data.write(to: fileURL, options: [.atomic])
    }
}

/// Keeps the record in memory: tests, previews and UI tests that start fresh.
@MainActor
public final class InMemoryReviewRecordStore: ReviewRecordStore {
    public private(set) var record: ReviewRecord
    /// How many times the record was saved.
    public private(set) var saveCount = 0

    public init(_ record: ReviewRecord = ReviewRecord()) {
        self.record = record
    }

    public func load() -> ReviewRecord {
        record
    }

    public func save(_ record: ReviewRecord) {
        self.record = record
        saveCount += 1
    }
}

/// How records are written: JSON, dates as seconds since 1970, sorted keys.
enum ReviewRecordCoding {
    /// Larger files are damaged: a record takes about 200 bytes.
    static let maximumSize = 16 * 1_024

    static func encode(_ record: ReviewRecord) throws -> Data {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .secondsSince1970
        encoder.outputFormatting = [.sortedKeys]
        return try encoder.encode(record)
    }

    /// The record in `data`, or nil when it is too large or not a JSON object.
    static func decode(_ data: Data) -> ReviewRecord? {
        guard data.count <= maximumSize else { return nil }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .secondsSince1970
        return try? decoder.decode(ReviewRecord.self, from: data)
    }
}
