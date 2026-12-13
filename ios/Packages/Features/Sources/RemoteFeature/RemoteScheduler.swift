import Foundation

/// Runs work later on the main actor: the long-press delay, the activation grace period and
/// toast timeouts. `ClockScheduler` uses a clock; tests advance time by hand.
@MainActor
public protocol RemoteScheduler: AnyObject {
    /// Runs `work` once after `delay`, unless the returned work is cancelled first.
    func schedule(after delay: Duration, _ work: @escaping @MainActor @Sendable () -> Void) -> RemoteScheduledWork
}

/// Work waiting in a `RemoteScheduler`.
@MainActor
public final class RemoteScheduledWork {
    private var cancellation: (@Sendable () -> Void)?
    public private(set) var isCancelled = false

    /// - Parameter cancellation: stops the scheduler's pending work, such as a sleeping task.
    public init(cancellation: (@Sendable () -> Void)? = nil) {
        self.cancellation = cancellation
    }

    public func cancel() {
        guard !isCancelled else { return }
        isCancelled = true
        cancellation?()
        cancellation = nil
    }
}

/// Schedules work with a clock (`ContinuousClock` in the app).
@MainActor
public final class ClockScheduler: RemoteScheduler {
    private let clock: any Clock<Duration>

    public init(clock: any Clock<Duration> = ContinuousClock()) {
        self.clock = clock
    }

    public func schedule(
        after delay: Duration,
        _ work: @escaping @MainActor @Sendable () -> Void
    ) -> RemoteScheduledWork {
        let clock = self.clock
        let task = Task { @MainActor in
            do {
                try await clock.sleep(for: delay)
            } catch {
                return
            }
            guard !Task.isCancelled else { return }
            work()
        }
        return RemoteScheduledWork { task.cancel() }
    }
}

/// Delays and limits of the remote screen.
public struct RemoteTiming: Hashable, Sendable {
    /// How long a key the TV holds natively must stay pressed to become a long press.
    public var longPressDelay: Duration
    /// After the finger lifts, how long the button's own activation may still arrive.
    public var activationGrace: Duration
    /// How long a toast without a button stays.
    public var toastDuration: Duration
    /// How long a toast with a button ("Troubleshoot") stays.
    public var actionableToastDuration: Duration
    /// Presses waiting beyond this many are dropped (a slow or unreachable TV). Releases are
    /// always kept, so no key stays held.
    public var maximumBacklog: Int

    public init(
        longPressDelay: Duration = .milliseconds(450),
        activationGrace: Duration = .milliseconds(400),
        toastDuration: Duration = .seconds(4),
        actionableToastDuration: Duration = .seconds(7),
        maximumBacklog: Int = 8
    ) {
        self.longPressDelay = longPressDelay
        self.activationGrace = activationGrace
        self.toastDuration = toastDuration
        self.actionableToastDuration = actionableToastDuration
        self.maximumBacklog = maximumBacklog
    }
}
