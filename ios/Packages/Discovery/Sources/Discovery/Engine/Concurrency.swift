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

/// Runs `body` for every element, at most `maximum` at once, and returns when all are done. Starts
/// no further element once the calling task is cancelled.
func forEachConcurrently<Element: Sendable>(
    _ elements: [Element],
    maximum: Int,
    _ body: @escaping @Sendable (Element) async -> Void
) async {
    await withTaskGroup(of: Void.self) { group in
        var iterator = elements.makeIterator()
        for _ in 0..<max(maximum, 1) {
            guard !Task.isCancelled, let element = iterator.next() else { break }
            group.addTask { await body(element) }
        }
        while await group.next() != nil {
            if !Task.isCancelled, let element = iterator.next() {
                group.addTask { await body(element) }
            }
        }
    }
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
