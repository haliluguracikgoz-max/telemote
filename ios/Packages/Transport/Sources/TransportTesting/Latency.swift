import Foundation
import Transport

/// Delays added around a transport, to test timeouts, slow TVs and the latency budget.
public struct InjectedLatency: Hashable, Sendable {
    /// Before a connection opens, or before an HTTP request or a datagram goes out.
    public var connect: Duration
    /// Before each message or byte chunk the adapter sends.
    public var send: Duration
    /// Before each message, byte chunk or HTTP response reaches the adapter.
    public var receive: Duration

    public init(connect: Duration = .zero, send: Duration = .zero, receive: Duration = .zero) {
        self.connect = connect
        self.send = send
        self.receive = receive
    }
}

/// Waits through a test's `pause` function; zero and negative delays return at once.
public typealias LatencyPause = @Sendable (Duration) async throws -> Void

enum LatencyDelay {
    static func wait(_ duration: Duration, _ pause: LatencyPause) async throws {
        guard duration > .zero else { return }
        try await pause(duration)
    }
}

// MARK: - WebSocket

/// Adds `latency` to every connection of `base`.
public struct LatencyWebSocketConnector: WebSocketConnecting {
    public let base: any WebSocketConnecting
    public let latency: InjectedLatency
    private let pause: LatencyPause

    public init(
        _ base: any WebSocketConnecting,
        latency: InjectedLatency,
        pause: @escaping LatencyPause = { try await Task.sleep(for: $0) }
    ) {
        self.base = base
        self.latency = latency
        self.pause = pause
    }

    public func connect(_ request: WebSocketRequest) async throws -> any WebSocketConnection {
        try await LatencyDelay.wait(latency.connect, pause)
        let connection = try await base.connect(request)
        return LatencyWebSocketConnection(connection, latency: latency, pause: pause)
    }
}

final class LatencyWebSocketConnection: WebSocketConnection {
    let messages: AsyncThrowingStream<WebSocketMessage, any Error>
    private let base: any WebSocketConnection
    private let latency: InjectedLatency
    private let pause: LatencyPause
    private let relay: Task<Void, Never>

    init(_ base: any WebSocketConnection, latency: InjectedLatency, pause: @escaping LatencyPause) {
        let relayed = AsyncThrowingStream.makeStream(of: WebSocketMessage.self, throwing: (any Error).self)
        messages = relayed.stream
        self.base = base
        self.latency = latency
        self.pause = pause
        relay = LatencyRelay.start(from: base.messages, to: relayed.continuation, delay: latency.receive, pause: pause)
    }

    deinit {
        relay.cancel()
    }

    var peerCertificate: PeerCertificate? { base.peerCertificate }

    func send(_ message: WebSocketMessage) async throws {
        try await LatencyDelay.wait(latency.send, pause)
        try await base.send(message)
    }

    func close() async {
        await base.close()
    }
}

// MARK: - Byte streams

/// Adds `latency` to every connection of `base`.
public struct LatencyStreamConnector: StreamConnecting {
    public let base: any StreamConnecting
    public let latency: InjectedLatency
    private let pause: LatencyPause

    public init(
        _ base: any StreamConnecting,
        latency: InjectedLatency,
        pause: @escaping LatencyPause = { try await Task.sleep(for: $0) }
    ) {
        self.base = base
        self.latency = latency
        self.pause = pause
    }

    public func connect(_ request: StreamRequest) async throws -> any StreamConnection {
        try await LatencyDelay.wait(latency.connect, pause)
        let connection = try await base.connect(request)
        return LatencyStreamConnection(connection, latency: latency, pause: pause)
    }
}

final class LatencyStreamConnection: StreamConnection {
    let incoming: AsyncThrowingStream<Data, any Error>
    private let base: any StreamConnection
    private let latency: InjectedLatency
    private let pause: LatencyPause
    private let relay: Task<Void, Never>

    init(_ base: any StreamConnection, latency: InjectedLatency, pause: @escaping LatencyPause) {
        let relayed = AsyncThrowingStream.makeStream(of: Data.self, throwing: (any Error).self)
        incoming = relayed.stream
        self.base = base
        self.latency = latency
        self.pause = pause
        relay = LatencyRelay.start(from: base.incoming, to: relayed.continuation, delay: latency.receive, pause: pause)
    }

    deinit {
        relay.cancel()
    }

    var peerCertificate: PeerCertificate? { base.peerCertificate }

    func send(_ data: Data) async throws {
        try await LatencyDelay.wait(latency.send, pause)
        try await base.send(data)
    }

    func close() async {
        await base.close()
    }
}

/// Forwards one stream to another with a delay before each element.
enum LatencyRelay {
    static func start<Element: Sendable>(
        from source: AsyncThrowingStream<Element, any Error>,
        to sink: AsyncThrowingStream<Element, any Error>.Continuation,
        delay: Duration,
        pause: @escaping LatencyPause
    ) -> Task<Void, Never> {
        let task = Task {
            do {
                for try await element in source {
                    try await LatencyDelay.wait(delay, pause)
                    sink.yield(element)
                }
                sink.finish()
            } catch {
                sink.finish(throwing: error)
            }
        }
        sink.onTermination = { _ in task.cancel() }
        return task
    }
}

// MARK: - HTTP and datagrams

/// Adds `latency` to every request of `base`: `connect` and `send` before it, `receive` after it.
public struct LatencyHTTPClient: HTTPClient {
    public let base: any HTTPClient
    public let latency: InjectedLatency
    private let pause: LatencyPause

    public init(
        _ base: any HTTPClient,
        latency: InjectedLatency,
        pause: @escaping LatencyPause = { try await Task.sleep(for: $0) }
    ) {
        self.base = base
        self.latency = latency
        self.pause = pause
    }

    public func send(_ request: HTTPRequest) async throws -> HTTPResponse {
        try await LatencyDelay.wait(latency.connect + latency.send, pause)
        let response = try await base.send(request)
        try await LatencyDelay.wait(latency.receive, pause)
        return response
    }
}

/// Adds `latency.connect + latency.send` before every datagram of `base`. Directed broadcast
/// stays available when `base` offers it.
public struct LatencyDatagramSender: DirectedBroadcastSending {
    public let base: any DatagramSending
    public let latency: InjectedLatency
    private let pause: LatencyPause

    public init(
        _ base: any DatagramSending,
        latency: InjectedLatency,
        pause: @escaping LatencyPause = { try await Task.sleep(for: $0) }
    ) {
        self.base = base
        self.latency = latency
        self.pause = pause
    }

    public func send(_ payload: Data, to host: String, port: UInt16) async throws {
        try await LatencyDelay.wait(latency.connect + latency.send, pause)
        try await base.send(payload, to: host, port: port)
    }

    public func directedBroadcastAddress(for host: String) -> String? {
        (base as? any DirectedBroadcastSending)?.directedBroadcastAddress(for: host)
    }

    public func sendBroadcast(_ payload: Data, to address: String, port: UInt16) async throws {
        guard let broadcaster = base as? any DirectedBroadcastSending else {
            throw TransportError.unsupportedOnThisPlatform
        }
        try await LatencyDelay.wait(latency.connect + latency.send, pause)
        try await broadcaster.sendBroadcast(payload, to: address, port: port)
    }
}
