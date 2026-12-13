#if canImport(Network) && canImport(Security)
import Foundation
import Network
import RemoteCore
import Security

/// What the TLS verify block saw: the leaf certificate it accepted, or why it refused the server.
final class TLSHandshakeRecord: Sendable {
    let accepted = Locked<PeerCertificate?>(nil)
    let rejection = Locked<TransportError?>(nil)
}

/// TLS options for the Network.framework connectors.
enum TLSOptionsFactory {
    /// `.system` keeps the platform's chain and host name validation untouched. Trust on first use
    /// replaces it, for this connection only, with a pin check on the leaf certificate
    /// (`ServerTrust.verdict`); callers run `ServerTrust.preflight` first, so it only applies to
    /// private IP literals.
    static func make(
        trust: ServerTrust,
        host: String,
        identity: SecIdentity?,
        record: TLSHandshakeRecord,
        queue: DispatchQueue
    ) throws -> NWProtocolTLS.Options {
        let options = NWProtocolTLS.Options()
        let security = options.securityProtocolOptions
        sec_protocol_options_set_min_tls_protocol_version(security, .TLSv12)
        if let identity {
            guard let localIdentity = sec_identity_create(identity) else { throw TransportError.tlsHandshakeFailed }
            sec_protocol_options_set_local_identity(security, localIdentity)
        }
        if case .trustOnFirstUse = trust {
            sec_protocol_options_set_verify_block(
                security,
                { metadata, secTrust, complete in
                    let leaf = PeerCertificates.leafDER(metadata: metadata, trust: secTrust)
                    switch trust.verdict(host: host, leafDER: leaf) {
                    case .accept(let certificate):
                        record.accepted.set(certificate)
                        complete(true)
                    case .reject(let error):
                        record.rejection.set(error)
                        complete(false)
                    case .systemValidation:
                        complete(false)
                    }
                },
                queue
            )
        }
        return options
    }
}

/// TCP options shared by the WebSocket and stream connectors.
enum TCPOptionsFactory {
    static func make(connectTimeout: Duration) -> NWProtocolTCP.Options {
        let options = NWProtocolTCP.Options()
        options.noDelay = true
        options.enableKeepalive = true
        options.keepaliveIdle = 10
        options.keepaliveInterval = 5
        options.keepaliveCount = 3
        options.connectionTimeout = max(1, Int(connectTimeout.secondsValue.rounded(.up)))
        return options
    }
}

/// Peer certificates seen on TLS connections.
enum PeerCertificates {
    /// DER of the leaf certificate the peer presented, for a verify block: from the handshake
    /// metadata when it carries the peer's chain, else from `trust`. Reading `trust` builds its
    /// chain first, a trust evaluation (an XPC round trip to trustd) that a pin check does not need.
    static func leafDER(metadata: sec_protocol_metadata_t, trust: sec_trust_t) -> Data? {
        leafDER(in: metadata) ?? leafDER(of: sec_trust_copy_ref(trust).takeRetainedValue())
    }

    /// DER of the first certificate of the peer's chain in `metadata`; nil when it has none yet.
    static func leafDER(in metadata: sec_protocol_metadata_t) -> Data? {
        let leaf = Locked<Data?>(nil)
        _ = sec_protocol_metadata_access_peer_certificate_chain(metadata) { certificate in
            guard leaf.value == nil else { return }
            let reference = sec_certificate_copy_ref(certificate).takeRetainedValue()
            leaf.set(SecCertificateCopyData(reference) as Data)
        }
        return leaf.value
    }

    /// DER of the leaf certificate in `trust`, which is evaluated first if it has not been.
    static func leafDER(of trust: SecTrust) -> Data? {
        guard let chain = SecTrustCopyCertificateChain(trust), CFArrayGetCount(chain) > 0,
            let first = CFArrayGetValueAtIndex(chain, 0)
        else { return nil }
        let certificate = Unmanaged<SecCertificate>.fromOpaque(first).takeUnretainedValue()
        return SecCertificateCopyData(certificate) as Data
    }

    /// The leaf certificate the server presented on an open TLS connection.
    static func leaf(of connection: NWConnection) -> PeerCertificate? {
        guard let metadata = connection.metadata(definition: NWProtocolTLS.definition) as? NWProtocolTLS.Metadata
        else { return nil }
        return leafDER(in: metadata.securityProtocolMetadata).map { PeerCertificate(der: $0) }
    }
}

/// Maps Network.framework errors to `TransportError`.
enum NetworkErrors {
    static func transportError(_ error: NWError, handshake: TLSHandshakeRecord?) -> TransportError {
        if let rejection = handshake?.rejection.value {
            return rejection
        }
        switch error {
        case .posix(let code):
            return transportError(posix: code)
        case .tls(let status):
            return transportError(tls: status)
        default:
            return .connectionFailed
        }
    }

    /// The error for a WebSocket that fails before it opens. Network.framework does not parse
    /// HTTP: when the server answers the upgrade with anything but 101, it aborts the handshake with
    /// ECONNABORTED (as `.waiting` since macOS 13), which means the TV refused the channel.
    static func webSocketOpeningError(_ error: NWError, handshake: TLSHandshakeRecord?) -> TransportError {
        if handshake?.rejection.value == nil, case .posix(.ECONNABORTED) = error {
            return .connectionRefused
        }
        return transportError(error, handshake: handshake)
    }

    static func transportError(posix code: POSIXErrorCode) -> TransportError {
        switch code {
        case .ECONNREFUSED:
            .connectionRefused
        case .ETIMEDOUT:
            .timedOut
        case .ECANCELED, .ECONNRESET, .ECONNABORTED, .EPIPE, .ENOTCONN:
            .closed
        default:
            .connectionFailed
        }
    }

    /// A TLS status. The peer closing or resetting the connection is `.closed`, even during the
    /// handshake: an Android TV that drops a connection must not look like one that refused our
    /// certificate with an alert (docs/protocols/androidtv.md section 9). Alerts and every other
    /// status are a failed handshake.
    static func transportError(tls status: OSStatus) -> TransportError {
        switch status {
        case -9805, -9806, -9816, -9844, -9852:
            // errSSLClosedGraceful, errSSLClosedAbort, errSSLClosedNoNotify, errSSLConnectionRefused
            // (the peer dropped the connection before answering), errSSLTransportReset
            .closed
        case -9853:  // errSSLNetworkTimeout
            .timedOut
        default:
            .tlsHandshakeFailed
        }
    }
}

/// Network.framework endpoints.
enum Endpoints {
    /// The host of an IP literal (brackets allowed for IPv6) or a name.
    static func host(_ text: String) -> NWEndpoint.Host {
        if text.hasPrefix("["), text.hasSuffix("]") {
            return NWEndpoint.Host(String(text.dropFirst().dropLast()))
        }
        return NWEndpoint.Host(text)
    }

    /// The port, or `TransportError.invalidURL` for port 0.
    static func port(_ value: UInt16) throws -> NWEndpoint.Port {
        guard value != 0, let port = NWEndpoint.Port(rawValue: value) else { throw TransportError.invalidURL }
        return port
    }
}
#endif
