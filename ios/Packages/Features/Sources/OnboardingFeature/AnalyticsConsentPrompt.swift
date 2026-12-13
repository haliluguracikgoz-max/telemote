import Foundation

/// The usage and diagnostics consent step of the first run (ADR 0004, #25): whether to show it and
/// where the answer goes. It is asked once, in every storefront, and nothing is recorded before the
/// answer. The app builds it from its consent store, the one the Settings switch and the event
/// queue also go through, so every reader sees the answer at once.
public struct AnalyticsConsentPrompt: Sendable {
    /// True while the step should show: the user has not answered yet. Read when the flow reaches
    /// the step after sign-in, and at a launch that resumes at or before it, so it must answer at
    /// once without waiting on the network.
    public var isNeeded: @MainActor @Sendable () -> Bool
    /// Stores the answer: true for Share, false for Don't Share.
    public var record: @MainActor @Sendable (_ isAllowed: Bool) -> Void

    public init(
        isNeeded: @escaping @MainActor @Sendable () -> Bool,
        record: @escaping @MainActor @Sendable (_ isAllowed: Bool) -> Void
    ) {
        self.isNeeded = isNeeded
        self.record = record
    }

    /// Never shows the step: previews, UI tests, and launches where the app does not ask.
    public static let notNeeded = AnalyticsConsentPrompt(isNeeded: { false }, record: { _ in })
}
