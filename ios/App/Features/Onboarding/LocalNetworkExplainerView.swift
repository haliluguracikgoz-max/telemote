import DesignSystem
import SwiftUI

/// The local network explainer (spec §5), right before the system asks for access: why the app
/// needs it and what it is used for. Its button shows the discovery list, whose first scan
/// brings up the system dialog.
struct LocalNetworkExplainerView: View {
    let onContinue: @MainActor () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Tokens.Spacing.xl) {
                OnboardingSymbol(systemName: "wifi")
                VStack(alignment: .leading, spacing: Tokens.Spacing.sm) {
                    Text(L10n.Onboarding.LocalNetwork.title)
                        .font(Tokens.Typography.title.font)
                        .foregroundStyle(Tokens.Color.textPrimary.color)
                        .accessibilityAddTraits(.isHeader)
                        .accessibilityIdentifier("onboarding.localNetwork.title")
                    Text(L10n.Onboarding.LocalNetwork.body)
                        .font(Tokens.Typography.body.font)
                        .foregroundStyle(Tokens.Color.textSecondary.color)
                }
                .fixedSize(horizontal: false, vertical: true)
                Card {
                    VStack(alignment: .leading, spacing: Tokens.Spacing.lg) {
                        OnboardingPoint(systemName: "house", text: L10n.Onboarding.LocalNetwork.pointHome)
                        OnboardingPoint(systemName: "lock.shield", text: L10n.Onboarding.LocalNetwork.pointPrivate)
                    }
                }
                OnboardingPoint(systemName: "hand.tap", text: L10n.Onboarding.LocalNetwork.nextStep)
            }
            .padding(.horizontal, Tokens.Spacing.xl)
            .padding(.vertical, Tokens.Spacing.xxl)
            .frame(maxWidth: OnboardingLayout.contentWidth)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .safeAreaInset(edge: .bottom) {
            OnboardingBottomBar {
                Button {
                    HapticEngine.shared.play(.firmPress)
                    onContinue()
                } label: {
                    Text(L10n.Onboarding.LocalNetwork.continueButton)
                }
                .buttonStyle(.primary)
                .accessibilityIdentifier("onboarding.localNetwork.continue")
            }
        }
        .screenBackground()
    }
}
