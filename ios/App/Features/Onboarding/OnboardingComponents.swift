import DesignSystem
import SwiftUI

/// Layout shared by the onboarding and discovery screens.
enum OnboardingLayout {
    /// The readable width of the content on iPad and in landscape.
    static let contentWidth: CGFloat = 560
}

/// A large symbol in a tinted rounded square, at the top of an onboarding screen. Decorative.
/// With `isAnimating` its layers pulse (searching), unless Reduce Motion is on.
struct OnboardingSymbol: View {
    let systemName: String
    var tint = Tokens.Color.accent.color
    var isAnimating = false

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ScaledMetric(relativeTo: .largeTitle) private var size: CGFloat = 88

    var body: some View {
        Image(systemName: systemName)
            .font(.system(size: size * 0.42, weight: .semibold))
            .foregroundStyle(tint)
            .symbolEffect(.variableColor.iterative, options: .repeating, isActive: isAnimating && !reduceMotion)
            .frame(width: size, height: size)
            .background(tint.opacity(0.14), in: RoundedRectangle(cornerRadius: Tokens.Radius.xl, style: .continuous))
            .accessibilityHidden(true)
    }
}

/// A row with a symbol, a heading and a sentence, read by VoiceOver as one element.
struct OnboardingFeatureRow: View {
    let systemName: String
    let title: LocalizedStringResource
    let message: LocalizedStringResource

    @ScaledMetric(relativeTo: .title2) private var iconWidth: CGFloat = 36

    var body: some View {
        HStack(alignment: .top, spacing: Tokens.Spacing.lg) {
            Image(systemName: systemName)
                .font(Tokens.Typography.title2.font)
                .foregroundStyle(Tokens.Color.accent.color)
                .frame(width: iconWidth)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: Tokens.Spacing.xxs) {
                Text(title)
                    .font(Tokens.Typography.headline.font)
                    .foregroundStyle(Tokens.Color.textPrimary.color)
                Text(message)
                    .font(Tokens.Typography.subheadline.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
            }
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .accessibilityElement(children: .combine)
    }
}

/// A short line with a symbol in front, such as a point of an explanation.
struct OnboardingPoint: View {
    let systemName: String
    let text: LocalizedStringResource

    @ScaledMetric(relativeTo: .body) private var iconWidth: CGFloat = 28

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: Tokens.Spacing.md) {
            Image(systemName: systemName)
                .font(Tokens.Typography.headline.font)
                .foregroundStyle(Tokens.Color.accent.color)
                .frame(width: iconWidth)
                .accessibilityHidden(true)
            Text(text)
                .font(Tokens.Typography.body.font)
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

/// Keeps a screen's main buttons above the bottom edge, over the screen background, at the
/// readable width.
struct OnboardingBottomBar<Content: View>: View {
    private let content: Content

    init(@ViewBuilder content: () -> Content) {
        self.content = content()
    }

    var body: some View {
        VStack(spacing: Tokens.Spacing.sm) {
            content
        }
        .padding(.horizontal, Tokens.Spacing.xl)
        .padding(.top, Tokens.Spacing.md)
        .padding(.bottom, Tokens.Spacing.sm)
        .frame(maxWidth: OnboardingLayout.contentWidth)
        .frame(maxWidth: .infinity)
        .background {
            Tokens.Color.background.color
                .opacity(0.96)
                .ignoresSafeArea(edges: .bottom)
        }
    }
}
