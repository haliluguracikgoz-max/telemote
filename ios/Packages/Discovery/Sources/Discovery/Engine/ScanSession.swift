import Foundation
import RemoteCore

/// Work a scan does off the strategy loops, at most `maximumConcurrentJobs` at once.
enum ScanJob: Sendable {
    case probe(host: String, brands: Set<ProbeBrand>, thorough: Bool)
    case describe(URL, host: String)
    case resolve(BonjourService, BonjourClue)
}

/// One running scan. It owns the merged results and every strategy's state, and lives as long as
/// the consumer of `DiscoveryService.discover(knownDevices:)` iterates.
actor ScanSession {
    private struct ProbeKey: Hashable {
        let host: String
        let brand: ProbeBrand
    }

    let dependencies: DiscoveryService.Dependencies
    let configuration: DiscoveryService.Configuration
    let prober: BrandProber
    let knownDevices: [TVDevice]
    private let output: AsyncStream<DiscoverySnapshot>.Continuation
    private let jobs: AsyncStream<ScanJob>
    private let jobInput: AsyncStream<ScanJob>.Continuation
    private let startedAt = ContinuousClock.now

    var registry: DeviceRegistry
    var access = DiscoverySnapshot.Access.undetermined
    var network = DiscoverySnapshot.NetworkStatus.unknown
    var isMulticastActive = false
    /// The hosts of the scanned subnet, nearest first.
    var subnetHosts: [String] = []
    var subnetKey: String?
    var sweepsRunning = 0
    private var activeJobs = 0
    private var probeHistory: [ProbeKey: ContinuousClock.Instant] = [:]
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
        self.prober = BrandProber(dependencies: dependencies)
        self.knownDevices = knownDevices
        self.output = output
        let (stream, input) = AsyncStream.makeStream(of: ScanJob.self)
        jobs = stream
        jobInput = input
        registry = DeviceRegistry(knownDevices: knownDevices)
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

    var isSearching: Bool {
        activeJobs > 0 || sweepsRunning > 0 || ContinuousClock.now - startedAt < configuration.initialSearchDuration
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
    func noteLocalAnswer() {
        access = .granted
    }

    // MARK: - Jobs

    /// Queues a probe of `brands` on `host`, skipping brands probed there within `reprobeInterval`.
    func enqueueProbe(_ host: String, brands: Set<ProbeBrand>, thorough: Bool) {
        let due = takeDueBrands(brands, on: host)
        guard !due.isEmpty else { return }
        enqueue(.probe(host: host, brands: due, thorough: thorough))
    }

    func enqueueDescription(_ location: URL, host: String) {
        guard describedLocations.count < 256, describedLocations.insert(location).inserted else { return }
        enqueue(.describe(location, host: host))
    }

    func enqueueResolution(_ service: BonjourService, clue: BonjourClue) {
        let key = BonjourClassifier.normalizedType(service.type) + "|" + service.name
        guard resolvedServices.count < 256, resolvedServices.insert(key).inserted else { return }
        enqueue(.resolve(service, clue))
    }

    /// Forgets when each host was probed, so the hosts of a new network are probed at once.
    func forgetProbes() {
        probeHistory.removeAll()
    }

    /// Marks the brands of `brands` that are due on `host` as probed now and returns them.
    func takeDueBrands(_ brands: Set<ProbeBrand>, on host: String) -> Set<ProbeBrand> {
        let now = ContinuousClock.now
        let due = brands.filter { brand in
            guard let last = probeHistory[ProbeKey(host: host, brand: brand)] else { return true }
            return now - last >= configuration.reprobeInterval
        }
        for brand in due {
            probeHistory[ProbeKey(host: host, brand: brand)] = now
        }
        return due
    }

    private func enqueue(_ job: ScanJob) {
        activeJobs += 1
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
        case .probe(let host, let brands, let thorough):
            let timeout = thorough ? configuration.targetedProbeTimeout : configuration.probeTimeout
            let report = await prober.probe(host: host, brands: brands, timeout: timeout, thorough: thorough)
            ingest(report)
        case .describe(let location, let host):
            let description = await prober.description(at: location, timeout: configuration.descriptionTimeout)
            ingest(description, host: host)
        case .resolve(let service, let clue):
            let addresses = await dependencies.bonjour.resolve(service, timeout: configuration.resolveTimeout)
            ingest(clue, addresses: addresses)
        }
        activeJobs -= 1
        publish()
    }

    // MARK: - Known devices

    /// Probes each known TV's brand at its last address right away (again after a network change).
    func probeKnownDevices() {
        for device in knownDevices {
            guard let brand = ProbeBrand(device.tvProtocol), IPv4Host(device.host)?.isLocalNetwork == true else {
                continue
            }
            enqueueProbe(device.host, brands: [brand], thorough: true)
        }
    }

    /// Known TVs' addresses, for unicast searches.
    var knownHosts: [String] {
        knownDevices.map(\.host).filter { IPv4Host($0)?.isLocalNetwork == true }
    }
}
