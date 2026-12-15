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
    /// Every TV found so far in this scan that the app may control, one entry per physical TV (the
    /// best protocol for it). Each update replaces the previous list. TVs whose protocol this build
    /// does not control are counted, not listed.
    case devices([TVDevice])
    /// TVs found so far that the app can never control, whatever their protocol (for example a
    /// 2014-2015 Samsung set that pairs only with encrypted PIN pairing). They are counted, not
    /// listed. Each update replaces the previous list.
    case unsupported([TVDevice])
    /// What iOS answered about local network access.
    case access(LocalNetworkAccess)
    /// Whether the device has a usable local network (Wi-Fi or Ethernet).
    case network(isAvailable: Bool)
    /// The active search is over. The scan goes on watching in the background, so TVs can still
    /// arrive after it. The discovery list does not end its search on this: its own search window
    /// (`DiscoveryTimings.emptyAfter`) does, which waits while the app is in the background.
    case searchFinished
}

/// What answered at an address the user typed.
public enum ProbeResult: Hashable, Sendable {
    /// A TV answered. It is offered for pairing when this build controls its protocol.
    case found(TVDevice)
    /// A TV answered that the app can never control, whatever its protocol.
    case unsupported(TVDevice)
    /// No TV answered: nothing did, or the device that did is not a TV.
    case notFound
}

/// What the onboarding and discovery screens need from the Discovery package. The app passes
/// `LiveTVDiscovery`; tests and previews pass fakes such as `StaticTVDiscovery`.
public protocol TVDiscovering: Sendable {
    /// Starts a scan (Bonjour, SSDP where allowed, unicast probes). Updates arrive until the
    /// consuming task is cancelled, which must stop the scan, or until the scan ends on its own,
    /// which finishes the stream. The discovery list cancels its scan while the app is in the
    /// background and starts a new one when the app comes back, so each scan starts a fresh search.
    func scan() -> AsyncStream<DiscoveryUpdate>

    /// Identifies the TV at an address the user typed: a normalized IP literal that
    /// `ManualHostParser` accepted. Must return promptly when the calling task is cancelled. An
    /// error counts as `.notFound`.
    func probe(host: String) async throws -> ProbeResult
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

    public func probe(host: String) async throws -> ProbeResult {
        guard let device = devices.first(where: { $0.host == host }) else { return .notFound }
        return .found(device)
    }
}
