import Foundation
import RemoteCore

/// A TV that is on and announces itself on the network, but answers nothing (#28): it stopped
/// receiving what is sent to everyone on the network, so no device can connect to it until it
/// restarts. The discovery screen says so and never offers it for pairing.
public struct UnresponsiveTV: Identifiable, Hashable, Sendable {
    /// The TV's hardware id, as in `TVDevice.hardwareIDs`.
    public let id: String
    public let tvProtocol: TVProtocol
    /// The address it announces itself from.
    public let host: String
    /// The saved TV it is. Nil for a TV that was never saved: its announcement tells no name.
    public let knownDevice: TVDevice?

    public init(id: String, tvProtocol: TVProtocol, host: String, knownDevice: TVDevice? = nil) {
        self.id = id
        self.tvProtocol = tvProtocol
        self.host = host
        self.knownDevice = knownDevice
    }

    /// The name of a saved TV: the user's own, else the TV's.
    public var savedName: String? {
        DiscoveredTV.cleaned(knownDevice?.displayName)
    }

    /// The maker, as the list names it for the TVs it found.
    public var brand: String? {
        knownDevice.flatMap { DiscoveredTV.brand(for: $0) } ?? TVBrandName.names(for: tvProtocol).first
    }

    /// What the list calls it; never empty.
    public var name: String { savedName ?? brand ?? host }

    /// The TV for the troubleshooting center, whose checks connect to it: the saved TV, or one made
    /// from the announcement.
    public var device: TVDevice {
        var device = knownDevice ?? TVDevice(id: DeviceID(rawValue: id), tvProtocol: tvProtocol, name: "", host: host)
        device.host = host
        device.hardwareIDs.insert(id)
        return device
    }

    func isSameTV(as other: TVDevice) -> Bool {
        DiscoveryMerge.isSameTV(device, other)
    }
}

/// The TVs the user should restart. A TV does not announce itself while it restarts, which takes up
/// to two minutes, so one that fell silent stays in the list: until it answers, the user searches
/// again, or `DiscoveryTimings.restartGrace` has passed.
struct UnresponsiveTVList: Hashable, Sendable {
    /// In the order they were first reported.
    private(set) var tvs: [UnresponsiveTV] = []
    /// Those that do not announce themselves now.
    private(set) var silentIDs: Set<UnresponsiveTV.ID> = []

    /// Takes over what discovery reports now. Whatever is missing from `reported` fell silent; an
    /// empty report therefore also stands for a scan that stopped.
    mutating func report(_ reported: [UnresponsiveTV]) {
        for tv in reported {
            if let index = tvs.firstIndex(where: { $0.id == tv.id }) {
                tvs[index] = tv
            } else {
                tvs.append(tv)
            }
        }
        silentIDs = Set(tvs.map(\.id)).subtracting(reported.map(\.id))
    }

    /// Forgets a TV, unless it announces itself again.
    mutating func forgetSilent(_ id: UnresponsiveTV.ID) {
        guard silentIDs.contains(id) else { return }
        removeAll { $0.id == id }
    }

    mutating func removeAll(where shouldRemove: (UnresponsiveTV) -> Bool) {
        tvs.removeAll(where: shouldRemove)
        silentIDs.formIntersection(tvs.map(\.id))
    }
}
