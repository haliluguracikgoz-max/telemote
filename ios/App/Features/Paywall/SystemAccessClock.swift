import Entitlements
import Foundation

/// The device's clocks for `AccessService`: the wall clock, and the time since boot including time
/// asleep. The access service measures elapsed time with the second one, so setting the wall clock
/// back does not extend the free window, and the window keeps running while the phone sleeps.
struct SystemAccessClock: AccessClock {
    func reading() -> ClockReading {
        ClockReading(wallTime: Date(), uptime: Self.uptime())
    }

    func sleep(for duration: Duration) async throws {
        try await Task.sleep(for: duration)
    }

    /// Seconds since boot, sleep included: on Apple platforms `CLOCK_MONOTONIC_RAW` keeps counting
    /// while the device is asleep (`CLOCK_UPTIME_RAW` would stop). It restarts at zero after a reboot,
    /// which the server clock detects.
    static func uptime() -> TimeInterval {
        TimeInterval(clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW)) / 1_000_000_000
    }
}
