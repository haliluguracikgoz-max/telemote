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

    /// A JSON fixture file as `FixtureJSON`.
    public static func json(_ relativePath: String) throws -> FixtureJSON {
        guard let value = FixtureJSON(parsing: try data(relativePath)) else {
            throw CocoaError(.propertyListReadCorrupt)
        }
        return value
    }

    /// A JSON fixture file decoded as `type`.
    public static func decode<T: Decodable>(_ type: T.Type, from relativePath: String) throws -> T {
        try JSONDecoder().decode(type, from: try data(relativePath))
    }

    /// The DER of the first certificate in a PEM file (`tools/mock-tvs/androidtv/certs/*.cert.pem`).
    public static func pemCertificate(_ relativePath: String) throws -> Data {
        let lines = try string(relativePath).split(whereSeparator: \.isNewline).map(String.init)
        guard let begin = lines.firstIndex(of: "-----BEGIN CERTIFICATE-----"),
            let end = lines[begin...].firstIndex(of: "-----END CERTIFICATE-----"),
            let der = Data(base64Encoded: lines[(begin + 1)..<end].joined())
        else { throw CocoaError(.fileReadCorruptFile) }
        return der
    }

    /// Bytes from hex text. Whitespace and colons are ignored; anything else must be hex digits.
    public static func bytes(hex: String) throws -> Data {
        let digits = hex.filter { !$0.isWhitespace && $0 != ":" }
        guard digits.count.isMultiple(of: 2), digits.allSatisfy(\.isHexDigit) else {
            throw CocoaError(.formatting)
        }
        var bytes = Data(capacity: digits.count / 2)
        var index = digits.startIndex
        while index < digits.endIndex {
            let next = digits.index(index, offsetBy: 2)
            guard let byte = UInt8(digits[index..<next], radix: 16) else { throw CocoaError(.formatting) }
            bytes.append(byte)
            index = next
        }
        return bytes
    }

    /// Lower-case hex of `data`.
    public static func hex(_ data: Data) -> String {
        let digits = Array("0123456789abcdef")
        return String(data.flatMap { [digits[Int($0 >> 4)], digits[Int($0 & 0x0F)]] })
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

    /// Every request, in order.
    public var requests: [StreamRequest] { log.withLock { $0 } }

    /// Host and port of every request, in order.
    public var requestedEndpoints: [String] { log.withLock { $0.map { "\($0.host):\($0.port)" } } }

    public func connect(_ request: StreamRequest) async throws -> any StreamConnection {
        log.withLock { $0.append(request) }
        return try await handler(request)
    }
}

// MARK: - Datagrams

/// Records datagrams instead of sending them. It also plays a sender that may broadcast:
/// `broadcastAddresses` maps a TV address to the directed broadcast address of its subnet.
public final class FakeDatagramSender: DirectedBroadcastSending {
    public struct Datagram: Hashable, Sendable {
        public var payload: Data
        public var host: String
        public var port: UInt16

        public init(payload: Data, host: String, port: UInt16) {
            self.payload = payload
            self.host = host
            self.port = port
        }
    }

    private let broadcastAddresses: [String: String]
    private let failure: (any Error)?
    private let log = Mutex<[Datagram]>([])
    private let broadcastLog = Mutex<[Datagram]>([])

    /// - Parameters:
    ///   - broadcastAddresses: TV address to directed broadcast address; empty means no broadcast.
    ///   - failure: When set, every send throws it (and records nothing).
    public init(broadcastAddresses: [String: String] = [:], failure: (any Error)? = nil) {
        self.broadcastAddresses = broadcastAddresses
        self.failure = failure
    }

    /// Unicast datagrams, in order.
    public var sent: [Datagram] { log.withLock { $0 } }

    /// Directed broadcast datagrams, in order.
    public var broadcasts: [Datagram] { broadcastLog.withLock { $0 } }

    public func send(_ payload: Data, to host: String, port: UInt16) async throws {
        if let failure {
            throw failure
        }
        log.withLock { $0.append(Datagram(payload: payload, host: host, port: port)) }
    }

    public func directedBroadcastAddress(for host: String) -> String? {
        broadcastAddresses[host]
    }

    public func sendBroadcast(_ payload: Data, to address: String, port: UInt16) async throws {
        if let failure {
            throw failure
        }
        broadcastLog.withLock { $0.append(Datagram(payload: payload, host: address, port: port)) }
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
