import Foundation
import RemoteCore

/// Timing of the discovery screen.
public struct DiscoveryTimings: Hashable, Sendable {
    /// No TV after this long: "still looking", with manual entry and help moved up.
    public var slowAfter: Duration
    /// The search window: no TV after this long, the empty state. Only time in the foreground
    /// counts (the window waits while the app is in the background), and "Search Again" starts it
    /// over. A TV found at any time is listed at once.
    public var emptyAfter: Duration
    /// Back from Settings, how long a scan must run without a refusal to count as allowed.
    /// Discovery reports a refusal within about 1.5 seconds.
    public var recheckGrace: Duration
    /// After the app became active, how long a refusal must stand before the recovery screen
    /// opens. While iOS's prompt is up, connections are blocked and the app is not active: after
    /// Allow, discovery needs a moment to see that they get out again.
    public var activationGrace: Duration
    /// The longest a manual address check may take.
    public var probeTimeout: Duration
    /// How long the advice to restart a TV stays after the TV fell silent. While it restarts, for up
    /// to two minutes, it does not announce itself.
    public var restartGrace: Duration

    public init(
        slowAfter: Duration = .seconds(4),
        emptyAfter: Duration = .seconds(5 * 60),
        recheckGrace: Duration = .seconds(2),
        activationGrace: Duration = .seconds(1),
        probeTimeout: Duration = .seconds(10),
        restartGrace: Duration = .seconds(3 * 60)
    ) {
        self.slowAfter = slowAfter
        self.emptyAfter = max(emptyAfter, slowAfter)
        self.recheckGrace = recheckGrace
        self.activationGrace = activationGrace
        self.probeTimeout = probeTimeout
        self.restartGrace = restartGrace
    }

    /// The app's timings: the search goes on for up to 5 minutes.
    public static let standard = DiscoveryTimings()

    /// For UI tests and previews, which cannot wait minutes: the empty state after 15 seconds.
    public static let short = DiscoveryTimings(emptyAfter: .seconds(15))
}

/// What the discovery screen needs. The app builds it once, at the composition root.
public struct DiscoveryDependencies: Sendable {
    public var discovery: any TVDiscovering
    /// Protocols this build can control: the registered adapters minus kill-switched ones.
    public var supportedProtocols: Set<TVProtocol>
    /// Whether the Demo TV can be opened. Its entry points are hidden otherwise.
    public var isDemoAvailable: Bool
    /// Accept loopback addresses in manual entry (debug builds that talk to a mock TV).
    public var allowsLoopbackAddresses: Bool
    public var clock: any Clock<Duration>
    public var timings: DiscoveryTimings

    public init(
        discovery: any TVDiscovering,
        supportedProtocols: Set<TVProtocol>,
        isDemoAvailable: Bool = true,
        allowsLoopbackAddresses: Bool = false,
        clock: any Clock<Duration> = ContinuousClock(),
        timings: DiscoveryTimings = .standard
    ) {
        self.discovery = discovery
        self.supportedProtocols = supportedProtocols
        self.isDemoAvailable = isDemoAvailable
        self.allowsLoopbackAddresses = allowsLoopbackAddresses
        self.clock = clock
        self.timings = timings
    }
}

/// Why the user asked for help on the discovery screen, so the troubleshooting center can show
/// the relevant steps first (spec §8.3).
public struct DiscoveryHelpRequest: Hashable, Sendable {
    public enum Reason: Hashable, Sendable {
        /// The TV is not in the list.
        case tvNotFound
        /// A TV is on the network but does not respond: it needs a restart.
        case tvNotResponding
        /// Nothing answered at the address the user typed.
        case addressNotAnswering
        /// A device answered at the typed address, but this build cannot control it.
        case deviceNotSupported
        /// iOS keeps the app from the local network: access is off, or connections are blocked.
        case localNetworkDenied
        /// There is no local network (Wi-Fi off).
        case noNetwork
    }

    public var reason: Reason
    /// The TV's protocol when one was identified (brand-aware steps); nil otherwise.
    public var tvProtocol: TVProtocol?
    /// The TV that does not respond, so that the troubleshooting center's checks ask this TV and not
    /// any TV; nil for every other reason.
    public var device: TVDevice?

    public init(reason: Reason, tvProtocol: TVProtocol? = nil, device: TVDevice? = nil) {
        self.reason = reason
        self.tvProtocol = tvProtocol
        self.device = device
    }

    init(_ tv: UnresponsiveTV) {
        self.init(reason: .tvNotResponding, tvProtocol: tv.tvProtocol, device: tv.device)
    }

    /// The matching `TVError`, for a troubleshooting context that is keyed by errors.
    public var issue: TVError? {
        switch reason {
        case .tvNotResponding, .addressNotAnswering:
            .unreachable
        case .deviceNotSupported:
            .unsupported
        case .tvNotFound, .localNetworkDenied, .noNetwork:
            nil
        }
    }
}

/// Where the discovery screen hands off. The app wires each route.
public struct DiscoveryRoutes: Sendable {
    /// The user picked a TV, from the list or by address: start pairing with it.
    public var selectTV: @MainActor @Sendable (TVDevice) -> Void
    /// Open the troubleshooting center.
    public var needHelp: @MainActor @Sendable (DiscoveryHelpRequest) -> Void
    /// Open the Demo TV.
    public var tryDemo: @MainActor @Sendable () -> Void

    public init(
        selectTV: @escaping @MainActor @Sendable (TVDevice) -> Void,
        needHelp: @escaping @MainActor @Sendable (DiscoveryHelpRequest) -> Void,
        tryDemo: @escaping @MainActor @Sendable () -> Void
    ) {
        self.selectTV = selectTV
        self.needHelp = needHelp
        self.tryDemo = tryDemo
    }

    /// Routes that do nothing, for previews.
    public static var unhandled: DiscoveryRoutes {
        DiscoveryRoutes(selectTV: { _ in }, needHelp: { _ in }, tryDemo: {})
    }
}
