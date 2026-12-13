import Foundation
import Network

/// The device's network as far as a TV connection cares (#21): whether it is usable, the interface
/// it goes through first, and the network's gateways (another Wi-Fi network has other ones). Kept
/// in memory to compare; never stored, logged or sent.
struct NetworkPathSummary: Hashable, Sendable {
    var isSatisfied: Bool
    /// The preferred interface as "<type>:<name>", for example "wifi:en0"; nil without one.
    var interface: String?
    /// The network's gateways, sorted.
    var gateways: [String]

    /// True when a TV that did not answer deserves another try at once: the network became usable
    /// again, or a usable network moved to another interface or another network. The first update
    /// only describes the network at start, and a lost network leaves nothing to try.
    static func isWorthRetrying(from previous: NetworkPathSummary?, to current: NetworkPathSummary) -> Bool {
        guard let previous, current.isSatisfied else { return false }
        guard previous.isSatisfied else { return true }
        return previous.interface != current.interface || previous.gateways != current.gateways
    }
}

extension NetworkPathSummary {
    init(_ path: NWPath) {
        self.init(
            isSatisfied: path.status == .satisfied,
            interface: path.availableInterfaces.first.map { "\($0.type):\($0.name)" },
            gateways: path.gateways.map { "\($0)" }.sorted()
        )
    }
}

/// The device's network, from `NWPathMonitor`.
enum NetworkPaths {
    /// The network now, then after each update, for as long as the stream is kept.
    static func updates() -> AsyncStream<NetworkPathSummary> {
        let monitor = PathMonitor()
        return AsyncStream { continuation in
            continuation.onTermination = { _ in monitor.cancel() }
            monitor.start { continuation.yield($0) }
        }
    }
}

/// One `NWPathMonitor` with a queue of its own.
private final class PathMonitor: @unchecked Sendable {
    // @unchecked: NWPathMonitor is thread-safe and calls back on `queue`; the handler is set once,
    // before the monitor starts.
    private let monitor = NWPathMonitor()
    private let queue = DispatchQueue(label: "app.telemote.network-path")

    func start(_ update: @escaping @Sendable (NetworkPathSummary) -> Void) {
        monitor.pathUpdateHandler = { update(NetworkPathSummary($0)) }
        monitor.start(queue: queue)
    }

    func cancel() {
        monitor.cancel()
    }
}
