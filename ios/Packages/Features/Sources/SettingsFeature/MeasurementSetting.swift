import Foundation

/// The Apple Ads measurement switch of the settings screen (#23). The app builds it from paywall's
/// measurement policy and choice store (Entitlements). Onboarding's consent step writes the same
/// store, and the purchase service reads it, so all three agree.
public struct MeasurementSetting: Sendable {
    /// True while measurement is on. That is the stored choice, or, when none is stored, the default
    /// of the App Store storefront: on outside the consent regions, off in the EEA, the UK and
    /// Switzerland and while the storefront is not known. Read each time the screen draws, so it
    /// must answer at once without waiting on the network.
    public var isOn: @MainActor @Sendable () -> Bool
    /// Stores the user's choice: true is granted, false is declined.
    public var record: @MainActor @Sendable (_ isOn: Bool) -> Void

    public init(
        isOn: @escaping @MainActor @Sendable () -> Bool,
        record: @escaping @MainActor @Sendable (_ isOn: Bool) -> Void
    ) {
        self.isOn = isOn
        self.record = record
    }
}
