import Foundation
import RemoteCore
import Transport

/// Finds TVs on the local network (spec §5) and identifies a TV at a typed address.
///
/// `discover(knownDevices:)` streams snapshots: the first TVs typically within 3 seconds, then the
/// search goes on in the background (periodic searches and sweeps) until the consumer stops
/// iterating. Each call runs its own independent scan.
public final class DiscoveryService: Sendable {
    let dependencies: Dependencies
    let configuration: Configuration

    public init(dependencies: Dependencies, configuration: Configuration = Configuration()) {
        self.dependencies = dependencies
        self.configuration = configuration
    }

    /// Starts a scan. `knownDevices` (saved TVs) are probed first at their last address and keep
    /// their identity when found again. The scan stops when the consumer stops iterating.
    public func discover(knownDevices: [TVDevice] = []) -> AsyncStream<DiscoverySnapshot> {
        let (stream, continuation) = AsyncStream.makeStream(
            of: DiscoverySnapshot.self,
            bufferingPolicy: .bufferingNewest(1)
        )
        let session = ScanSession(
            dependencies: dependencies,
            configuration: configuration,
            knownDevices: knownDevices,
            output: continuation
        )
        let task = Task {
            await session.run()
        }
        continuation.onTermination = { _ in
            task.cancel()
        }
        return stream
    }

    /// Identifies the TV at an address the user typed: probes every brand endpoint on that host only.
    /// Returns promptly when the calling task is cancelled.
    public func identify(
        host input: String,
        allowsLoopback: Bool = false,
        knownDevices: [TVDevice] = []
    ) async throws(ManualAddressError) -> IdentificationResult {
        let address = try ManualAddress(input, allowsLoopback: allowsLoopback)
        let prober = BrandProber(dependencies: dependencies)
        let report = await prober.probe(
            host: address.host,
            brands: ProbeBrand.everyBrand,
            timeout: configuration.targetedProbeTimeout,
            thorough: true
        )
        var registry = DeviceRegistry(knownDevices: knownDevices)
        for var candidate in report.candidates {
            candidate.source = .manualEntry
            registry.add(candidate, at: Date())
        }
        if let result = registry.results.min(by: { Self.preference($0) < Self.preference($1) }) {
            return .found(result)
        }
        return report.hostResponded ? .unrecognizedDevice : .noResponse
    }

    /// When one address answers for several protocols: a supported one first, then the brand's own
    /// protocol before Android TV.
    private static func preference(_ result: DiscoveryResult) -> Int {
        let support = result.support == .supported ? 0 : 10
        switch result.device.tvProtocol {
        case .samsungTizen, .lgWebOS, .rokuECP:
            return support
        default:
            return support + 1
        }
    }
}

extension DiscoveryService {
    /// Timing and limits. The defaults suit a home network; tests shorten them.
    public struct Configuration: Hashable, Sendable {
        /// Per probe during the subnet sweep.
        public var probeTimeout: Duration = .milliseconds(1500)
        /// Per probe of a host a strategy pointed at (known TVs, SSDP and Bonjour hints, typed addresses).
        public var targetedProbeTimeout: Duration = .milliseconds(2500)
        public var descriptionTimeout: Duration = .seconds(2)
        public var resolveTimeout: Duration = .seconds(2)
        /// The sweep starts this long after the unicast searches without multicast...
        public var sweepDelay: Duration = .milliseconds(800)
        /// ...and this long after the multicast searches, and only when nothing was found by then.
        public var multicastSweepDelay: Duration = .seconds(6)
        public var resweepInterval: Duration = .seconds(90)
        public var multicastSearchInterval: Duration = .seconds(20)
        public var unicastSearchInterval: Duration = .seconds(45)
        /// How often the interfaces are read: a new network is searched within about this long.
        public var interfaceCheckInterval: Duration = .seconds(2)
        /// A host and brand probed less than this long ago is not probed again.
        public var reprobeInterval: Duration = .seconds(60)
        /// `isSearching` stays true at least this long after the scan starts.
        public var initialSearchDuration: Duration = .seconds(10)
        /// Hosts probed at once during the sweep.
        public var sweepConcurrency = 16
        /// Probes, description fetches and resolutions at once outside the sweep.
        public var maximumConcurrentJobs = 16
        /// Hosts swept at most (a /24 without the network, broadcast and own addresses).
        public var maximumSweepHosts = 254
        /// Unicast M-SEARCH datagrams sent before a short pause, so a burst does not flood the network.
        public var searchBurstSize = 64

        public init() {}
    }

    /// What discovery needs from the platform. `live(...)` builds the real ones.
    public struct Dependencies: Sendable {
        public var http: any HTTPClient
        public var webSockets: any WebSocketConnecting
        public var streams: any StreamConnecting
        public var bonjour: any BonjourBrowsing
        public var interfaces: any NetworkInterfaceProviding
        public var makeDatagramChannel: @Sendable () throws -> any DatagramChannel
        /// True when the app has the `com.apple.developer.networking.multicast` entitlement.
        public var isMulticastEntitled: Bool

        public init(
            http: any HTTPClient,
            webSockets: any WebSocketConnecting,
            streams: any StreamConnecting,
            bonjour: any BonjourBrowsing,
            interfaces: any NetworkInterfaceProviding,
            makeDatagramChannel: @escaping @Sendable () throws -> any DatagramChannel,
            isMulticastEntitled: Bool
        ) {
            self.http = http
            self.webSockets = webSockets
            self.streams = streams
            self.bonjour = bonjour
            self.interfaces = interfaces
            self.makeDatagramChannel = makeDatagramChannel
            self.isMulticastEntitled = isMulticastEntitled
        }

        /// The platform implementations: `NWBrowser` for Bonjour (none on Linux), a POSIX UDP socket
        /// for SSDP and `getifaddrs` for the interfaces. HTTP, WebSocket and TCP come from Transport.
        public static func live(
            http: any HTTPClient,
            webSockets: any WebSocketConnecting,
            streams: any StreamConnecting,
            isMulticastEntitled: Bool
        ) -> Dependencies {
            Dependencies(
                http: http,
                webSockets: webSockets,
                streams: streams,
                bonjour: platformBonjourBrowser(),
                interfaces: SystemNetworkInterfaces(),
                makeDatagramChannel: { try POSIXDatagramChannel() },
                isMulticastEntitled: isMulticastEntitled
            )
        }
    }
}
