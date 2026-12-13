import Foundation
import Testing

@testable import Entitlements

struct AccessCacheTests {
    private let snapshot = AccessSnapshot(userID: "user-1", freeWindow: .standard, premium: .active)

    /// A cache file in a folder of its own that does not exist yet.
    private func makeFileCache() -> (cache: FileAccessCache, folder: URL) {
        let folder = FileManager.default.temporaryDirectory
            .appendingPathComponent("entitlements-tests-\(UUID().uuidString)", isDirectory: true)
        let fileURL = folder.appendingPathComponent("Access/access.json", isDirectory: false)
        return (FileAccessCache(fileURL: fileURL), folder)
    }

    @Test func fileCacheRoundTripsAndClears() throws {
        let (cache, folder) = makeFileCache()
        defer { try? FileManager.default.removeItem(at: folder) }

        #expect(try cache.load() == nil)
        try cache.save(snapshot)
        #expect(try cache.load() == snapshot)

        var changed = snapshot
        changed.premium = .inactive(checkedAt: TestTime.after(TestTime.day))
        try cache.save(changed)
        #expect(try cache.load() == changed)

        try cache.clear()
        #expect(try cache.load() == nil)
        try cache.clear()
    }

    @Test func corruptFileFailsToLoad() throws {
        let (cache, folder) = makeFileCache()
        defer { try? FileManager.default.removeItem(at: folder) }
        try FileManager.default.createDirectory(
            at: cache.fileURL.deletingLastPathComponent(),
            withIntermediateDirectories: true
        )
        try Data("not json".utf8).write(to: cache.fileURL)
        #expect(throws: (any Error).self) { try cache.load() }
    }

    @Test func oversizedSnapshotIsRejected() {
        let data = Data(repeating: 0x20, count: AccessSnapshotCoding.maximumSize + 1)
        #expect(throws: DecodingError.self) { try AccessSnapshotCoding.decode(data) }
    }

    @Test func inMemoryCache() throws {
        let cache = InMemoryAccessCache()
        #expect(try cache.load() == nil)
        try cache.save(snapshot)
        #expect(try cache.load() == snapshot)
        try cache.clear()
        #expect(try cache.load() == nil)
    }

    @Test func snapshotHoldsNoPersonalData() throws {
        let json = try #require(String(data: AccessSnapshotCoding.encode(snapshot), encoding: .utf8))
        #expect(!json.contains("@"))
        #expect(json.contains("user-1"))
    }
}

struct FreeTimeLeftTests {
    static let cases: [(remaining: TimeInterval, shown: FreeTimeLeft)] = [
        (86_400, .hours(24)),
        (86_399, .hours(23)),
        (7_200, .hours(2)),
        (7_199, .hours(1)),
        (3_600, .hours(1)),
        (3_599.5, .hours(1)),
        (3_540, .minutes(59)),
        (61, .minutes(2)),
        (60, .minutes(1)),
        (0.5, .minutes(1)),
    ]

    @Test(arguments: cases)
    func shownValue(remaining: TimeInterval, shown: FreeTimeLeft) {
        #expect(FreeTimeLeft(remaining: remaining) == shown)
    }

    @Test func noTimeLeft() {
        #expect(FreeTimeLeft(remaining: 0) == nil)
        #expect(FreeTimeLeft(remaining: -5) == nil)
        #expect(FreeTimeLeft(remaining: .nan) == nil)
        #expect(FreeTimeLeft.timeUntilChange(remaining: 0) == nil)
    }

    @Test func nextChangeIsJustPastTheBoundary() {
        func next(_ remaining: TimeInterval) -> TimeInterval {
            FreeTimeLeft.timeUntilChange(remaining: remaining) ?? -1
        }
        // 24 hours: "24 hours" turns into "23 hours" right away.
        #expect(abs(next(86_400) - 0.001) < 1e-9)
        // 23 h 30 min: "23 hours" until 23 hours remain.
        #expect(abs(next(84_600) - 1_800.001) < 1e-6)
        // 1 h 30 min: "1 hour" until 59 minutes remain.
        #expect(abs(next(5_400) - 1_860.001) < 1e-6)
        // 90 s: "2 minutes" until one minute remains.
        #expect(abs(next(90) - 30.001) < 1e-6)
        // 30 s: "1 minute" until the end.
        #expect(abs(next(30) - 30.001) < 1e-6)
    }
}
