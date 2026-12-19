import Foundation
import Synchronization

/// Runs `operation` and returns its result, or nil when it throws or does not finish within
/// `timeout`. Returns at the deadline even if the operation ignores cancellation (it is cancelled
/// then), and returns nil right away when the calling task is cancelled.
func withDeadline<T: Sendable>(
    _ timeout: Duration,
    operation: @escaping @Sendable () async throws -> T
) async -> T? {
    let (results, continuation) = AsyncStream.makeStream(of: T?.self, bufferingPolicy: .bufferingOldest(1))
    let work = Task {
        let value = try? await operation()
        continuation.yield(value)
        continuation.finish()
    }
    let timer = Task {
        try? await Task.sleep(for: timeout)
        continuation.yield(nil)
        continuation.finish()
    }
    defer {
        work.cancel()
        timer.cancel()
    }
    for await result in results {
        return result
    }
    return nil
}

/// A value shared between tasks, guarded by a lock.
final class LockedValue<Value: Sendable>: Sendable {
    private let storage: Mutex<Value>

    init(_ value: Value) {
        storage = Mutex(value)
    }

    var value: Value {
        storage.withLock { $0 }
    }

    func set(_ value: Value) {
        storage.withLock { $0 = value }
    }
}
