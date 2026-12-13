import Foundation
import Synchronization

/// A clock that moves only when a test advances it, for deterministic tests of reconnects, key
/// repeat, keep-alive and timeouts. Code under test takes `any Clock<Duration>` and never knows.
///
/// Typical use: start the work, `await clock.waitForSleepers(1)` until it sleeps, then
/// `clock.advance(by:)` past its deadline. Sleepers wake in deadline order; a cancelled sleeper
/// throws `CancellationError`.
public final class ManualClock: Clock, Sendable {
    /// A point on the manual timeline: the time since the clock was created.
    public struct Instant: InstantProtocol, CustomStringConvertible {
        public var offset: Swift.Duration

        public init(offset: Swift.Duration) {
            self.offset = offset
        }

        public func advanced(by duration: Swift.Duration) -> Instant {
            Instant(offset: offset + duration)
        }

        public func duration(to other: Instant) -> Swift.Duration {
            other.offset - offset
        }

        public static func < (lhs: Instant, rhs: Instant) -> Bool {
            lhs.offset < rhs.offset
        }

        public var description: String { "\(offset)" }
    }

    private struct Sleeper {
        var deadline: Instant
        var continuation: CheckedContinuation<Void, any Error>
    }

    private struct SleeperWaiter {
        var count: Int
        var continuation: CheckedContinuation<Void, Never>
    }

    private enum Registration {
        case cancelled
        case due
        case sleeping([CheckedContinuation<Void, Never>])
    }

    private struct State {
        var now = Instant(offset: .zero)
        var nextID = 0
        /// Sleep calls that have an id but no continuation yet.
        var pending: Set<Int> = []
        /// Pending sleep calls whose task was cancelled before the continuation existed.
        var cancelledPending: Set<Int> = []
        var sleepers: [Int: Sleeper] = [:]
        var waiters: [SleeperWaiter] = []
    }

    private let state = Mutex(State())

    public init() {}

    public var now: Instant {
        state.withLock { $0.now }
    }

    public var minimumResolution: Swift.Duration { .zero }

    /// How many tasks are sleeping on this clock right now.
    public var sleeperCount: Int {
        state.withLock { $0.sleepers.count }
    }

    public func sleep(until deadline: Instant, tolerance: Swift.Duration? = nil) async throws {
        try Task.checkCancellation()
        let id = state.withLock { state in
            state.nextID += 1
            state.pending.insert(state.nextID)
            return state.nextID
        }
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, any Error>) in
                switch register(id, deadline: deadline, continuation: continuation) {
                case .cancelled:
                    continuation.resume(throwing: CancellationError())
                case .due:
                    continuation.resume()
                case .sleeping(let readyWaiters):
                    for waiter in readyWaiters {
                        waiter.resume()
                    }
                }
            }
        } onCancel: {
            cancelSleeper(id)
        }
    }

    /// Moves time forward and wakes every sleeper whose deadline is now due, earliest first.
    public func advance(by duration: Swift.Duration) {
        let due = state.withLock { state -> [CheckedContinuation<Void, any Error>] in
            state.now = state.now.advanced(by: duration)
            let now = state.now
            let ready = state.sleepers
                .filter { $0.value.deadline <= now }
                .sorted { ($0.value.deadline, $0.key) < ($1.value.deadline, $1.key) }
            for entry in ready {
                state.sleepers.removeValue(forKey: entry.key)
            }
            return ready.map { $0.value.continuation }
        }
        for continuation in due {
            continuation.resume()
        }
    }

    /// Returns once at least `count` tasks are sleeping on this clock. Sleepers woken by
    /// `advance(by:)` no longer count, so after an advance this waits for the next sleep.
    public func waitForSleepers(_ count: Int = 1) async {
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            let isReady = state.withLock { state in
                if state.sleepers.count >= count {
                    return true
                }
                state.waiters.append(SleeperWaiter(count: count, continuation: continuation))
                return false
            }
            if isReady {
                continuation.resume()
            }
        }
    }

    private func register(
        _ id: Int,
        deadline: Instant,
        continuation: CheckedContinuation<Void, any Error>
    ) -> Registration {
        state.withLock { state in
            state.pending.remove(id)
            if state.cancelledPending.remove(id) != nil {
                return .cancelled
            }
            if deadline <= state.now {
                return .due
            }
            state.sleepers[id] = Sleeper(deadline: deadline, continuation: continuation)
            let count = state.sleepers.count
            var ready: [CheckedContinuation<Void, Never>] = []
            state.waiters.removeAll { waiter in
                guard waiter.count <= count else { return false }
                ready.append(waiter.continuation)
                return true
            }
            return .sleeping(ready)
        }
    }

    private func cancelSleeper(_ id: Int) {
        let sleeper = state.withLock { state -> Sleeper? in
            if let sleeper = state.sleepers.removeValue(forKey: id) {
                return sleeper
            }
            if state.pending.contains(id) {
                state.cancelledPending.insert(id)
            }
            return nil
        }
        sleeper?.continuation.resume(throwing: CancellationError())
    }
}

/// Measures elapsed time on any clock, including an existential `any Clock<Duration>`.
public struct Stopwatch: Sendable {
    private let read: @Sendable () -> Duration

    /// Starts measuring now.
    public init<C: Clock<Duration>>(clock: C) {
        let start = clock.now
        read = { start.duration(to: clock.now) }
    }

    /// The time since the stopwatch was created.
    public var elapsed: Duration { read() }
}
