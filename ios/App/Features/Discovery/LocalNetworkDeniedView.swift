import DesignSystem
import OnboardingFeature
import SwiftUI

/// The recovery screen when iOS keeps the app from the local network (spec §5): how to turn the
/// access on in Settings, what to do when the switch is already on or missing (#28), a button that
/// opens Settings, and a re-check (also automatic when the app comes back from Settings). Help and
/// the Demo TV stay reachable.
struct LocalNetworkDeniedView: View {
    let model: DiscoveryListModel
    let openSettings: @MainActor () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Tokens.Spacing.xl) {
                OnboardingSymbol(systemName: "wifi.exclamationmark", tint: Tokens.Color.warning.color)
                VStack(alignment: .leading, spacing: Tokens.Spacing.sm) {
                    OnboardingTitle(L10n.Discovery.Denied.title, identifier: "discovery.denied.title")
                    Text(L10n.Discovery.Denied.body)
                        .font(Tokens.Typography.body.font)
                        .foregroundStyle(Tokens.Color.textSecondary.color)
                }
                .fixedSize(horizontal: false, vertical: true)
                VStack(alignment: .leading, spacing: Tokens.Spacing.md) {
                    Card {
                        VStack(alignment: .leading, spacing: Tokens.Spacing.lg) {
                            NumberedStep(number: 1, text: L10n.Discovery.Denied.stepSettings)
                            NumberedStep(number: 2, text: L10n.Discovery.Denied.stepTurnOn)
                            NumberedStep(number: 3, text: L10n.Discovery.Denied.stepReturn)
                        }
                    }
                    Text(L10n.Discovery.Denied.alreadyOn)
                        .font(Tokens.Typography.callout.font)
                        .foregroundStyle(Tokens.Color.textSecondary.color)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("discovery.denied.alreadyOn")
                }
                OnboardingLinkColumn {
                    Button {
                        HapticEngine.shared.play(.keyPress)
                        model.needHelpTapped()
                    } label: {
                        Text(L10n.Discovery.Action.help)
                            .multilineTextAlignment(.leading)
                    }
                    .accessibilityIdentifier("discovery.denied.help")
                    if model.isDemoAvailable {
                        Button {
                            HapticEngine.shared.play(.keyPress)
                            model.tryDemoTapped()
                        } label: {
                            Text(L10n.Discovery.Action.demo)
                                .multilineTextAlignment(.leading)
                        }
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

/// One numbered instruction. The number is a localized numeral; at accessibility text sizes it sits
/// above the text (`OnboardingLayout.symbolRow`).
private struct NumberedStep: View {
    let number: Int
    let text: LocalizedStringResource

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .headline) private var badgeSize: CGFloat = 28

    var body: some View {
        let layout = OnboardingLayout.symbolRow(for: dynamicTypeSize)
        layout {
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
