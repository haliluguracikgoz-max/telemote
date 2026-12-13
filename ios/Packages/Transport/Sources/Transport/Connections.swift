import Foundation

// Transport contracts. Protocol adapters depend only on these protocols, so they are unit tested
// on Linux with fakes that replay `shared/protocol-fixtures`. The Apple implementations
// (Network.framework, URLSession) sit behind `#if canImport(Network)` in this package.

// MARK: - WebSocket

public enum WebSocketMessage: Hashable, Sendable {
    case text(String)
    case binary(Data)
}

public struct WebSocketRequest: Hashable, Sendable {
    public var url: URL
    public var trust: ServerTrust
    public var headers: [String: String]
    public var connectTimeout: Duration
    /// Silence limit, counted from when `connect` returns. The transport answers the server's
    /// pings itself, and once no frame at all (data, ping or pong) has arrived for this long it
    /// fails `messages` with `TransportError.timedOut` and closes the socket. For servers that
    /// ping but never answer client pings (Samsung, `docs/protocols/samsung.md` §4.3).
    /// `nil`: no limit. Fakes ignore it; tests simulate the timeout by failing the stream with
    /// `TransportError.timedOut`.
    public var idleTimeout: Duration?

    public init(
        url: URL,
        trust: ServerTrust = .system,
        headers: [String: String] = [:],
        connectTimeout: Duration = .seconds(5),
        idleTimeout: Duration? = nil
    ) {
        self.url = url
        self.trust = trust
        self.headers = headers
        self.connectTimeout = connectTimeout
        self.idleTimeout = idleTimeout
    }
}

public protocol WebSocketConnection: Sendable {
    /// The server certificate, for `wss://` connections.
    var peerCertificate: PeerCertificate? { get }
    /// Incoming messages (single consumer). Finishes when the socket closes; throws on failure.
    var messages: AsyncThrowingStream<WebSocketMessage, any Error> { get }
    /// Returns once the message is handed to the network stack. Throws `TransportError.timedOut`
    /// after `TransportTiming.sendTimeout` when the peer stopped reading; that also ends the connection.
    func send(_ message: WebSocketMessage) async throws
    func close() async
}

public protocol WebSocketConnecting: Sendable {
    func connect(_ request: WebSocketRequest) async throws -> any WebSocketConnection
}

// MARK: - HTTP

public struct HTTPRequest: Hashable, Sendable {
    public enum Method: String, Hashable, Sendable {
        case get = "GET"
        case post = "POST"
        case put = "PUT"
        case delete = "DELETE"
    }

    public var method: Method
    public var url: URL
    public var headers: [String: String]
    public var body: Data?
    public var timeout: Duration
    public var trust: ServerTrust
    /// Larger responses fail with `TransportError.responseTooLarge` (defensive parsing).
    public var maximumResponseBytes: Int

    public init(
        method: Method = .get,
        url: URL,
        headers: [String: String] = [:],
        body: Data? = nil,
        timeout: Duration = .seconds(5),
        trust: ServerTrust = .system,
        maximumResponseBytes: Int = 2_000_000
    ) {
        self.method = method
        self.url = url
        self.headers = headers
        self.body = body
        self.timeout = timeout
        self.trust = trust
        self.maximumResponseBytes = maximumResponseBytes
    }
}

public struct HTTPResponse: Hashable, Sendable {
    public var status: Int
    /// Header names are lower-cased.
    public var headers: [String: String]
    public var body: Data

    public init(status: Int, headers: [String: String] = [:], body: Data = Data()) {
        self.status = status
        self.headers = headers
        self.body = body
    }
}

public protocol HTTPClient: Sendable {
    func send(_ request: HTTPRequest) async throws -> HTTPResponse
}

// MARK: - Byte streams (TCP / TLS with an optional client certificate)

/// A client certificate with its private key for mutual TLS (Android TV Remote v2). On Apple
/// platforms the implementation wraps a Keychain identity.
public protocol ClientIdentity: Sendable {
    /// DER-encoded X.509 certificate (its RSA public key feeds the Android TV pairing secret).
    var certificateDER: Data { get }
}

/// Creates and keeps client identities. The Apple implementation generates an RSA 2048 key in the
/// Keychain (shared access group) and a self-signed certificate for it; it is never exported.
public protocol ClientIdentityProviding: Sendable {
    /// The identity stored under `label`, created when missing. `commonName` is only used when
    /// creating it (e.g. "Telemote"; it is shown on some TVs).
    func identity(label: String, commonName: String) async throws -> any ClientIdentity
    /// Deletes the identity (unpairing, account deletion, reset).
    func deleteIdentity(label: String) async throws
}

public struct StreamRequest: Sendable {
    public var host: String
    public var port: UInt16
    /// nil for plain TCP.
    public var tls: ServerTrust?
    public var clientIdentity: (any ClientIdentity)?
    public var connectTimeout: Duration

    public init(
        host: String,
        port: UInt16,
        tls: ServerTrust? = nil,
        clientIdentity: (any ClientIdentity)? = nil,
        connectTimeout: Duration = .seconds(5)
    ) {
        self.host = host
        self.port = port
        self.tls = tls
        self.clientIdentity = clientIdentity
        self.connectTimeout = connectTimeout
    }
}

public protocol StreamConnection: Sendable {
    var peerCertificate: PeerCertificate? { get }
    /// Incoming bytes (single consumer); chunk boundaries are arbitrary.
    var incoming: AsyncThrowingStream<Data, any Error> { get }
    /// Returns once the data is handed to the network stack. Throws `TransportError.timedOut`
    /// after `TransportTiming.sendTimeout` when the peer stopped reading; that also ends the connection.
    func send(_ data: Data) async throws
    func close() async
}

public protocol StreamConnecting: Sendable {
    func connect(_ request: StreamRequest) async throws -> any StreamConnection
}

// MARK: - Datagrams

public protocol DatagramSending: Sendable {
    /// Sends one unicast UDP datagram (no multicast entitlement needed).
    func send(_ payload: Data, to host: String, port: UInt16) async throws
}

// MARK: - Errors

/// Transport failures. Adapters map them to `TVError` for the UI.
public enum TransportError: Error, Hashable, Sendable {
    case invalidURL
    case connectionFailed
    case connectionRefused
    case timedOut
    case closed
    case tls(TOFUFailure)
    case tlsHandshakeFailed
    case responseTooLarge
    case unsupportedOnThisPlatform
}
