import Foundation
import Transport

/// Builds URLs for a TV from `TVDevice.host`, which may be an IPv4 literal, an IPv6 literal
/// (possibly with a zone such as `%en0`, possibly bracketed) or a host name.
public enum EndpointURL {
    /// `scheme://host:port/path?query`, with IPv6 literals bracketed and their zone escaped. Nil
    /// when the parts cannot form a valid URL, for example a host containing `/` or `@`.
    /// `queryItems` are percent-encoded by `URLComponents`.
    public static func make(
        scheme: String,
        host: String,
        port: Int? = nil,
        path: String = "",
        queryItems: [URLQueryItem] = []
    ) -> URL? {
        guard isValidScheme(scheme), path.isEmpty || path.hasPrefix("/"),
            let hostAndPort = authority(host: host, port: port),
            var components = URLComponents(string: "\(scheme)://\(hostAndPort)")
        else { return nil }
        components.path = path
        if !queryItems.isEmpty {
            components.queryItems = queryItems
        }
        return components.url
    }

    /// The URL authority for `host` and `port`: `192.168.1.20:8002`, `[fe80::1%25en0]:8002`,
    /// `tv.local`. Nil for an invalid host or a port outside 1...65535.
    public static func authority(host: String, port: Int?) -> String? {
        if let port, !(1...65_535).contains(port) {
            return nil
        }
        guard let formattedHost = formatHost(host) else { return nil }
        guard let port else { return formattedHost }
        return "\(formattedHost):\(port)"
    }

    private static func formatHost(_ host: String) -> String? {
        var text = Substring(host)
        if text.hasPrefix("["), text.hasSuffix("]") {
            text = text.dropFirst().dropLast()
        }
        guard !text.isEmpty, text.utf8.count <= 253 else { return nil }
        guard text.contains(":") else {
            return text.allSatisfy(isHostNameCharacter) ? String(text) : nil
        }
        // IPv6 literal, optionally with a zone (RFC 6874: the "%" is written "%25").
        let parts = text.split(separator: "%", maxSplits: 1, omittingEmptySubsequences: false)
        let address = String(parts[0])
        guard HostAddress.ipv6Bytes(address) != nil else { return nil }
        guard parts.count == 2 else { return "[\(address)]" }
        var zone = parts[1]
        if zone.hasPrefix("25") {
            zone = zone.dropFirst(2)  // already escaped
        }
        guard !zone.isEmpty, zone.allSatisfy(isZoneCharacter) else { return nil }
        return "[\(address)%25\(zone)]"
    }

    private static func isValidScheme(_ scheme: String) -> Bool {
        guard let first = scheme.first, first.isASCII, first.isLetter else { return false }
        return scheme.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || "+-.".contains($0)) }
    }

    private static func isHostNameCharacter(_ character: Character) -> Bool {
        character.isASCII && (character.isLetter || character.isNumber || character == "-" || character == ".")
    }

    private static func isZoneCharacter(_ character: Character) -> Bool {
        character.isASCII && (character.isLetter || character.isNumber || "-._~".contains(character))
    }
}
