import SwiftUI

/// The usage and diagnostics consent (ADR 0004, #25), shown once after sign-in in every storefront:
/// what is shared and why, that nothing is linked to the account, and two choices of equal weight.
/// Nothing is shared before the answer.
struct AnalyticsConsentView: View {
    /// Called with true for Share and false for Don't Share.
    let onAnswer: @MainActor (_ isAllowed: Bool) -> Void

    var body: some View {
        ConsentScreen(
            systemName: "stethoscope",
            title: L10n.Onboarding.Analytics.title,
            message: L10n.Onboarding.Analytics.body,
            points: [
                ConsentPoint(systemName: "list.bullet.rectangle", text: L10n.Onboarding.Analytics.pointEvents),
                ConsentPoint(systemName: "hand.raised", text: L10n.Onboarding.Analytics.pointAnonymous),
                ConsentPoint(systemName: "gearshape", text: L10n.Onboarding.Analytics.pointSettings),
            ],
            allowLabel: L10n.Onboarding.Analytics.allowButton,
            declineLabel: L10n.Onboarding.Analytics.declineButton,
            identifier: "onboarding.analytics",
            onAnswer: onAnswer
        )
    }
}
