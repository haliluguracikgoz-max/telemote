import BackendClient
import Foundation
import Testing

@testable import Telemote

/// Where the usage-sharing answer, the waiting events and the waiting MetricKit payloads live
/// between launches (ADR 0004).
@MainActor
@Suite("Analytics storage")
struct AnalyticsStorageTests {
    private let at = Date(timeIntervalSince1970: 1_797_242_400)

    // MARK: - The answer

    @Test func theAnswerStartsUnansweredAndOff() {
        let consent = UsageSharingConsent(store: InMemoryUsageSharingChoiceStore())
        #expect(consent.answer == nil)
        #expect(!consent.isSharing)
    }

    @Test func theAnswerIsKeptInUserDefaults() throws {
        let suite = "telemote.tests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = UserDefaultsUsageSharingChoiceStore(defaults: defaults)

        UsageSharingConsent(store: store).record(true)
        #expect(UsageSharingConsent(store: store).isSharing)
        UsageSharingConsent(store: store).record(false)
        let reloaded = UsageSharingConsent(store: store)
        #expect(reloaded.answer == .declined)
        #expect(!reloaded.isSharing)

        // A value this build does not know reads as no answer: nothing is shared.
        defaults.set("maybe", forKey: UserDefaultsUsageSharingChoiceStore.defaultKey)
        #expect(UsageSharingConsent(store: store).answer == nil)
    }

    // MARK: - Events

    @Test func eventsSurviveARelaunch() {
        let directory = makeDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let file = directory.appending(path: "events.json")
        let queue = EventQueue(fileURL: file)
        queue.append(AnalyticsEvent(name: "demo_started", at: at))
        queue.append(AnalyticsEvent(name: "paywall_shown", at: at, properties: ["reason": .string("banner")]))

        let reloaded = EventQueue(fileURL: file)
        #expect(reloaded.events == queue.events)
        #expect(reloaded.events.map(\.name) == ["demo_started", "paywall_shown"])
    }

    @Test func theQueueKeepsTheNewestEvents() {
        let queue = EventQueue(fileURL: nil)
        for index in 0..<(EventQueue.capacity + 3) {
            queue.append(AnalyticsEvent(name: "event_\(index)", at: at))
        }
        #expect(queue.events.count == EventQueue.capacity)
        #expect(queue.events.first?.name == "event_3")
        #expect(queue.events.last?.name == "event_\(EventQueue.capacity + 2)")
    }

    @Test func answeredEventsLeaveFromTheFront() {
        let queue = EventQueue(fileURL: nil)
        for name in ["a", "b", "c"] {
            queue.append(AnalyticsEvent(name: name, at: at))
        }
        queue.removeFirst(2)
        #expect(queue.events.map(\.name) == ["c"])
        queue.removeFirst(5)
        #expect(queue.events.isEmpty)
    }

    @Test func removingEverythingDeletesTheFile() {
        let directory = makeDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let file = directory.appending(path: "events.json")
        let queue = EventQueue(fileURL: file)
        queue.append(AnalyticsEvent(name: "demo_started", at: at))
        #expect(FileManager.default.fileExists(atPath: file.path(percentEncoded: false)))

        queue.removeAll()
        #expect(!FileManager.default.fileExists(atPath: file.path(percentEncoded: false)))
        #expect(EventQueue(fileURL: file).events.isEmpty)
    }

    @Test func anUnreadableQueueIsDeleted() throws {
        let directory = makeDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let file = directory.appending(path: "events.json")
        try Data("{not json".utf8).write(to: file)

        #expect(EventQueue(fileURL: file).events.isEmpty)
        #expect(!FileManager.default.fileExists(atPath: file.path(percentEncoded: false)))
    }

    // MARK: - MetricKit payloads

    @Test func payloadsSurviveARelaunchInTheirOrder() throws {
        let directory = makeDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let pending = PendingDiagnostics(directory: directory)
        pending.add(Data(#"{"n":1}"#.utf8), kind: .metricKitMetric)
        pending.add(Data(#"{"n":2}"#.utf8), kind: .metricKitDiagnostic)
        // A file that is not a payload of ours is left alone.
        try Data().write(to: directory.appending(path: "notes.txt"))

        let reloaded = PendingDiagnostics(directory: directory)
        #expect(reloaded.items == pending.items)
        #expect(reloaded.items.map(\.kind) == [.metricKitMetric, .metricKitDiagnostic])
    }

    @Test func onlyTheNewestPayloadsAreKept() {
        let pending = PendingDiagnostics(directory: nil)
        for index in 0..<(PendingDiagnostics.capacity + 2) {
            pending.add(Data(#"{"n":\#(index)}"#.utf8), kind: .metricKitMetric)
        }
        #expect(pending.items.count == PendingDiagnostics.capacity)
        #expect(pending.items.first?.payload == Data(#"{"n":2}"#.utf8))
    }

    @Test func sentAndDeletedPayloadsLeaveTheDisk() throws {
        let directory = makeDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let pending = PendingDiagnostics(directory: directory)
        pending.add(Data(#"{"n":1}"#.utf8), kind: .metricKitMetric)
        pending.add(Data(#"{"n":2}"#.utf8), kind: .metricKitMetric)
        let first = try #require(pending.items.first)

        pending.remove(first)
        #expect(PendingDiagnostics(directory: directory).items.map(\.payload) == [Data(#"{"n":2}"#.utf8)])
        pending.removeAll()
        #expect(pending.items.isEmpty)
        #expect(!FileManager.default.fileExists(atPath: directory.path(percentEncoded: false)))
    }

    private func makeDirectory() -> URL {
        let directory = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory
    }
}
