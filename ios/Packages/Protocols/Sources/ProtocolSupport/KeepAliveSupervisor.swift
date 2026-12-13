import Foundation
import RemoteCore
import Synchronization

/// Watches a long-lived TV connection. Every `interval` it checks how long the TV has been silent
/// and, when a `ping` is given, sends one. Once nothing has arrived for `timeout` (or a ping
/// fails), it calls `onTimeout` once and stops: the adapter then closes its socket and publishes
/// `.disconnected`, and the session manager reconnects.
///
/// Call `noteActivity()` for every message from the TV, pongs included. Two common setups:
/// - The TV pings us (Android TV every 5 s): no `ping`, `timeout` about 16 s.
/// - We ping the TV (LG every 10 s): `ping` sends a cheap request, `timeout` about 15 s.
///
/// The silence check runs once per `interval`, so a dead connection is noticed between `timeout`
/// and `timeout + interval` after the last message. Time this process spent not running (busy, or
/// suspended in the background) is not held against the TV: a check that comes more than two
/// intervals after the previous one waits one more interval before it judges silence, so messages
/// queued meanwhile count first (#21).
public final class KeepAliveSupervisor: Sendable {
    public typealias Ping = @Sendable () async throws -> Void
    public typealias TimeoutHandler = @Sendable () async -> Void

    private let interval: Duration
    private let timeout: Duration
    private let clock: any Clock<Duration>
    private let ping: Ping?
    private let onTimeout: TimeoutHandler
    private let activity = Activity()
    private let task = Mutex<Task<Void, Never>?>(nil)

    public init(
        interval: Duration,
        timeout: Duration,
        clock: any Clock<Duration> = ContinuousClock(),
        ping: Ping? = nil,
        onTimeout: @escaping TimeoutHandler
    ) {
        self.interval = interval
        self.timeout = timeout
        self.clock = clock
        self.ping = ping
        self.onTimeout = onTimeout
    }

    deinit {
        stop()
    }

    /// Starts watching, or restarts: the silence timer starts now.
    public func start() {
        let activity = self.activity
        let interval = self.interval
        let timeout = self.timeout
        let clock = self.clock
        let ping = self.ping
        let onTimeout = self.onTimeout
        activity.reset(Stopwatch(clock: clock))
        let watcher = Task {
            await KeepAliveSupervisor.watch(
                Watch(interval: interval, timeout: timeout, clock: clock, ping: ping),
                activity: activity,
                onTimeout: onTimeout
            )
        }
        let previous = task.withLock { slot in
            let old = slot
            slot = watcher
            return old
        }
        previous?.cancel()
    }

    /// Records a message from the TV.
    public func noteActivity() {
        activity.note()
    }

    /// Stops watching; `onTimeout` is not called.
    public func stop() {
        let current = task.withLock { slot in
            let old = slot
            slot = nil
            return old
        }
        current?.cancel()
    }

    private struct Watch: Sendable {
        var interval: Duration
        var timeout: Duration
        var clock: any Clock<Duration>
        var ping: Ping?
    }

    private static func watch(_ config: Watch, activity: Activity, onTimeout: TimeoutHandler) async {
        let stopwatch = Stopwatch(clock: config.clock)
        var lastCheck = Duration.zero
        while true {
            do {
                try await config.clock.sleep(for: config.interval)
            } catch {
                return
            }
            let now = stopwatch.elapsed
            let isLate = now - lastCheck > config.interval * 2
            lastCheck = now
            if !isLate, activity.silence >= config.timeout {
                if !Task.isCancelled {
                    await onTimeout()
                }
                return
            }
            guard let ping = config.ping else { continue }
            do {
                try await ping()
            } catch {
                if !Task.isCancelled {
                    await onTimeout()
                }
                return
            }
        }
    }

    /// When the TV last spoke, measured on the supervisor's clock.
    private final class Activity: Sendable {
        private struct State {
            var stopwatch: Stopwatch?
            var lastActivity: Duration = .zero
        }

        private let state = Mutex(State())

        func reset(_ stopwatch: Stopwatch) {
            state.withLock { state in
                state.stopwatch = stopwatch
                state.lastActivity = .zero
            }
        }

        func note() {
            state.withLock { state in
                if let stopwatch = state.stopwatch {
                    state.lastActivity = stopwatch.elapsed
                }
            }
        }

        var silence: Duration {
            state.withLock { state in
                guard let stopwatch = state.stopwatch else { return .zero }
                return stopwatch.elapsed - state.lastActivity
            }
        }
    }
}
