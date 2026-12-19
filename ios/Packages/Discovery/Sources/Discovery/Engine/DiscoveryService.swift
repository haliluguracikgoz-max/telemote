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
    /// What the running scan knows about local network access, for `reachabilityProblem(host:)`. Nil
    /// while none runs.
    let scanAccess = LockedValue<DiscoverySnapshot.Access?>(nil)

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
            output: continuation,
            scanAccess: scanAccess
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
        /// The sweep asks one host after the other, one every this long (#28). Each address that the
        /// phone does not know yet costs a broadcast, and home routers hand broadcasts on slowly:
        /// about 22 per second were measured. When more arrive, the router's buffer fills up, and the
        /// request for the TV gets lost. Keep it above 55 ms in any case: iOS holds back 1,024 packets
        /// at most for addresses that nobody answered for yet, and each host takes four, for up to
        /// 14 s.
        public var sweepHostInterval: Duration = .milliseconds(65)
        /// How long the sweep waits for a host to accept or refuse a connection. After 1 s TCP would
        /// try again, which costs another broadcast. Timers may run 10% late.
        public var sweepConnectTimeout: Duration = .milliseconds(850)
        /// A sweep asks the same host again after this long at the earliest. On a small subnet it
        /// waits for that: iOS asks for an address only once a second.
        public var sweepRepeatInterval: Duration = .seconds(2)
        /// Per probe of a host that exists or that a strategy pointed at: known TVs, SSDP and Bonjour
        /// hints, typed addresses, a brand's port that the sweep found open, and a second look at a
        /// host that answered but stayed silent on a brand's port. References wait 1.5 to 5 s for a
        /// Samsung info answer (samsung.md §2).
        public var targetedProbeTimeout: Duration = .seconds(3)
        public var descriptionTimeout: Duration = .seconds(2)
        /// Per Bonjour resolution, and the pause before trying a failed one again.
        public var resolveTimeout: Duration = .seconds(2)
        /// The sweep of a network starts this long after the scan finds it: at once, because some
        /// TVs answer nothing but a request to their own address (samsung.md §14.1).
        public var sweepDelay: Duration = .zero
        /// How long a scan searches actively (`DiscoverySnapshot.isSearching`). Only running time
        /// counts: while iOS suspends the app in the background, the search waits.
        public var searchDuration: Duration = .seconds(300)
        /// When the SSDP search rounds start, from the first: 0, 10, 30 and 60 s, then every
        /// `unicastSearchInterval` (45 s), or `multicastSearchInterval` (20 s) with multicast. The
        /// schedule starts over on a new network, back from a suspension, and once iOS lets the app
        /// into the local network.
        public var searchSchedule: [Duration] = [.zero, .seconds(10), .seconds(30), .seconds(60)]
        public var unicastSearchInterval: Duration = .seconds(45)
        public var multicastSearchInterval: Duration = .seconds(20)
        /// When the sweeps start, from the first: 0, 20, 45 and 90 s, then every `resweepInterval`
        /// (90 s), starting over like the searches. A sweep never starts sooner after the last one
        /// ended than that one took, so sweeping takes at most half the time: on a /24 (about 38 s a
        /// sweep) they start at about 0, 76, 152 and 228 s, then every 90 s.
        public var sweepSchedule: [Duration] = [.zero, .seconds(20), .seconds(45), .seconds(90)]
        public var resweepInterval: Duration = .seconds(90)
        /// How often the interfaces are read: a new network is searched within about this long.
        public var interfaceCheckInterval: Duration = .seconds(2)
        /// How long a connection check waits for the host. iOS names a block at once.
        public var connectionCheckTimeout: Duration = .milliseconds(400)
        /// The pause between two connection checks while nothing has answered yet.
        public var connectionCheckInterval: Duration = .seconds(3)
        /// The pause while iOS seems to block connections, or when a check told nothing. With
        /// `connectionCheckTimeout` the scan notices within about 0.7 s that connections get out: the
        /// list waits 1 s for that after the user answered iOS's prompt.
        public var blockedCheckInterval: Duration = .milliseconds(250)
        /// Access is denied once no check got out for this long, which a scan reports within 1.5 s of
        /// its start.
        public var blockedAfter: Duration = .seconds(1)
        /// A host and brand whose endpoint answered less than this long ago is not swept again. A
        /// probe that got no answer holds nothing back. Short enough that most hosts that answered
        /// are asked again by the sweep's second pass: a TV that is starting up refuses connections
        /// at first, and a host that answered costs no broadcast.
        public var reprobeInterval: Duration = .seconds(15)
        /// A TV that is starting up is asked again after this long: one that refused the connection at
        /// a known TV's address, or where a TV announced itself. The CU7100 refuses connections for about
        /// 50 s after a restart (samsung.md §14.1).
        public var startupRetryInterval: Duration = .milliseconds(2_500)
        /// A TV that announces itself is listed as unreachable once it has answered nothing for this
        /// long.
        public var unreachableAfter: Duration = .seconds(6)
        /// A TV that announced nothing for this long is gone. Samsung TVs announce themselves every 2 s,
        /// and say themselves that it counts for 8 s.
        public var announcementLifetime: Duration = .seconds(8)
        /// Hosts the sweep asks at once at most, with one connection per brand. The pace keeps it to
        /// about 14 silent ones. iOS lets an app have 256 files and sockets open: a sweep keeps to
        /// 128, so that the targeted probes always get theirs (`maximumConcurrentJobs`, up to 64) and
        /// the rest of the app has room.
        public var sweepConcurrency = 32
        /// Probes, description fetches and resolutions at once outside the sweep. They have their own
        /// limit: a busy sweep never holds back a hint.
        public var maximumConcurrentJobs = 16
        /// Hosts swept at most: a /22 without the network, broadcast and own addresses.
        public var maximumSweepHosts = 1_022
        /// Hosts that get unicast searches at most, of those that answered anything (known TVs always
        /// get them). Nobody else does: a search for a host that may not exist costs a broadcast.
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
        public var connectionChecker: any ConnectionChecking
        public var bonjour: any BonjourBrowsing
        public var interfaces: any NetworkInterfaceProviding
        public var makeDatagramChannel: @Sendable () throws -> any DatagramChannel
        /// Opens a channel that receives what the TVs on the network of an interface announce to everyone.
        public var makeAnnouncementChannel: @Sendable (NetworkInterface) throws -> any DatagramChannel
        /// True when the app has the `com.apple.developer.networking.multicast` entitlement.
        public var isMulticastEntitled: Bool

        public init(
            http: any HTTPClient,
            webSockets: any WebSocketConnecting,
            streams: any StreamConnecting,
            connectionChecker: any ConnectionChecking,
            bonjour: any BonjourBrowsing,
            interfaces: any NetworkInterfaceProviding,
            makeDatagramChannel: @escaping @Sendable () throws -> any DatagramChannel,
            makeAnnouncementChannel: @escaping @Sendable (NetworkInterface) throws -> any DatagramChannel,
            isMulticastEntitled: Bool
        ) {
            self.http = http
            self.webSockets = webSockets
            self.streams = streams
            self.connectionChecker = connectionChecker
            self.bonjour = bonjour
            self.interfaces = interfaces
            self.makeDatagramChannel = makeDatagramChannel
            self.makeAnnouncementChannel = makeAnnouncementChannel
            self.isMulticastEntitled = isMulticastEntitled
        }

        /// The platform implementations: `NWBrowser` for Bonjour and `NWConnection` for the connection
        /// checks (none on Linux), POSIX UDP sockets for SSDP and for the announcements, and `getifaddrs`
        /// for the interfaces. HTTP, WebSocket and TCP come from Transport.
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
                connectionChecker: platformConnectionChecker(),
                bonjour: platformBonjourBrowser(),
                interfaces: SystemNetworkInterfaces(),
                makeDatagramChannel: { try POSIXDatagramChannel() },
                makeAnnouncementChannel: { try SamsungAnnouncement.channel(on: $0) },
                isMulticastEntitled: isMulticastEntitled
            )
        }
    }
}
