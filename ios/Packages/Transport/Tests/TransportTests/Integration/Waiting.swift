import Foundation

@testable import Transport

// Bounded waits for the integration tests. A test that awaits a stuck call directly hangs, and its
// time limit cannot end the wait; these wait from the outside, so a stuck call fails the test on time.

extension Integration {
    /// Checks `condition` every 20 ms until it holds or `limit` passes; returns whether it held.
    static func poll(upTo limit: Duration, until condition: () -> Bool) async -> Bool {
        let deadline = ContinuousClock.now.advanced(by: limit)
        while !condition() {
            guard ContinuousClock.now < deadline else { return false }
            do {
                try await Task.sleep(for: .milliseconds(20))
            } catch {
                return condition()  // cancelled: no busy loop until the deadline
            }
        }
        return true
    }

    /// Runs `operation` in a task of its own and waits up to `limit` for its result: nil when it
    /// has not finished by then (it keeps running; the caller reports a hang).
    static func outcome<T: Sendable>(
        within limit: Duration,
        of operation: @escaping @Sendable () async throws -> T
    ) async -> Result<T, any Error>? {
        let result = Locked<Result<T, any Error>?>(nil)
        Task {
            do {
                let value = try await operation()
                result.set(.success(value))
            } catch {
                result.set(.failure(error))
            }
        }
        _ = await poll(upTo: limit) { result.value != nil }
        return result.value
    }
}
