import Foundation
import Transport

/// An IPv4 address as a 32-bit value (the first octet in the high byte), for subnet arithmetic and
/// address checks.
struct IPv4Host: Hashable, Comparable, Sendable, CustomStringConvertible {
    let value: UInt32

    init(value: UInt32) {
        self.value = value
    }

    /// A dotted-quad literal without leading zeros (`HostAddress.ipv4Octets`).
    init?(_ text: String) {
        guard let octets = HostAddress.ipv4Octets(text) else { return nil }
        self.init(octets: octets)
    }

    init?(octets: [UInt8]) {
        guard octets.count == 4 else { return nil }
        value = octets.reduce(0) { ($0 << 8) | UInt32($1) }
    }

    var octets: [UInt8] {
        [UInt8(value >> 24), UInt8((value >> 16) & 0xFF), UInt8((value >> 8) & 0xFF), UInt8(value & 0xFF)]
    }

    var description: String {
        octets.map { String($0) }.joined(separator: ".")
    }

    /// RFC 1918: 10/8, 172.16/12 and 192.168/16.
    var isPrivate: Bool {
        let first = value >> 24
        let second = (value >> 16) & 0xFF
        return first == 10 || (first == 172 && (16...31).contains(second)) || (first == 192 && second == 168)
    }

    /// 169.254/16.
    var isLinkLocal: Bool {
        value >> 16 == 0xA9FE
    }

    var isLoopback: Bool {
        value >> 24 == 127
    }

    /// Where a TV on the user's network can be: a private or link-local address.
    var isLocalNetwork: Bool {
        isPrivate || isLinkLocal
    }

    static func < (lhs: IPv4Host, rhs: IPv4Host) -> Bool {
        lhs.value < rhs.value
    }
}
