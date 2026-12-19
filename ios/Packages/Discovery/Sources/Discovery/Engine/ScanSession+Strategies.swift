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
                noteRefusedBrowse()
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

    /// Searches on `searchSchedule`: by multicast with the multicast entitlement, and when that
    /// fails, or without it, by unicast to the known TVs and the hosts that answered. Every round
    /// tries multicast first: it fails while iOS's prompt is up. A new network and a requested round
    /// are searched at once and start the schedule over.
    private func searchPeriodically(on channel: any DatagramChannel) async {
        var searchedSubnet = subnetKey
        var round = 0
        while !Task.isCancelled {
            if searchedSubnet != subnetKey {
                searchedSubnet = subnetKey
                round = 0
            }
            if isSearchRoundRequested {
                isSearchRoundRequested = false
                round = 0
            }
            let started = ContinuousClock.now
            var usesMulticast = false
            if dependencies.isMulticastEntitled {
                usesMulticast = await searchMulticast(on: channel)
            }
            if isMulticastActive != usesMulticast {
                isMulticastActive = usesMulticast
                publish()
            }
            if !usesMulticast {
                // A multicast search that went out needs no repetition at the first sign of access.
                if !hasSignOfAccess {
                    hasSearchedWithoutAccess = true
                }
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

    /// Every search target to the known TVs and the hosts that answered anything, twice (TVs skip
    /// searches now and then, samsung.md §2). The rest of the subnet is left to the sweep: a search
    /// for a host that may not exist costs a broadcast as well (#28).
    private func searchUnicast(on channel: any DatagramChannel) async {
        let hosts = answeringHosts.union(knownHosts).sorted()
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

    /// Sweeps the subnet at once, then on `sweepSchedule`. A requested sweep and a new network cut
    /// the running one short and start the schedule over. Sweeps run with or without multicast and
    /// whatever was found already: some TVs answer nothing but a request to their own address
    /// (samsung.md §14.1, #28). A sweep never starts sooner after the last one ended than that one
    /// took (the probe load stays calm on a large subnet).
    func sweepPeriodically() async {
        var sweptSubnet: String?
        var round = 0
        while !Task.isCancelled {
            let subnet = subnetKey
            if subnet != sweptSubnet {
                await pause(configuration.sweepDelay) { self.isSweepRequested }
                guard !Task.isCancelled, subnet == subnetKey else { continue }
                sweptSubnet = subnet
                round = 0
            }
            if isSweepRequested {
                isSweepRequested = false
                round = 0
            }
            let started = ContinuousClock.now
            await sweep()
            guard subnet == subnetKey else { continue }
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

    /// One sweep. It ends early when another sweep is requested or the subnet changes.
    private func sweep() async {
        await withTaskGroup(of: Void.self) { group in
            group.addTask { await self.askHosts() }
            group.addTask { await self.waitForSweepInterruption() }
            _ = await group.next()
            group.cancelAll()
        }
    }

    private func waitForSweepInterruption() async {
        await pause(.seconds(3600)) { self.isSweepRequested }
    }

    /// Asks the hosts in the order of `SweepPlan`, one every `sweepHostInterval`, and
    /// `sweepConcurrency` of them at once at most. Hosts where no brand is due take no time.
    private func askHosts() async {
        var generator = SystemRandomNumberGenerator()
        let hosts = SweepPlan.requests(for: sweepHosts, using: &generator)
        let interval = configuration.sweepHostInterval
        await withTaskGroup(of: Void.self) { group in
            var running = 0
            var asked: [String: ContinuousClock.Instant] = [:]
            var next = ContinuousClock.now
            for host in hosts {
                guard let ticket = ledger.sweepTicket(for: host, at: .now) else { continue }
                if running >= max(configuration.sweepConcurrency, 1) {
                    _ = await group.next()
                    running -= 1
                }
                if let last = asked[host] {
                    next = max(next, last + configuration.sweepRepeatInterval)
                }
                try? await Task.sleep(until: next, clock: .continuous)
                guard !Task.isCancelled else { return }
                let now = ContinuousClock.now
                asked[host] = now
                next = Self.nextRequest(after: next, sentAt: now, interval: interval)
                running += 1
                group.addTask { await self.look(at: ticket) }
            }
        }
    }

    /// When the sweep may ask the next host, after a request that was due at `due` and went out at
    /// `now`. A late timer is made up for, but a longer delay never ends in a burst: two requests are
    /// at least half an interval apart.
    static func nextRequest(
        after due: ContinuousClock.Instant,
        sentAt now: ContinuousClock.Instant,
        interval: Duration
    ) -> ContinuousClock.Instant {
        max(due + interval, now + interval / 2)
    }

    /// Asks a host for every due brand at once: iOS asks the network for its address once, however
    /// many connections wait for the answer. Each brand's answer counts as soon as it is there, so a
    /// TV is listed while its other ports are still silent.
    private func look(at ticket: ProbeTicket) async {
        let prober = self.prober
        let connectTimeout = configuration.sweepConnectTimeout
        let timeout = configuration.targetedProbeTimeout
        let report: BrandProber.Report = await withTaskGroup(of: BrandProber.Report.self) { group in
            for brand in ticket.brands {
                group.addTask {
                    await prober.look(for: brand, at: ticket.host, connectTimeout: connectTimeout, timeout: timeout)
                }
            }
            var merged = BrandProber.Report()
            for await answer in group {
                if answer.hostResponded {
                    finish(ticket, with: answer)
                }
                merged.merge(answer)
            }
            return merged
        }
        if report.hostResponded {
            lookAgain(at: ticket, after: report)
        } else if report.connections == [.failed], !hasSignOfAccess {
            // No connection got out, maybe because of iOS's prompt: the first sign of access sweeps
            // again (`noteSignOfAccess`). Silence needs no new sweep: this one asks everybody again.
            hasSweptWithoutAccess = true
        }
    }

    /// A host that answered on one brand's port, but neither turned out to be a TV nor answered on
    /// another brand's port, gets a second, longer look at the silent ones. Silent hosts wait for
    /// their next turn.
    private func lookAgain(at ticket: ProbeTicket, after report: BrandProber.Report) {
        let silent = ticket.brands.subtracting(report.respondedBrands)
        if report.candidates.isEmpty, !silent.isEmpty {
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
                isListenerStale = true
                announcedTVs.startOver(at: .now)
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

    /// Changes when the scanned subnet changes; nil while there is no network.
    var subnetKey: String? {
        scannedInterface.map { SubnetPlanner.subnetKey(of: $0) }
    }

    /// Reads the interfaces: whether there is a local network, and the subnet to search and sweep.
    /// On a new subnet every host and known TV is probed again.
    func refreshNetwork() {
        let interfaces = dependencies.interfaces.currentInterfaces()
        guard let interface = SubnetPlanner.preferredInterface(among: interfaces) else {
            network = .unavailable
            subnetHosts = []
            sweepHosts = []
            leaveNetwork()
            return
        }
        network = .available
        guard interface != scannedInterface else { return }
        leaveNetwork()
        scannedInterface = interface
        subnetHosts = SubnetPlanner.sweepHosts(around: interface, limit: configuration.maximumSweepHosts)
        sweepHosts = SweepPlan.likelyFirst(subnetHosts, around: interface.address)
        ledger.forget()
        probeKnownDevices()
    }

    /// Forgets the hosts of the network that was scanned so far.
    private func leaveNetwork() {
        scannedInterface = nil
        answeringHosts = []
        announcedTVs = AnnouncedTVs(lifetime: configuration.announcementLifetime)
        startingTVs = [:]
        isListenerStale = true
    }
}
