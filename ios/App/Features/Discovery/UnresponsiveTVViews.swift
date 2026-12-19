import DesignSystem
import OnboardingFeature
import SwiftUI

/// What to do about a TV that is on the network but does not respond (#28): restart it, then wait.
/// `waitStep` says what happens after the restart.
struct RestartTVSteps: View {
    var waitStep = L10n.Discovery.NotResponding.stepWait

    var body: some View {
        VStack(alignment: .leading, spacing: Tokens.Spacing.lg) {
            NumberedStep(number: 1, text: L10n.Discovery.NotResponding.stepRestart)
            NumberedStep(number: 2, text: waitStep)
        }
    }
}

/// A TV that does not respond, next to the TVs that were found: its name, its status, the steps to
/// restart it and help. It is no button like a found TV: connecting to it fails until it restarted.
struct UnresponsiveTVCard: View {
    let tv: UnresponsiveTV
    let getHelp: @MainActor () -> Void

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        let symbolAndText = OnboardingLayout.symbolRow(for: dynamicTypeSize, alignment: .center)
        Card {
            VStack(alignment: .leading, spacing: Tokens.Spacing.lg) {
                symbolAndText {
                    DiscoveryCardSymbol(systemName: "tv", tint: Tokens.Color.warning.color)
                    identity
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("discovery.list.unresponsiveTV")
                RestartTVSteps()
                OnboardingLinkColumn {
                    Button {
                        getHelp()
                    } label: {
                        Text(L10n.Discovery.Action.help)
                            .multilineTextAlignment(.leading)
                    }
                    .accessibilityIdentifier("discovery.list.unresponsiveTV.help")
                }
            }
        }
        .overlay {
            // The same edge as the found TVs above it.
            RoundedRectangle(cornerRadius: Tokens.Radius.lg, style: .continuous)
                .stroke(Tokens.Color.separator.color.opacity(0.6), lineWidth: 0.5)
        }
    }

    private var identity: some View {
        VStack(alignment: .leading, spacing: Tokens.Spacing.xxs) {
            Text(verbatim: tv.name)
                .font(Tokens.Typography.headline.font)
                .foregroundStyle(Tokens.Color.textPrimary.color)
            if let brand = tv.brand, brand != tv.name {
                Text(verbatim: brand)
                    .font(Tokens.Typography.subheadline.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
            }
            Label {
                Text(L10n.Discovery.NotResponding.status)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
            } icon: {
                Image(systemName: "exclamationmark.triangle.fill")
                    .foregroundStyle(Tokens.Color.warning.color)
                    .accessibilityHidden(true)
            }
            .font(Tokens.Typography.footnote.font)
            .padding(.top, Tokens.Spacing.xxs)
        }
        .multilineTextAlignment(.leading)
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

extension UnresponsiveTV {
    /// What is wrong, as a sentence about the TV: by the name of a saved TV, else by the brand.
    var message: LocalizedStringResource {
        // A brand such as "Android TV" already says TV: it stands alone in the sentence, like a name.
        if savedName == nil, let brand, !brand.hasSuffix("TV") {
            return L10n.Discovery.NotResponding.bodyBrand(brand)
        }
        return L10n.Discovery.NotResponding.bodyName(name)
    }
}
