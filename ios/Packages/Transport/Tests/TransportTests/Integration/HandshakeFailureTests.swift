#if canImport(Network) && os(macOS)
import CryptoKit
import Foundation
import Network
import Testing

@testable import Transport

// A TV that refuses a connection during the TLS or WebSocket handshake must show the error at
// once, not at the connect timeout: the 2 s reconnect budget and quick pairing errors depend on it.

@Suite("Handshake failures on Network.framework", .enabled(if: Integration.isEnabled), .timeLimit(.minutes(1)))
struct HandshakeFailureTests {
    /// How the server refuses, and the error the connector must report.
    struct Refusal: Sendable, CustomTestStringConvertible {
        var behavior: HandshakeBreaker.Behavior
        var expected: TransportError

        var testDescription: String { "\(behavior): \(expected)" }
    }

    /// Long, so that only a failure the connector noticed by itself can beat it.
    static let connectTimeout = Duration.seconds(10)
    /// The reconnect budget (reconnect after foreground < 2 s).
    static let budget = Duration.seconds(2)

    /// Answers to a ClientHello. A dropped connection is `.closed` and an alert is a failed handshake,
    /// which the Android TV adapter tells apart (docs/protocols/androidtv.md section 9).
    static let tlsRefusals = [
        Refusal(behavior: .tlsAlert, expected: .tlsHandshakeFailed),
        Refusal(behavior: .close, expected: .closed),
        Refusal(behavior: .abort, expected: .closed),
    ]

    /// Answers to a WebSocket upgrade request.
    static let upgradeRefusals = [
        Refusal(behavior: .httpStatus(403), expected: .connectionRefused),
        Refusal(behavior: .httpStatus(404), expected: .connectionRefused),
        Refusal(behavior: .httpStatus(500), expected: .connectionRefused),
        Refusal(behavior: .httpStatus(503), expected: .connectionRefused),
        Refusal(behavior: .close, expected: .closed),
    ]

    @Test(arguments: tlsRefusals)
    func tlsStreams(_ refusal: Refusal) async throws {
        let server = try await HandshakeBreaker.started(refusal.behavior)
        defer { server.stop() }
        let request = StreamRequest(
            host: "127.0.0.1",
            port: server.port,
            tls: .trustOnFirstUse(pinnedSHA256: nil),
            connectTimeout: Self.connectTimeout
        )
        await Self.expectQuickFailure(refusal, server: server) {
            let connection = try await NWStreamConnector().connect(request)
            await connection.close()
        }
    }

    @Test(arguments: tlsRefusals)
    func secureWebSockets(_ refusal: Refusal) async throws {
        let server = try await HandshakeBreaker.started(refusal.behavior)
        defer { server.stop() }
        let url = try #require(URL(string: "wss://127.0.0.1:\(server.port)/api/v2"))
        let request = WebSocketRequest(
            url: url,
            trust: .trustOnFirstUse(pinnedSHA256: nil),
            connectTimeout: Self.connectTimeout
        )
        await Self.expectQuickFailure(refusal, server: server) {
            let connection = try await NWWebSocketConnector().connect(request)
            await connection.close()
        }
    }

    @Test(arguments: upgradeRefusals)
    func webSocketUpgrades(_ refusal: Refusal) async throws {
        let server = try await HandshakeBreaker.started(refusal.behavior)
        defer { server.stop() }
        let url = try #require(URL(string: "ws://127.0.0.1:\(server.port)/api/v2"))
        let request = WebSocketRequest(url: url, connectTimeout: Self.connectTimeout)
        await Self.expectQuickFailure(refusal, server: server) {
            let connection = try await NWWebSocketConnector().connect(request)
            await connection.close()
        }
    }

    /// A server that closes the connection during a WebSocket upgrade leaves Network.framework's
    /// connection state at preparing; `NWWebSocketConnector` notices through a receive it starts with
    /// the connection. This pins that platform behavior, and lists every callback when it changes.
    /// It waits up to the connect timeout: how quickly the connector notices is `webSocketUpgrades`'s
    /// concern, and a busy runner once kept this probe past the 2 s budget.
    @Test func aClosedUpgradeEndsAPendingReceive() async throws {
        let server = try await HandshakeBreaker.started(.close)
        defer { server.stop() }
        let url = try #require(URL(string: "ws://127.0.0.1:\(server.port)/api/v2"))
        let parameters = NWParameters.tcp
        parameters.defaultProtocolStack.applicationProtocols.insert(NWProtocolWebSocket.Options(), at: 0)
        let connection = NWConnection(to: .url(url), using: parameters)
        defer { connection.cancel() }
        let start = ContinuousClock.now
        let seen = Locked<[String]>([])
        let note: @Sendable (String) -> Void = { event in
            let elapsed = Int(start.duration(to: .now) / .milliseconds(1))
            seen.withLock { $0.append("\(elapsed) ms \(event)") }
        }
        let ended = OneShot<Void>()
        connection.stateUpdateHandler = { state in
            note("state \(state)")
            switch state {
            case .waiting, .failed, .cancelled:
                ended.resolve(.success(()))
            default:
                break
            }
        }
        connection.viabilityUpdateHandler = { viable in
            note("viable \(viable)")
        }
        connection.start(queue: DispatchQueue(label: "app.telemote.tests.upgrade-probe"))
        connection.receiveMessage { content, context, isComplete, error in
            let line =
                "receive \(content?.count ?? 0) bytes, final \(context?.isFinal ?? false), "
                + "complete \(isComplete), error \(String(describing: error))"
            note(line)
            ended.resolve(.success(()))
        }
        let timer = Task {
            try? await Task.sleep(for: Self.connectTimeout)
            ended.resolve(.failure(TransportError.timedOut))
        }
        defer { timer.cancel() }
        let noticed = (try? await ended.value()) != nil
        #expect(noticed, "Network.framework reported \(seen.value); the server saw \(server.events.value)")
    }

    /// Runs `connect`, which must fail with the refusal's error well within the budget, after the
    /// server answered as told.
    static func expectQuickFailure(
        _ refusal: Refusal,
        server: HandshakeBreaker,
        sourceLocation: SourceLocation = #_sourceLocation,
        _ connect: () async throws -> Void
    ) async {
        let clock = ContinuousClock()
        let start = clock.now
        var failure: (any Error)?
        do {
            try await connect()
        } catch {
            failure = error
        }
        let elapsed = start.duration(to: clock.now)
        let outcome = failure.map { String(describing: $0) } ?? "connected"
        let seen = server.events.value
        #expect(server.reacted.value, "the server saw \(seen)", sourceLocation: sourceLocation)
        #expect(
            (failure as? TransportError) == refusal.expected,
            "\(outcome); the server saw \(seen)",
            sourceLocation: sourceLocation
        )
        #expect(elapsed < budget, "took \(elapsed); the server saw \(seen)", sourceLocation: sourceLocation)
    }
}

@Suite("Network.framework error mapping")
struct NetworkErrorMappingTests {
    @Test func peerClosesAreClosedAndAlertsFailTheHandshake() {
        #expect(NetworkErrors.transportError(.tls(-9805), handshake: nil) == .closed)  // errSSLClosedGraceful
        #expect(NetworkErrors.transportError(.tls(-9806), handshake: nil) == .closed)  // errSSLClosedAbort
        #expect(NetworkErrors.transportError(.tls(-9816), handshake: nil) == .closed)  // errSSLClosedNoNotify
        #expect(NetworkErrors.transportError(.tls(-9844), handshake: nil) == .closed)  // errSSLConnectionRefused
        #expect(NetworkErrors.transportError(.tls(-9852), handshake: nil) == .closed)  // errSSLTransportReset
        #expect(NetworkErrors.transportError(.tls(-9853), handshake: nil) == .timedOut)  // errSSLNetworkTimeout
        #expect(NetworkErrors.transportError(.tls(-9824), handshake: nil) == .tlsHandshakeFailed)  // peer alert
        #expect(NetworkErrors.transportError(.tls(-9858), handshake: nil) == .tlsHandshakeFailed)  // handshake failed
    }

    @Test func anAbortedUpgradeIsARefusal() {
        let aborted = NWError.posix(.ECONNABORTED)
        #expect(NetworkErrors.webSocketOpeningError(aborted, handshake: nil) == .connectionRefused)
        #expect(NetworkErrors.transportError(aborted, handshake: nil) == .closed)
        #expect(NetworkErrors.webSocketOpeningError(.posix(.ECONNREFUSED), handshake: nil) == .connectionRefused)
        #expect(NetworkErrors.webSocketOpeningError(.tls(-9806), handshake: nil) == .closed)
        let record = TLSHandshakeRecord()
        record.rejection.set(.tls(.certificateChanged))
        #expect(NetworkErrors.webSocketOpeningError(aborted, handshake: record) == .tls(.certificateChanged))
    }
}

/// A loopback TCP server that breaks the handshake its client starts. It reads the first bytes (a
/// TLS ClientHello, a WebSocket upgrade or an HTTP request), answers with a TLS alert, an HTTP error,
/// a close, an abort or given bytes, and otherwise leaves the connection open until `stop()`. To
/// stall a client's sends, it never reads at all, or never again after accepting a WebSocket upgrade.
/// Events carry the milliseconds since the server was created.
final class HandshakeBreaker: @unchecked Sendable {
    // @unchecked: NWListener and NWConnection are thread-safe; mutable state is lock-protected.
    enum Behavior: Sendable, CustomStringConvertible {
        /// A fatal handshake_failure alert in answer to the ClientHello.
        case tlsAlert
        /// A close (FIN) once the first bytes arrive.
        case close
        /// An abortive close (`forceCancel`) once the first bytes arrive.
        case abort
        /// This HTTP status in answer to the whole upgrade request.
        case httpStatus(Int)
        /// No reading at all: the client's sends stall once the buffers between them are full.
        case ignore
        /// A WebSocket upgrade (101) in answer to the whole upgrade request, then no more reading.
        case upgradeThenIgnore
        /// These bytes in answer to the whole request head, then silence, or a close (FIN) when
        /// `thenClose`; no more reading.
        case answer(Data, thenClose: Bool)
        /// A WebSocket upgrade (101) in answer to the whole upgrade request, these bytes 300 ms
        /// later (once the client has opened), then silence; no more reading.
        case upgradeThenSend(Data)

        var description: String {
            switch self {
            case .tlsAlert:
                "TLS alert"
            case .close:
                "close"
            case .abort:
                "abort"
            case .httpStatus(let status):
                "HTTP \(status)"
            case .ignore:
                "never read"
            case .upgradeThenIgnore:
                "upgrade, then never read"
            case .answer(let bytes, let thenClose):
                "\(bytes.count) bytes" + (thenClose ? ", then close" : "")
            case .upgradeThenSend(let bytes):
                "upgrade, then \(bytes.count) bytes"
            }
        }
    }

    /// A TLS record: alert (21), version 1.2, length 2, fatal (2), handshake_failure (40).
    static let handshakeFailureAlert = Data([0x15, 0x03, 0x03, 0x00, 0x02, 0x02, 0x28])
    /// Reason phrases (RFC 9110) for the statuses the tests send.
    static let reasonPhrases = [
        401: "Unauthorized",
        403: "Forbidden",
        404: "Not Found",
        500: "Internal Server Error",
        503: "Service Unavailable",
    ]

    /// What the server saw and did, for failure messages.
    let events = Locked<[String]>([])
    /// Whether it answered a client as its behavior says.
    let reacted = Locked(false)
    private let behavior: Behavior
    private let listener: NWListener
    private let queue = DispatchQueue(label: "app.telemote.tests.handshake-breaker")
    private let connections = Locked<[NWConnection]>([])
    private let created = ContinuousClock.now

    init(_ behavior: Behavior) throws {
        self.behavior = behavior
        listener = try NWListener(using: .tcp, on: .any)
    }

    /// A server listening on a loopback port.
    static func started(_ behavior: Behavior) async throws -> HandshakeBreaker {
        let server = try HandshakeBreaker(behavior)
        try await server.start()
        return server
    }

    var port: UInt16 { listener.port?.rawValue ?? 0 }

    func start() async throws {
        let ready = OneShot<Void>()
        listener.stateUpdateHandler = { state in
            switch state {
            case .ready:
                ready.resolve(.success(()))
            case .failed(let error):
                ready.resolve(.failure(error))
            case .cancelled:
                ready.resolve(.failure(TransportError.closed))
            default:
                break
            }
        }
        listener.newConnectionHandler = { [weak self] connection in
            self?.accept(connection)
        }
        listener.start(queue: queue)
        try await ready.value()
    }

    func stop() {
        listener.cancel()
        for connection in connections.value {
            connection.cancel()
        }
    }

    private func accept(_ connection: NWConnection) {
        connections.withLock { $0.append(connection) }
        note("accepted")
        connection.start(queue: queue)
        if case .ignore = behavior {
            reacted.set(true)
        } else {
            receive(on: connection, buffered: Data())
        }
    }

    /// Records `event` with the milliseconds since the server was created.
    private func note(_ event: String) {
        let elapsed = Int(created.duration(to: .now) / .milliseconds(1))
        events.withLock { $0.append("\(elapsed) ms \(event)") }
    }

    private func receive(on connection: NWConnection, buffered: Data) {
        connection.receive(
            minimumIncompleteLength: 1,
            maximumLength: 65_536
        ) { [weak self] content, _, isComplete, error in
            guard let self else { return }
            var received = buffered
            if let content {
                received.append(content)
            }
            if let error {
                note("receive failed: \(error)")
            } else if hasEnough(received) {
                react(on: connection, to: received)
            } else if isComplete {
                note("the client closed")
            } else {
                receive(on: connection, buffered: received)
            }
        }
    }

    /// Whether `received` holds what the behavior answers: any bytes, or a whole HTTP request head.
    private func hasEnough(_ received: Data) -> Bool {
        switch behavior {
        case .httpStatus, .upgradeThenIgnore, .answer, .upgradeThenSend:
            return received.range(of: Data("\r\n\r\n".utf8)) != nil
        case .tlsAlert, .close, .abort, .ignore:
            return !received.isEmpty
        }
    }

    private func react(on connection: NWConnection, to received: Data) {
        note("\(behavior) after \(received.count) bytes")
        reacted.set(true)
        switch behavior {
        case .tlsAlert:
            connection.send(content: Self.handshakeFailureAlert, completion: .idempotent)
        case .close:
            connection.cancel()
        case .abort:
            connection.forceCancel()
        case .httpStatus(let status):
            let reason = Self.reasonPhrases[status] ?? "Error"
            let head = "HTTP/1.1 \(status) \(reason)\r\nContent-Length: 0\r\n\r\n"
            connection.send(content: Data(head.utf8), completion: .idempotent)
        case .upgradeThenIgnore:
            connection.send(content: Self.upgradeAnswer(to: received), completion: .idempotent)
        case .answer(let bytes, let thenClose):
            if thenClose {
                let finishing = NWConnection.ContentContext.finalMessage  // a FIN after the bytes
                connection.send(content: bytes, contentContext: finishing, isComplete: true, completion: .idempotent)
            } else {
                connection.send(content: bytes, completion: .idempotent)
            }
        case .upgradeThenSend(let bytes):
            connection.send(content: Self.upgradeAnswer(to: received), completion: .idempotent)
            queue.asyncAfter(deadline: .now() + 0.3) {
                connection.send(content: bytes, completion: .idempotent)
            }
        case .ignore:
            break
        }
    }

    /// A WebSocket upgrade (101) answering `request`, with its `Sec-WebSocket-Accept`.
    static func upgradeAnswer(to request: Data) -> Data {
        let head =
            "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
            + "Sec-WebSocket-Accept: \(webSocketAccept(for: request))\r\n\r\n"
        return Data(head.utf8)
    }

    /// The `Sec-WebSocket-Accept` answer to the upgrade request `head` (RFC 6455 section 4.2.2):
    /// empty when the request has no key, and the client then refuses the upgrade.
    static func webSocketAccept(for head: Data) -> String {
        let lines = String(bytes: head, encoding: .utf8)?.components(separatedBy: "\r\n") ?? []
        for line in lines {
            let parts = line.split(separator: ":", maxSplits: 1)
            guard parts.count == 2, parts[0].lowercased() == "sec-websocket-key" else { continue }
            let key = parts[1].trimmingCharacters(in: .whitespaces)
            let digest = Insecure.SHA1.hash(data: Data((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").utf8))
            return Data(digest).base64EncodedString()
        }
        return ""
    }
}
#endif
