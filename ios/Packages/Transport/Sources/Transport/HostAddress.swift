import Foundation

/// IP literal parsing and the address ranges where trust on first use (TOFU) is allowed.
public enum HostAddress {
    /// The four octets of a dotted-quad IPv4 literal. Each octet is 1 to 3 ASCII decimal digits: no
    /// sign, no whitespace, no `0x`, and no leading zero (some parsers read that as octal).
    public static func ipv4Octets(_ host: String) -> [UInt8]? {
        let parts = host.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4 else { return nil }
        var octets: [UInt8] = []
        for part in parts {
            guard (1...3).contains(part.count), part.allSatisfy(\.isASCII), part.allSatisfy(\.isNumber),
                part == "0" || !part.hasPrefix("0"), let value = UInt8(part)
            else { return nil }
            octets.append(value)
        }
        return octets
    }

    /// The 16 bytes of an IPv6 literal. Accepts `::` compression, an IPv4 tail (octets as in
    /// `ipv4Octets`), brackets and a zone id. Each group is 1 to 4 ASCII hex digits: no sign, no
    /// whitespace, no `0x`. A zone id is an interface name (`fe80::1%en0`: an ASCII letter, then
    /// ASCII letters, digits, `.`, `_` or `-`) or an interface index (`fe80::1%4`: decimal digits
    /// only), at most 32 characters.
    public static func ipv6Bytes(_ host: String) -> [UInt8]? {
        var text = Substring(host)
        if text.hasPrefix("["), text.hasSuffix("]") {
            text = text.dropFirst().dropLast()
        }
        if let percent = text.firstIndex(of: "%") {
            guard isZone(text[text.index(after: percent)...]) else { return nil }
            text = text[..<percent]
        }
        guard text.contains(":") else { return nil }
        let halves = String(text).components(separatedBy: "::")
        switch halves.count {
        case 1:
            guard let bytes = groups(halves[0], allowIPv4Tail: true), bytes.count == 16 else { return nil }
            return bytes
        case 2:
            guard let head = groups(halves[0], allowIPv4Tail: false),
                let tail = groups(halves[1], allowIPv4Tail: true),
                head.count + tail.count <= 14
            else { return nil }
            return head + [UInt8](repeating: 0, count: 16 - head.count - tail.count) + tail
        default:
            return nil
        }
    }

    /// True for IP literals in RFC 1918, loopback, IPv4 link-local (169.254/16), IPv6 link-local
    /// (fe80::/10) and unique-local (fc00::/7) ranges. Host names are never private here: TOFU
    /// needs an address we can reason about.
    public static func isPrivateLiteral(_ host: String) -> Bool {
        if let octets = ipv4Octets(host) {
            return isPrivate(ipv4: octets)
        }
        guard let bytes = ipv6Bytes(host) else { return false }
        if bytes == [UInt8](repeating: 0, count: 15) + [1] {
            return true  // ::1
        }
        if bytes[0] == 0xFE, bytes[1] & 0xC0 == 0x80 {
            return true  // fe80::/10
        }
        if bytes[0] & 0xFE == 0xFC {
            return true  // fc00::/7
        }
        if bytes[0..<10].allSatisfy({ $0 == 0 }), bytes[10] == 0xFF, bytes[11] == 0xFF {
            return isPrivate(ipv4: Array(bytes[12..<16]))  // ::ffff:a.b.c.d
        }
        return false
    }

    private static func isPrivate(ipv4 octets: [UInt8]) -> Bool {
        switch (octets[0], octets[1]) {
        case (10, _), (127, _), (192, 168), (169, 254):
            true
        case (172, let second):
            second & 0xF0 == 16
        default:
            false
        }
    }

    /// An interface name (`en0`, `bridge100`) or an interface index (`4`), as `ipv6Bytes` describes.
    private static func isZone(_ zone: Substring) -> Bool {
        guard let first = zone.first, zone.count <= 32, zone.allSatisfy(\.isASCII) else { return false }
        if first.isNumber {
            return zone.allSatisfy(\.isNumber)
        }
        return first.isLetter && zone.allSatisfy { $0.isLetter || $0.isNumber || "._-".contains($0) }
    }

    private static func groups(_ text: String, allowIPv4Tail: Bool) -> [UInt8]? {
        if text.isEmpty {
            return []
        }
        let pieces = text.split(separator: ":", omittingEmptySubsequences: false)
        var bytes: [UInt8] = []
        for (index, piece) in pieces.enumerated() {
            if allowIPv4Tail, index == pieces.count - 1, piece.contains(".") {
                guard let octets = ipv4Octets(String(piece)) else { return nil }
                bytes += octets
            } else {
                // `UInt16(_:radix:)` alone would take a sign: `+1`, `-0`.
                guard (1...4).contains(piece.count), piece.allSatisfy(\.isASCII), piece.allSatisfy(\.isHexDigit),
                    let value = UInt16(piece, radix: 16)
                else { return nil }
                bytes += [UInt8(value >> 8), UInt8(value & 0xFF)]
            }
        }
        return bytes
    }
}

/// How a TLS connection decides to trust the server.
public enum ServerTrust: Hashable, Sendable {
    /// Normal system validation (public hosts such as the backend).
    case system
    /// Trust on first use for a TV's self-signed certificate. Only for private IP literals.
    /// With no pin yet, the first certificate is accepted and reported for pinning.
    case trustOnFirstUse(pinnedSHA256: Data?)
}

/// The server certificate seen during a TLS handshake.
public struct PeerCertificate: Hashable, Sendable {
    /// DER-encoded X.509 certificate.
    public var der: Data
    /// SHA-256 of `der`: the value pinned in `DeviceCredentials`.
    public var sha256: Data

    public init(der: Data, sha256: Data) {
        self.der = der
        self.sha256 = sha256
    }
}

/// The outcome of a TOFU check, decided before any application data is sent.
public enum TrustDecision: Hashable, Sendable {
    /// The certificate matches the pin, or system validation applies.
    case trust
    /// First connection: trust this certificate and pin its fingerprint once pairing succeeds.
    case trustAndPin(Data)
    case reject(TOFUFailure)
}

/// Why a TOFU check failed.
public enum TOFUFailure: Hashable, Sendable {
    /// TOFU was requested for a public address or a host name.
    case untrustedHost
    /// The TV presented a different certificate than the pinned one.
    case certificateChanged
}

extension ServerTrust {
    /// Decides whether to trust `presentedSHA256` from `host` under this policy.
    public func evaluate(host: String, presentedSHA256: Data) -> TrustDecision {
        switch self {
        case .system:
            return .trust
        case .trustOnFirstUse(let pinned):
            guard HostAddress.isPrivateLiteral(host) else { return .reject(.untrustedHost) }
            guard let pinned else { return .trustAndPin(presentedSHA256) }
            return pinned == presentedSHA256 ? .trust : .reject(.certificateChanged)
        }
    }
}
