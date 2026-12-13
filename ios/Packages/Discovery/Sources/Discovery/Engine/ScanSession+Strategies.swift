import Foundation
import RemoteCore

/// A host of the subnet sweep and the brands still due there.
private struct SweepItem: Sendable {
    let host: String
    let brands: Set<ProbeBrand>
}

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
    /// known TVs and the subnet. A new network is searched at once, with multicast tried again.
    private func searchPeriodically(on channel: any DatagramChannel) async {
        var usesMulticast = dependencies.isMulticastEntitled
        var searchedSubnet = subnetKey
        while !Task.isCancelled {
            if searchedSubnet != subnetKey {
                searchedSubnet = subnetKey
                usesMulticast = dependencies.isMulticastEntitled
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
            await pause(usesMulticast ? configuration.multicastSearchInterval : configuration.unicastSearchInterval)
        }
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

    /// Every search target to the known TVs and every host of the subnet, then once more to the
    /// known TVs (TVs skip searches now and then).
    private func searchUnicast(on channel: any DatagramChannel) async {
        let known = knownHosts
        await sendUnicastSearches(on: channel, to: Self.unique(known + subnetHosts))
        guard !known.isEmpty else { return }
        try? await Task.sleep(for: .milliseconds(150))
        await sendUnicastSearches(on: channel, to: known)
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

    /// Probes every host of the subnet after the searches had a head start, then again every
    /// `resweepInterval` and at once on a new network. With multicast working the sweep runs only
    /// while nothing was found.
    func sweepPeriodically() async {
        let delay = dependencies.isMulticastEntitled ? configuration.multicastSweepDelay : configuration.sweepDelay
        while !Task.isCancelled {
            let subnet = subnetKey
            await pause(delay)
            guard !Task.isCancelled, subnet == subnetKey else { continue }
            if !isMulticastActive || registry.isEmpty {
                await sweep()
            }
            await pause(configuration.resweepInterval)
        }
    }

    private func sweep() async {
        var items: [SweepItem] = []
        for host in subnetHosts {
            let brands = takeDueBrands(ProbeBrand.everyBrand, on: host)
            if !brands.isEmpty {
                items.append(SweepItem(host: host, brands: brands))
            }
        }
        guard !items.isEmpty else { return }
        sweepsRunning += 1
        publish()
        let prober = self.prober
        let timeout = configuration.probeTimeout
        await forEachConcurrently(items, maximum: configuration.sweepConcurrency) { item in
            let report = await prober.probe(host: item.host, brands: item.brands, timeout: timeout, thorough: false)
            await self.ingest(report)
        }
        sweepsRunning -= 1
        publish()
    }

    // MARK: - Network

    func watchNetwork() async {
        while !Task.isCancelled {
            try? await Task.sleep(for: configuration.interfaceCheckInterval)
            refreshNetwork()
            publish()
        }
    }

    /// Sleeps for `duration`, or less when the task is cancelled or the scanned subnet changes.
    func pause(_ duration: Duration) async {
        let subnet = subnetKey
        let clock = ContinuousClock()
        let deadline = clock.now + duration
        let step = min(configuration.interfaceCheckInterval, .milliseconds(500))
        while !Task.isCancelled, subnet == subnetKey {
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
        forgetProbes()
        probeKnownDevices()
    }

    private static func unique(_ hosts: [String]) -> [String] {
        var seen: Set<String> = []
        return hosts.filter { seen.insert($0).inserted }
    }
}
