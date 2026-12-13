import Foundation
import RemoteCore
import Synchronization

/// Matches replies from a TV to the requests that asked for them, by key: an SSAP message id, a
/// Samsung event name, a protobuf message type. Every waiter for a key gets the reply.
///
/// `request` registers before it sends, so a reply that arrives before `send` returns is not lost,
/// and its one deadline holds even when `send` never returns:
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

    /// Registers a waiter for `key`, runs `send` in a task of its own, and waits for the reply. A
    /// reply that comes while `send` runs is kept, and returned once `send` has returned; an error
    /// from `send` (mapped to `TVError`) wins over it. The error given to `fail` / `failAll` ends
    /// the request at once. The request throws `TVError.timedOut` once `timeout` has passed since it
    /// started (#21), even when `send` never returns: a send can hang, and Network.framework's
    /// ignores task cancellation. On a failure or a timeout `send` is cancelled, and its late result
    /// is dropped.
    ///
    /// The timer is armed once `send` has started, for what is left of `timeout`, so `send` always
    /// runs before the request can time out. A cancelled request cancels `send` too, and skips it if
    /// it has not started yet.
    public func request(
        _ key: Key,
        timeout: Duration,
        send: @escaping @Sendable () async throws -> Void
    ) async throws(TVError) -> Value {
        let clock = self.clock
        let sinceStart = Stopwatch(clock: clock)
        let id = register(key)
        let (started, markStarted) = AsyncStream<Void>.makeStream()
        let (sent, reportSent) = AsyncStream<Result<Void, TVError>>.makeStream()
        let sender = Task {
            defer { reportSent.finish() }
            let isCancelled = Task.isCancelled
            markStarted.finish()
            guard !isCancelled else { return }
            do {
                try await send()
                reportSent.yield(.success(()))
            } catch {
                reportSent.yield(.failure(TVError(mapping: error)))
            }
        }
        // Waits until the sender has started, or this task is cancelled.
        for await _ in started {}
        do throws(TVError) {
            return try await wait(id, timeout: timeout - sinceStart.elapsed, after: sent)
        } catch {
            sender.cancel()
            throw error
        }
    }

    /// Waits for the next reply to `key` without sending anything (an unsolicited event).
    public func next(_ key: Key, timeout: Duration) async throws(TVError) -> Value {
        try await wait(register(key), timeout: timeout)
    }

    /// Delivers a reply to every waiter for `key`. Returns false when nobody waits for it.
    @discardableResult
    public func resolve(_ key: Key, with value: Value) -> Bool {
        settleAll(with: .success(value)) { $0 == key }
    }

    /// Fails every waiter for `key`. Returns false when nobody waits for it.
    @discardableResult
    public func fail(_ key: Key, with error: TVError) -> Bool {
        settleAll(with: .failure(error)) { $0 == key }
    }

    /// Fails every waiter, for example with `.unreachable` when the socket closed.
    public func failAll(_ error: TVError) {
        _ = settleAll(with: .failure(error)) { _ in true }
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

    /// A step of a wait: the send went out, or the reply came.
    private enum Step: Sendable {
        case sent
        case reply(Value)
    }

    /// Waits for entry `id` until `timeout`. With `sent`, a reply is kept until that send has
    /// returned, and an error from the send wins over it; a failure in the entry ends the wait at once.
    private func wait(
        _ id: Int,
        timeout: Duration,
        after sent: AsyncStream<Result<Void, TVError>>? = nil
    ) async throws(TVError) -> Value {
        let clock = self.clock
        do {
            return try await withThrowingTaskGroup(of: Step.self) { group in
                defer { group.cancelAll() }
                group.addTask {
                    try await clock.sleep(for: timeout)
                    throw TVError.timedOut
                }
                group.addTask {
                    let value = try await self.awaitSlot(id)
                    return .reply(value)
                }
                if let sent {
                    group.addTask {
                        for await result in sent {
                            try result.get()
                            return .sent
                        }
                        throw CancellationError()
                    }
                }
                // Any error ends the wait at once; a reply waits for the send to have returned.
                var isSent = sent == nil
                var reply: Value?
                while let step = try await group.next() {
                    switch step {
                    case .sent:
                        isSent = true
                    case .reply(let value):
                        reply = value
                    }
                    if isSent, let reply {
                        return reply
                    }
                }
                throw TVError.cancelled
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

    /// Gives `result` to every entry whose key `matches` and has no outcome yet. Returns whether any
    /// took it.
    private func settleAll(with result: Result<Value, TVError>, where matches: (Key) -> Bool) -> Bool {
        let outcome = state.withLock { state -> (taken: Bool, waiters: [CheckedContinuation<Value, any Error>]) in
            var taken = false
            var waiters: [CheckedContinuation<Value, any Error>] = []
            for (id, entry) in state.entries where matches(entry.key) {
                let settled = Self.settle(id, with: result, in: &state)
                taken = taken || settled.taken
                if let waiter = settled.waiter {
                    waiters.append(waiter)
                }
            }
            return (taken, waiters)
        }
        let delivered = result.mapError { $0 as any Error }
        for waiter in outcome.waiters {
            waiter.resume(with: delivered)
        }
        return outcome.taken
    }

    /// Gives entry `id` its outcome unless it has one. Returns whether it took it, and the waiter to
    /// resume once the lock is released.
    private static func settle(
        _ id: Int,
        with result: Result<Value, TVError>,
        in state: inout State
    ) -> (taken: Bool, waiter: CheckedContinuation<Value, any Error>?) {
        guard let entry = state.entries[id] else { return (false, nil) }
        switch entry.slot {
        case .registered:
            state.entries[id]?.slot = .done(result)
            return (true, nil)
        case .waiting(let continuation):
            state.entries[id] = nil
            return (true, continuation)
        case .done, .cancelled:
            return (false, nil)
        }
    }
}
