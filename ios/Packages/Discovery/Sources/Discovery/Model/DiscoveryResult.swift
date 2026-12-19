import Foundation
import RemoteCore

/// How a TV was found. A TV found several ways lists each of them.
public enum DiscoverySource: Hashable, Sendable, CaseIterable {
    case bonjour
    case ssdp
    case unicastProbe
    case manualEntry
    /// It matched one of the known devices passed to the scan.
    case knownDevice
}

/// Whether the app can control a TV that answered.
public enum TVSupport: Hashable, Sendable {
    case supported
    /// The TV answered but cannot be controlled (for example a 2015 Samsung set).
    case unsupported(UnsupportedReason)
    /// The TV can be controlled after the user changes a setting on it.
    case needsSettingChange(SettingChange)
}

public enum UnsupportedReason: Hashable, Sendable {
    /// A 2014-2015 Samsung set (or another H or J series model) that only pairs through encrypted
    /// PIN pairing.
    case encryptedPairing
}

public enum SettingChange: Hashable, Sendable {
    /// Roku: Settings > System > Advanced system settings > Control by mobile apps is Disabled.
    case rokuMobileControl
}

/// One TV found by a scan or at a typed address.
public struct DiscoveryResult: Identifiable, Hashable, Sendable {
    /// The TV with a first capability guess. `name` is empty when the TV reported none; a known
    /// device keeps its id, custom name, room and capabilities.
    public var device: TVDevice
    public var sources: Set<DiscoverySource>
    public var support: TVSupport
    /// True when `device` is one of the known devices passed to the scan, matched by MAC address,
    /// hardware id or address.
    public var isKnown: Bool

    public var id: DeviceID { device.id }

    public init(device: TVDevice, sources: Set<DiscoverySource>, support: TVSupport, isKnown: Bool) {
        self.device = device
        self.sources = sources
        self.support = support
        self.isKnown = isKnown
    }
}

/// A TV that is on and announces itself on the network, but answers nothing that the app sends to it
/// (#28). Some TVs stop receiving what is sent to everyone on the network, so no device can look up
/// their hardware address. A restart of the TV cures that.
public struct UnreachableTV: Identifiable, Hashable, Sendable {
    /// The TV's hardware id, as in `TVDevice.hardwareIDs`.
    public var id: String
    public var tvProtocol: TVProtocol
    public var host: String
    /// The known device passed to the scan that this TV is. Nil for a TV that was never saved: its
    /// announcement tells no name.
    public var knownDevice: TVDevice?

    public init(id: String, tvProtocol: TVProtocol, host: String, knownDevice: TVDevice? = nil) {
        self.id = id
        self.tvProtocol = tvProtocol
        self.host = host
        self.knownDevice = knownDevice
    }
}

/// The state of a running scan. Each snapshot replaces the previous one.
public struct DiscoverySnapshot: Hashable, Sendable {
    /// Whether iOS lets the app's connections out to the local network. iOS has no API to ask, so a
    /// scan infers it (`AccessTracker`).
    public enum Access: Hashable, Sendable {
        /// Not known yet. After `denied`: connections get out again, and nothing has answered yet.
        case undetermined
        /// A host on the device's own subnet answered, which settles it for this scan. A Bonjour
        /// service alone does not count: iOS can let Bonjour in and still block the app's connections.
        case granted
        /// iOS refuses the app's Bonjour browse or blocks its connections, as it also does while its
        /// prompt is up. The scan goes on, and notices when connections get out again.
        case denied
    }

    public enum NetworkStatus: Hashable, Sendable {
        case unknown
        /// A Wi-Fi or Ethernet interface with a private IPv4 address is up.
        case available
        case unavailable
    }

    /// Every TV found so far (supported or not), in the order they were first found.
    public var results: [DiscoveryResult]
    /// The TVs that are on, but have not answered for a while. A TV leaves this list as soon as it
    /// answers, or when it stops announcing itself. Empty while `access` is `denied`: no TV can answer then.
    public var unreachableTVs: [UnreachableTV]
    public var access: Access
    public var network: NetworkStatus
    /// True while multicast SSDP works (the multicast entitlement is present and sending succeeds).
    public var isMulticastActive: Bool
    /// True during the active search: the first `DiscoveryService.Configuration.searchDuration` of
    /// running time (5 minutes by default). Scanning goes on at a slower pace afterwards.
    public var isSearching: Bool

    public init(
        results: [DiscoveryResult] = [],
        unreachableTVs: [UnreachableTV] = [],
        access: Access = .undetermined,
        network: NetworkStatus = .unknown,
        isMulticastActive: Bool = false,
        isSearching: Bool = true
    ) {
        self.results = results
        self.unreachableTVs = unreachableTVs
        self.access = access
        self.network = network
        self.isMulticastActive = isMulticastActive
        self.isSearching = isSearching
    }

    /// The TVs the app can control, in the order they were first found.
    public var devices: [TVDevice] {
        results.filter { $0.support == .supported }.map(\.device)
    }
}

/// What answered at an address the user typed.
public enum IdentificationResult: Hashable, Sendable {
    case found(DiscoveryResult)
    /// Something answered, but it is not a TV this package recognizes.
    case unrecognizedDevice
    case noResponse
}
