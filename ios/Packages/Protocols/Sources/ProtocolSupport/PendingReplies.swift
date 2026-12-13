import Foundation
import RemoteCore
import Synchronization

/// Matches replies from a TV to the requests that asked for them, by key: an SSAP message id, a
/// Samsung event name, a protobuf message type. Every waiter for a key gets the reply.
///
/// `request` registers before it sends, so a reply that arrives before the `await` is not lost:
/// ```
/// let reply = try await replies.request("42", timeout: .seconds(10)) {
///     try await connection.send(.text(frame))
/// }
/// ```
/// The receive loop calls `resolve(_:with:)` for each reply and `failAll(_:)` when the socket
/// closes.
public final class PendingReplies<Key: Hashable & Sendable, Value: Sendable>: Sendable {
    private enum Slot {
        case registered
        case waiting(CheckedContinuation<Value, any Error>)
        case done(Result<Value, TVError>)
        case cancelled
    }

    private struct Entry {
        var key: Key
        var slot: Slot
    }

    private struct State {
        var nextID = 0
        var entries: [Int: Entry] = [:]
    }

    private let clock: any Clock<Duration>
    private let state = Mutex(State())

    public init(clock: any Clock<Duration> = ContinuousClock()) {
        self.clock = clock
    }

    /// Requests that are waiting for a reply (for tests).
    public var pendingCount: Int {
        state.withLock { $0.entries.count }
    }

    /// Registers a waiter for `key`, runs `send`, then waits for the reply. Throws
    /// `TVError.timedOut` after `timeout`, the error `send` threw (mapped to `TVError`), or the
    /// error given to `fail` / `failAll`.
    public func request(
        _ key: Key,
        timeout: Duration,
        isolation: isolated (any Actor)? = #isolation,
        send: () async throws -> Void
    ) async throws(TVError) -> Value {
        let id = register(key)
        do {
            try await send()
        } catch {
            discard(id)
            throw TVError(mapping: error)
        }
        return try await wait(id, timeout: timeout)
    }

    /// Waits for the next reply to `key` without sending anything (an unsolicited event).
    public func next(_ key: Key, timeout: Duration) async throws(TVError) -> Value {
        try await wait(register(key), timeout: timeout)
    }

    /// Delivers a reply to every waiter for `key`. Returns false when nobody waits for it.
    @discardableResult
    public func resolve(_ key: Key, with value: Value) -> Bool {
        complete(key, with: .success(value))
    }

    /// Fails every waiter for `key`. Returns false when nobody waits for it.
    @discardableResult
    public func fail(_ key: Key, with error: TVError) -> Bool {
        complete(key, with: .failure(error))
    }

    /// Fails every waiter, for example with `.unreachable` when the socket closed.
    public func failAll(_ error: TVError) {
        let continuations = state.withLock { state -> [CheckedContinuation<Value, any Error>] in
            var resumed: [CheckedContinuation<Value, any Error>] = []
            for (id, entry) in state.entries {
                switch entry.slot {
                case .registered:
                    state.entries[id]?.slot = .done(.failure(error))
                case .waiting(let continuation):
                    state.entries[id] = nil
                    resumed.append(continuation)
                case .done, .cancelled:
                    break
                }
            }
            return resumed
        }
        for continuation in continuations {
            continuation.resume(throwing: error)
        }
    }

    private func register(_ key: Key) -> Int {
        state.withLock { state in
            state.nextID += 1
            state.entries[state.nextID] = Entry(key: key, slot: .registered)
            return state.nextID
        }
    }

    private func discard(_ id: Int) {
        let continuation = state.withLock { state -> CheckedContinuation<Value, any Error>? in
            guard let entry = state.entries.removeValue(forKey: id) else { return nil }
            if case .waiting(let continuation) = entry.slot {
                return continuation
            }
            return nil
        }
        continuation?.resume(throwing: CancellationError())
    }

    private func wait(_ id: Int, timeout: Duration) async throws(TVError) -> Value {
        let clock = self.clock
        do {
            return try await withThrowingTaskGroup(of: Value.self) { group in
                group.addTask {
                    try await self.awaitSlot(id)
                }
                group.addTask {
                    try await clock.sleep(for: timeout)
                    throw TVError.timedOut
                }
                defer { group.cancelAll() }
                guard let value = try await group.next() else { throw TVError.cancelled }
                return value
            }
        } catch {
            discard(id)
            throw TVError(mapping: error)
        }
    }

    private func awaitSlot(_ id: Int) async throws -> Value {
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Value, any Error>) in
                let ready = state.withLock { state -> Result<Value, any Error>? in
                    guard let entry = state.entries[id] else { return .failure(CancellationError()) }
                    switch entry.slot {
                    case .registered:
                        state.entries[id]?.slot = .waiting(continuation)
                        return nil
                    case .done(let result):
                        state.entries[id] = nil
                        return result.mapError { $0 as any Error }
                    case .cancelled, .waiting:
                        state.entries[id] = nil
                        return .failure(CancellationError())
                    }
                }
                if let ready {
                    continuation.resume(with: ready)
                }
            }
        } onCancel: {
            cancelSlot(id)
        }
    }

    private func cancelSlot(_ id: Int) {
        let continuation = state.withLock { state -> CheckedContinuation<Value, any Error>? in
            guard let entry = state.entries[id] else { return nil }
            switch entry.slot {
            case .waiting(let continuation):
                state.entries[id] = nil
                return continuation
            case .registered:
                state.entries[id]?.slot = .cancelled
                return nil
            case .done, .cancelled:
                return nil
            }
        }
        continuation?.resume(throwing: CancellationError())
    }

    private func complete(_ key: Key, with result: Result<Value, TVError>) -> Bool {
        let outcome = state.withLock { state -> (matched: Bool, resumed: [CheckedContinuation<Value, any Error>]) in
            var matched = false
            var resumed: [CheckedContinuation<Value, any Error>] = []
            for (id, entry) in state.entries where entry.key == key {
                switch entry.slot {
                case .registered:
                    state.entries[id]?.slot = .done(result)
                    matched = true
                case .waiting(let continuation):
                    state.entries[id] = nil
                    resumed.append(continuation)
                    matched = true
                case .done, .cancelled:
                    break
                }
            }
            return (matched, resumed)
        }
        let delivered = result.mapError { $0 as any Error }
        for continuation in outcome.resumed {
            continuation.resume(with: delivered)
        }
        return outcome.matched
    }
}
