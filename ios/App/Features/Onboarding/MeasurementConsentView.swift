import DesignSystem
import SwiftUI

/// The Apple Ads measurement consent (#23), shown once after sign-in in the consent regions: what
/// Apple can tell us, what never happens, and two choices of equal weight. Neither choice is
/// preselected or emphasized: same style, same size, same haptic.
struct MeasurementConsentView: View {
    /// Called with true for Allow and false for Don't Allow.
    let onAnswer: @MainActor (_ isAllowed: Bool) -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Tokens.Spacing.xl) {
                OnboardingSymbol(systemName: "chart.bar.xaxis")
                VStack(alignment: .leading, spacing: Tokens.Spacing.sm) {
                    Text(L10n.Onboarding.Measurement.title)
                        .font(Tokens.Typography.title.font)
                        .foregroundStyle(Tokens.Color.textPrimary.color)
                        .accessibilityAddTraits(.isHeader)
                        .accessibilityIdentifier("onboarding.measurement.title")
                    Text(L10n.Onboarding.Measurement.body)
                        .font(Tokens.Typography.body.font)
                        .foregroundStyle(Tokens.Color.textSecondary.color)
                }
                .fixedSize(horizontal: false, vertical: true)
                Card {
                    VStack(alignment: .leading, spacing: Tokens.Spacing.lg) {
                        OnboardingPoint(systemName: "eye.slash", text: L10n.Onboarding.Measurement.pointNoTracking)
                        OnboardingPoint(systemName: "nosign", text: L10n.Onboarding.Measurement.pointNoAds)
                        OnboardingPoint(systemName: "gearshape", text: L10n.Onboarding.Measurement.pointSettings)
                    }
                }
            }
            .padding(.horizontal, Tokens.Spacing.xl)
            .padding(.vertical, Tokens.Spacing.xxl)
            .frame(maxWidth: OnboardingLayout.contentWidth)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .safeAreaInset(edge: .bottom) {
            OnboardingBottomBar {
                EqualChoicesLayout(spacing: Tokens.Spacing.md) {
                    answerButton(isAllowed: false)
                    answerButton(isAllowed: true)
                }
            }
        }
        .screenBackground()
    }

    private func answerButton(isAllowed: Bool) -> some View {
        Button {
            HapticEngine.shared.play(.selection)
            onAnswer(isAllowed)
        } label: {
            Text(isAllowed ? L10n.Onboarding.Measurement.allowButton : L10n.Onboarding.Measurement.declineButton)
        }
        .buttonStyle(.secondary)
        .accessibilityIdentifier(isAllowed ? "onboarding.measurement.allow" : "onboarding.measurement.decline")
    }
}
