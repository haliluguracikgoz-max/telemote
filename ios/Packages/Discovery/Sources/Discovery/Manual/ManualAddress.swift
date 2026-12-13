import Foundation
import Transport

public enum ManualAddressError: Error, Hashable, Sendable {
    case empty
    /// Not an IPv4 or IPv6 literal. Host names are refused: pairing needs an address it can trust.
    case invalidFormat
    /// A public address: TVs are only reached on private, link-local and unique-local addresses.
    case notLocal
    /// An address no TV can have: unspecified, multicast, broadcast or (unless allowed) loopback.
    case reserved
}

/// A TV address the user typed, checked before anything is sent to it.
public struct ManualAddress: Hashable, Sendable {
    /// The literal to connect to: a dotted quad, or a lower-cased IPv6 literal with its zone.
    public let host: String
    public let isIPv6: Bool

    /// Input longer than this is refused before it is read: no address comes close.
    static let maximumInputBytes = 1_024

    /// Accepts surrounding whitespace, digits of any script, the decimal separators number pads type
    /// (`,` and `٫`) and brackets around an IPv6 literal.
    public init(_ input: String, allowsLoopback: Bool = false) throws(ManualAddressError) {
        guard input.utf8.count <= Self.maximumInputBytes else { throw ManualAddressError.invalidFormat }
        let text = Self.normalized(input)
        guard !text.isEmpty else { throw ManualAddressError.empty }
        guard text.count <= 100 else { throw ManualAddressError.invalidFormat }
        if let octets = HostAddress.ipv4Octets(text) {
            try Self.check(ipv4: octets, allowsLoopback: allowsLoopback)
            host = octets.map { String($0) }.joined(separator: ".")
            isIPv6 = false
            return
        }
        guard text.contains(":"), let bytes = HostAddress.ipv6Bytes(text), Self.hasValidZone(text) else {
            throw ManualAddressError.invalidFormat
        }
        if bytes[0..<10].allSatisfy({ $0 == 0 }), bytes[10] == 0xFF, bytes[11] == 0xFF {
            let octets = Array(bytes[12..<16])
            try Self.check(ipv4: octets, allowsLoopback: allowsLoopback)
            host = octets.map { String($0) }.joined(separator: ".")
            isIPv6 = false
            return
        }
        try Self.check(ipv6: bytes, allowsLoopback: allowsLoopback)
        host = text.trimmingCharacters(in: CharacterSet(charactersIn: "[]")).lowercased()
        isIPv6 = true
    }

    private static func normalized(_ input: String) -> String {
        var result = ""
        for character in input where !character.isWhitespace {
            if let digit = character.wholeNumberValue, (0...9).contains(digit), character.unicodeScalars.count == 1 {
                result.append(String(digit))
            } else if character == "," || character == "\u{066B}" {
                result.append(".")
            } else {
                result.append(character)
            }
        }
        return result
    }

    private static func check(ipv4 octets: [UInt8], allowsLoopback: Bool) throws(ManualAddressError) {
        guard let address = IPv4Host(octets: octets) else { throw ManualAddressError.invalidFormat }
        if address.isLocalNetwork {
            return
        }
        if address.isLoopback {
            guard allowsLoopback else { throw ManualAddressError.reserved }
            return
        }
        if octets[0] == 0 || octets[0] >= 224 {
            throw ManualAddressError.reserved
        }
        throw ManualAddressError.notLocal
    }

    private static func check(ipv6 bytes: [UInt8], allowsLoopback: Bool) throws(ManualAddressError) {
        if bytes.allSatisfy({ $0 == 0 }) || bytes[0] == 0xFF {
            throw ManualAddressError.reserved
        }
        if bytes[0..<15].allSatisfy({ $0 == 0 }), bytes[15] == 1 {
            guard allowsLoopback else { throw ManualAddressError.reserved }
            return
        }
        let isLinkLocal = bytes[0] == 0xFE && bytes[1] & 0xC0 == 0x80
        let isUniqueLocal = bytes[0] & 0xFE == 0xFC
        guard isLinkLocal || isUniqueLocal else { throw ManualAddressError.notLocal }
    }

    /// A zone (`%en0`, inside the brackets of `[fe80::1%en0]`) may only hold letters, digits, `.`, `_`
    /// and `-`.
    private static func hasValidZone(_ text: String) -> Bool {
        guard let percent = text.firstIndex(of: "%") else { return true }
        var zone = text[text.index(after: percent)...]
        if text.hasPrefix("["), zone.hasSuffix("]") {
            zone = zone.dropLast()
        }
        return (1...32).contains(zone.count)
            && zone.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || "._-".contains($0)) }
    }
}
