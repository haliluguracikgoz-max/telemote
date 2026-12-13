import Foundation
import Synchronization
import Transport

// Test doubles for the Transport contracts. Adapters are tested against these on Linux and macOS:
// a fake records what the adapter sends and lets the test (or a scripted responder) play the TV.

/// Files under the repository checkout, for tests (`shared/protocol-fixtures/...`).
public enum Fixtures {
    /// The repository root, found from this source file (`ios/Packages/Transport/Sources/TransportTesting`).
    public static let repositoryRoot: URL = {
        var url = URL(fileURLWithPath: #filePath)
        for _ in 0..<6 {
            url.deleteLastPathComponent()
        }
        return url
    }()

    public static func url(_ relativePath: String) -> URL {
        repositoryRoot.appendingPathComponent(relativePath)
    }

    public static func data(_ relativePath: String) throws -> Data {
        try Data(contentsOf: url(relativePath))
    }

    public static func string(_ relativePath: String) throws -> String {
        guard let text = String(bytes: try data(relativePath), encoding: .utf8) else {
            throw CocoaError(.fileReadInapplicableStringEncoding)
        }
        return text
    }
}

// MARK: - WebSocket

/// A fake WebSocket peer. `responder` answers each message the adapter sends; `receive(_:)` pushes
/// unsolicited messages from the "TV".
public final class FakeWebSocketConnection: WebSocketConnection {
    public let peerCertificate: PeerCertificate?
    public let messages: AsyncThrowingStream<WebSocketMessage, any Error>
    private let continuation: AsyncThrowingStream<WebSocketMessage, any Error>.Continuation
    private let responder: @Sendable (WebSocketMessage) -> [WebSocketMessage]
    private let log = Mutex<[WebSocketMessage]>([])
    private let isClosed = Mutex(false)

    public init(
        peerCertificate: PeerCertificate? = nil,
        responder: @escaping @Sendable (WebSocketMessage) -> [WebSocketMessage] = { _ in [] }
    ) {
        self.peerCertificate = peerCertificate
        self.responder = responder
        let (stream, continuation) = AsyncThrowingStream.makeStream(
            of: WebSocketMessage.self,
            throwing: (any Error).self
        )
        self.messages = stream
        self.continuation = continuation
    }

    /// Everything the adapter sent, in order.
    public var sent: [WebSocketMessage] { log.withLock { $0 } }

    /// Text frames the adapter sent, in order.
    public var sentText: [String] {
        sent.compactMap {
            if case .text(let text) = $0 { return text }
            return nil
        }
    }

    public var closed: Bool { isClosed.withLock { $0 } }

    public func send(_ message: WebSocketMessage) async throws {
        guard !closed else { throw TransportError.closed }
        log.withLock { $0.append(message) }
        for reply in responder(message) {
            continuation.yield(reply)
        }
    }

    /// Delivers a message from the TV.
    public func receive(_ message: WebSocketMessage) {
        continuation.yield(message)
    }

    /// Ends the incoming stream with an error (connection dropped).
    public func fail(_ error: any Error) {
        continuation.finish(throwing: error)
    }

    public func close() async {
        isClosed.withLock { $0 = true }
        continuation.finish()
    }
}

/// Hands out connections chosen by the test and records every request.
public final class FakeWebSocketConnector: WebSocketConnecting {
    private let handler: @Sendable (WebSocketRequest) async throws -> any WebSocketConnection
    private let log = Mutex<[WebSocketRequest]>([])

    public init(_ handler: @escaping @Sendable (WebSocketRequest) async throws -> any WebSocketConnection) {
        self.handler = handler
    }

    public var requests: [WebSocketRequest] { log.withLock { $0 } }

    public func connect(_ request: WebSocketRequest) async throws -> any WebSocketConnection {
        log.withLock { $0.append(request) }
        return try await handler(request)
    }
}

// MARK: - HTTP

/// Answers requests with a handler and records them.
public final class FakeHTTPClient: HTTPClient {
    private let handler: @Sendable (HTTPRequest) async throws -> HTTPResponse
    private let log = Mutex<[HTTPRequest]>([])

    public init(_ handler: @escaping @Sendable (HTTPRequest) async throws -> HTTPResponse) {
        self.handler = handler
    }

    public var requests: [HTTPRequest] { log.withLock { $0 } }

    public func send(_ request: HTTPRequest) async throws -> HTTPResponse {
        log.withLock { $0.append(request) }
        let response = try await handler(request)
        guard response.body.count <= request.maximumResponseBytes else { throw TransportError.responseTooLarge }
        return response
    }
}

// MARK: - Byte streams

/// A fake TCP/TLS peer, like `FakeWebSocketConnection` but for raw bytes.
public final class FakeStreamConnection: StreamConnection {
    public let peerCertificate: PeerCertificate?
    public let incoming: AsyncThrowingStream<Data, any Error>
    private let continuation: AsyncThrowingStream<Data, any Error>.Continuation
    private let responder: @Sendable (Data) -> [Data]
    private let log = Mutex<[Data]>([])
    private let isClosed = Mutex(false)

    public init(
        peerCertificate: PeerCertificate? = nil,
        responder: @escaping @Sendable (Data) -> [Data] = { _ in [] }
    ) {
        self.peerCertificate = peerCertificate
        self.responder = responder
        let (stream, continuation) = AsyncThrowingStream.makeStream(of: Data.self, throwing: (any Error).self)
        self.incoming = stream
        self.continuation = continuation
    }

    /// Every chunk the adapter sent, in order.
    public var sent: [Data] { log.withLock { $0 } }

    public var closed: Bool { isClosed.withLock { $0 } }

    public func send(_ data: Data) async throws {
        guard !closed else { throw TransportError.closed }
        log.withLock { $0.append(data) }
        for reply in responder(data) {
            continuation.yield(reply)
        }
    }

    /// Delivers bytes from the TV.
    public func receive(_ data: Data) {
        continuation.yield(data)
    }

    public func fail(_ error: any Error) {
        continuation.finish(throwing: error)
    }

    public func close() async {
        isClosed.withLock { $0 = true }
        continuation.finish()
    }
}

/// Hands out stream connections chosen by the test and records every request.
public final class FakeStreamConnector: StreamConnecting {
    private let handler: @Sendable (StreamRequest) async throws -> any StreamConnection
    private let log = Mutex<[StreamRequest]>([])

    public init(_ handler: @escaping @Sendable (StreamRequest) async throws -> any StreamConnection) {
        self.handler = handler
    }

    /// Host and port of every request, in order.
    public var requestedEndpoints: [String] { log.withLock { $0.map { "\($0.host):\($0.port)" } } }

    public func connect(_ request: StreamRequest) async throws -> any StreamConnection {
        log.withLock { $0.append(request) }
        return try await handler(request)
    }
}

// MARK: - Datagrams

/// Records datagrams instead of sending them.
public final class FakeDatagramSender: DatagramSending {
    public struct Datagram: Hashable, Sendable {
        public var payload: Data
        public var host: String
        public var port: UInt16
    }

    private let log = Mutex<[Datagram]>([])

    public init() {}

    public var sent: [Datagram] { log.withLock { $0 } }

    public func send(_ payload: Data, to host: String, port: UInt16) async throws {
        log.withLock { $0.append(Datagram(payload: payload, host: host, port: port)) }
    }
}

// MARK: - Client identities

/// A client identity with a fixed certificate (tests use a certificate from the fixtures).
public struct FakeClientIdentity: ClientIdentity, Hashable {
    public var certificateDER: Data

    public init(certificateDER: Data) {
        self.certificateDER = certificateDER
    }
}

/// Hands out one identity per label, made by `make`, and records deletions.
public final class FakeClientIdentityProvider: ClientIdentityProviding {
    private let make: @Sendable (_ label: String, _ commonName: String) throws -> any ClientIdentity
    private let identities = Mutex<[String: any ClientIdentity]>([:])
    private let deletions = Mutex<[String]>([])

    public init(make: @escaping @Sendable (_ label: String, _ commonName: String) throws -> any ClientIdentity) {
        self.make = make
    }

    /// Labels passed to `deleteIdentity`, in order.
    public var deletedLabels: [String] { deletions.withLock { $0 } }

    public func identity(label: String, commonName: String) async throws -> any ClientIdentity {
        if let existing = identities.withLock({ $0[label] }) {
            return existing
        }
        let created = try make(label, commonName)
        identities.withLock { $0[label] = created }
        return created
    }

    public func deleteIdentity(label: String) async throws {
        _ = identities.withLock { $0.removeValue(forKey: label) }
        deletions.withLock { $0.append(label) }
    }
}
