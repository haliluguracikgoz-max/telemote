#if canImport(Network) && os(macOS)
import Foundation
import Testing

@testable import Transport

// A TV that stops reading must not hold a send or a close for ever: once the buffers between the
// phone and the TV are full, Network.framework takes no more data, and only the transport's own
// limits end the wait. The session manager then reconnects.

@Suite("A peer that stops reading", .enabled(if: Integration.isEnabled), .timeLimit(.minutes(1)))
struct StalledPeerTests {
    /// How the client talks to the peer.
    enum Kind: String, Sendable, CustomTestStringConvertible {
        case stream
        case webSocket

        var testDescription: String { rawValue }

        /// The peer never reads; a WebSocket peer first accepts the upgrade.
        var peer: HandshakeBreaker.Behavior {
            self == .stream ? .ignore : .upgradeThenIgnore
        }
    }

    static let kinds: [Kind] = [.stream, .webSocket]
    /// Sent again and again until the buffers between client and peer are full.
    static let chunk = Data(repeating: 0x5A, count: 65_536)
    /// The buffers hold a few megabytes: a send stalls long before this much went out.
    static let cap = 64 << 20
    /// How long filling the buffers may take on a busy runner.
    static let fillAllowance = Duration.seconds(3)
    /// A loopback send takes well under a millisecond: one still waiting after this has stalled.
    static let stalledAfter = Duration.milliseconds(300)
    /// Room for a busy runner on top of a limit.
    static let slack = Duration.seconds(2)

    /// A send stuck behind full buffers fails with `.timedOut` at `TransportTiming.sendTimeout`,
    /// and the connection ends with the same error, so the session manager reconnects.
    @Test(arguments: kinds)
    func aStalledSendTimesOut(_ kind: Kind) async throws {
        let server = try await HandshakeBreaker.started(kind.peer)
        defer { server.stop() }
        let link = try await Link.connect(kind, port: server.port)
        defer { link.closeLater() }
        let flood = Flood(sending: Self.chunk, upTo: Self.cap, with: link.send)
        let limit = TransportTiming.sendTimeout
        let finished = await Self.poll(upTo: Self.fillAllowance + limit + Self.slack) {
            flood.outcome.value != nil
        }
        guard finished, let outcome = flood.outcome.value else {
            Issue.record("a stalled send did not end; the server saw \(server.events.value)")
            return
        }
        #expect(outcome.bytes > 0, "\(outcome)")
        #expect((outcome.error as? TransportError) == .timedOut, "\(outcome)")
        #expect(outcome.duration >= limit - .milliseconds(50), "\(outcome)")
        #expect(outcome.duration < limit + Self.slack, "\(outcome)")
        let end = await link.ended(within: .seconds(1))
        if case .failure(let error)? = end {
            #expect((error as? TransportError) == .timedOut, "the connection failed with \(error)")
        } else {
            Issue.record("the connection ended with \(String(describing: end))")
        }
    }

    /// `close()` returns within its own limit while a send is stuck: at once for a stream, after a
    /// second's try at a close frame for a WebSocket. The stuck send then fails as closed, before
    /// its own limit.
    @Test(arguments: kinds)
    func closeEndsAStalledSend(_ kind: Kind) async throws {
        let server = try await HandshakeBreaker.started(kind.peer)
        defer { server.stop() }
        let link = try await Link.connect(kind, port: server.port)
        let flood = Flood(sending: Self.chunk, upTo: Self.cap, with: link.send)
        let stalled = await Self.poll(upTo: Self.fillAllowance) { flood.pending >= Self.stalledAfter }
        guard stalled, flood.outcome.value == nil else {
            let outcome = String(describing: flood.outcome.value)
            Issue.record("no send stalled: \(outcome); the server saw \(server.events.value)")
            link.closeLater()
            return
        }
        let closeLimit: Duration = kind == .stream ? .zero : .seconds(1)
        let start = ContinuousClock.now
        let closed = Locked<Duration?>(nil)
        Task {
            await link.close()
            closed.set(start.duration(to: .now))
        }
        let returned = await Self.poll(upTo: closeLimit + Self.slack) { closed.value != nil }
        #expect(returned, "close() did not return within \(closeLimit + Self.slack)")
        let sendEnded = await Self.poll(upTo: Self.slack) { flood.outcome.value != nil }
        #expect(sendEnded, "the stalled send did not end after close()")
        if let outcome = flood.outcome.value {
            #expect((outcome.error as? TransportError) == .closed, "\(outcome)")
            #expect(outcome.duration < TransportTiming.sendTimeout, "\(outcome)")
        }
    }

    /// The WebSocket peer answers the upgrade with RFC 6455's own example (section 1.3).
    @Test func theUpgradeAnswerFollowsRFC6455() {
        let request = "GET /chat HTTP/1.1\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n"
        #expect(HandshakeBreaker.webSocketAccept(for: Data(request.utf8)) == "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=")
    }

    /// Checks `condition` every 20 ms until it holds or `limit` passes; returns whether it held.
    static func poll(upTo limit: Duration, until condition: () -> Bool) async -> Bool {
        let deadline = ContinuousClock.now.advanced(by: limit)
        while !condition() {
            guard ContinuousClock.now < deadline else { return false }
            try? await Task.sleep(for: .milliseconds(20))
        }
        return true
    }
}

/// Sends one chunk after another from a task of its own, until a send fails or `cap` bytes went
/// out. Tests watch it instead of awaiting it, so a send that never ends cannot hang them.
final class Flood: Sendable {
    struct Outcome: Sendable, CustomStringConvertible {
        /// Why the last send failed; nil when the cap was reached.
        var error: (any Error)?
        /// How long the last send took.
        var duration: Duration
        /// The bytes sent before it.
        var bytes: Int

        var description: String {
            let result = error.map { "failed with \($0)" } ?? "succeeded"
            return "after \(bytes) bytes, a send took \(duration) and \(result)"
        }
    }

    /// The last send's result; nil while sends go on.
    let outcome = Locked<Outcome?>(nil)
    private let pendingSince = Locked<ContinuousClock.Instant?>(nil)

    init(sending chunk: Data, upTo cap: Int, with send: @escaping @Sendable (Data) async throws -> Void) {
        let outcome = self.outcome
        let pendingSince = self.pendingSince
        Task {
            var bytes = 0
            var failure: (any Error)?
            var duration = Duration.zero
            while failure == nil, bytes < cap {
                let start = ContinuousClock.now
                pendingSince.set(start)
                do {
                    try await send(chunk)
                    bytes += chunk.count
                } catch {
                    failure = error
                }
                duration = start.duration(to: .now)
                pendingSince.set(nil)
            }
            outcome.set(Outcome(error: failure, duration: duration, bytes: bytes))
        }
    }

    /// How long the send in flight has waited so far; zero between sends.
    var pending: Duration {
        pendingSince.value.map { $0.duration(to: .now) } ?? .zero
    }
}

/// A stream or a WebSocket to the peer, behind the same operations.
struct Link: Sendable {
    let send: @Sendable (Data) async throws -> Void
    let close: @Sendable () async -> Void
    /// How the incoming side ended: nil while it is open.
    let end: Locked<Result<Void, any Error>?>

    static func connect(_ kind: StalledPeerTests.Kind, port: UInt16) async throws -> Link {
        switch kind {
        case .stream:
            let stream = try await NWStreamConnector().connect(StreamRequest(host: "127.0.0.1", port: port))
            return Link(
                send: { try await stream.send($0) },
                close: { await stream.close() },
                end: watch(stream.incoming)
            )
        case .webSocket:
            guard let url = URL(string: "ws://127.0.0.1:\(port)/stall") else { throw TransportError.invalidURL }
            let request = WebSocketRequest(url: url, connectTimeout: .seconds(5))
            let socket = try await NWWebSocketConnector().connect(request)
            return Link(
                send: { try await socket.send(.binary($0)) },
                close: { await socket.close() },
                end: watch(socket.messages)
            )
        }
    }

    /// Reads `stream` to its end from a task of its own and records how it ended.
    static func watch<Element: Sendable>(
        _ stream: AsyncThrowingStream<Element, any Error>
    ) -> Locked<Result<Void, any Error>?> {
        let end = Locked<Result<Void, any Error>?>(nil)
        Task {
            do {
                for try await _ in stream {}
                end.set(.success(()))
            } catch {
                end.set(.failure(error))
            }
        }
        return end
    }

    /// Starts `close()` without waiting for it, for cleanup.
    func closeLater() {
        let close = self.close
        Task { await close() }
    }

    /// How the incoming side ended, waiting up to `limit` for it to end.
    func ended(within limit: Duration) async -> Result<Void, any Error>? {
        let end = self.end
        _ = await StalledPeerTests.poll(upTo: limit) { end.value != nil }
        return end.value
    }
}
#endif
