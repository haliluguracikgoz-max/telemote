import Discovery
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
///
/// The address rules are Discovery's `ManualAddress`, so every address this field accepts is one
/// `DiscoveryService.identify` accepts too.
public enum ManualHostParser {
    /// The example address shown in the field and in the format error.
    public static let example = "192.168.1.20"

    private static let separators: Set<Character> = [",", "\u{066B}", "\u{FF0E}", "\u{3002}"]
    private static let maximumLength = 64

    public static func parse(_ input: String, allowsLoopback: Bool = false) -> Result<ManualHost, ManualHostError> {
        let text = withoutLeadingZeros(normalized(input))
        guard !text.isEmpty else { return .failure(.empty) }
        guard text.count <= maximumLength, hasOnlyAddressCharacters(text) else { return .failure(.invalidFormat) }
        do throws(ManualAddressError) {
            let address = try ManualAddress(text, allowsLoopback: allowsLoopback)
            return .success(ManualHost(address: address.host, family: address.isIPv6 ? .ipv6 : .ipv4))
        } catch {
            return .failure(ManualHostError(error))
        }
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

    /// TV network menus often show each part of the address in a three-digit box
    /// (`192.168.001.020`), so padded parts of a dotted quad are read as decimal, which is what
    /// people mean, never as octal.
    private static func withoutLeadingZeros(_ text: String) -> String {
        let parts = text.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4, parts.allSatisfy(isDecimalPart) else { return text }
        let unpadded = parts.map { part -> String in
            let digits = part.drop(while: { $0 == "0" })
            return digits.isEmpty ? "0" : String(digits)
        }
        return unpadded.joined(separator: ".")
    }

    private static func isDecimalPart(_ part: Substring) -> Bool {
        (1...3).contains(part.count) && part.allSatisfy { $0.isASCII && $0.isWholeNumber }
    }

    /// Hex digits, `.`, `:` and brackets before the zone: `ManualAddress` reads IPv6 groups with
    /// `UInt16(_:radix:)`, which also accepts a sign (`fe80::+1`).
    private static func hasOnlyAddressCharacters(_ text: String) -> Bool {
        text.prefix(while: { $0 != "%" }).allSatisfy { $0.isASCII && ($0.isHexDigit || ".:[]".contains($0)) }
    }
}

extension ManualHostError {
    init(_ error: ManualAddressError) {
        switch error {
        case .empty:
            self = .empty
        case .invalidFormat:
            self = .invalidFormat
        case .notLocal:
            self = .notLocal
        case .reserved:
            self = .reserved
        }
    }
}
