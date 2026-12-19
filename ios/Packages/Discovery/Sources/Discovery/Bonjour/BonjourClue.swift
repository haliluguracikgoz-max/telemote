import Foundation
import RemoteCore

/// The brand endpoints a unicast probe can try on a host, in the order the sweep tries them: a
/// Samsung set may answer no search and no mDNS question at all (samsung.md §14.1).
enum ProbeBrand: Hashable, Sendable, CaseIterable {
    case samsung
    case lg
    case roku
    case androidTV

    static let everyBrand = Set(allCases)

    /// The waves of the sweep's quick pass. Each one tries its first brand on every host that is
    /// still silent, and the others only on hosts that answer there.
    static let sweepWaves: [[ProbeBrand]] = allCases.indices.map { Array(allCases[$0...] + allCases[..<$0]) }

    init?(_ tvProtocol: TVProtocol) {
        switch tvProtocol {
        case .samsungTizen:
            self = .samsung
        case .lgWebOS:
            self = .lg
        case .rokuECP:
            self = .roku
        case .androidTVRemote:
            self = .androidTV
        case .fireTV, .vizioSmartCast, .sonyBravia, .philipsJointSpace, .dlna, .demo:
            return nil
        }
    }

    /// The brands a manufacturer name points at; every brand when it is unknown.
    static func brands(forManufacturer manufacturer: String?) -> Set<ProbeBrand> {
        let name = manufacturer?.lowercased() ?? ""
        if name.hasPrefix("samsung") {
            return [.samsung]
        }
        if name.hasPrefix("lg") {
            return [.lg]
        }
        if name.hasPrefix("roku") {
            return [.roku]
        }
        return everyBrand
    }
}

/// Names, models and ids a strategy learned about a host before (or without) knowing its brand.
struct HostHint: Hashable, Sendable {
    var name: RankedName?
    var manufacturer: String?
    var model: String?
    var hardwareIDs: Set<String> = []
}

/// A device name and how much to trust it: a higher rank replaces a lower one.
struct RankedName: Hashable, Sendable {
    enum Rank: Int, Comparable, Sendable {
        /// From a saved device: replaced by anything discovery finds.
        case stored
        /// A model name standing in for a name.
        case model
        /// Announced on the network (UPnP friendlyName, Bonjour instance name).
        case announced
        /// From the TV's own API (Samsung device info, Roku device-info).
        case deviceAPI

        static func < (lhs: Rank, rhs: Rank) -> Bool {
            lhs.rawValue < rhs.rawValue
        }
    }

    var text: String
    var rank: Rank

    init?(_ text: String?, rank: Rank) {
        guard let cleaned = DisplayText.clean(text) else { return nil }
        self.text = cleaned
        self.rank = rank
    }
}

/// What a Bonjour service says about the device behind it.
enum BonjourClue: Hashable, Sendable {
    /// An Android TV remote service: the protocol is known.
    case androidTV(name: RankedName?, bluetoothMAC: MACAddress?)
    /// A Samsung multiscreen service. `infoHost` is the private IPv4 host of the TXT `se` URL.
    case samsung(deviceUUID: String?, infoHost: String?)
    /// An AirPlay or Google Cast receiver that may be a TV: probe `brands` at its address.
    case receiver(brands: Set<ProbeBrand>, hint: HostHint)
}

enum BonjourClassifier {
    static func clue(for service: BonjourService) -> BonjourClue? {
        switch normalizedType(service.type) {
        case BonjourServiceType.androidTVRemote:
            let bluetooth = service.txt["bt"].flatMap { MACAddress($0) }
            return .androidTV(name: RankedName(service.name, rank: .announced), bluetoothMAC: bluetooth)
        case BonjourServiceType.samsungMultiscreen:
            return .samsung(deviceUUID: HardwareID.uuidValue(service.name), infoHost: infoHost(service.txt["se"]))
        case BonjourServiceType.airPlay:
            return airPlayClue(service)
        case BonjourServiceType.googleCast:
            let name = RankedName(service.txt["fn"], rank: .announced) ?? RankedName(service.name, rank: .announced)
            var hint = HostHint(name: name, model: DisplayText.clean(service.txt["md"]))
            if let id = HardwareID.uuidValue(service.txt["id"]) {
                hint.hardwareIDs.insert(HardwareID.uuid(id))
            }
            return .receiver(brands: ProbeBrand.everyBrand, hint: hint)
        default:
            return nil
        }
    }

    /// `_Type._TCP.` and `_type._tcp` are the same type.
    static func normalizedType(_ type: String) -> String {
        var normalized = type.lowercased()
        while normalized.hasSuffix(".") {
            normalized.removeLast()
        }
        return normalized
    }

    /// AirPlay receivers without a `manufacturer` (Apple devices) or from Apple are not TVs to probe.
    private static func airPlayClue(_ service: BonjourService) -> BonjourClue? {
        guard let manufacturer = DisplayText.clean(service.txt["manufacturer"]),
            !manufacturer.lowercased().hasPrefix("apple")
        else { return nil }
        let hint = HostHint(
            name: RankedName(service.name, rank: .announced),
            manufacturer: manufacturer,
            model: DisplayText.clean(service.txt["model"])
        )
        return .receiver(brands: ProbeBrand.brands(forManufacturer: manufacturer), hint: hint)
    }

    /// The host of Samsung's `se` URL (`http://192.168.1.20:8001/api/v2/`) when it is a private IPv4
    /// address. Like an SSDP LOCATION, a URL over 512 bytes is refused unread.
    static func infoHost(_ url: String?) -> String? {
        guard let url, url.utf8.count <= 512, let components = URLComponents(string: url),
            let scheme = components.scheme?.lowercased(), scheme == "http" || scheme == "https",
            let host = components.host, let address = IPv4Host(host), address.isLocalNetwork
        else { return nil }
        return address.description
    }
}
