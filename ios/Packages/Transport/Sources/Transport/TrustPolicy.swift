import Foundation

/// What a TLS handshake does with the certificate the server presents.
public enum TLSVerdict: Hashable, Sendable {
    /// The platform validates the chain and the host name as usual (`ServerTrust.system`).
    case systemValidation
    /// Accept this leaf certificate: it matches the pin, or there is no pin yet (TOFU).
    case accept(PeerCertificate)
    /// Abort the handshake with this error.
    case reject(TransportError)
}

extension ServerTrust {
    /// Fails before any packet is sent when the policy cannot apply to `host`: trust on first use
    /// is only for private IP literals (RFC 1918, loopback, link-local, ULA), never a host name.
    public func preflight(host: String) throws {
        if case .trustOnFirstUse = self, !HostAddress.isPrivateLiteral(host) {
            throw TransportError.tls(.untrustedHost)
        }
    }

    /// The verdict for the leaf certificate `leafDER` that `host` presented. The system policy
    /// never bypasses platform validation; TOFU accepts only a self-consistent pin match.
    public func verdict(host: String, leafDER: Data?) -> TLSVerdict {
        switch self {
        case .system:
            return .systemValidation
        case .trustOnFirstUse:
            guard let leafDER, !leafDER.isEmpty else { return .reject(.tlsHandshakeFailed) }
            let certificate = PeerCertificate(der: leafDER)
            switch evaluate(host: host, presentedSHA256: certificate.sha256) {
            case .trust, .trustAndPin:
                return .accept(certificate)
            case .reject(let failure):
                return .reject(.tls(failure))
            }
        }
    }
}

/// Host, port and TLS flag of a `ws`, `wss`, `http` or `https` URL.
struct URLEndpoint: Hashable, Sendable {
    var host: String
    var port: UInt16
    var usesTLS: Bool

    static func webSocket(_ url: URL) throws -> URLEndpoint {
        try make(url, plain: "ws", secure: "wss")
    }

    static func http(_ url: URL) throws -> URLEndpoint {
        try make(url, plain: "http", secure: "https")
    }

    private static func make(_ url: URL, plain: String, secure: String) throws -> URLEndpoint {
        guard let scheme = url.scheme?.lowercased(), scheme == plain || scheme == secure,
            let rawHost = url.host, !rawHost.isEmpty
        else { throw TransportError.invalidURL }
        let usesTLS = scheme == secure
        var port: UInt16 = usesTLS ? 443 : 80
        if let explicit = url.port {
            guard let value = UInt16(exactly: explicit), value != 0 else { throw TransportError.invalidURL }
            port = value
        }
        var host = rawHost.removingPercentEncoding ?? rawHost
        if host.hasPrefix("["), host.hasSuffix("]") {
            host = String(host.dropFirst().dropLast())
        }
        guard !host.isEmpty else { throw TransportError.invalidURL }
        return URLEndpoint(host: host, port: port, usesTLS: usesTLS)
    }
}
