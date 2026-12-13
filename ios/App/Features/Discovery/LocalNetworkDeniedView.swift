import DesignSystem
import OnboardingFeature
import SwiftUI

/// The recovery screen when iOS refused local network access (spec §5): how to turn it on in
/// Settings, a button that opens Settings, and a re-check (also automatic when the app comes back
/// from Settings). Help and the Demo TV stay reachable.
struct LocalNetworkDeniedView: View {
    let model: DiscoveryListModel
    let openSettings: @MainActor () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Tokens.Spacing.xl) {
                OnboardingSymbol(systemName: "wifi.exclamationmark", tint: Tokens.Color.warning.color)
                VStack(alignment: .leading, spacing: Tokens.Spacing.sm) {
                    Text(L10n.Discovery.Denied.title)
                        .font(Tokens.Typography.title.font)
                        .foregroundStyle(Tokens.Color.textPrimary.color)
                        .accessibilityAddTraits(.isHeader)
                        .accessibilityIdentifier("discovery.denied.title")
                    Text(L10n.Discovery.Denied.body)
                        .font(Tokens.Typography.body.font)
                        .foregroundStyle(Tokens.Color.textSecondary.color)
                }
                .fixedSize(horizontal: false, vertical: true)
                Card {
                    VStack(alignment: .leading, spacing: Tokens.Spacing.lg) {
                        NumberedStep(number: 1, text: L10n.Discovery.Denied.stepSettings)
                        NumberedStep(number: 2, text: L10n.Discovery.Denied.stepTurnOn)
                        NumberedStep(number: 3, text: L10n.Discovery.Denied.stepReturn)
                    }
                }
                VStack(alignment: .leading, spacing: 0) {
                    Button {
                        HapticEngine.shared.play(.keyPress)
                        model.needHelpTapped()
                    } label: {
                        Text(L10n.Discovery.Action.help)
                    }
                    .buttonStyle(.tertiary)
                    .accessibilityIdentifier("discovery.denied.help")
                    if model.isDemoAvailable {
                        Button {
                            HapticEngine.shared.play(.keyPress)
                            model.tryDemoTapped()
                        } label: {
                            Text(L10n.Discovery.Action.demo)
                        }
                        .buttonStyle(.tertiary)
                        .accessibilityIdentifier("discovery.denied.demo")
                    }
                }
            }
            .padding(.horizontal, Tokens.Spacing.xl)
            .padding(.vertical, Tokens.Spacing.xxl)
            .frame(maxWidth: OnboardingLayout.contentWidth, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .safeAreaInset(edge: .bottom) {
            OnboardingBottomBar {
                Button {
                    HapticEngine.shared.play(.firmPress)
                    model.openSettingsTapped()
                    openSettings()
                } label: {
                    Text(L10n.Discovery.Denied.openSettings)
                }
                .buttonStyle(.primary)
                .accessibilityIdentifier("discovery.denied.openSettings")
                Button {
                    HapticEngine.shared.play(.keyPress)
                    model.checkAgainTapped()
                } label: {
                    Text(model.isRecheckingAccess ? L10n.Discovery.Denied.checking : L10n.Discovery.Denied.checkAgain)
                }
                .buttonStyle(.secondary(isLoading: model.isRecheckingAccess))
                .disabled(model.isRecheckingAccess)
                .accessibilityIdentifier("discovery.denied.checkAgain")
            }
        }
        .screenBackground()
    }
}

/// One numbered instruction. The number is a localized numeral.
private struct NumberedStep: View {
    let number: Int
    let text: LocalizedStringResource

    @ScaledMetric(relativeTo: .headline) private var badgeSize: CGFloat = 28

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: Tokens.Spacing.md) {
            Text(number, format: .number)
                .font(Tokens.Typography.subheadline.font.weight(.bold))
                .foregroundStyle(Tokens.Color.onAccent.color)
                .frame(width: badgeSize, height: badgeSize)
                .background(Tokens.Color.accent.color, in: Circle())
            Text(text)
                .font(Tokens.Typography.body.font)
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .accessibilityElement(children: .combine)
    }
}
