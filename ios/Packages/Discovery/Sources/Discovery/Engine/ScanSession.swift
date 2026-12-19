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
    private let jobs: AsyncStream<ScanJob>
    private let jobInput: AsyncStream<ScanJob>.Continuation

    var registry: DeviceRegistry
    var ledger: ProbeLedger
    var runningTime: RunningTime
    var access = DiscoverySnapshot.Access.undetermined
    var network = DiscoverySnapshot.NetworkStatus.unknown
    var isMulticastActive = false
    /// The hosts of the scanned subnet, nearest first.
    var subnetHosts: [String] = []
    var subnetKey: String?
    /// Set to run a search round, or a sweep, now instead of after the current pause.
    var isSearchRoundRequested = false
    var isSweepRequested = false
    /// A search round ran, or a sweep's probe got no answer, while local network access was not
    /// known to be granted.
    var hasSearchedWithoutAccess = false
    var hasSweptWithoutAccess = false
    private var describedLocations: Set<URL> = []
    private var resolvedServices: Set<String> = []
    private var lastSnapshot: DiscoverySnapshot?

    init(
        dependencies: DiscoveryService.Dependencies,
        configuration: DiscoveryService.Configuration,
        knownDevices: [TVDevice],
        output: AsyncStream<DiscoverySnapshot>.Continuation
    ) {
        self.dependencies = dependencies
        self.configuration = configuration
        self.prober = BrandProber(dependencies: dependencies, ports: configuration.ports)
        self.knownDevices = knownDevices
        self.output = output
        let (stream, input) = AsyncStream.makeStream(of: ScanJob.self)
        jobs = stream
        jobInput = input
        registry = DeviceRegistry(knownDevices: knownDevices)
        ledger = ProbeLedger(reprobeInterval: configuration.reprobeInterval)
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
            group.addTask { await self.browseBonjour() }
            group.addTask { await self.runSSDP() }
            group.addTask { await self.sweepPeriodically() }
            group.addTask { await self.watchNetwork() }
        }
        jobInput.finish()
        output.finish()
    }

    // MARK: - Snapshots

    /// True during the first `searchDuration` of running time.
    var isSearching: Bool {
        runningTime.elapsed(at: .now) < configuration.searchDuration
    }

    /// Sends a snapshot when anything changed.
    func publish() {
        let snapshot = DiscoverySnapshot(
            results: registry.results,
            access: access,
            network: network,
            isMulticastActive: isMulticastActive,
            isSearching: isSearching
        )
        guard snapshot != lastSnapshot else { return }
        lastSnapshot = snapshot
        output.yield(snapshot)
    }

    /// Anything that answered from the local network proves iOS allows local network access.
    ///
    /// While iOS asks the user for that access, every local packet fails. So the first answer after
    /// a search round or a sweep that ran without it starts them again at once (issue #28), except
    /// a search round when the answer came from one (`fromSearch`): that round got through.
    func noteLocalAnswer(fromSearch: Bool = false) {
        guard access != .granted else { return }
        access = .granted
        if hasSearchedWithoutAccess, !fromSearch {
            isSearchRoundRequested = true
        }
        if hasSweptWithoutAccess {
            isSweepRequested = true
        }
        hasSearchedWithoutAccess = false
        hasSweptWithoutAccess = false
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

    /// Records a finished probe in the ledger and merges what it found.
    func finish(_ ticket: ProbeTicket, with report: BrandProber.Report) {
        ledger.finish(ticket, answered: report.respondedBrands, at: .now)
        ingest(report)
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
