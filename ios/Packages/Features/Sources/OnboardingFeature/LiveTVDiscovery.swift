import Discovery
import Foundation
import RemoteCore

/// The Discovery package as the onboarding and discovery screens see it: `DiscoveryService` scans
/// become `DiscoveryUpdate`s, a typed address is identified with `DiscoveryService.identify`, and
/// `DiscoveryService.reachabilityProblem` explains why nothing answered there.
///
/// ```swift
/// let discovery = LiveTVDiscovery(service: discoveryService) { await savedTVs() }
/// let dependencies = DiscoveryDependencies(discovery: discovery, supportedProtocols: protocols)
/// ```
public struct LiveTVDiscovery: TVDiscovering {
    private let service: DiscoveryService
    private let knownDevices: @Sendable () async -> [TVDevice]

    /// - Parameters:
    ///   - service: the app's discovery service.
    ///   - knownDevices: the saved TVs. Found again, they keep their id, name, room and
    ///     capabilities, so the list shows the user's own names for them.
    public init(service: DiscoveryService, knownDevices: @escaping @Sendable () async -> [TVDevice] = { [] }) {
        self.service = service
        self.knownDevices = knownDevices
    }

    public func scan() -> AsyncStream<DiscoveryUpdate> {
        let service = service
        let knownDevices = knownDevices
        let (stream, continuation) = AsyncStream.makeStream(of: DiscoveryUpdate.self)
        let task = Task {
            let known = await knownDevices()
            var translator = DiscoverySnapshotTranslator()
            for await snapshot in service.discover(knownDevices: known) {
                for update in translator.updates(for: snapshot) {
                    continuation.yield(update)
                }
            }
            continuation.finish()
        }
        continuation.onTermination = { _ in
            task.cancel()
        }
        return stream
    }

    public func probe(host: String) async throws -> ProbeResult {
        let known = await knownDevices()
        // `host` already passed ManualHostParser, which applies the loopback rule of the build.
        let result = try await service.identify(host: host, allowsLoopback: true, knownDevices: known)
        return Self.probeResult(for: result)
    }

    public func unreachableReason(host: String) async -> UnreachableReason? {
        guard let problem = await service.reachabilityProblem(host: host) else { return nil }
        return UnreachableReason(problem)
    }

    /// A TV that needs a setting changed (Roku's "Control by mobile apps") is offered like any
    /// other: connecting to it explains the setting.
    static func probeResult(for result: IdentificationResult) -> ProbeResult {
        switch result {
        case .found(let found):
            if DiscoverySnapshotTranslator.isNeverControllable(found) {
                return .unsupported(found.device)
            }
            return .found(found.device)
        case .unrecognizedDevice, .noResponse:
            return .notFound
        }
    }
}

/// Turns discovery snapshots into list updates, sending only what changed since the last one.
struct DiscoverySnapshotTranslator {
    private var lastAccess: LocalNetworkAccess?
    private var lastNetworkAvailability: Bool?
    private var lastDevices: [TVDevice]?
    private var lastUnsupported: [TVDevice]?
    private var lastUnresponsive: [UnresponsiveTV] = []
    private var hasReportedSearchFinished = false

    mutating func updates(for snapshot: DiscoverySnapshot) -> [DiscoveryUpdate] {
        var updates: [DiscoveryUpdate] = []
        let access = LocalNetworkAccess(snapshot.access)
        if access != lastAccess {
            lastAccess = access
            updates.append(.access(access))
        }
        if let isAvailable = Self.isAvailable(snapshot.network), isAvailable != lastNetworkAvailability {
            lastNetworkAvailability = isAvailable
            updates.append(.network(isAvailable: isAvailable))
        }
        let devices = snapshot.results.filter { !Self.isNeverControllable($0) }.map(\.device)
        if devices != lastDevices {
            lastDevices = devices
            updates.append(.devices(devices))
        }
        let unsupported = snapshot.results.filter { Self.isNeverControllable($0) }.map(\.device)
        if unsupported != lastUnsupported {
            lastUnsupported = unsupported
            updates.append(.unsupported(unsupported))
        }
        let unresponsive = snapshot.unreachableTVs.map { UnresponsiveTV($0) }
        if unresponsive != lastUnresponsive {
            lastUnresponsive = unresponsive
            updates.append(.unresponsive(unresponsive))
        }
        // Only the first search counts: later background sweeps must not bring the spinner back.
        if !snapshot.isSearching, !hasReportedSearchFinished {
            hasReportedSearchFinished = true
            updates.append(.searchFinished)
        }
        return updates
    }

    /// True for a TV that answered but that the app cannot control, whatever its protocol.
    static func isNeverControllable(_ result: DiscoveryResult) -> Bool {
        switch result.support {
        case .unsupported:
            return true
        case .supported, .needsSettingChange:
            return false
        }
    }

    /// Nil while discovery does not know yet.
    private static func isAvailable(_ status: DiscoverySnapshot.NetworkStatus) -> Bool? {
        switch status {
        case .unknown:
            return nil
        case .available:
            return true
        case .unavailable:
            return false
        }
    }
}

extension UnresponsiveTV {
    init(_ tv: UnreachableTV) {
        self.init(id: tv.id, tvProtocol: tv.tvProtocol, host: tv.host, knownDevice: tv.knownDevice)
    }
}

extension UnreachableReason {
    init(_ problem: ReachabilityProblem) {
        switch problem {
        case .noNetwork:
            self = .noNetwork
        case .localNetworkDenied:
            self = .localNetworkDenied
        case .otherNetwork(let deviceAddress):
            self = .otherNetwork(deviceAddress: deviceAddress)
        }
    }
}

extension LocalNetworkAccess {
    init(_ access: DiscoverySnapshot.Access) {
        switch access {
        case .undetermined:
            self = .undetermined
        case .granted:
            self = .granted
        case .denied:
            self = .denied
        }
    }
}
