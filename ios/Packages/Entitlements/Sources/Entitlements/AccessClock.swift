import Foundation

/// The clocks the access service reads and waits on. The app passes `SystemAccessClock` (wall clock
/// plus the boot-relative clock that keeps counting while the device sleeps); tests pass a manual clock.
public protocol AccessClock: Sendable {
    /// The device's clocks now.
    func reading() -> ClockReading

    /// Suspends for `duration` of real time, counting time the device sleeps. Throws
    /// `CancellationError` when the task is cancelled.
    func sleep(for duration: Duration) async throws
}

extension Duration {
    /// The duration in seconds.
    var timeInterval: TimeInterval {
        let parts = components
        return TimeInterval(parts.seconds) + TimeInterval(parts.attoseconds) / 1e18
    }
}
