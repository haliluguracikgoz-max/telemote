#if canImport(Network) && canImport(Security)
import Foundation
import Network
import Security

/// `StreamConnecting` on Network.framework: plain TCP, or TLS with the `ServerTrust` rules and an
/// optional client certificate for mutual TLS (Android TV Remote v2).
public struct NWStreamConnector: StreamConnecting {
    /// The largest chunk one read delivers.
    public static let readChunkSize = 65_536

    /// A send the network stack has not taken by then ends the connection with `.timedOut`.
    public var sendTimeout: Duration

    public init(sendTimeout: Duration = TransportTiming.sendTimeout) {
        self.sendTimeout = sendTimeout
    }

    public func connect(_ request: StreamRequest) async throws -> any StreamConnection {
        guard !request.host.isEmpty else { throw TransportError.invalidURL }
        let port = try Endpoints.port(request.port)
        let identity = try Self.secIdentity(of: request)
        let record = TLSHandshakeRecord()
        let queue = DispatchQueue(label: "app.telemote.transport.stream")
        var tls: NWProtocolTLS.Options?
        if let trust = request.tls {
            try trust.preflight(host: request.host)
            tls = try TLSOptionsFactory.make(
                trust: trust,
                host: request.host,
                identity: identity,
                record: record,
                queue: queue
            )
        }
        let parameters = NWParameters(tls: tls, tcp: TCPOptionsFactory.make(connectTimeout: request.connectTimeout))
        let connection = NWConnection(host: Endpoints.host(request.host), port: port, using: parameters)
        let driver = NWConnectionDriver(
            connection: connection,
            handshake: record,
            queue: queue,
            sendTimeout: sendTimeout
        )
        try await driver.open(timeout: request.connectTimeout)
        let peer = request.tls == nil ? nil : (record.accepted.value ?? PeerCertificates.leaf(of: connection))
        let stream = NWStreamConnection(driver: driver, peerCertificate: peer)
        stream.start()
        return stream
    }

    /// The Keychain identity behind the request's client certificate. A client certificate needs
    /// TLS, and on Apple platforms it must come from `KeychainClientIdentityProvider`.
    private static func secIdentity(of request: StreamRequest) throws -> SecIdentity? {
        guard let clientIdentity = request.clientIdentity else { return nil }
        guard request.tls != nil else { throw TransportError.invalidURL }
        guard let keychainIdentity = clientIdentity as? any SecIdentityProviding else {
            throw TransportError.unsupportedOnThisPlatform
        }
        return keychainIdentity.secIdentity
    }
}

/// An open TCP or TLS stream. Dropping it without `close()` cancels the connection.
final class NWStreamConnection: StreamConnection {
    let peerCertificate: PeerCertificate?
    let incoming: AsyncThrowingStream<Data, any Error>
    private let continuation: AsyncThrowingStream<Data, any Error>.Continuation
    private let driver: NWConnectionDriver

    init(driver: NWConnectionDriver, peerCertificate: PeerCertificate?) {
        let pair = AsyncThrowingStream<Data, any Error>.makeStream()
        incoming = pair.stream
        continuation = pair.continuation
        self.driver = driver
        self.peerCertificate = peerCertificate
        let sink = pair.continuation
        driver.onTermination { error in
            if let error {
                sink.finish(throwing: error)
            } else {
                sink.finish()
            }
        }
    }

    deinit {
        continuation.finish()
    }

    func start() {
        receiveNext()
    }

    func send(_ data: Data) async throws {
        try await driver.send(data, as: .bytes)
    }

    func close() async {
        driver.terminate(with: nil)
    }

    private func receiveNext() {
        driver.connection.receive(
            minimumIncompleteLength: 1,
            maximumLength: NWStreamConnector.readChunkSize
        ) { [weak self] content, _, isComplete, error in
            guard let self else { return }
            if let content, !content.isEmpty {
                continuation.yield(content)
            }
            if let error {
                driver.terminate(with: NetworkErrors.transportError(error, handshake: nil))
            } else if isComplete {
                driver.terminate(with: nil)
            } else {
                receiveNext()
            }
        }
    }
}
#endif
