import Foundation
import Synchronization

@testable import RemoteCore

/// A value shared between a test and the tasks it starts.
final class Locked<Value: Sendable>: Sendable {
    private let mutex: Mutex<Value>

    init(_ value: Value) {
        mutex = Mutex(value)
    }

    var value: Value {
        mutex.withLock { $0 }
    }

    func set(_ value: Value) {
        mutex.withLock { $0 = value }
    }

    func update(_ body: @Sendable (inout Value) -> Void) {
        mutex.withLock { body(&$0) }
    }
}

/// A counter a test can wait on.
final class AsyncCounter: Sendable {
    private struct Waiter {
        var target: Int
        var continuation: CheckedContinuation<Void, Never>
    }

    private struct State {
        var value = 0
        var waiters: [Waiter] = []
    }

    private let state = Mutex(State())

    var value: Int {
        state.withLock { $0.value }
    }

    func increment() {
        let ready = state.withLock { state -> [CheckedContinuation<Void, Never>] in
            state.value += 1
            let value = state.value
            var ready: [CheckedContinuation<Void, Never>] = []
            state.waiters.removeAll { waiter in
                guard waiter.target <= value else { return false }
                ready.append(waiter.continuation)
                return true
            }
            return ready
        }
        for continuation in ready {
            continuation.resume()
        }
    }

    /// Returns once the counter reaches `target`.
    func wait(for target: Int) async {
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            let isDone = state.withLock { state in
                if state.value >= target {
                    return true
                }
                state.waiters.append(Waiter(target: target, continuation: continuation))
                return false
            }
            if isDone {
                continuation.resume()
            }
        }
    }
}
