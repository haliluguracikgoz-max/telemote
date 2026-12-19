import Foundation
import RemoteCore

/// Work a scan does off the strategy loops, at most `maximumConcurrentJobs` at once.
enum ScanJob: Sendable {
    /// A targeted probe that the probe ledger let through.
    case probe(ProbeTicket)
    case describe(URL, host: String)
    case resolve(BonjourService, BonjourClue)
}

/// One running scan. It owns the merged results and every strategy's state, and lives as long as
/// the consumer of `DiscoveryService.discover(knownDevices:)` iterates.
actor ScanSession {
    /// A gap between two interface checks longer than their interval plus this is a suspension.
    static let suspensionAllowance: Duration = .seconds(3)

    let dependencies: DiscoveryService.Dependencies
    let configuration: DiscoveryService.Configuration
    let prober: BrandProber
    let knownDevices: [TVDevice]
    private let output: AsyncStream<DiscoverySnapshot>.Continuation
    /// Where the service reads what this scan knows about local network access.
    private let scanAccess: LockedValue<DiscoverySnapshot.Access?>
    private let jobs: AsyncStream<ScanJob>
    private let jobInput: AsyncStream<ScanJob>.Continuation

    var registry: DeviceRegistry
    var ledger: ProbeLedger
    var runningTime: RunningTime
    var accessTracker: AccessTracker
    var network = DiscoverySnapshot.NetworkStatus.unknown
    var isMulticastActive = false
    /// The hosts of the scanned subnet, nearest first, and in the order the sweep asks them.
    var subnetHosts: [String] = []
    var sweepHosts: [String] = []
    /// The interface whose network is scanned; nil while there is none.
    var scannedInterface: NetworkInterface?
    /// The hosts that answered anything on this network.
    var answeringHosts: Set<String> = []
    /// The TVs that announce themselves on this network.
    var announcedTVs: AnnouncedTVs
    /// The TVs that refused the connection where the scan expects one, by address.
    var startingTVs: [String: Set<ProbeBrand>] = [:]
    /// Set to listen for announcements with a new socket: on another network, or after a suspension.
    var isListenerStale = false
    /// Set to run a search round, or a sweep, now instead of after the current pause.
    var isSearchRoundRequested = false
    var isSweepRequested = false
    /// Something got through: an answer, a Bonjour service, or connections after a block.
    var hasSignOfAccess = false
    /// A search round, or a sweep's connections, failed before that: iOS may have stopped them.
    var hasSearchedWithoutAccess = false
    var hasSweptWithoutAccess = false
    private var describedLocations: Set<URL> = []
    private var resolvedServices: Set<String> = []
    private var lastSnapshot: DiscoverySnapshot?

    init(
        dependencies: DiscoveryService.Dependencies,
        configuration: DiscoveryService.Configuration,
        knownDevices: [TVDevice],
        output: AsyncStream<DiscoverySnapshot>.Continuation,
        scanAccess: LockedValue<DiscoverySnapshot.Access?>
    ) {
        self.dependencies = dependencies
        self.configuration = configuration
        self.prober = BrandProber(dependencies: dependencies, ports: configuration.ports)
        self.knownDevices = knownDevices
        self.output = output
        self.scanAccess = scanAccess
        let (stream, input) = AsyncStream.makeStream(of: ScanJob.self)
        jobs = stream
        jobInput = input
        registry = DeviceRegistry(knownDevices: knownDevices)
        ledger = ProbeLedger(reprobeInterval: configuration.reprobeInterval)
        announcedTVs = AnnouncedTVs(lifetime: configuration.announcementLifetime)
        accessTracker = AccessTracker(blockedAfter: configuration.blockedAfter)
        runningTime = RunningTime(
            startingAt: .now,
            longestGap: configuration.interfaceCheckInterval + Self.suspensionAllowance
        )
    }

    /// Runs every strategy until the task is cancelled, then finishes the output.
    func run() async {
        refreshNetwork()
        publish()
        probeKnownDevices()
        await withDiscardingTaskGroup { group in
            group.addTask { await self.processJobs() }
            group.addTask { await self.watchAccess() }
            group.addTask { await self.browseBonjour() }
            group.addTask { await self.runSSDP() }
            group.addTask { await self.listenForAnnouncements() }
            group.addTask { await self.askStartingTVs() }
            group.addTask { await self.sweepPeriodically() }
            group.addTask { await self.watchNetwork() }
        }
        jobInput.finish()
        output.finish()
        scanAccess.set(nil)
    }

    // MARK: - Snapshots

    /// True during the first `searchDuration` of running time.
    var isSearching: Bool {
        runningTime.elapsed(at: .now) < configuration.searchDuration
    }

    /// Sends a snapshot when anything changed.
    func publish() {
        scanAccess.set(access)
        let snapshot = DiscoverySnapshot(
            results: registry.results,
            unreachableTVs: unreachableTVs,
            access: access,
            network: network,
            isMulticastActive: isMulticastActive,
            isSearching: isSearching
        )
        guard snapshot != lastSnapshot else { return }
        lastSnapshot = snapshot
        output.yield(snapshot)
    }

    // MARK: - Jobs

    /// Queues a targeted probe of the brands of `brands` that the ledger lets through on `host`.
    func enqueueProbe(_ host: String, brands: Set<ProbeBrand>) {
        guard let ticket = ledger.targetedTicket(for: host, brands: brands, at: .now) else { return }
        enqueue(.probe(ticket))
    }

    func enqueueDescription(_ location: URL, host: String) {
        guard describedLocations.count < 256, describedLocations.insert(location).inserted else { return }
        enqueue(.describe(location, host: host))
    }

    func enqueueResolution(_ service: BonjourService, clue: BonjourClue) {
        guard resolvedServices.count < 256, resolvedServices.insert(Self.resolutionKey(service)).inserted else {
            return
        }
        enqueue(.resolve(service, clue))
    }

    /// Records a finished probe in the ledger and merges what it found. The refusal of a TV that is
    /// starting up holds no other probe back.
    func finish(_ ticket: ProbeTicket, with report: BrandProber.Report) {
        let starting = noteStartingTVs(ticket, report)
        ledger.finish(ticket, answered: report.respondedBrands.subtracting(starting), at: .now)
        ingest(report, host: ticket.host)
    }

    private static func resolutionKey(_ service: BonjourService) -> String {
        BonjourClassifier.normalizedType(service.type) + "|" + service.name
    }

    private func enqueue(_ job: ScanJob) {
        jobInput.yield(job)
    }

    private func processJobs() async {
        await withTaskGroup(of: Void.self) { group in
            var running = 0
            for await job in jobs {
                if running >= max(configuration.maximumConcurrentJobs, 1) {
                    _ = await group.next()
                    running -= 1
                }
                running += 1
                group.addTask { await self.perform(job) }
            }
            group.cancelAll()
        }
    }

    private func perform(_ job: ScanJob) async {
        switch job {
        case .probe(let ticket):
            let timeout = configuration.targetedProbeTimeout
            let report = await prober.probe(host: ticket.host, brands: ticket.brands, timeout: timeout)
            finish(ticket, with: report)
        case .describe(let location, let host):
            let description = await prober.description(at: location, timeout: configuration.descriptionTimeout)
            ingest(description, host: host)
        case .resolve(let service, let clue):
            let addresses = await resolve(service)
            ingest(clue, addresses: addresses)
        }
        publish()
    }

    /// Resolves `service`, twice more after a pause when it does not resolve: a TV that just
    /// appeared can be slow to answer. A service that never resolves is forgotten, so Bonjour
    /// reporting it again tries again.
    private func resolve(_ service: BonjourService) async -> [String] {
        for attempt in 0..<3 {
            if attempt > 0 {
                await pause(configuration.resolveTimeout)
            }
            let addresses = await dependencies.bonjour.resolve(service, timeout: configuration.resolveTimeout)
            if !addresses.isEmpty {
                return addresses
            }
        }
        resolvedServices.remove(Self.resolutionKey(service))
        return []
    }

    // MARK: - Known devices

    /// Probes each known TV's brand at its last address right away (again after a network change).
    func probeKnownDevices() {
        for device in knownDevices {
            guard let brand = ProbeBrand(device.tvProtocol), IPv4Host(device.host)?.isLocalNetwork == true else {
                continue
            }
            enqueueProbe(device.host, brands: [brand])
        }
    }

    /// Known TVs' addresses, for unicast searches.
    var knownHosts: [String] {
        knownDevices.map(\.host).filter { IPv4Host($0)?.isLocalNetwork == true }
    }
}
