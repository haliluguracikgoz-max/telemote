import Foundation
import Transport

/// One step of a scripted byte-stream conversation (TCP or TLS), seen from the TV.
public enum StreamScriptStep: Sendable {
    /// Wait until the adapter has sent exactly these bytes next. They may arrive split over several
    /// `send` calls or joined with the bytes of the next step.
    case expect(Data)
    /// Send bytes to the adapter.
    case reply(Data)
    /// Do nothing for this long (the connection's `pause` function does the waiting).
    case pause(Duration)
    /// End the connection cleanly: the adapter's byte stream finishes.
    case close
    /// Drop the connection: the adapter's byte stream throws the error.
    case fail(TransportError)
}

/// A TCP or TLS peer that follows a script, like `ScriptedWebSocketConnection` for raw bytes.
public final class ScriptedStreamConnection: StreamConnection {
    public let peerCertificate: PeerCertificate?
    public let incoming: AsyncThrowingStream<Data, any Error>
    private let progress: ScriptProgress<Data>
    private let inbox: AsyncThrowingStream<Data, any Error>.Continuation
    private let outbox: AsyncStream<Data>.Continuation
    private let runner: Task<Void, Never>

    /// - Parameters:
    ///   - strict: count bytes the adapter sends after the last step as violations.
    ///   - pause: how `.pause` steps wait. Pass `{ try await clock.sleep(for: $0) }` to use the
    ///     test's clock.
    public init(
        _ steps: [StreamScriptStep],
        peerCertificate: PeerCertificate? = nil,
        strict: Bool = true,
        pause: @escaping @Sendable (Duration) async throws -> Void = { try await Task.sleep(for: $0) }
    ) {
        let received = AsyncThrowingStream.makeStream(of: Data.self, throwing: (any Error).self)
        let sentBytes = AsyncStream.makeStream(of: Data.self)
        let progress = ScriptProgress<Data>()
        self.peerCertificate = peerCertificate
        self.progress = progress
        incoming = received.stream
        inbox = received.continuation
        outbox = sentBytes.continuation
        let script = StreamScriptRunner(inbox: received.continuation, progress: progress, pause: pause)
        runner = Task {
            await script.run(steps, adapterBytes: sentBytes.stream, strict: strict)
        }
    }

    deinit {
        runner.cancel()
        outbox.finish()
        inbox.finish()
    }

    /// Every chunk the adapter sent, in order.
    public var sent: [Data] { progress.sent }

    /// What went wrong, in order; empty when the adapter followed the script.
    public var violations: [String] { progress.violations }

    /// True once every step ran, or the script ended early (`.close`, `.fail`, or the adapter closed).
    public var isFinished: Bool { progress.isFinished }

    /// True once the adapter called `close()` or a `.close` or `.fail` step ran.
    public var closed: Bool { progress.isClosed }

    /// Returns once the script has finished.
    public func waitUntilFinished() async {
        await progress.waitUntilFinished()
    }

    /// Closes the connection as the adapter would, waits until the script has handled everything
    /// the adapter sent (and any pause in progress), and returns the violations. A step still
    /// waiting for the adapter counts as a violation.
    public func end() async -> [String] {
        await close()
        await runner.value
        return violations
    }

    public func send(_ data: Data) async throws {
        guard progress.record(data) else { throw TransportError.closed }
        outbox.yield(data)
    }

    public func close() async {
        progress.markClosed()
        outbox.finish()
        inbox.finish()
    }
}

/// Plays the steps of a byte-stream script.
struct StreamScriptRunner: Sendable {
    let inbox: AsyncThrowingStream<Data, any Error>.Continuation
    let progress: ScriptProgress<Data>
    let pause: @Sendable (Duration) async throws -> Void

    func run(_ steps: [StreamScriptStep], adapterBytes: AsyncStream<Data>, strict: Bool) async {
        var chunks = adapterBytes.makeAsyncIterator()
        var pending = Data()
        for (index, step) in steps.enumerated() {
            switch step {
            case .expect(let expected):
                while pending.count < expected.count {
                    guard let chunk = await chunks.next() else {
                        let wanted = ScriptDescription.hex(expected)
                        let got = ScriptDescription.hex(pending)
                        progress.violate("step \(index + 1): expected \(wanted), but the adapter closed after \(got)")
                        progress.finish()
                        return
                    }
                    pending.append(chunk)
                }
                let actual = Data(pending.prefix(expected.count))
                pending = Data(pending.dropFirst(expected.count))
                if actual != expected {
                    let wanted = ScriptDescription.hex(expected)
                    progress.violate("step \(index + 1): expected \(wanted), got \(ScriptDescription.hex(actual))")
                }
            case .reply(let data):
                inbox.yield(data)
            case .pause(let duration):
                do {
                    try await pause(duration)
                } catch {
                    progress.finish()
                    return
                }
            case .close:
                end(with: nil)
                return
            case .fail(let error):
                end(with: error)
                return
            }
        }
        progress.finish()
        if strict, !pending.isEmpty {
            progress.violate("after the script: unexpected \(ScriptDescription.hex(pending))")
        }
        while let chunk = await chunks.next() {
            if strict {
                progress.violate("after the script: unexpected \(ScriptDescription.hex(chunk))")
            }
        }
    }

    private func end(with error: TransportError?) {
        progress.markClosed()
        if let error {
            inbox.finish(throwing: error)
        } else {
            inbox.finish()
        }
        progress.finish()
    }
}
