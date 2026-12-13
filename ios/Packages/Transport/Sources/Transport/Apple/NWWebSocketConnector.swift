#if canImport(Network) && canImport(Security)
import Foundation
import Network

/// `WebSocketConnecting` on Network.framework (`NWProtocolWebSocket`): `ws` and `wss`, custom
/// headers, a connect timeout, ping replies, optional keep-alive checks and a clean close.
public struct NWWebSocketConnector: WebSocketConnecting {
    public struct Options: Hashable, Sendable {
        /// Liveness checks for every connection; off by default (see `WebSocketKeepAlive`). A
        /// request's `idleTimeout` replaces `keepAlive.silenceTimeout` for that connection.
        public var keepAlive: WebSocketKeepAlive
        /// Larger incoming messages fail the connection (defensive parsing).
        public var maximumMessageSize: Int
        /// A send the network stack has not taken by then ends the connection with `.timedOut`.
        public var sendTimeout: Duration

        public init(
            keepAlive: WebSocketKeepAlive = .none,
            maximumMessageSize: Int = 4 << 20,
            sendTimeout: Duration = TransportTiming.sendTimeout
        ) {
            self.keepAlive = keepAlive
            self.maximumMessageSize = maximumMessageSize
            self.sendTimeout = sendTimeout
        }
    }

    public var options: Options

    public init(options: Options = Options()) {
        self.options = options
    }

    public func connect(_ request: WebSocketRequest) async throws -> any WebSocketConnection {
        let endpoint = try URLEndpoint.webSocket(request.url)
        try HTTPHeaderRules.validate(request.headers)
        let record = TLSHandshakeRecord()
        let queue = DispatchQueue(label: "app.telemote.transport.websocket")
        var tls: NWProtocolTLS.Options?
        if endpoint.usesTLS {
            try request.trust.preflight(host: endpoint.host)
            tls = try TLSOptionsFactory.make(
                trust: request.trust,
                host: endpoint.host,
                identity: nil,
                record: record,
                queue: queue
            )
        }
        let parameters = NWParameters(tls: tls, tcp: TCPOptionsFactory.make(connectTimeout: request.connectTimeout))
        let webSocket = NWProtocolWebSocket.Options()
        // Pings are answered by NWWebSocketConnection itself, so that they count as signs of life.
        webSocket.autoReplyPing = false
        webSocket.maximumMessageSize = max(1, options.maximumMessageSize)
        if !request.headers.isEmpty {
            let headers = request.headers.sorted { $0.key < $1.key }.map { (name: $0.key, value: $0.value) }
            webSocket.setAdditionalHeaders(headers)
        }
        parameters.defaultProtocolStack.applicationProtocols.insert(webSocket, at: 0)
        let connection = NWConnection(to: .url(request.url), using: parameters)
        let driver = NWConnectionDriver(
            connection: connection,
            handshake: record,
            queue: queue,
            carriesWebSocket: true,
            sendTimeout: options.sendTimeout
        )
        var keepAlive = options.keepAlive
        if let idleTimeout = request.idleTimeout {
            keepAlive.silenceTimeout = idleTimeout
        }
        let socket = NWWebSocketConnection(driver: driver, keepAlive: keepAlive)
        // Receiving starts with the connection: a server that closes it during the upgrade is
        // reported only to a pending receive, never to the connection's state.
        try await driver.open(timeout: request.connectTimeout) {
            socket.startReceiving()
        }
        let peer = endpoint.usesTLS ? (record.accepted.value ?? PeerCertificates.leaf(of: connection)) : nil
        socket.opened(peerCertificate: peer)
        return socket
    }
}

/// A WebSocket, receiving from the start of its connection. Dropping it without `close()` cancels
/// the connection.
final class NWWebSocketConnection: WebSocketConnection {
    /// How long a receive that ended before the upgrade waits for the connection's state to say why.
    static let openingGrace = Duration.milliseconds(200)

    let messages: AsyncThrowingStream<WebSocketMessage, any Error>
    private let continuation: AsyncThrowingStream<WebSocketMessage, any Error>.Continuation
    private let driver: NWConnectionDriver
    private let peer = Locked<PeerCertificate?>(nil)
    private let monitor: Locked<KeepAliveMonitor>
    private let keepAliveTask = Locked<Task<Void, Never>?>(nil)

    var peerCertificate: PeerCertificate? { peer.value }

    init(driver: NWConnectionDriver, keepAlive: WebSocketKeepAlive) {
        let pair = AsyncThrowingStream<WebSocketMessage, any Error>.makeStream()
        messages = pair.stream
        continuation = pair.continuation
        self.driver = driver
        monitor = Locked(KeepAliveMonitor(keepAlive: keepAlive, now: .now))
        let sink = pair.continuation
        let task = keepAliveTask
        driver.onTermination { error in
            task.value?.cancel()
            if let error {
                sink.finish(throwing: error)
            } else {
                sink.finish()
            }
        }
    }

    deinit {
        keepAliveTask.value?.cancel()
        continuation.finish()
    }

    /// Starts receiving, as soon as the connection starts.
    func startReceiving() {
        receiveNext()
    }

    /// The upgrade is done: records the server's certificate and starts the keep-alive checks, whose
    /// clock starts now: the upgrade's own time is no silence.
    func opened(peerCertificate: PeerCertificate?) {
        peer.set(peerCertificate)
        monitor.withLock { $0 = KeepAliveMonitor(keepAlive: $0.keepAlive, now: .now) }
        startKeepAlive()
    }

    func send(_ message: WebSocketMessage) async throws {
        switch message {
        case .text(let text):
            try await driver.send(Data(text.utf8), as: .text)
        case .binary(let data):
            try await driver.send(data, as: .binary)
        }
    }

    /// Sends a close frame and closes. Returns within about a second even when the frame cannot go
    /// out, for example to a TV that stopped reading.
    func close() async {
        keepAliveTask.value?.cancel()
        if driver.connection.state == .ready {
            let connection = driver
            await withTaskGroup(of: Void.self) { group in
                group.addTask {
                    _ = try? await connection.send(nil, as: .close)
                }
                group.addTask {
                    _ = try? await Task.sleep(for: .seconds(1))
                }
                _ = await group.next()
                // The group waits for both children, and a send ignores task cancellation: only
                // cancelling the connection completes a send that is still pending.
                connection.terminate(with: nil)
                group.cancelAll()
            }
        }
        driver.terminate(with: nil)
    }

    private func receiveNext() {
        driver.connection.receiveMessage { [weak self] content, context, _, error in
            guard let self else { return }
            if let error {
                if driver.isOpening {
                    receiveEndedBeforeOpening(
                        NetworkErrors.webSocketOpeningError(error, handshake: driver.handshake),
                        ending: NetworkErrors.transportError(error, handshake: nil)
                    )
                } else {
                    driver.terminate(with: NetworkErrors.transportError(error, handshake: nil))
                }
                return
            }
            monitor.withLock { $0.noteActivity(at: .now) }
            let metadata =
                context?.protocolMetadata(definition: NWProtocolWebSocket.definition) as? NWProtocolWebSocket.Metadata
            switch metadata?.opcode {
            case .text:
                guard let text = String(data: content ?? Data(), encoding: .utf8) else {
                    driver.terminate(with: .connectionFailed)  // RFC 6455: invalid UTF-8 fails the connection
                    return
                }
                continuation.yield(.text(text))
            case .binary:
                continuation.yield(.binary(content ?? Data()))
            case .ping:
                driver.sendPong(content ?? Data())
            case .close, nil:
                if driver.isOpening {
                    receiveEndedBeforeOpening(.closed, ending: nil)
                } else {
                    driver.terminate(with: nil)
                }
                return
            default:
                break  // pongs and continuation frames
            }
            receiveNext()
        }
    }

    /// The input ended before the upgrade finished. The connection's state usually says why at the
    /// same moment (a TLS alert, a refused upgrade); when it has not within `openingGrace`, the server
    /// closed the connection during the upgrade, which Network.framework reports nowhere else. A
    /// socket that opened meanwhile ends with `ending`: its input is gone.
    private func receiveEndedBeforeOpening(_ failure: TransportError, ending: TransportError?) {
        let driver = self.driver
        let grace = Self.openingGrace
        Task {
            try? await Task.sleep(for: grace)
            if !driver.failOpening(with: failure) {
                driver.terminate(with: ending)
            }
        }
    }

    private func startKeepAlive() {
        guard let tick = monitor.value.keepAlive.tickInterval else { return }
        let task = Task { [weak self] in
            while !Task.isCancelled {
                do {
                    try await Task.sleep(for: tick)
                } catch {
                    return
                }
                guard let self else { return }
                switch monitor.withLock({ $0.action(at: .now) }) {
                case .wait:
                    break
                case .ping:
                    ping()
                case .timeOut:
                    driver.terminate(with: .timedOut)
                    return
                }
            }
        }
        keepAliveTask.set(task)
    }

    private func ping() {
        let activity = monitor
        driver.sendPing { error in
            // An unanswered ping is left to the silence watchdog.
            guard error == nil else { return }
            activity.withLock { $0.noteActivity(at: .now) }
        }
    }
}
#endif
