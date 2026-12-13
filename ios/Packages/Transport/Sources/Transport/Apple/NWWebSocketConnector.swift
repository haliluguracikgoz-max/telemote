#if canImport(Network) && canImport(Security)
import Foundation
import Network

/// `WebSocketConnecting` on Network.framework (`NWProtocolWebSocket`): `ws` and `wss`, custom
/// headers, a connect timeout, automatic ping replies, keep-alive pings and a clean close.
public struct NWWebSocketConnector: WebSocketConnecting {
    public struct Options: Hashable, Sendable {
        /// How often to ping an idle TV; nil turns keep-alive pings off.
        public var pingInterval: Duration?
        /// When true, a ping still unanswered when the next one is due fails the connection with
        /// `TransportError.timedOut`. Off by default: some TVs never answer pings.
        public var requiresPong: Bool
        /// Larger incoming messages fail the connection (defensive parsing).
        public var maximumMessageSize: Int

        public init(
            pingInterval: Duration? = .seconds(20),
            requiresPong: Bool = false,
            maximumMessageSize: Int = 4 << 20
        ) {
            self.pingInterval = pingInterval
            self.requiresPong = requiresPong
            self.maximumMessageSize = maximumMessageSize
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
        webSocket.autoReplyPing = true
        webSocket.maximumMessageSize = max(1, options.maximumMessageSize)
        if !request.headers.isEmpty {
            let headers = request.headers.sorted { $0.key < $1.key }.map { (name: $0.key, value: $0.value) }
            webSocket.setAdditionalHeaders(headers)
        }
        parameters.defaultProtocolStack.applicationProtocols.insert(webSocket, at: 0)
        let connection = NWConnection(to: .url(request.url), using: parameters)
        let driver = NWConnectionDriver(connection: connection, handshake: record, queue: queue)
        try await driver.open(timeout: request.connectTimeout)
        let peer = endpoint.usesTLS ? (record.accepted.value ?? PeerCertificates.leaf(of: connection)) : nil
        let socket = NWWebSocketConnection(driver: driver, peerCertificate: peer, options: options)
        socket.start()
        return socket
    }
}

/// An open WebSocket. Dropping it without `close()` cancels the connection.
final class NWWebSocketConnection: WebSocketConnection {
    let peerCertificate: PeerCertificate?
    let messages: AsyncThrowingStream<WebSocketMessage, any Error>
    private let continuation: AsyncThrowingStream<WebSocketMessage, any Error>.Continuation
    private let driver: NWConnectionDriver
    private let options: NWWebSocketConnector.Options
    private let keepAlive = Locked<Task<Void, Never>?>(nil)
    private let pongPending = Locked(false)

    init(driver: NWConnectionDriver, peerCertificate: PeerCertificate?, options: NWWebSocketConnector.Options) {
        let pair = AsyncThrowingStream<WebSocketMessage, any Error>.makeStream()
        messages = pair.stream
        continuation = pair.continuation
        self.driver = driver
        self.peerCertificate = peerCertificate
        self.options = options
        let sink = pair.continuation
        let keepAlive = self.keepAlive
        driver.onTermination { error in
            keepAlive.value?.cancel()
            if let error {
                sink.finish(throwing: error)
            } else {
                sink.finish()
            }
        }
    }

    deinit {
        keepAlive.value?.cancel()
        continuation.finish()
    }

    func start() {
        receiveNext()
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

    func close() async {
        keepAlive.value?.cancel()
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
                group.cancelAll()
            }
        }
        driver.terminate(with: nil)
    }

    private func receiveNext() {
        driver.connection.receiveMessage { [weak self] content, context, _, error in
            guard let self else { return }
            if let error {
                driver.terminate(with: NetworkErrors.transportError(error, handshake: nil))
                return
            }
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
            case .close, nil:
                driver.terminate(with: nil)
                return
            default:
                break  // ping, pong and continuation frames: the framework handles them
            }
            receiveNext()
        }
    }

    private func startKeepAlive() {
        guard let interval = options.pingInterval, interval > .zero else { return }
        let requiresPong = options.requiresPong
        let task = Task { [weak self] in
            while !Task.isCancelled {
                do {
                    try await Task.sleep(for: interval)
                } catch {
                    return
                }
                guard let self else { return }
                if requiresPong, pongPending.value {
                    driver.terminate(with: .timedOut)
                    return
                }
                ping()
            }
        }
        keepAlive.set(task)
    }

    private func ping() {
        let pending = pongPending
        let connection = driver
        pending.set(true)
        connection.sendPing { error in
            if let error {
                connection.terminate(with: NetworkErrors.transportError(error, handshake: nil))
            } else {
                pending.set(false)
            }
        }
    }
}
#endif
