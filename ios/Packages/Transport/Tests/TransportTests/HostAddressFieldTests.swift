import Foundation
import Testing

@testable import Transport

/// Each field of an IP literal holds only what its kind allows: an IPv4 octet ASCII decimal digits,
/// an IPv6 group ASCII hex digits, a zone id an interface name or index. A sign, whitespace, a `0x`
/// prefix or a non-ASCII digit is refused wherever it appears.
@Suite("Host address fields")
struct HostAddressFieldTests {
    /// A field (group, octet or zone id) or a one-character separator of a literal.
    struct Piece {
        var text: String
        let isField: Bool
    }

    /// Literals that parse, covering every kind of field. Each field is replaced in turn.
    static let templates = [
        "192.168.1.20", "fe80:0:0:0:0:0:0:1", "fe80::1", "fd12:3456::789a:1", "[fe80::abcd]",
        "::ffff:192.168.0.10", "0:0:0:0:0:ffff:10.0.0.5", "fe80::1%en0", "[fe80::1%bridge100]", "fe80::1%4",
    ]

    /// Never a valid field. In a zone id, `0x1` and `1 ` are neither a name nor an index.
    static let badFields = [
        "+1", "-1", "+0", "-0", "+a", " 1", "1 ", "\t1", "1\n", "0x1", "0X1", "1\u{0}", "\u{FF11}", "\u{0661}",
        "1\u{0301}",
    ]

    /// Refused as a whole; with the templates, the starting points of the fuzz test.
    static let corpus = [
        "+192.168.1.20", "192.+168.1.20", "192.168.-1.20", "192.168.1. 20", "0x7f.0.0.1", "192.168.1.0x14",
        "127.1", "1e2.0.0.1", "192.168.1.20.", ".192.168.1.20", "\u{FF11}92.168.1.20", "fe80::+1", "fe80::-1",
        "+fe80::1", "fe80::0x1", "0xfe80::1", " fe80::1", "fe80::1 ", "fe80::1\n", "fe80:+0::1", "fe80::12345",
        ":::1", "fe80:::1", "1:2:3:4:5:6:7:8:9", "::+ffff:192.168.0.10", "::ffff:+192.168.0.10",
        "::ffff:192.168.0.+10", "::ffff:192.168.0.0x1", "::ffff:192.168.0.10 ", "[fe80::+1]", "fe80::1%",
        "fe80::1%+1", "fe80::1%-1", "fe80::1%0x1", "fe80::1% en0", "fe80::1%en0 ", "fe80::1%%en0",
        "fe80::1%en0%en1", "fe80::1%-en0", "fe80::1%.en0", "fe80::1%1a", "fe80::1%e/n", "[fe80::1]%en0",
        "[fe80::1%+1]",
    ]

    @Test(arguments: HostAddressFieldTests.templates)
    func everyFieldRefusesWhatItCannotHold(_ template: String) {
        #expect(Self.parses(template))
        let pieces = Self.pieces(of: template)
        for index in pieces.indices where pieces[index].isField {
            #expect(Self.parses(Self.host(pieces, replacing: index, with: "1")))
            for field in Self.badFields {
                let host = Self.host(pieces, replacing: index, with: field)
                #expect(!Self.parses(host), "\(host.debugDescription) parsed")
                #expect(!HostAddress.isPrivateLiteral(host))
            }
        }
    }

    @Test(arguments: HostAddressFieldTests.corpus)
    func corpusIsRefused(_ host: String) {
        #expect(!Self.parses(host))
        #expect(!HostAddress.isPrivateLiteral(host))
    }

    @Test func zoneIdsAreInterfaceNamesOrIndexes() {
        let address = HostAddress.ipv6Bytes("fe80::1")
        for zone in ["en0", "bridge100", "utun3", "en0.5", "br-lan", "4", "15", String(repeating: "a", count: 32)] {
            #expect(HostAddress.ipv6Bytes("fe80::1%\(zone)") == address, "zone \(zone)")
            #expect(HostAddress.ipv6Bytes("[fe80::1%\(zone)]") == address, "zone \(zone)")
        }
        #expect(HostAddress.ipv6Bytes("fe80::1%" + String(repeating: "a", count: 33)) == nil)
    }

    /// Random edits of the templates and the corpus: whatever still parses follows the field rules.
    @Test func fuzzedLiteralsFollowTheFieldRules() {
        var generator = SplitMix64(seed: 0x484F_5354)
        let seeds = Self.templates + Self.corpus
        let alphabet = Array("0123456789abcdefABCDEFxXgz:.%[]+- \t\n") + ["\u{0}", "\u{FF11}", "\u{0661}", "\u{0301}"]
        var parsed = 0
        for _ in 0..<5_000 {
            var characters = Array(seeds[Int.random(in: 0..<seeds.count, using: &generator)])
            for _ in 0..<Int.random(in: 0...3, using: &generator) {
                let position = Int.random(in: 0...characters.count, using: &generator)
                let character = alphabet[Int.random(in: 0..<alphabet.count, using: &generator)]
                switch Int.random(in: 0..<3, using: &generator) {
                case 0 where position < characters.count:
                    characters[position] = character
                case 1 where position < characters.count:
                    characters.remove(at: position)
                default:
                    characters.insert(character, at: position)
                }
            }
            let host = String(characters)
            if Self.parses(host) {
                parsed += 1
            }
            Self.checkFieldRules(host)
        }
        #expect(parsed > 100)
    }

    static func parses(_ host: String) -> Bool {
        HostAddress.ipv4Octets(host) != nil || HostAddress.ipv6Bytes(host) != nil
    }

    /// `host` cut into fields and the one-character separators between them.
    static func pieces(of host: String) -> [Piece] {
        var pieces: [Piece] = []
        for character in host {
            if ":.[]%".contains(character) {
                pieces.append(Piece(text: String(character), isField: false))
            } else if let last = pieces.last, last.isField {
                pieces[pieces.count - 1].text.append(character)
            } else {
                pieces.append(Piece(text: String(character), isField: true))
            }
        }
        return pieces
    }

    /// The literal `pieces` spell, with the field at `index` replaced by `field`.
    static func host(_ pieces: [Piece], replacing index: Int, with field: String) -> String {
        var pieces = pieces
        pieces[index].text = field
        return pieces.map(\.text).joined()
    }

    /// What any accepted literal satisfies, checked without the parser's own code.
    static func checkFieldRules(_ host: String) {
        if let octets = HostAddress.ipv4Octets(host) {
            // Only ASCII digits without leading zeros spell exactly the canonical form.
            #expect(octets.map { String($0) }.joined(separator: ".") == host, "\(host.debugDescription)")
        }
        if let bytes = HostAddress.ipv6Bytes(host) {
            #expect(isPlainIPv6(host), "\(host.debugDescription)")
            let groups = stride(from: 0, to: bytes.count - 1, by: 2).map { index in
                String(UInt16(bytes[index]) << 8 | UInt16(bytes[index + 1]), radix: 16)
            }
            #expect(groups.count == 8)
            #expect(HostAddress.ipv6Bytes(groups.joined(separator: ":")) == bytes, "\(host.debugDescription)")
        }
        if HostAddress.isPrivateLiteral(host) {
            #expect(parses(host), "\(host.debugDescription)")
        }
    }

    /// Only ASCII hex digits, `:` and `.` before the zone id, which is an interface name (a letter
    /// first) or an interface index (digits only).
    static func isPlainIPv6(_ host: String) -> Bool {
        var text = Substring(host)
        if text.hasPrefix("["), text.hasSuffix("]") {
            text = text.dropFirst().dropLast()
        }
        let parts = text.split(separator: "%", maxSplits: 1, omittingEmptySubsequences: false)
        let address = parts.first ?? ""
        guard address.allSatisfy({ $0.isASCII && ($0.isHexDigit || ":.".contains($0)) }) else { return false }
        guard parts.count == 2 else { return true }
        let zone = parts[1]
        guard let first = zone.first, zone.count <= 32, zone.allSatisfy(\.isASCII) else { return false }
        if first.isNumber {
            return zone.allSatisfy(\.isNumber)
        }
        return first.isLetter && zone.allSatisfy { $0.isLetter || $0.isNumber || "._-".contains($0) }
    }
}

/// SplitMix64: a small seedable generator, so a fuzz failure repeats exactly.
private struct SplitMix64: RandomNumberGenerator {
    private var state: UInt64

    init(seed: UInt64) {
        state = seed
    }

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var value = state
        value = (value ^ (value >> 30)) &* 0xBF58_476D_1CE4_E5B9
        value = (value ^ (value >> 27)) &* 0x94D0_49BB_1331_11EB
        return value ^ (value >> 31)
    }
}
