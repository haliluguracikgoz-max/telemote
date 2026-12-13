import SwiftUI

/// The Apple Ads measurement consent (#23), shown once after sign-in in the consent regions: what
/// Apple can tell us, what never happens, and two choices of equal weight.
struct MeasurementConsentView: View {
    /// Called with true for Allow and false for Don't Allow.
    let onAnswer: @MainActor (_ isAllowed: Bool) -> Void

    var body: some View {
        ConsentScreen(
            systemName: "chart.bar.xaxis",
            title: L10n.Onboarding.Measurement.title,
            message: L10n.Onboarding.Measurement.body,
            points: [
                ConsentPoint(systemName: "eye.slash", text: L10n.Onboarding.Measurement.pointNoTracking),
                ConsentPoint(systemName: "nosign", text: L10n.Onboarding.Measurement.pointNoAds),
                ConsentPoint(systemName: "gearshape", text: L10n.Onboarding.Measurement.pointSettings),
            ],
            allowLabel: L10n.Onboarding.Measurement.allowButton,
            declineLabel: L10n.Onboarding.Measurement.declineButton,
            identifier: "onboarding.measurement",
            onAnswer: onAnswer
        )
    }
}
