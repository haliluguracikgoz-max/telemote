import Foundation

/// A stable local identifier for a saved TV. Generated on this device; never sent to the backend.
public struct DeviceID: RawRepresentable, Hashable, Codable, Sendable, CustomStringConvertible {
    public let rawValue: String

    public init(rawValue: String) {
        self.rawValue = rawValue
    }

    /// A new random identifier.
    public static func random() -> DeviceID {
        DeviceID(rawValue: UUID().uuidString.lowercased())
    }

    public var description: String { rawValue }
}

/// The control protocol (adapter family) a TV speaks. Adapters, pairing flows and kill switches are
/// keyed by it. Raw values match the `killSwitches` keys of the backend config (docs/API.md).
public enum TVProtocol: String, Codable, Sendable, CaseIterable {
    case samsungTizen = "samsung"
    case lgWebOS = "lg"
    case rokuECP = "roku"
    case androidTVRemote = "androidtv"
    case fireTV = "firetv"
    case vizioSmartCast = "vizio"
    case sonyBravia = "sony"
    case philipsJointSpace = "philips"
    case dlna = "dlna"
    case demo = "demo"
}

/// A 48-bit hardware address, used only for Wake-on-LAN and de-duplication. Never logged or sent.
public struct MACAddress: Hashable, Sendable, CustomStringConvertible {
    public let bytes: [UInt8]

    public init?(bytes: [UInt8]) {
        guard bytes.count == 6 else { return nil }
        self.bytes = bytes
    }

    /// Parses `aa:bb:cc:dd:ee:ff`, `AA-BB-CC-DD-EE-FF`, `aabb.ccdd.eeff` or `aabbccddeeff`.
    public init?(_ string: String) {
        let hex = string.filter(\.isHexDigit)
        let separators = string.filter { !$0.isHexDigit }
        guard hex.count == 12, separators.allSatisfy({ ":-. ".contains($0) }) else { return nil }
        var result: [UInt8] = []
        result.reserveCapacity(6)
        var index = hex.startIndex
        while index < hex.endIndex {
            let next = hex.index(index, offsetBy: 2)
            guard let byte = UInt8(hex[index..<next], radix: 16) else { return nil }
            result.append(byte)
            index = next
        }
        self.bytes = result
    }

    /// `AA:BB:CC:DD:EE:FF`.
    public var description: String {
        let digits = Array("0123456789ABCDEF")
        return bytes.map { String([digits[Int($0 >> 4)], digits[Int($0 & 0x0F)]]) }.joined(separator: ":")
    }
}

extension MACAddress: Codable {
    public init(from decoder: any Decoder) throws {
        let container = try decoder.singleValueContainer()
        guard let value = MACAddress(try container.decode(String.self)) else {
            throw DecodingError.dataCorruptedError(in: container, debugDescription: "Invalid MAC address")
        }
        self = value
    }

    public func encode(to encoder: any Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(description)
    }
}
