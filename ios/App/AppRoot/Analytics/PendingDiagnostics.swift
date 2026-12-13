import BackendClient
import Foundation

/// MetricKit payloads (already redacted) waiting to be sent, one file each, so that a payload that
/// met no network survives until the next try. MetricKit delivers about once a day, so a few are
/// kept: the oldest go first.
@MainActor
final class PendingDiagnostics {
    struct Item: Hashable, Sendable {
        /// The file name: the time it arrived (for the order) and its kind.
        let id: String
        let kind: DiagnosticKind
        let payload: Data
    }

    static let capacity = 5

    private(set) var items: [Item]
    /// nil keeps the payloads in memory only (unit tests).
    private let directory: URL?
    private var counter = 0

    init(directory: URL?) {
        self.directory = directory
        items = directory.map { PendingDiagnostics.load($0) } ?? []
    }

    func add(_ payload: Data, kind: DiagnosticKind) {
        counter += 1
        let stamp = String(format: "%015.0f-%04ld", Date().timeIntervalSince1970 * 1_000, counter % 10_000)
        let item = Item(id: "\(stamp)-\(kind.rawValue).json", kind: kind, payload: payload)
        items.append(item)
        if let directory {
            try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try? payload.write(
                to: directory.appending(path: item.id),
                options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]
            )
        }
        while items.count > Self.capacity {
            remove(items[0])
        }
    }

    func remove(_ item: Item) {
        items.removeAll { $0.id == item.id }
        if let directory {
            try? FileManager.default.removeItem(at: directory.appending(path: item.id))
        }
    }

    func removeAll() {
        items.removeAll()
        if let directory {
            try? FileManager.default.removeItem(at: directory)
        }
    }

    /// The payloads in `directory`, oldest first; files that are not ours are ignored.
    private static func load(_ directory: URL) -> [Item] {
        let path = directory.path(percentEncoded: false)
        let names = (try? FileManager.default.contentsOfDirectory(atPath: path)) ?? []
        let items = names.sorted().compactMap { name -> Item? in
            guard
                let kind = DiagnosticKind.allCases.first(where: { name.hasSuffix("-\($0.rawValue).json") }),
                let payload = try? Data(contentsOf: directory.appending(path: name))
            else { return nil }
            return Item(id: name, kind: kind, payload: payload)
        }
        return Array(items.suffix(capacity))
    }
}
