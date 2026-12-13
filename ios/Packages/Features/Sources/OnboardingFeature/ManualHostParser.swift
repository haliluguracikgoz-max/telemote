import Foundation

/// A TV address the user typed, normalized.
public struct ManualHost: Hashable, Sendable {
    public enum Family: Hashable, Sendable {
        case ipv4
        case ipv6
    }

    /// The literal to connect to, for example `192.168.1.20` or `fe80::1%en0`.
    public let address: String
    public let family: Family

    public init(address: String, family: Family) {
        self.address = address
        self.family = family
    }
}

/// Why a typed address cannot be a TV on the local network.
public enum ManualHostError: Error, Hashable, Sendable {
    /// Nothing typed.
    case empty
    /// Not an IPv4 or IPv6 address.
    case invalidFormat
    /// A valid address outside the local network: the public internet or carrier NAT. TVs are
    /// only paired on private, link-local and unique-local addresses (TOFU pinning rule).
    case notLocal
    /// An address no TV can have: unspecified, broadcast, multicast, reserved or loopback.
    case reserved
}

/// Turns what the user typed into an IP literal. Number pads type the decimal separator of the
/// language (`,` in French, Spanish and Turkish, `٫` in Arabic) and digits of any script, so both
/// are accepted; host names are not, because TV pairing needs an address it can trust.
public enum ManualHostParser {
    /// The example address shown in the field and in the format error.
    public static let example = "192.168.1.20"

    private static let separators: Set<Character> = [",", "\u{066B}", "\u{FF0E}", "\u{3002}"]
    private static let maximumLength = 64

    public static func parse(_ input: String, allowsLoopback: Bool = false) -> Result<ManualHost, ManualHostError> {
        let text = normalized(input)
        guard !text.isEmpty else { return .failure(.empty) }
        guard text.count <= maximumLength else { return .failure(.invalidFormat) }
        if text.contains(":") || text.contains("[") {
            return parseIPv6(text, allowsLoopback: allowsLoopback)
        }
        return parseIPv4(text, allowsLoopback: allowsLoopback)
    }

    /// Drops whitespace, maps decimal digits of any script to ASCII and the decimal separators
    /// of number pads to `.`.
    static func normalized(_ input: String) -> String {
        var result = ""
        for character in input where !character.isWhitespace {
            if let digit = asciiDigit(character) {
                result.append(digit)
            } else if separators.contains(character) {
                result.append(".")
            } else {
                result.append(character)
            }
        }
        return result
    }

    private static func asciiDigit(_ character: Character) -> Character? {
        guard character.unicodeScalars.count == 1, let scalar = character.unicodeScalars.first,
            scalar.properties.numericType == .decimal, let value = scalar.properties.numericValue,
            value >= 0, value <= 9
        else { return nil }
        return Character(String(Int(value)))
    }

    // MARK: - IPv4

    private static func parseIPv4(_ text: String, allowsLoopback: Bool) -> Result<ManualHost, ManualHostError> {
        guard let octets = ipv4Octets(Substring(text)) else { return .failure(.invalidFormat) }
        if let problem = ipv4Problem(octets, allowsLoopback: allowsLoopback) {
            return .failure(problem)
        }
        let address = octets.map { String($0) }.joined(separator: ".")
        return .success(ManualHost(address: address, family: .ipv4))
    }

    /// Four decimal octets. Leading zeros are read as decimal (`192.168.001.020` is
    /// `192.168.1.20`), which is what people mean when they pad.
    private static func ipv4Octets(_ text: Substring) -> [UInt8]? {
        let parts = text.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4 else { return nil }
        var octets: [UInt8] = []
        for part in parts {
            guard (1...3).contains(part.count), part.allSatisfy({ $0.isASCII && $0.isWholeNumber }),
                let value = UInt8(part)
            else { return nil }
            octets.append(value)
        }
        return octets
    }

    private static func ipv4Problem(_ octets: [UInt8], allowsLoopback: Bool) -> ManualHostError? {
        switch (octets[0], octets[1]) {
        case (10, _), (192, 168), (169, 254), (172, 16...31):
            return nil
        case (127, _):
            return allowsLoopback ? nil : .reserved
        case (0, _), (224...255, _):
            return .reserved
        default:
            return .notLocal
        }
    }

    // MARK: - IPv6

    private static func parseIPv6(_ text: String, allowsLoopback: Bool) -> Result<ManualHost, ManualHostError> {
        var body = Substring(text)
        if body.hasPrefix("[") || body.hasSuffix("]") {
            guard body.hasPrefix("["), body.hasSuffix("]"), body.count > 2 else { return .failure(.invalidFormat) }
            body = body.dropFirst().dropLast()
        }
        var zone: Substring?
        if let percent = body.firstIndex(of: "%") {
            let zoneText = body[body.index(after: percent)...]
            guard isValidZone(zoneText) else { return .failure(.invalidFormat) }
            zone = zoneText
            body = body[..<percent]
        }
        guard let bytes = ipv6Bytes(body) else { return .failure(.invalidFormat) }
        if bytes[0..<10].allSatisfy({ $0 == 0 }), bytes[10] == 0xFF, bytes[11] == 0xFF {
            // An IPv4-mapped address (::ffff:a.b.c.d) is an IPv4 address.
            let octets = Array(bytes[12..<16])
            if let problem = ipv4Problem(octets, allowsLoopback: allowsLoopback) {
                return .failure(problem)
            }
            return .success(ManualHost(address: octets.map { String($0) }.joined(separator: "."), family: .ipv4))
        }
        if let problem = ipv6Problem(bytes, allowsLoopback: allowsLoopback) {
            return .failure(problem)
        }
        var address = body.lowercased()
        if let zone {
            address += "%" + zone
        }
        return .success(ManualHost(address: address, family: .ipv6))
    }

    private static func isValidZone(_ zone: Substring) -> Bool {
        !zone.isEmpty && zone.count <= 32
            && zone.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || "._-".contains($0)) }
    }

    private static func ipv6Bytes(_ text: Substring) -> [UInt8]? {
        guard text.contains(":") else { return nil }
        let halves = text.components(separatedBy: "::")
        switch halves.count {
        case 1:
            guard let bytes = ipv6Groups(halves[0], allowsIPv4Tail: true), bytes.count == 16 else { return nil }
            return bytes
        case 2:
            guard let head = ipv6Groups(halves[0], allowsIPv4Tail: false),
                let tail = ipv6Groups(halves[1], allowsIPv4Tail: true),
                head.count + tail.count <= 14
            else { return nil }
            return head + [UInt8](repeating: 0, count: 16 - head.count - tail.count) + tail
        default:
            return nil
        }
    }

    private static func ipv6Groups(_ text: String, allowsIPv4Tail: Bool) -> [UInt8]? {
        if text.isEmpty {
            return []
        }
        let pieces = text.split(separator: ":", omittingEmptySubsequences: false)
        var bytes: [UInt8] = []
        for (index, piece) in pieces.enumerated() {
            if allowsIPv4Tail, index == pieces.count - 1, piece.contains(".") {
                guard let octets = ipv4Octets(piece) else { return nil }
                bytes += octets
            } else {
                guard (1...4).contains(piece.count), piece.allSatisfy({ $0.isASCII && $0.isHexDigit }),
                    let value = UInt16(piece, radix: 16)
                else { return nil }
                bytes += [UInt8(value >> 8), UInt8(value & 0xFF)]
            }
        }
        return bytes
    }

    private static func ipv6Problem(_ bytes: [UInt8], allowsLoopback: Bool) -> ManualHostError? {
        if bytes.allSatisfy({ $0 == 0 }) {
            return .reserved  // ::
        }
        if bytes[0..<15].allSatisfy({ $0 == 0 }), bytes[15] == 1 {
            return allowsLoopback ? nil : .reserved  // ::1
        }
        if bytes[0] == 0xFF {
            return .reserved  // ff00::/8 multicast
        }
        if bytes[0] == 0xFE, bytes[1] & 0xC0 == 0x80 {
            return nil  // fe80::/10 link-local
        }
        if bytes[0] & 0xFE == 0xFC {
            return nil  // fc00::/7 unique local
        }
        return .notLocal
    }
}
