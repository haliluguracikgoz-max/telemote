import Synchronization

/// A value behind a lock, shared by reference between callbacks that run on different threads.
final class Locked<Value: Sendable>: Sendable {
    private let storage: Mutex<Value>

    init(_ value: Value) {
        storage = Mutex(value)
    }

    var value: Value {
        storage.withLock { $0 }
    }

    func set(_ newValue: Value) {
        storage.withLock { $0 = newValue }
    }

    /// Runs `body` with exclusive access to the value.
    func withLock<Output: Sendable>(_ body: (inout Value) -> Output) -> Output {
        storage.withLock { body(&$0) }
    }
}

/// A result that racing callbacks (a state handler, a timeout, task cancellation) may deliver.
/// The first one wins; the waiting task receives it whether it started waiting before or after.
final class OneShot<Value: Sendable>: Sendable {
    private enum State {
        case pending
        case waiting(CheckedContinuation<Value, any Error>)
        case resolved(Result<Value, any Error>)
        case delivered
    }

    private let state = Mutex(State.pending)

    init() {}

    /// True once a result arrived.
    var isResolved: Bool {
        state.withLock { current in
            switch current {
            case .pending, .waiting:
                false
            case .resolved, .delivered:
                true
            }
        }
    }

    /// Delivers `result` unless another result already won. Returns true when this call won.
    @discardableResult
    func resolve(_ result: Result<Value, any Error>) -> Bool {
        let outcome: (won: Bool, continuation: CheckedContinuation<Value, any Error>?) = state.withLock { current in
            switch current {
            case .pending:
                current = .resolved(result)
                return (true, nil)
            case .waiting(let continuation):
                current = .delivered
                return (true, continuation)
            case .resolved, .delivered:
                return (false, nil)
            }
        }
        outcome.continuation?.resume(with: result)
        return outcome.won
    }

    /// Waits for the result. Call it once; a second caller gets `TransportError.closed`.
    func value() async throws -> Value {
        try await withCheckedThrowingContinuation { continuation in
            let ready: Result<Value, any Error>? = state.withLock { current in
                switch current {
                case .pending:
                    current = .waiting(continuation)
                    return nil
                case .resolved(let result):
                    current = .delivered
                    return result
                case .waiting, .delivered:
                    return .failure(TransportError.closed)
                }
            }
            if let ready {
                continuation.resume(with: ready)
            }
        }
    }
}
