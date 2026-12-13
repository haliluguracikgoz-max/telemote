import Foundation

/// The Apple Ads measurement consent step of the first run (#23): whether to show it and where the
/// answer goes. The app builds it from paywall's shared `MeasurementConsent` (Entitlements), the
/// instance the purchase service and Settings also use:
/// `MeasurementConsentPrompt(isNeeded: { consent.needsPrompt }, record: { consent.setAllowed($0) })`.
/// Going through that instance, not its store, keeps every reader of the choice current at once.
public struct MeasurementConsentPrompt: Sendable {
    /// True while the step should show: the App Store storefront is in a consent region (the EEA,
    /// the UK or Switzerland, or not known yet) and no choice is stored. Read when the flow reaches
    /// the step after sign-in, and at a launch that resumes at or before it, so it must answer at
    /// once without waiting on the network.
    public var isNeeded: @MainActor @Sendable () -> Bool
    /// Stores the answer: true for Allow, false for Don't Allow.
    public var record: @MainActor @Sendable (_ isAllowed: Bool) -> Void

    public init(
        isNeeded: @escaping @MainActor @Sendable () -> Bool,
        record: @escaping @MainActor @Sendable (_ isAllowed: Bool) -> Void
    ) {
        self.isNeeded = isNeeded
        self.record = record
    }

    /// Never shows the step: previews, UI tests, and launches where the app does not ask.
    public static let notNeeded = MeasurementConsentPrompt(isNeeded: { false }, record: { _ in })
}
