import Foundation

/// The "Share Usage and Diagnostics" switch of the settings screen (ADR 0004, #25). The app builds
/// it from its consent store: onboarding's consent step writes the same store, and the event queue
/// and the MetricKit subscriber read it, so all of them see a change at once.
public struct UsageSharingSetting: Sendable {
    /// True while the user shares anonymous usage events and MetricKit diagnostics. False before
    /// any answer: nothing is recorded or sent until the user agrees. Read each time the screen
    /// draws, so it must answer at once without waiting on the network.
    public var isOn: @MainActor @Sendable () -> Bool
    /// Stores the choice: true shares, false stops sharing. Off takes effect before it returns
    /// (ADR 0004): collection stops, the events still queued on the device are deleted, and
    /// MetricKit payloads are no longer forwarded.
    public var record: @MainActor @Sendable (_ isOn: Bool) -> Void

    public init(
        isOn: @escaping @MainActor @Sendable () -> Bool,
        record: @escaping @MainActor @Sendable (_ isOn: Bool) -> Void
    ) {
        self.isOn = isOn
        self.record = record
    }
}
