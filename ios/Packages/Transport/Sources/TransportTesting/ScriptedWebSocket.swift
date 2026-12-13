import Foundation
import Synchronization
import Transport

// Scripted WebSocket peers: a "TV" that checks what the adapter sends and answers as recorded,
// usually built from a fixture transcript (`WebSocketTranscript`).

/// One step of a scripted WebSocket conversation, seen from the TV.
public enum WebSocketScriptStep: Sendable {
    /// Wait for the adapter's next message and check it.
    case expect(WebSocketMatcher)
    /// Send a message to the adapter.
    case reply(WebSocketMessage)
    /// Do nothing for this long (the connection's `pause` function does the waiting).
    case pause(Duration)
    /// Close the connection cleanly: the adapter's message stream finishes.
    case close
    /// Drop the connection: the adapter's message stream throws the error.
    case fail(TransportError)
}

/// A check on one message the adapter sent.
public struct WebSocketMatcher: Sendable, CustomStringConvertible {
    public let description: String
    private let predicate: @Sendable (WebSocketMessage) -> Bool

    public init(_ description: String, matching predicate: @escaping @Sendable (WebSocketMessage) -> Bool) {
        self.description = description
        self.predicate = predicate
    }

    public func matches(_ message: WebSocketMessage) -> Bool {
        predicate(message)
    }

    /// Any message.
    public static let anything = WebSocketMatcher("any message") { _ in true }

    /// A text message with exactly this text.
    public static func text(_ expected: String) -> WebSocketMatcher {
        WebSocketMatcher("text \(ScriptDescription.clipped(expected))") { $0 == .text(expected) }
    }

    /// A binary message with exactly these bytes.
    public static func binary(_ expected: Data) -> WebSocketMatcher {
        WebSocketMatcher("binary \(ScriptDescription.hex(expected))") { $0 == .binary(expected) }
    }

    /// A text message holding JSON equal to `expected`; key order, whitespace and number spelling
    /// do not matter.
    public static func json(_ expected: FixtureJSON) -> WebSocketMatcher {
        WebSocketMatcher("JSON \(ScriptDescription.clipped(expected.jsonText))") { message in
            ScriptDescription.json(in: message) == expected
        }
    }

    /// A text message holding JSON that contains `expected` (see `FixtureJSON.contains(_:)`).
    public static func jsonContaining(_ expected: FixtureJSON) -> WebSocketMatcher {
        WebSocketMatcher("JSON containing \(ScriptDescription.clipped(expected.jsonText))") { message in
            ScriptDescription.json(in: message)?.contains(expected) ?? false
        }
    }
}

/// A WebSocket peer that follows a script. Mismatches are collected in `violations` instead of
/// stopping the test, so check them at the end:
///
///     await connection.waitUntilFinished()
///     #expect(connection.violations.isEmpty, "\(connection.violations)")
///
/// Give such tests a time limit: a script that waits for a message the adapter never sends waits
/// until the adapter closes the connection.
public final class ScriptedWebSocketConnection: WebSocketConnection {
    public let peerCertificate: PeerCertificate?
    public let messages: AsyncThrowingStream<WebSocketMessage, any Error>
    private let progress: ScriptProgress<WebSocketMessage>
    private let inbox: AsyncThrowingStream<WebSocketMessage, any Error>.Continuation
    private let outbox: AsyncStream<WebSocketMessage>.Continuation
    private let runner: Task<Void, Never>

    /// - Parameters:
    ///   - strict: count messages the adapter sends after the last step as violations.
    ///   - pause: how `.pause` steps wait. Pass `{ try await clock.sleep(for: $0) }` to use the
    ///     test's clock.
    public init(
        _ steps: [WebSocketScriptStep],
        peerCertificate: PeerCertificate? = nil,
        strict: Bool = true,
        pause: @escaping @Sendable (Duration) async throws -> Void = { try await Task.sleep(for: $0) }
    ) {
        let incoming = AsyncThrowingStream.makeStream(of: WebSocketMessage.self, throwing: (any Error).self)
        let outgoing = AsyncStream.makeStream(of: WebSocketMessage.self)
        let progress = ScriptProgress<WebSocketMessage>()
        self.peerCertificate = peerCertificate
        self.progress = progress
        messages = incoming.stream
        inbox = incoming.continuation
        outbox = outgoing.continuation
        let script = WebSocketScriptRunner(inbox: incoming.continuation, progress: progress, pause: pause)
        runner = Task {
            await script.run(steps, adapterMessages: outgoing.stream, strict: strict)
        }
    }

    deinit {
        runner.cancel()
        outbox.finish()
        inbox.finish()
    }

    /// Everything the adapter sent, in order.
    public var sent: [WebSocketMessage] { progress.sent }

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

    public func send(_ message: WebSocketMessage) async throws {
        guard progress.record(message) else { throw TransportError.closed }
        outbox.yield(message)
    }

    public func close() async {
        progress.markClosed()
        outbox.finish()
        inbox.finish()
    }
}

/// Plays the steps of a WebSocket script.
struct WebSocketScriptRunner: Sendable {
    let inbox: AsyncThrowingStream<WebSocketMessage, any Error>.Continuation
    let progress: ScriptProgress<WebSocketMessage>
    let pause: @Sendable (Duration) async throws -> Void

    func run(_ steps: [WebSocketScriptStep], adapterMessages: AsyncStream<WebSocketMessage>, strict: Bool) async {
        var received = adapterMessages.makeAsyncIterator()
        for (index, step) in steps.enumerated() {
            switch step {
            case .expect(let matcher):
                guard let message = await received.next() else {
                    progress.violate("step \(index + 1): expected \(matcher), but the adapter closed the connection")
                    progress.finish()
                    return
                }
                if !matcher.matches(message) {
                    let actual = ScriptDescription.message(message)
                    progress.violate("step \(index + 1): expected \(matcher), got \(actual)")
                }
            case .reply(let message):
                inbox.yield(message)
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
        while let message = await received.next() {
            if strict {
                progress.violate("after the script: unexpected \(ScriptDescription.message(message))")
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

/// Turns a recorded WebSocket session (the `frames` or `steps` of a fixture) into script steps.
///
/// Each frame is an object with `from` and one payload: `json`, `text`, `none` + `forMs`,
/// `silenceMs`, `eof`, `close` or `closes`. Adapter frames become `.expect` steps, TV frames
/// `.reply`, `.pause`, `.fail(.closed)` (for `eof`) or `.close`. `repeat` and `delayMs` are applied;
/// ping and pong frames are skipped (the transport answers pings); `mock` and `user` frames are
/// harness-only and skipped; `clock` frames (`ms`) become pauses. Descriptive keys (`note`,
/// `evidence`, `via`, `dynamic`, `match`, `optional`, `unordered`, `minGapMs`, `meaning`) are
/// ignored; any other key throws, so a new fixture feature is never replayed wrongly.
public enum WebSocketTranscript {
    public struct UnsupportedFrame: Error, Equatable, CustomStringConvertible {
        public let index: Int
        public let reason: String

        public init(index: Int, reason: String) {
            self.index = index
            self.reason = reason
        }

        public var description: String { "frame \(index + 1): \(reason)" }
    }

    /// - Parameters:
    ///   - adapter: the `from` values of the adapter side (Samsung `app`, LG `client`).
    ///   - peer: the `from` values of the TV side.
    ///   - channel: when set, only frames whose `on` is this value, or that have no `on` (LG `main`).
    ///   - matcher: how the JSON of an adapter frame is checked; exact equality by default.
    public static func steps(
        _ frames: [FixtureJSON],
        adapter: Set<String> = ["app", "client"],
        peer: Set<String> = ["tv"],
        channel: String? = nil,
        matcher: (FixtureJSON) -> WebSocketMatcher = { .json($0) }
    ) throws -> [WebSocketScriptStep] {
        var steps: [WebSocketScriptStep] = []
        for (index, frame) in frames.enumerated() {
            guard let fields = frame.objectValue, let from = fields["from"]?.stringValue else {
                throw UnsupportedFrame(index: index, reason: "not an object with a string `from`")
            }
            if let channel, let on = fields["on"]?.stringValue, on != channel { continue }
            let unknown = fields.keys.filter { !TranscriptKeys.known.contains($0) }.min()
            if let unknown, !TranscriptKeys.harnessSides.contains(from) {
                throw UnsupportedFrame(index: index, reason: "unsupported key `\(unknown)`")
            }
            if adapter.contains(from) {
                steps += try adapterSteps(fields, index: index, matcher: matcher)
            } else if peer.contains(from) {
                steps += try peerSteps(fields, index: index)
            } else if from == "clock", let milliseconds = fields["ms"]?.intValue {
                steps.append(.pause(.milliseconds(milliseconds)))
            } else if !TranscriptKeys.harnessSides.contains(from) {
                throw UnsupportedFrame(index: index, reason: "unknown side `\(from)`")
            }
        }
        return steps
    }

    private static func adapterSteps(
        _ fields: [String: FixtureJSON],
        index: Int,
        matcher: (FixtureJSON) -> WebSocketMatcher
    ) throws -> [WebSocketScriptStep] {
        let count = try repeatCount(fields, index: index)
        if let json = fields["json"] {
            return Array(repeating: WebSocketScriptStep.expect(matcher(json)), count: count)
        }
        if let text = fields["text"]?.stringValue {
            return Array(repeating: WebSocketScriptStep.expect(.text(text)), count: count)
        }
        if fields["ping"] != nil || fields["pong"] != nil {
            return []
        }
        throw UnsupportedFrame(index: index, reason: "an adapter frame needs `json` or `text`")
    }

    private static func peerSteps(_ fields: [String: FixtureJSON], index: Int) throws -> [WebSocketScriptStep] {
        var steps: [WebSocketScriptStep] = []
        if let delay = fields["delayMs"]?.intValue, delay > 0 {
            steps.append(.pause(.milliseconds(delay)))
        }
        let count = try repeatCount(fields, index: index)
        if let json = fields["json"] {
            steps += Array(repeating: WebSocketScriptStep.reply(.text(json.jsonText)), count: count)
        } else if let text = fields["text"]?.stringValue {
            steps += Array(repeating: WebSocketScriptStep.reply(.text(text)), count: count)
        } else if let silence = fields["forMs"]?.intValue ?? fields["silenceMs"]?.intValue {
            steps.append(.pause(.milliseconds(max(0, silence))))
        } else if fields["eof"]?.boolValue == true {
            steps.append(.fail(.closed))
        } else if fields["close"] != nil || fields["closes"]?.boolValue == true {
            steps.append(.close)
        } else if fields["ping"] == nil, fields["pong"] == nil {
            throw UnsupportedFrame(index: index, reason: "a TV frame needs a payload")
        }
        return steps
    }

    private static func repeatCount(_ fields: [String: FixtureJSON], index: Int) throws -> Int {
        guard let value = fields["repeat"] else { return 1 }
        guard let count = value.intValue, (1...10_000).contains(count) else {
            throw UnsupportedFrame(index: index, reason: "`repeat` must be a whole number from 1 to 10000")
        }
        return count
    }
}

private enum TranscriptKeys {
    /// Sides that only drive the harness (the mock's control API, a person at the TV).
    static let harnessSides: Set<String> = ["mock", "user"]

    static let known: Set<String> = [
        "from", "on", "json", "text", "ping", "pong", "none", "forMs", "silenceMs", "eof", "close", "closes",
        "repeat", "delayMs", "ms", "note", "evidence", "via", "dynamic", "match", "optional", "unordered",
        "minGapMs", "meaning",
    ]
}

/// Shared bookkeeping of a scripted peer: what the adapter sent, violations, and the end.
final class ScriptProgress<Message: Sendable>: Sendable {
    private struct State {
        var sent: [Message] = []
        var violations: [String] = []
        var isFinished = false
        var isClosed = false
        var waiters: [CheckedContinuation<Void, Never>] = []
    }

    private let state = Mutex(State())

    var sent: [Message] { state.withLock { $0.sent } }
    var violations: [String] { state.withLock { $0.violations } }
    var isFinished: Bool { state.withLock { $0.isFinished } }
    var isClosed: Bool { state.withLock { $0.isClosed } }

    /// Records a message from the adapter; false when the connection is closed.
    func record(_ message: Message) -> Bool {
        state.withLock { current in
            guard !current.isClosed else { return false }
            current.sent.append(message)
            return true
        }
    }

    func violate(_ description: String) {
        state.withLock { $0.violations.append(description) }
    }

    func markClosed() {
        state.withLock { $0.isClosed = true }
    }

    func finish() {
        let waiters: [CheckedContinuation<Void, Never>] = state.withLock { current in
            current.isFinished = true
            let waiters = current.waiters
            current.waiters.removeAll()
            return waiters
        }
        for waiter in waiters {
            waiter.resume()
        }
    }

    func waitUntilFinished() async {
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            let finished: Bool = state.withLock { current in
                if current.isFinished { return true }
                current.waiters.append(continuation)
                return false
            }
            if finished {
                continuation.resume()
            }
        }
    }
}

/// Short descriptions of messages for violation reports.
enum ScriptDescription {
    static func message(_ message: WebSocketMessage) -> String {
        switch message {
        case .text(let text):
            return "text \(clipped(text))"
        case .binary(let data):
            return "binary \(hex(data))"
        }
    }

    static func json(in message: WebSocketMessage) -> FixtureJSON? {
        guard case .text(let text) = message else { return nil }
        return FixtureJSON(parsing: text)
    }

    static func clipped(_ text: String, limit: Int = 300) -> String {
        text.count <= limit ? text : "\(text.prefix(limit))… (\(text.count) characters)"
    }

    static func hex(_ data: Data, limit: Int = 64) -> String {
        let shown = Fixtures.hex(data.prefix(limit))
        return data.count <= limit ? shown : "\(shown)… (\(data.count) bytes)"
    }
}
