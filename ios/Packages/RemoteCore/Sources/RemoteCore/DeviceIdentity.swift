import Foundation

/// What brings a TV's id back after the app is reinstalled (pair once, #21, #29). Reinstalling
/// erases the saved TVs, but a TV's secrets stay in the Keychain under its id. When the same TV is
/// found again, its identity leads back to that id, so the TV connects with the secrets it knows and
/// does not ask again.
///
/// An identity holds only hashed keys. Each is the hex SHA-256 of `<protocol>|<hardware id>`: the
/// `TVProtocol` raw value, then a lower-cased entry of `TVDevice.hardwareIDs` or `mac:<MAC address>`
/// (for example `samsung|uuid:…`). Never a host or a name: an address can move to another TV. The
/// scheme is stored, so changing it would lose every identity kept.
public struct DeviceIdentity: Hashable, Codable, Sendable {
    /// At most the 32 hardware ids a TV report may add, and the MAC address.
    static let maximumKeys = DeviceMatching.maximumHardwareIDs + 1

    public let id: DeviceID
    /// The hashed keys. Sharing one makes two TVs the same TV.
    public let keys: Set<String>
    /// When the identity last changed. The newest wins when several match.
    public let updated: Date

    init(id: DeviceID, keys: Set<String>, updated: Date) {
        self.id = id
        self.keys = keys
        self.updated = updated
    }

    /// The identity of `device` as of `updated`. Nil when the TV has no hardware id and no MAC address
    /// (the Demo TV, a TV known only by its address).
    public init?(_ device: TVDevice, updated: Date) {
        let keys = Self.keys(for: device)
        guard !keys.isEmpty else { return nil }
        self.init(id: device.id, keys: keys, updated: updated)
    }

    /// The hashed keys of `device`: its hardware ids and its MAC address. Hardware ids are compared
    /// lower-cased. An empty one, or one over `DeviceMatching.maximumHardwareIDLength` characters, is
    /// left out, and only the first `DeviceMatching.maximumHardwareIDs` in sorted order count.
    static func keys(for device: TVDevice) -> Set<String> {
        let hardwareIDs = Set(device.hardwareIDs.map { $0.lowercased() })
            .filter { !$0.isEmpty && $0.count <= DeviceMatching.maximumHardwareIDLength }
            .sorted()
            .prefix(DeviceMatching.maximumHardwareIDs)
        var names = Array(hardwareIDs)
        if let mac = device.macAddress {
            names.append("mac:" + mac.description.lowercased())
        }
        let prefix = device.tvProtocol.rawValue + "|"
        return Set(names.map { PortableSHA256.hexDigest(of: prefix + $0) })
    }

    /// True when `left` is newer than `right`. The id breaks a tie, so the order never depends on
    /// how the identities were read.
    static func isNewer(_ left: DeviceIdentity, than right: DeviceIdentity) -> Bool {
        (left.updated, left.id.rawValue) > (right.updated, right.id.rawValue)
    }

    /// True when this identity is one the app writes: an id, and 1 to `maximumKeys` keys of 64
    /// lower-case hexadecimal digits each.
    var isWellFormed: Bool {
        !id.rawValue.isEmpty && (1...Self.maximumKeys).contains(keys.count) && keys.allSatisfy(Self.isDigest)
    }

    private static func isDigest(_ key: String) -> Bool {
        key.utf8.count == 64 && key.utf8.allSatisfy(isLowercaseHexDigit)
    }

    private static func isLowercaseHexDigit(_ byte: UInt8) -> Bool {
        switch byte {
        case UInt8(ascii: "0")...UInt8(ascii: "9"), UInt8(ascii: "a")...UInt8(ascii: "f"):
            true
        default:
            false
        }
    }
}

/// Where the identities of saved TVs are kept. In the app that is the Keychain
/// (`KeychainDeviceIdentityIndex`), which keeps them through a reinstall like the TVs' secrets; in
/// tests and previews, memory. `DeviceRepository` is the only writer.
public protocol DeviceIdentityIndex: Sendable {
    /// Every identity kept. One that does not decode is left out.
    func identities() async throws -> [DeviceIdentity]

    /// Saves `identity`, replacing the one with the same id.
    func save(_ identity: DeviceIdentity) async throws

    /// Deletes the identity of `id`. Nothing happens when there is none.
    func remove(_ id: DeviceID) async throws

    /// Deletes every identity, including those an earlier installation left.
    func removeAll() async throws
}

/// Identities kept in memory: tests, previews and the UI-test environment.
public actor InMemoryDeviceIdentityIndex: DeviceIdentityIndex {
    private var storage: [DeviceID: DeviceIdentity] = [:]

    public init() {}

    public func identities() async throws -> [DeviceIdentity] {
        Array(storage.values)
    }

    public func save(_ identity: DeviceIdentity) async throws {
        storage[identity.id] = identity
    }

    public func remove(_ id: DeviceID) async throws {
        storage[id] = nil
    }

    public func removeAll() async throws {
        storage = [:]
    }
}

/// How one identity is kept in a Keychain item: compact JSON, at most 8 KiB. An item that does not
/// decode, or holds anything but hashed keys, reads as no identity.
enum DeviceIdentityCoding {
    static let maximumBytes = 8 * 1_024
    static let maximumDepth = 4

    static func encode(_ identity: DeviceIdentity) throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        let data = try encoder.encode(identity)
        guard data.count <= maximumBytes else { throw CredentialStoreError.tooLarge }
        return data
    }

    static func decode(_ data: Data) -> DeviceIdentity? {
        guard JSONShape.fits(data, maximumBytes: maximumBytes, maximumDepth: maximumDepth),
            let identity = try? JSONDecoder().decode(DeviceIdentity.self, from: data),
            identity.isWellFormed
        else { return nil }
        return identity
    }
}
