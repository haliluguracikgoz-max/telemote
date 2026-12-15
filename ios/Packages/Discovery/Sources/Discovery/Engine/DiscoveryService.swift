import Foundation
import RemoteCore
import Transport

/// Finds TVs on the local network (spec §5) and identifies a TV at a typed address.
///
/// `discover(knownDevices:)` streams snapshots: the first TVs typically within 3 seconds. Each call
/// runs its own scan until the consumer stops iterating, searching actively (`isSearching`) for
/// `Configuration.searchDuration`, 5 minutes of running time (issue #28): Bonjour throughout, SSDP
/// searches and subnet sweeps often at first, then at a calm pace (`searchSchedule`,
/// `sweepSchedule`; the numbers are in the package README).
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
        let prober = BrandProber(dependencies: dependencies, ports: configuration.ports)
        let report = await prober.probe(
            host: address.host,
            brands: ProbeBrand.everyBrand,
            timeout: configuration.targetedProbeTimeout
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
        /// Per host during the subnet sweep (every brand at once). A 2023 Samsung answered its info
        /// within about 2 s (samsung.md §2; references wait 1.5 to 5 s). At 16 hosts at once a
        /// /24 of silent addresses takes up to about 45 s, a /22 up to about 3 minutes.
        public var probeTimeout: Duration = .milliseconds(2500)
        /// Per probe of a host a strategy pointed at: known TVs, SSDP and Bonjour hints, typed
        /// addresses, and a second look at a host that answered but stayed silent on a brand's port.
        /// References wait 1.5 to 5 s for a Samsung info answer (samsung.md §2).
        public var targetedProbeTimeout: Duration = .seconds(3)
        public var descriptionTimeout: Duration = .seconds(2)
        /// Per Bonjour resolution, and the pause before trying a failed one again.
        public var resolveTimeout: Duration = .seconds(2)
        /// The sweep starts this long after the unicast searches without multicast...
        public var sweepDelay: Duration = .milliseconds(800)
        /// ...and this long after the multicast searches, and only when nothing was found by then.
        public var multicastSweepDelay: Duration = .seconds(6)
        /// How long a scan searches actively (`DiscoverySnapshot.isSearching`). Only running time
        /// counts: while iOS suspends the app in the background, the search waits.
        public var searchDuration: Duration = .seconds(300)
        /// When the SSDP search rounds start, from the first: 0, 10, 30 and 60 s, then every
        /// `unicastSearchInterval` (45 s), or `multicastSearchInterval` (20 s) with multicast. The
        /// schedule starts over on a new network, back from a suspension, and at the first answer
        /// after local network access was granted.
        public var searchSchedule: [Duration] = [.zero, .seconds(10), .seconds(30), .seconds(60)]
        public var unicastSearchInterval: Duration = .seconds(45)
        public var multicastSearchInterval: Duration = .seconds(20)
        /// When the sweeps start, from the first (after `sweepDelay`): 0, 20, 45 and 90 s, then every
        /// `resweepInterval` (90 s), starting over like the searches. A sweep never starts sooner
        /// after the last one ended than that one took, so sweeping takes at most half the time: on
        /// a /24 (up to about 45 s a sweep) they start about 85 s apart until the 90 s pace.
        public var sweepSchedule: [Duration] = [.zero, .seconds(20), .seconds(45), .seconds(90)]
        public var resweepInterval: Duration = .seconds(90)
        /// How often the interfaces are read: a new network is searched within about this long.
        public var interfaceCheckInterval: Duration = .seconds(2)
        /// A host and brand whose endpoint answered less than this long ago is not swept again. A
        /// probe that got no answer holds nothing back.
        public var reprobeInterval: Duration = .seconds(60)
        /// Hosts probed at once during the sweep.
        public var sweepConcurrency = 16
        /// Probes, description fetches and resolutions at once outside the sweep.
        public var maximumConcurrentJobs = 16
        /// Hosts swept at most: a /22 without the network, broadcast and own addresses.
        public var maximumSweepHosts = 1_022
        /// Subnet hosts that get unicast searches, nearest first (known TVs always get them).
        public var maximumSearchHosts = 254
        /// Unicast M-SEARCH datagrams sent before a short pause, so a burst does not flood the network.
        public var searchBurstSize = 64
        /// The brand ports probes use (tests point them at mock TVs).
        var ports = ProbePorts.standard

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
