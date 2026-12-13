import Foundation
import RemoteCore
import Transport

extension TVError {
    /// Maps any error an adapter meets (transport, decoding, cancellation) to the `TVError` the UI
    /// shows. The associated text stays static: never a payload, address or token.
    public init(mapping error: any Error) {
        switch error {
        case let error as TVError:
            self = error
        case let error as TransportError:
            self = TVError(transport: error)
        case is CancellationError:
            self = .cancelled
        case is DecodingError:
            self = .protocolViolation("Undecodable message")
        default:
            self = .unreachable
        }
    }

    /// The `TVError` for a transport failure.
    public init(transport error: TransportError) {
        switch error {
        case .invalidURL, .connectionFailed, .closed:
            self = .unreachable
        case .connectionRefused:
            self = .connectionRefused
        case .timedOut:
            self = .timedOut
        case .tls(.certificateChanged):
            self = .certificateChanged
        case .tls(.untrustedHost):
            self = .untrustedHost
        case .tlsHandshakeFailed:
            self = .protocolViolation("TLS handshake failed")
        case .responseTooLarge:
            self = .protocolViolation("Response too large")
        case .unsupportedOnThisPlatform:
            self = .unsupported
        }
    }
}
