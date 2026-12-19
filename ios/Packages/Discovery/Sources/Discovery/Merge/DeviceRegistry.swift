import Foundation
import RemoteCore

/// Merges what the strategies find into one entry per TV and protocol.
///
/// A finding joins an entry of the same protocol that shares a hardware id (UUID, serial, MAC) or
/// has the same MAC address or, when not both MAC addresses are known, the same address; two
/// different MAC addresses without a shared hardware id never merge.
/// Hints (names, models, ids learned before the brand is known) are kept per address and applied
/// to every entry there. Entries keep their id and their place for the whole scan; a known device
/// gives its id, custom name, room and capabilities to the entry that matches it.
struct DeviceRegistry: Sendable {
    struct Entry: Hashable, Sendable {
        var device: TVDevice
        var nameRank: RankedName.Rank?
        var sources: Set<DiscoverySource>
        var support: TVSupport
        var isKnown: Bool
    }

    private(set) var entries: [Entry] = []
    private var hints: [String: HostHint] = [:]
    private let knownDevices: [TVDevice]

    init(knownDevices: [TVDevice]) {
        self.knownDevices = knownDevices
    }

    var results: [DiscoveryResult] {
        entries.map {
            DiscoveryResult(device: $0.device, sources: $0.sources, support: $0.support, isKnown: $0.isKnown)
        }
    }

    func hasEntry(of tvProtocol: TVProtocol, at host: String) -> Bool {
        entries.contains { $0.device.tvProtocol == tvProtocol && $0.device.host == host }
    }

    mutating func add(_ candidate: DeviceCandidate, at date: Date) {
        if let index = entries.firstIndex(where: { Self.isSameTV($0.device, candidate) }) {
            merge(candidate, into: index, at: date)
        } else {
            insert(candidate, at: date)
        }
    }

    mutating func addHint(_ hint: HostHint, for host: String) {
        var merged = hints[host] ?? HostHint()
        if let name = hint.name, merged.name.map({ $0.rank < name.rank }) ?? true {
            merged.name = name
        }
        merged.manufacturer = merged.manufacturer ?? hint.manufacturer
        merged.model = merged.model ?? hint.model
        merged.hardwareIDs.formUnion(hint.hardwareIDs)
        hints[host] = merged
        for index in entries.indices where entries[index].device.host == host {
            Self.apply(merged, to: &entries[index])
        }
    }

    /// Same protocol, and a shared hardware id, the same MAC address or (when not both MAC
    /// addresses are known) the same host.
    static func isSameTV(_ device: TVDevice, _ candidate: DeviceCandidate) -> Bool {
        guard device.tvProtocol == candidate.tvProtocol else { return false }
        if !device.hardwareIDs.isDisjoint(with: candidate.hardwareIDs) {
            return true
        }
        if let left = device.macAddress, let right = candidate.macAddress {
            return left == right
        }
        return device.host == candidate.host
    }

    private mutating func insert(_ candidate: DeviceCandidate, at date: Date) {
        let known = knownDevices.first { Self.isSameTV($0, candidate) }
        let device = TVDevice(
            id: known?.id ?? .random(),
            tvProtocol: candidate.tvProtocol,
            manufacturer: candidate.manufacturer,
            model: candidate.model,
            name: "",
            customName: known?.customName,
            host: candidate.host,
            port: candidate.port,
            macAddress: candidate.macAddress ?? known?.macAddress,
            room: known?.room ?? candidate.room,
            capabilities: known.map { $0.capabilities.isEmpty ? candidate.capabilities : $0.capabilities }
                ?? candidate.capabilities,
            lastSeen: date,
            hardwareIDs: candidate.hardwareIDs.union(known?.hardwareIDs ?? [])
        )
        var entry = Entry(
            device: device,
            nameRank: nil,
            sources: [candidate.source],
            support: candidate.support ?? .supported,
            isKnown: known != nil
        )
        if let known {
            entry.sources.insert(.knownDevice)
            Self.apply(RankedName(known.name, rank: .stored), to: &entry)
        }
        Self.apply(candidate.name, to: &entry)
        if let hint = hints[candidate.host] {
            Self.apply(hint, to: &entry)
        }
        entries.append(entry)
    }

    private mutating func merge(_ candidate: DeviceCandidate, into index: Int, at date: Date) {
        var entry = entries[index]
        if entry.device.host != candidate.host {
            entry.device.host = candidate.host
            if let hint = hints[candidate.host] {
                Self.apply(hint, to: &entry)
            }
        }
        entry.device.port = candidate.port ?? entry.device.port
        entry.device.macAddress = entry.device.macAddress ?? candidate.macAddress
        entry.device.manufacturer = entry.device.manufacturer ?? candidate.manufacturer
        entry.device.model = entry.device.model ?? candidate.model
        entry.device.room = entry.device.room ?? candidate.room
        entry.device.hardwareIDs.formUnion(candidate.hardwareIDs)
        if !entry.isKnown {
            entry.device.capabilities.formUnion(candidate.capabilities)
        }
        if let support = candidate.support {
            entry.support = support
        }
        entry.sources.insert(candidate.source)
        entry.device.lastSeen = date
        Self.apply(candidate.name, to: &entry)
        entries[index] = entry
    }

    private static func apply(_ name: RankedName?, to entry: inout Entry) {
        guard let name else { return }
        if let rank = entry.nameRank, rank >= name.rank {
            return
        }
        entry.device.name = name.text
        entry.nameRank = name.rank
    }

    private static func apply(_ hint: HostHint, to entry: inout Entry) {
        apply(hint.name, to: &entry)
        entry.device.manufacturer = entry.device.manufacturer ?? hint.manufacturer
        entry.device.model = entry.device.model ?? hint.model
        entry.device.hardwareIDs.formUnion(hint.hardwareIDs)
    }
}
