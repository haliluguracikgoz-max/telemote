#if canImport(Network) && canImport(Security)
import Foundation
import Network
import RemoteCore

/// What a frame sent through `NWConnectionDriver` is.
enum FrameKind: Sendable {
    /// Bytes on a TCP or TLS stream, or one UDP datagram.
    case bytes
    /// A WebSocket text message.
    case text
    /// A WebSocket binary message.
    case binary
    /// A WebSocket close frame with status 1000 (normal closure).
    case close
    /// A WebSocket pong, the answer to a ping.
    case pong
}

/// Runs one `NWConnection`: opens it with a timeout and task cancellation, reports once when it
/// fails or ends afterwards, and sends with a time limit.
final class NWConnectionDriver: @unchecked Sendable {
    // @unchecked: NWConnection is thread-safe and calls back on `queue`; the mutable state lives in
    // `opening`, `terminationHandler` and `endReason`, which are lock-protected.
    let connection: NWConnection
    let queue: DispatchQueue
    let handshake: TLSHandshakeRecord
    /// A WebSocket whose upgrade the server refuses fails to open with `.connectionRefused`.
    let carriesWebSocket: Bool
    /// How long a send may wait for Network.framework to take its data (see `send`).
    let sendTimeout: Duration
    private let opening = OneShot<Void>()
    private let terminationHandler = Locked<(@Sendable (TransportError?) -> Void)?>(nil)
    /// Why `terminate` ended the connection: sends still pending fail with it.
    private let endReason = Locked<TransportError?>(nil)

    init(
        connection: NWConnection,
        handshake: TLSHandshakeRecord,
        queue: DispatchQueue,
        carriesWebSocket: Bool = false,
        sendTimeout: Duration = TransportTiming.sendTimeout
    ) {
        self.connection = connection
        self.handshake = handshake
        self.queue = queue
        self.carriesWebSocket = carriesWebSocket
        self.sendTimeout = sendTimeout
    }

    deinit {
        connection.cancel()
    }

    /// Runs once when the open connection fails (with the error) or ends (nil).
    func onTermination(_ handler: @escaping @Sendable (TransportError?) -> Void) {
        terminationHandler.set(handler)
    }

    /// Whether `open` is still waiting for the connection.
    var isOpening: Bool { !opening.isResolved }

    /// Starts the connection and returns when it is ready. A connection that has to wait (no route,
    /// refused, local network access denied) fails at once instead: a remote must not hang.
    /// `whenStarted` runs right after the connection starts.
    func open(timeout: Duration, whenStarted: () -> Void = {}) async throws {
        connection.stateUpdateHandler = { [weak self] state in
            self?.handle(state)
        }
        let opening = self.opening
        try await withTaskCancellationHandler {
            connection.start(queue: queue)
            whenStarted()
            let timer = Task {
                do {
                    try await Task.sleep(for: timeout)
                } catch {
                    return
                }
                opening.resolve(.failure(TransportError.timedOut))
            }
            defer { timer.cancel() }
            do {
                try await opening.value()
            } catch {
                connection.cancel()
                throw error
            }
        } onCancel: {
            opening.resolve(.failure(CancellationError()))
        }
    }

    /// Makes a pending `open` fail with `error`; false when it has already returned or thrown.
    @discardableResult
    func failOpening(with error: TransportError) -> Bool {
        opening.resolve(.failure(error))
    }

    /// Cancels the connection and reports `error` to the termination handler, once. Sends still
    /// pending then fail with `error` (`.closed` when it is nil).
    func terminate(with error: TransportError?) {
        let handler: (@Sendable (TransportError?) -> Void)? = terminationHandler.withLock { current in
            let handler = current
            current = nil
            return handler
        }
        if handler != nil {
            endReason.set(error)
        }
        connection.cancel()
        handler?(error)
    }

    /// Sends `content` and returns once Network.framework has handed it to the network stack.
    /// Network.framework holds that back while the buffers to the peer are full. A send it has not
    /// taken within `sendTimeout` means the peer stopped reading: the send and the connection end
    /// with `.timedOut`, and so do the sends queued behind it. No caller waits forever.
    func send(_ content: Data?, as kind: FrameKind) async throws {
        let context = Self.context(for: kind)
        let handshake = self.handshake
        let endReason = self.endReason
        let sent = OneShot<Void>()
        connection.send(
            content: content,
            contentContext: context,
            isComplete: true,
            completion: .contentProcessed { error in
                guard let error else {
                    sent.resolve(.success(()))
                    return
                }
                sent.resolve(.failure(endReason.value ?? NetworkErrors.transportError(error, handshake: handshake)))
            }
        )
        queue.asyncAfter(deadline: .now() + sendTimeout.secondsValue) { [weak self] in
            if sent.resolve(.failure(TransportError.timedOut)) {
                self?.terminate(with: .timedOut)
            }
        }
        try await sent.value()
    }

    /// Answers a WebSocket ping with the same payload (RFC 6455 section 5.5.3). A failed send shows
    /// up as a connection failure.
    func sendPong(_ payload: Data) {
        connection.send(
            content: payload,
            contentContext: Self.context(for: .pong),
            isComplete: true,
            completion: .contentProcessed { _ in }
        )
    }

    /// Sends a WebSocket ping. `onPong` runs with nil when the pong arrives, or with the error.
    func sendPing(onPong: @escaping @Sendable (NWError?) -> Void) {
        let metadata = NWProtocolWebSocket.Metadata(opcode: .ping)
        metadata.setPongHandler(queue) { error in
            onPong(error)
        }
        let context = NWConnection.ContentContext(identifier: "ping", metadata: [metadata])
        connection.send(
            content: Data(),
            contentContext: context,
            isComplete: true,
            completion: .contentProcessed { _ in }
        )
    }

    private func handle(_ state: NWConnection.State) {
        switch state {
        case .ready:
            opening.resolve(.success(()))
        case .waiting(let error), .failed(let error):
            let failure = NetworkErrors.transportError(error, handshake: handshake)
            let openingFailure =
                carriesWebSocket ? NetworkErrors.webSocketOpeningError(error, handshake: handshake) : failure
            if !opening.resolve(.failure(openingFailure)) {
                terminate(with: failure)
            }
        case .cancelled:
            if !opening.resolve(.failure(TransportError.closed)) {
                terminate(with: nil)
            }
        default:
            break
        }
    }

    private static func context(for kind: FrameKind) -> NWConnection.ContentContext {
        switch kind {
        case .bytes:
            return .defaultMessage
        case .text:
            return NWConnection.ContentContext(
                identifier: "text",
                metadata: [NWProtocolWebSocket.Metadata(opcode: .text)]
            )
        case .binary:
            return NWConnection.ContentContext(
                identifier: "binary",
                metadata: [NWProtocolWebSocket.Metadata(opcode: .binary)]
            )
        case .close:
            let metadata = NWProtocolWebSocket.Metadata(opcode: .close)
            metadata.closeCode = .protocolCode(.normalClosure)
            return NWConnection.ContentContext(identifier: "close", metadata: [metadata])
        case .pong:
            return NWConnection.ContentContext(
                identifier: "pong",
                metadata: [NWProtocolWebSocket.Metadata(opcode: .pong)]
            )
        }
    }
}
#endif
