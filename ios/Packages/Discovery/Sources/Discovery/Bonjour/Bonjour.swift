import Foundation

/// The Bonjour service types discovery browses. The app's `NSBonjourServices` (Info.plist) must
/// list every one of them, or iOS refuses the browse.
public enum BonjourServiceType {
    /// Android TV / Google TV remote service (Android TV Remote v2).
    public static let androidTVRemote = "_androidtvremote2._tcp"
    /// Samsung Tizen multiscreen: TXT `se` holds the device-info URL.
    public static let samsungMultiscreen = "_samsungmsf._tcp"
    /// AirPlay receivers: TVs report their maker in TXT `manufacturer`.
    public static let airPlay = "_airplay._tcp"
    /// Google Cast receivers: TXT `fn` is the name and `md` the model.
    public static let googleCast = "_googlecast._tcp"

    /// Every type a scan browses. The app's `NSBonjourServices` (Info.plist) must list exactly these:
    /// iOS refuses to browse a type that is missing there.
    public static let all = [androidTVRemote, samsungMultiscreen, airPlay, googleCast]
}

/// The key/value pairs of a DNS-SD TXT record (RFC 6763 §6). Keys are case-insensitive (stored
/// lower-cased), the first occurrence of a key wins and a key without `=` has an empty value.
public struct TXTRecord: Hashable, Sendable {
    public private(set) var entries: [String: String]

    /// From a dictionary such as `NWTXTRecord.dictionary`.
    public init(_ dictionary: [String: String] = [:]) {
        var entries: [String: String] = [:]
        for key in dictionary.keys.sorted() {
            let normalized = key.lowercased()
            guard !normalized.isEmpty, entries[normalized] == nil, let value = dictionary[key] else { continue }
            entries[normalized] = value
        }
        self.entries = entries
    }

    /// From the wire format: length-prefixed strings. Nil when a length runs past the end.
    public init?(wireFormat data: Data) {
        guard data.count <= 8192 else { return nil }
        var entries: [String: String] = [:]
        var index = data.startIndex
        while index < data.endIndex {
            let length = Int(data[index])
            index = data.index(after: index)
            guard length <= data.distance(from: index, to: data.endIndex) else { return nil }
            let end = data.index(index, offsetBy: length)
            Self.add(data[index..<end], to: &entries)
            index = end
        }
        self.entries = entries
    }

    public subscript(key: String) -> String? {
        entries[key.lowercased()]
    }

    private static func add(_ string: Data, to entries: inout [String: String]) {
        let separator = string.firstIndex(of: UInt8(ascii: "="))
        let keyBytes = separator.map { string[string.startIndex..<$0] } ?? string
        guard !keyBytes.isEmpty, keyBytes.allSatisfy({ $0 >= ASCIIByte.space && $0 < ASCIIByte.delete }),
            let key = String(validating: keyBytes, as: UTF8.self)?.lowercased(), entries[key] == nil
        else { return }
        guard let separator else {
            entries[key] = ""
            return
        }
        guard let value = String(validating: string[string.index(after: separator)...], as: UTF8.self) else { return }
        entries[key] = value
    }
}

/// A Bonjour service instance, as a browse found it.
public struct BonjourService: Hashable, Sendable {
    /// The instance name (often the device's name).
    public var name: String
    /// For example `_samsungmsf._tcp`.
    public var type: String
    public var domain: String
    public var txt: TXTRecord

    public init(name: String, type: String, domain: String = "local.", txt: TXTRecord = TXTRecord()) {
        self.name = name
        self.type = type
        self.domain = domain
        self.txt = txt
    }
}

public enum BonjourEvent: Hashable, Sendable {
    case found(BonjourService)
    /// iOS refused the browse: local network access is off for the app.
    case permissionDenied
}

/// Bonjour browsing and resolution. The Apple implementation uses `NWBrowser`; tests use fakes.
public protocol BonjourBrowsing: Sendable {
    /// Browses `serviceTypes` until the consumer stops iterating.
    func browse(serviceTypes: [String]) -> AsyncStream<BonjourEvent>
    /// The IPv4 addresses of `service`; empty when it cannot be resolved within `timeout`.
    func resolve(_ service: BonjourService, timeout: Duration) async -> [String]
}

/// Bonjour where the platform has none (Linux): browsing finds nothing.
struct UnavailableBonjourBrowser: BonjourBrowsing {
    func browse(serviceTypes: [String]) -> AsyncStream<BonjourEvent> {
        AsyncStream { $0.finish() }
    }

    func resolve(_ service: BonjourService, timeout: Duration) async -> [String] {
        []
    }
}
