import BackendClient
import Foundation

/// The usage events waiting to be sent (ADR 0004), in their wire form, kept in a JSON file so they
/// survive a quit. At most `capacity` events: the oldest go first. Only `UsageAnalytics` writes it,
/// and only while the user shares usage and diagnostics.
@MainActor
final class EventQueue {
    /// About two weeks of normal use; the server takes events up to 30 days old.
    static let capacity = 500

    private(set) var events: [AnalyticsEvent]
    /// nil keeps the queue in memory only (unit tests).
    private let fileURL: URL?

    init(fileURL: URL?) {
        self.fileURL = fileURL
        events = fileURL.flatMap { EventQueue.load($0) } ?? []
    }

    func append(_ event: AnalyticsEvent) {
        events.append(event)
        if events.count > Self.capacity {
            events.removeFirst(events.count - Self.capacity)
        }
        save()
    }

    /// Removes the first `count` events: a batch the server answered.
    func removeFirst(_ count: Int) {
        events.removeFirst(min(max(count, 0), events.count))
        save()
    }

    /// Deletes every event and the file, at once.
    func removeAll() {
        events.removeAll()
        save()
    }

    private func save() {
        guard let fileURL else { return }
        guard !events.isEmpty, let data = try? JSONEncoder().encode(events) else {
            try? FileManager.default.removeItem(at: fileURL)
            return
        }
        try? FileManager.default.createDirectory(
            at: fileURL.deletingLastPathComponent(),
            withIntermediateDirectories: true
        )
        try? data.write(to: fileURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    /// The events in `url`; a file that cannot be read is deleted.
    private static func load(_ url: URL) -> [AnalyticsEvent]? {
        guard let data = try? Data(contentsOf: url) else { return nil }
        guard let events = try? JSONDecoder().decode([AnalyticsEvent].self, from: data) else {
            try? FileManager.default.removeItem(at: url)
            return nil
        }
        return Array(events.suffix(capacity))
    }
}
