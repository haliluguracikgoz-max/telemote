import Foundation
import Transport

/// One attempt to identify an LG webOS TV on one WebSocket endpoint: `hello`, then the optional
/// `getSystemInfo`. What it learned is kept even when the deadline cuts the second step short.
struct LGProbe: Sendable {
    enum Attempt: Sendable {
        case identified(DeviceCandidate)
        /// The port refused the connection: the host exists.
        case refused
        /// Something accepted the connection but did not answer like an LG TV.
        case responded
        case failed

        var outcome: BrandOutcome {
            switch self {
            case .identified(let candidate):
                return BrandOutcome(candidate: candidate, responded: true)
            case .refused:
                return .refusal
            case .responded:
                return BrandOutcome(candidate: nil, responded: true)
            case .failed:
                return BrandOutcome(candidate: nil, responded: false)
            }
        }
    }

    private typealias Messages = AsyncThrowingStream<WebSocketMessage, any Error>.Iterator

    let url: URL?
    let trust: ServerTrust
    let host: String
    let timeout: Duration

    func run(using connector: any WebSocketConnecting) async -> Attempt {
        guard let url else { return .failed }
        let state = LockedValue<Attempt>(.failed)
        let request = WebSocketRequest(url: url, trust: trust, connectTimeout: timeout)
        let host = self.host
        _ = await withDeadline(timeout) {
            await Self.exchange(request: request, host: host, connector: connector, state: state)
        }
        return state.value
    }

    private static func exchange(
        request: WebSocketRequest,
        host: String,
        connector: any WebSocketConnecting,
        state: LockedValue<Attempt>
    ) async {
        let connection: any WebSocketConnection
        do {
            connection = try await connector.connect(request)
        } catch let error as TransportError where error == .connectionRefused {
            state.set(.refused)
            return
        } catch {
            state.set(.failed)
            return
        }
        state.set(.responded)
        await identify(on: connection, host: host, state: state)
        await connection.close()
    }

    private static func identify(
        on connection: any WebSocketConnection,
        host: String,
        state: LockedValue<Attempt>
    ) async {
        var messages = connection.messages.makeAsyncIterator()
        do {
            try await connection.send(.text(LGHandshake.hello))
            guard let hello = try await nextHello(from: &messages) else { return }
            var candidate = CandidateFactory.lg(hello, modelName: nil, host: host)
            state.set(.identified(candidate))
            try await connection.send(.text(LGHandshake.systemInfoRequest))
            guard let model = try await nextModelName(from: &messages) else { return }
            candidate.model = model
            candidate.name = RankedName(model, rank: .model)
            state.set(.identified(candidate))
        } catch {
            return
        }
    }

    private static func nextHello(from messages: inout Messages) async throws -> LGHandshake.Hello? {
        for _ in 0..<8 {
            guard let message = try await messages.next() else { return nil }
            if case .text(let text) = message, let hello = LGHandshake.parseHello(text) {
                return hello
            }
        }
        return nil
    }

    private static func nextModelName(from messages: inout Messages) async throws -> String? {
        for _ in 0..<8 {
            guard let message = try await messages.next() else { return nil }
            guard case .text(let text) = message, LGHandshake.isSystemInfoReply(text) else { continue }
            return LGHandshake.modelName(fromSystemInfoReply: text)
        }
        return nil
    }
}
