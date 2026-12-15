import Foundation
import RemoteCore

extension ScanSession {
    // MARK: - Bonjour

    func browseBonjour() async {
        for await event in dependencies.bonjour.browse(serviceTypes: BonjourServiceType.all) {
            switch event {
            case .found(let service):
                ingest(service)
            case .permissionDenied:
                access = .denied
                publish()
            }
        }
    }

    // MARK: - SSDP

    /// Opens the UDP channel, then receives answers and searches until cancelled.
    func runSSDP() async {
        guard let channel = try? dependencies.makeDatagramChannel() else { return }
        await withDiscardingTaskGroup { group in
            group.addTask { await self.receive(from: channel) }
            group.addTask { await self.searchPeriodically(on: channel) }
        }
        channel.close()
    }

    private func receive(from channel: any DatagramChannel) async {
        for await datagram in channel.datagrams {
            guard let advertisement = SSDPParser.advertisement(datagram.payload, from: datagram.host) else { continue }
            ingest(advertisement)
        }
    }

    /// Multicast searches while the multicast entitlement works, otherwise unicast searches to the
    /// known TVs and the subnet, on `searchSchedule`. A new network is searched at once, with
    /// multicast tried again; a requested round runs at once. Either starts the schedule over.
    private func searchPeriodically(on channel: any DatagramChannel) async {
        var usesMulticast = dependencies.isMulticastEntitled
        var searchedSubnet = subnetKey
        var round = 0
        while !Task.isCancelled {
            if searchedSubnet != subnetKey {
                searchedSubnet = subnetKey
                usesMulticast = dependencies.isMulticastEntitled
                round = 0
            }
            if isSearchRoundRequested {
                isSearchRoundRequested = false
                round = 0
            }
            let started = ContinuousClock.now
            if access != .granted {
                hasSearchedWithoutAccess = true
            }
            if usesMulticast {
                usesMulticast = await searchMulticast(on: channel)
                if isMulticastActive != usesMulticast {
                    isMulticastActive = usesMulticast
                    publish()
                }
            }
            if !usesMulticast {
                await searchUnicast(on: channel)
            }
            round += 1
            let gap = Self.gap(before: round, in: configuration.searchSchedule, then: searchInterval(usesMulticast))
            await pause(started + gap - ContinuousClock.now) { self.isSearchRoundRequested }
        }
    }

    /// The time between search rounds after the schedule.
    private func searchInterval(_ usesMulticast: Bool) -> Duration {
        usesMulticast ? configuration.multicastSearchInterval : configuration.unicastSearchInterval
    }

    /// Every search target twice (TVs skip searches now and then). False when sending fails: no
    /// multicast entitlement or no route.
    private func searchMulticast(on channel: any DatagramChannel) async -> Bool {
        for round in 0..<2 {
            for target in SSDP.SearchTarget.all {
                let datagram = SSDP.multicastSearch(for: target)
                do {
                    try await channel.send(datagram, to: SSDP.multicastAddress, port: SSDP.port)
                } catch {
                    return false
                }
            }
            if round == 0 {
                try? await Task.sleep(for: .milliseconds(150))
            }
        }
        return true
    }

    /// Every search target to the known TVs and the nearest `maximumSearchHosts` hosts of the
    /// subnet, twice (TVs skip searches now and then, samsung.md §2).
    private func searchUnicast(on channel: any DatagramChannel) async {
        let nearest = subnetHosts.prefix(max(configuration.maximumSearchHosts, 0))
        let hosts = Self.unique(knownHosts + nearest)
        guard !hosts.isEmpty else { return }
        await sendUnicastSearches(on: channel, to: hosts)
        try? await Task.sleep(for: .milliseconds(150))
        await sendUnicastSearches(on: channel, to: hosts)
    }

    /// Sends in bursts of `searchBurstSize` with a short pause between them.
    private func sendUnicastSearches(on channel: any DatagramChannel, to hosts: [String]) async {
        let burstSize = max(configuration.searchBurstSize, 1)
        var sent = 0
        for host in hosts {
            for target in SSDP.SearchTarget.all {
                guard !Task.isCancelled else { return }
                guard let datagram = SSDP.unicastSearch(for: target, host: host) else { continue }
                try? await channel.send(datagram, to: host, port: SSDP.port)
                sent += 1
                if sent.isMultiple(of: burstSize) {
                    try? await Task.sleep(for: .milliseconds(10))
                }
            }
        }
    }

    // MARK: - Subnet sweep

    /// Probes every host of the subnet once the searches had a head start there, then on
    /// `sweepSchedule`, and at once when a sweep is requested, which starts the schedule over, as
    /// does a new network. A sweep never starts sooner after the last one ended than that one took
    /// (the probe load stays calm on a large subnet). With multicast working the sweep runs only
    /// while nothing was found.
    func sweepPeriodically() async {
        let headStart = dependencies.isMulticastEntitled ? configuration.multicastSweepDelay : configuration.sweepDelay
        var sweptSubnet: String?
        var round = 0
        while !Task.isCancelled {
            let subnet = subnetKey
            if subnet != sweptSubnet {
                await pause(headStart) { self.isSweepRequested }
                guard !Task.isCancelled, subnet == subnetKey else { continue }
                sweptSubnet = subnet
                round = 0
            }
            if isSweepRequested {
                isSweepRequested = false
                round = 0
            }
            let started = ContinuousClock.now
            if !isMulticastActive || registry.isEmpty {
                await sweep()
            }
            round += 1
            let gap = Self.gap(before: round, in: configuration.sweepSchedule, then: configuration.resweepInterval)
            let next = Self.nextSweepStart(started: started, ended: ContinuousClock.now, gap: gap)
            await pause(next - ContinuousClock.now) { self.isSweepRequested }
        }
    }

    /// `gap` after the last sweep started, but never sooner after it ended than it took: sweeping
    /// takes at most half the time.
    static func nextSweepStart(
        started: ContinuousClock.Instant,
        ended: ContinuousClock.Instant,
        gap: Duration
    ) -> ContinuousClock.Instant {
        max(started + gap, ended + (ended - started))
    }

    /// The time from the start of round `round` - 1 to the start of round `round` (from 1): the gaps
    /// between the start times of `schedule` (from round 0), then `interval`.
    static func gap(before round: Int, in schedule: [Duration], then interval: Duration) -> Duration {
        guard round > 0 else { return .zero }
        guard round < schedule.count else { return max(interval, .milliseconds(10)) }
        return max(schedule[round] - schedule[round - 1], .zero)
    }

    /// Probes the due brands of every subnet host, `sweepConcurrency` hosts at once, nearest first.
    private func sweep() async {
        let hosts = subnetHosts
        let prober = self.prober
        let timeout = configuration.probeTimeout
        await forEachConcurrently(hosts, maximum: configuration.sweepConcurrency) { host in
            guard let ticket = await self.sweepTicket(for: host) else { return }
            let report = await prober.probe(host: host, brands: ticket.brands, timeout: timeout)
            await self.finishSweepProbe(ticket, with: report)
        }
    }

    /// The sweep's ticket for `host`, when a brand is due there.
    private func sweepTicket(for host: String) -> ProbeTicket? {
        guard let ticket = ledger.sweepTicket(for: host, at: .now) else { return nil }
        if access != .granted {
            hasSweptWithoutAccess = true
        }
        return ticket
    }

    /// Records a sweep probe. A host that answered on one brand's port, but neither turned out to be
    /// a TV nor answered on another brand's port, gets a second, longer look at the silent ones: a
    /// TV can be slow to answer (samsung.md §2). Silent hosts wait for the next sweep.
    private func finishSweepProbe(_ ticket: ProbeTicket, with report: BrandProber.Report) {
        finish(ticket, with: report)
        let silent = ticket.brands.subtracting(report.respondedBrands)
        if report.hostResponded, report.candidates.isEmpty, !silent.isEmpty {
            enqueueProbe(ticket.host, brands: silent)
        }
    }

    // MARK: - Network

    /// Reads the interfaces every `interfaceCheckInterval` and counts the running time. Back from
    /// a suspension (iOS stopped the app in the background), it searches and sweeps at once:
    /// sockets may be gone, and TVs may have come or gone.
    func watchNetwork() async {
        while !Task.isCancelled {
            try? await Task.sleep(for: configuration.interfaceCheckInterval)
            if runningTime.tick(at: .now) {
                isSearchRoundRequested = true
                isSweepRequested = true
            }
            refreshNetwork()
            publish()
        }
    }

    /// Sleeps for `duration`, or less when the task is cancelled, the scanned subnet changes or
    /// `isWoken` turns true.
    func pause(_ duration: Duration, wakingWhen isWoken: () -> Bool = { false }) async {
        let subnet = subnetKey
        let clock = ContinuousClock()
        let deadline = clock.now + duration
        let step = min(configuration.interfaceCheckInterval, .milliseconds(500))
        while !Task.isCancelled, subnet == subnetKey, !isWoken() {
            let remaining = deadline - clock.now
            guard remaining > .zero else { return }
            try? await Task.sleep(for: min(step, remaining))
        }
    }

    /// Reads the interfaces: whether there is a local network, and the subnet to search and sweep.
    /// On a new subnet every host and known TV is probed again.
    func refreshNetwork() {
        let interfaces = dependencies.interfaces.currentInterfaces()
        guard let interface = SubnetPlanner.preferredInterface(among: interfaces) else {
            network = .unavailable
            subnetHosts = []
            subnetKey = nil
            return
        }
        network = .available
        let key = SubnetPlanner.subnetKey(of: interface)
        guard key != subnetKey else { return }
        subnetKey = key
        subnetHosts = SubnetPlanner.sweepHosts(around: interface, limit: configuration.maximumSweepHosts)
        ledger.forget()
        probeKnownDevices()
    }

    private static func unique(_ hosts: [String]) -> [String] {
        var seen: Set<String> = []
        return hosts.filter { seen.insert($0).inserted }
    }
}
