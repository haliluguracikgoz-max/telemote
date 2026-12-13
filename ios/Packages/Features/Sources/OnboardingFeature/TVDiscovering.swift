import Foundation
import RemoteCore

/// Whether iOS lets the app talk to devices on the local network. iOS has no API to ask: discovery
/// infers it (a browse that iOS refuses means denied, a TV that answers means granted).
public enum LocalNetworkAccess: Hashable, Sendable {
    case granted
    case denied
    /// Not known yet: the system prompt may still be on screen.
    case undetermined
}

/// One update from a running scan.
public enum DiscoveryUpdate: Hashable, Sendable {
    /// Every TV found so far in this scan, one entry per physical TV (the best protocol for it).
    /// Each update replaces the previous list.
    case devices([TVDevice])
    /// What iOS answered about local network access.
    case access(LocalNetworkAccess)
    /// Whether the device has a usable local network (Wi-Fi or Ethernet).
    case network(isAvailable: Bool)
}

/// What the onboarding and discovery screens need from the Discovery package. The app passes the
/// real implementation; tests and previews pass fakes such as `StaticTVDiscovery`.
public protocol TVDiscovering: Sendable {
    /// Starts a scan (Bonjour, SSDP where allowed, unicast probes). Updates arrive until the
    /// consuming task is cancelled, which must stop the scan, or until the scan ends on its own,
    /// which finishes the stream.
    func scan() -> AsyncStream<DiscoveryUpdate>

    /// Identifies the TV at an address the user typed (a normalized IP literal), or returns nil
    /// when no TV answers there. Must return promptly when the calling task is cancelled.
    func probe(host: String) async throws -> TVDevice?
}

/// A scanner with fixed results: SwiftUI previews, UI tests and store screenshots.
public struct StaticTVDiscovery: TVDiscovering {
    /// The TVs every scan reports.
    public var devices: [TVDevice]
    /// How long a scan waits before it reports them.
    public var delay: Duration

    public init(devices: [TVDevice], delay: Duration = .zero) {
        self.devices = devices
        self.delay = delay
    }

    public func scan() -> AsyncStream<DiscoveryUpdate> {
        let devices = devices
        let delay = delay
        return AsyncStream { continuation in
            let task = Task {
                if delay > .zero {
                    try? await Task.sleep(for: delay)
                }
                guard !Task.isCancelled else { return }
                continuation.yield(.access(.granted))
                continuation.yield(.devices(devices))
            }
            continuation.onTermination = { _ in
                task.cancel()
            }
        }
    }

    public func probe(host: String) async throws -> TVDevice? {
        devices.first { $0.host == host }
    }
}
