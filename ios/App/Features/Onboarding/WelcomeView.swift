import DesignSystem
import OnboardingFeature
import SwiftUI

/// The value screen (ADR 0001), shown before sign-in: what the app does. Every highlight names
/// something that works in this build; brand names are plain text, never logos.
struct WelcomeView: View {
    let content: WelcomeContent
    let onContinue: @MainActor () -> Void

    var body: some View {
        ScrollView {
            VStack(spacing: Tokens.Spacing.xxl) {
                WelcomeHero()
                header
                VStack(alignment: .leading, spacing: Tokens.Spacing.xl) {
                    ForEach(content.highlights) { highlight in
                        row(for: highlight)
                    }
                }
                if content.highlights.contains(.supportedBrands) {
                    Text(L10n.Onboarding.Welcome.disclaimer)
                        .font(Tokens.Typography.footnote.font)
                        .foregroundStyle(Tokens.Color.textSecondary.color)
                        .multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("onboarding.welcome.disclaimer")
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
                Button {
                    HapticEngine.shared.play(.firmPress)
                    onContinue()
                } label: {
                    Text(L10n.Onboarding.Welcome.startButton)
                }
                .buttonStyle(.primary)
                .accessibilityIdentifier("onboarding.welcome.continue")
            }
        }
        .screenBackground()
    }

    private var header: some View {
        VStack(spacing: Tokens.Spacing.sm) {
            Text(L10n.Onboarding.Welcome.title)
                .font(Tokens.Typography.largeTitle.font)
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("onboarding.welcome.title")
            Text(L10n.Onboarding.Welcome.subtitle)
                .font(Tokens.Typography.body.font)
                .foregroundStyle(Tokens.Color.textSecondary.color)
        }
        .multilineTextAlignment(.center)
        .fixedSize(horizontal: false, vertical: true)
    }

    @ViewBuilder
    private func row(for highlight: WelcomeHighlight) -> some View {
        switch highlight {
        case .supportedBrands:
            OnboardingFeatureRow(
                systemName: "tv",
                title: L10n.Onboarding.Welcome.Highlight.brandsTitle,
                message: L10n.Onboarding.Welcome.Highlight.brandsBody(content.brandNames.formatted(.list(type: .and)))
            )
        case .automaticDiscovery:
            OnboardingFeatureRow(
                systemName: "dot.radiowaves.left.and.right",
                title: L10n.Onboarding.Welcome.Highlight.discoveryTitle,
                message: L10n.Onboarding.Welcome.Highlight.discoveryBody
            )
        case .demoTV:
            OnboardingFeatureRow(
                systemName: "play.tv",
                title: L10n.Onboarding.Welcome.Highlight.demoTitle,
                message: L10n.Onboarding.Welcome.Highlight.demoBody
            )
        case .privacy:
            OnboardingFeatureRow(
                systemName: "hand.raised",
                title: L10n.Onboarding.Welcome.Highlight.privacyTitle,
                message: L10n.Onboarding.Welcome.Highlight.privacyBody
            )
        }
    }
}

/// The value screen's illustration: a remote reaching a TV. Decorative; the waves animate unless
/// Reduce Motion is on, and the picture keeps its direction in right-to-left languages.
private struct WelcomeHero: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ScaledMetric(relativeTo: .largeTitle) private var tile: CGFloat = 96

    var body: some View {
        HStack(spacing: Tokens.Spacing.md) {
            Image(systemName: "av.remote.fill")
                .font(.system(size: tile * 0.42, weight: .semibold))
                .foregroundStyle(Tokens.Color.onAccent.color)
                .frame(width: tile, height: tile)
                .background(gradient, in: RoundedRectangle(cornerRadius: Tokens.Radius.xl, style: .continuous))
                .shadow(color: Tokens.Color.shadow.color, radius: 12, y: 6)
                .accessibilityHidden(true)
            Image(systemName: "dot.radiowaves.right")
                .font(.system(size: tile * 0.3, weight: .semibold))
                .foregroundStyle(Tokens.Color.accent.color)
                .symbolEffect(.variableColor.iterative, options: .repeating, isActive: !reduceMotion)
                .accessibilityHidden(true)
            Image(systemName: "tv")
                .font(.system(size: tile * 0.5, weight: .regular))
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .frame(width: tile, height: tile)
                .accessibilityHidden(true)
        }
        .physicalDirection()
        .accessibilityHidden(true)
    }

    private var gradient: LinearGradient {
        LinearGradient(
            colors: [Tokens.Color.accent.color, Tokens.Color.brandIndigo.color],
            startPoint: .topLeading,
            endPoint: .bottomTrailing
        )
    }
}
