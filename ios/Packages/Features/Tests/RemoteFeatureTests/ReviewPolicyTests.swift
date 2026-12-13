import Foundation
import Testing

@testable import RemoteFeature

private let day: TimeInterval = 24 * 60 * 60
/// 15 January 2027, 08:00 UTC.
private let start = Date(timeIntervalSince1970: 1_800_000_000)

/// A history that meets the day and command thresholds, with no request yet.
private let seasoned = ReviewRecord(
    activeDays: 3,
    lastActiveDay: ReviewDay(year: 2027, month: 1, day: 15),
    successfulCommands: 20
)

/// A deterministic generator (SplitMix64), so a failing fuzz case repeats exactly.
private struct SeededGenerator: RandomNumberGenerator {
    private var state: UInt64

    init(seed: UInt64) {
        state = seed
    }

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var value = state
        value = (value ^ (value >> 30)) &* 0xBF58_476D_1CE4_E5B9
        value = (value ^ (value >> 27)) &* 0x94D0_49BB_1331_11EB
        return value ^ (value >> 31)
    }
}

/// The keys of a JSON object.
private struct ObjectKeys: Decodable {
    private struct Key: CodingKey {
        let stringValue: String
        var intValue: Int? { nil }

        init(stringValue: String) {
            self.stringValue = stringValue
        }

        init?(intValue: Int) {
            return nil
        }
    }

    let names: Set<String>

    init(from decoder: any Decoder) throws {
        names = try Set(decoder.container(keyedBy: Key.self).allKeys.map(\.stringValue))
    }
}

@Suite("Review policy")
struct ReviewPolicyTests {
    private let policy = ReviewPolicy()

    private func allows(
        _ record: ReviewRecord = seasoned,
        session: ReviewSession = ReviewSession(successfulCommands: 10),
        version: String = "1.0",
        isRemoteCovered: Bool = false
    ) -> Bool {
        policy.allowsRequest(
            record: record,
            session: session,
            appVersion: version,
            isRemoteCovered: isRemoteCovered,
            now: start
        )
    }

    @Test func theNumbersFollowTheBrief() {
        #expect(policy.minimumActiveDays == 3)
        #expect(policy.minimumCommands == 20)
        #expect(policy.minimumSessionCommands == 10)
        #expect(policy.pause == .seconds(10))
        #expect(policy.troubleQuietPeriod == 5 * 60)
        #expect(policy.minimumRequestInterval == 122 * day)
    }

    @Test func asksWhenEveryConditionHolds() {
        #expect(allows())
    }

    @Test func waitsForThreeDaysAndTwentyCommands() {
        var fewDays = seasoned
        fewDays.activeDays = 2
        var fewCommands = seasoned
        fewCommands.successfulCommands = 19
        #expect(!allows(fewDays))
        #expect(!allows(fewCommands))
        #expect(!allows(ReviewRecord()))
    }

    @Test func waitsForTenCommandsInThisUseOfTheApp() {
        #expect(!allows(session: ReviewSession(successfulCommands: 9)))
    }

    @Test func waitsFiveMinutesAfterTrouble() {
        #expect(!allows(session: ReviewSession(successfulCommands: 10, lastTrouble: start - 299)))
        #expect(allows(session: ReviewSession(successfulCommands: 10, lastTrouble: start - 300)))
    }

    @Test func neverAsksWhileSomethingCoversTheRemote() {
        #expect(!allows(isRemoteCovered: true))
    }

    @Test func asksOncePerAppVersion() {
        var asked = seasoned
        asked.lastRequestVersion = "1.0"
        asked.lastRequestDate = start - 400 * day
        #expect(!allows(asked, version: "1.0"))
        #expect(allows(asked, version: "1.1"))
    }

    @Test func waits122DaysBetweenRequests() {
        var asked = seasoned
        asked.lastRequestVersion = "1.0"
        asked.lastRequestDate = start - 121 * day
        #expect(!allows(asked, version: "1.1"))
        asked.lastRequestDate = start - 122 * day
        #expect(allows(asked, version: "1.1"))
    }

    @Test func fourRequestsNeverFitInAppleYearlyLimit() {
        // Apple shows the prompt at most three times in 365 days.
        #expect(3 * policy.minimumRequestInterval > 365 * day)
    }

    @Test func aClockSetBackDoesNotAskEarly() {
        var asked = seasoned
        asked.lastRequestVersion = "1.0"
        asked.lastRequestDate = start + day
        #expect(!policy.leavesRoom(after: asked, appVersion: "1.1", now: start))
    }
}

@MainActor
@Suite("Review record")
struct ReviewRecordTests {
    private let record = ReviewRecord(
        activeDays: 4,
        lastActiveDay: ReviewDay(year: 2027, month: 1, day: 15),
        successfulCommands: 20,
        lastRequestVersion: "1.2.0",
        lastRequestDate: start
    )

    /// A record file in a folder of its own that does not exist yet.
    private func makeFileStore() -> (store: FileReviewRecordStore, folder: URL) {
        let folder = FileManager.default.temporaryDirectory
            .appendingPathComponent("review-tests-\(UUID().uuidString)", isDirectory: true)
        let fileURL = folder.appendingPathComponent("Review/review.json", isDirectory: false)
        return (FileReviewRecordStore(fileURL: fileURL), folder)
    }

    @Test func theFileKeepsTheRecordAcrossLaunches() {
        let (store, folder) = makeFileStore()
        defer { try? FileManager.default.removeItem(at: folder) }

        #expect(store.load() == ReviewRecord())
        store.save(record)
        #expect(FileReviewRecordStore(fileURL: store.fileURL).load() == record)
    }

    @Test func damagedFilesReadAsAFreshStart() throws {
        let (store, folder) = makeFileStore()
        defer { try? FileManager.default.removeItem(at: folder) }
        store.save(record)

        let oversized = String(repeating: " ", count: ReviewRecordCoding.maximumSize) + #"{"activeDays": 4}"#
        for damaged in ["not json", "[1, 2]", "", oversized] {
            try Data(damaged.utf8).write(to: store.fileURL)
            #expect(store.load() == ReviewRecord())
        }
    }

    @Test func wrongOrNegativeValuesReadAsDefaults() throws {
        let json = #"""
            {"activeDays": 4, "successfulCommands": -3, "lastRequestVersion": 7, "lastActiveDay": {"year": 2027}}
            """#
        let decoded = try #require(ReviewRecordCoding.decode(Data(json.utf8)))
        #expect(decoded == ReviewRecord(activeDays: 4))
    }

    @Test func aRecordFromAnotherVersionKeepsWhatItHas() throws {
        let json = #"{"activeDays": 2, "lastRequestDate": 1800000000, "somethingNew": true}"#
        let decoded = try #require(ReviewRecordCoding.decode(Data(json.utf8)))
        #expect(decoded == ReviewRecord(activeDays: 2, lastRequestDate: start))
    }

    @Test func theFileHoldsOnlyCountsDaysAndTheLastRequest() throws {
        let keys = try JSONDecoder().decode(ObjectKeys.self, from: ReviewRecordCoding.encode(record))
        let names = ["activeDays", "lastActiveDay", "successfulCommands", "lastRequestVersion", "lastRequestDate"]
        #expect(keys.names == Set(names))
    }

    @Test func mutatedFilesNeverGiveNegativeCounts() throws {
        let valid = try [UInt8](ReviewRecordCoding.encode(record))
        var generator = SeededGenerator(seed: 23)
        for _ in 0..<500 {
            var bytes = valid
            for _ in 0..<3 {
                let index = Int.random(in: bytes.indices, using: &generator)
                bytes[index] = UInt8(truncatingIfNeeded: generator.next())
            }
            guard let decoded = ReviewRecordCoding.decode(Data(bytes)) else { continue }
            #expect(decoded.activeDays >= 0)
            #expect(decoded.successfulCommands >= 0)
        }
    }

    @Test func daysFollowTheCalendarsTimeZone() throws {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = try #require(TimeZone(secondsFromGMT: 0))
        var utcPlusThree = utc
        utcPlusThree.timeZone = try #require(TimeZone(secondsFromGMT: 3 * 60 * 60))
        let lateEvening = start + 15.5 * 60 * 60

        #expect(ReviewDay(lateEvening, in: utc) == ReviewDay(year: 2027, month: 1, day: 15))
        #expect(ReviewDay(lateEvening, in: utcPlusThree) == ReviewDay(year: 2027, month: 1, day: 16))
    }

    @Test func daysCompareInCalendarOrder() {
        #expect(ReviewDay(year: 2026, month: 12, day: 31) < ReviewDay(year: 2027, month: 1, day: 1))
        #expect(ReviewDay(year: 2027, month: 1, day: 9) < ReviewDay(year: 2027, month: 1, day: 10))
        #expect(ReviewDay(year: 2027, month: 2, day: 1) > ReviewDay(year: 2027, month: 1, day: 28))
    }
}
