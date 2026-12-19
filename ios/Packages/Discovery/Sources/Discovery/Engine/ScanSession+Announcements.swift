import Foundation
import RemoteCore

/// The TVs that announce themselves, and those that are starting up (issue #28). Both are there, so they
/// are asked again and again until they answer. Nobody can look up the hardware address of a TV that
/// stopped receiving what is sent to everyone, but the moment it sends anything that tells it, a
/// connection that is waiting for it gets through.
extension ScanSession {
    // MARK: - Listening

    /// Hears the announcements on the scanned network as long as the scan runs. Without the multicast
    /// entitlement, or while the socket does not open, the scan goes on without them.
    func listenForAnnouncements() async {
        guard dependencies.isMulticastEntitled else { return }
        while !Task.isCancelled {
            isListenerStale = false
            if let interface = scannedInterface, let channel = try? dependencies.makeAnnouncementChannel(interface) {
                await hearAnnouncements(on: channel, of: interface)
            }
            await pause(configuration.interfaceCheckInterval) { self.isListenerStale }
        }
    }

    /// Until `channel` closes or a new one is needed.
    private func hearAnnouncements(on channel: any DatagramChannel, of interface: NetworkInterface) async {
        await withTaskGroup(of: Void.self) { group in
            group.addTask { await self.receiveAnnouncements(from: channel, on: interface) }
            group.addTask { await self.waitForStaleListener() }
            _ = await group.next()
            group.cancelAll()
        }
        channel.close()
    }

    private func waitForStaleListener() async {
        await pause(.seconds(3600)) { self.isListenerStale }
    }

    private func receiveAnnouncements(from channel: any DatagramChannel, on interface: NetworkInterface) async {
        // Once the listener is stale, what still waits came from the last network.
        for await datagram in channel.datagrams where !isListenerStale {
            guard let announcement = SamsungAnnouncement(datagram, on: interface) else { continue }
            ingest(announcement)
        }
    }

    /// An announcement is a hint like any other, and it comes again every 2 s: a TV that is not listed yet
    /// is asked each time, one attempt after the other (`ProbeLedger`). A device that invents TVs does not
    /// get more addresses asked than `announcedTVs` remembers.
    private func ingest(_ announcement: SamsungAnnouncement) {
        announcedTVs.hear(announcement, at: .now)
        if !announcement.isGoodbye, isAnnouncedTVMissing(at: announcement.host) {
            enqueueProbe(announcement.host, brands: [.samsung])
        }
        publish()
    }

    /// Whether a TV announced itself at `host` that is not listed yet.
    private func isAnnouncedTVMissing(at host: String) -> Bool {
        announcedTVs.hosts.contains(host) && !registry.hasEntry(of: .samsungTizen, at: host)
    }

    // MARK: - Unreachable TVs

    /// The TVs that have announced themselves for `unreachableAfter`, but never answered: not even with a
    /// refused connection. None while iOS blocks the app: then nothing can answer.
    var unreachableTVs: [UnreachableTV] {
        guard access != .denied else { return [] }
        return announcedTVs.present(for: configuration.unreachableAfter, at: .now).compactMap { tv in
            guard !answeringHosts.contains(tv.host), !isListed(tv) else { return nil }
            return UnreachableTV(
                id: HardwareID.uuid(tv.uuid),
                tvProtocol: .samsungTizen,
                host: tv.host,
                knownDevice: knownDevices.first { $0.isAnnounced(as: tv.uuid, at: tv.host) }
            )
        }
    }

    /// Whether the scan found `tv`, at this address or at an earlier one.
    private func isListed(_ tv: AnnouncedTVs.Announcer) -> Bool {
        registry.hasEntry(of: .samsungTizen, at: tv.host)
            || registry.entries.contains { $0.device.hardwareIDs.contains(HardwareID.uuid(tv.uuid)) }
    }

    // MARK: - Starting up

    /// Asks the TVs that are starting up every `startupRetryInterval`.
    func askStartingTVs() async {
        while !Task.isCancelled {
            await pause(configuration.startupRetryInterval)
            for (host, brands) in startingTVs {
                enqueueProbe(host, brands: brands)
            }
        }
    }

    /// Takes in what became of the TVs that the scan misses at the host of `ticket`. Returns the brands of
    /// those that refused the connection: such a TV is starting up (samsung.md §14.1).
    func noteStartingTVs(_ ticket: ProbeTicket, _ report: BrandProber.Report) -> Set<ProbeBrand> {
        // A probe of the last network says nothing about this one.
        guard ticket.generation == ledger.generation else { return [] }
        let refusing = report.refusedBrands.intersection(missingBrands(at: ticket.host))
        // The sweep reports the brands one by one, and only those that answered.
        let settled = ticket.isTargeted ? ticket.brands : report.respondedBrands
        let starting = startingTVs[ticket.host, default: []].subtracting(settled).union(refusing)
        startingTVs[ticket.host] = starting.isEmpty ? nil : starting
        return refusing
    }

    /// The brands of the TVs that should be at `host`, but are not listed yet: the known ones, and one that
    /// announced itself there.
    private func missingBrands(at host: String) -> Set<ProbeBrand> {
        let listed = Set(registry.entries.map(\.device.id))
        let missing = knownDevices.filter { $0.host == host && !listed.contains($0.id) }
        var brands = Set(missing.compactMap { ProbeBrand($0.tvProtocol) })
        if isAnnouncedTVMissing(at: host) {
            brands.insert(.samsung)
        }
        return brands
    }
}
