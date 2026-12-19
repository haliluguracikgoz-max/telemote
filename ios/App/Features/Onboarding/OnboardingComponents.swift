import DesignSystem
import SwiftUI

/// Layout shared by the onboarding and discovery screens.
enum OnboardingLayout {
    /// The readable width of the content on iPad and in landscape.
    static let contentWidth: CGFloat = 560

    /// A symbol in front of its text: side by side, or, at accessibility text sizes, the symbol above
    /// the text, which then gets the full width. Beside a symbol column that grows with the text,
    /// long words such as "Televizyonunuz" or "démonstration" broke in the middle at AX3. The
    /// paywall's value points do the same.
    @MainActor
    static func symbolRow(
        for dynamicTypeSize: DynamicTypeSize,
        alignment: VerticalAlignment = .firstTextBaseline,
        spacing: CGFloat = Tokens.Spacing.md
    ) -> AnyLayout {
        if dynamicTypeSize.isAccessibilitySize {
            return AnyLayout(VStackLayout(alignment: .leading, spacing: Tokens.Spacing.xs))
        }
        return AnyLayout(HStackLayout(alignment: alignment, spacing: spacing))
    }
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

/// A row with a symbol, a heading and a sentence, read by VoiceOver as one element. At accessibility
/// text sizes the symbol sits above the text (`OnboardingLayout.symbolRow`).
struct OnboardingFeatureRow: View {
    let systemName: String
    let title: LocalizedStringResource
    let message: LocalizedStringResource

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .title2) private var iconWidth: CGFloat = 36

    var body: some View {
        let layout = OnboardingLayout.symbolRow(for: dynamicTypeSize, alignment: .top, spacing: Tokens.Spacing.lg)
        layout {
            Image(systemName: systemName)
                .font(Tokens.Typography.title2.font)
                .foregroundStyle(Tokens.Color.accent.color)
                .frame(width: dynamicTypeSize.isAccessibilitySize ? nil : iconWidth)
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

/// A short line with a symbol in front, such as a point of an explanation. At accessibility text
/// sizes the symbol sits above the text (`OnboardingLayout.symbolRow`).
struct OnboardingPoint: View {
    let systemName: String
    let text: LocalizedStringResource

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .body) private var iconWidth: CGFloat = 28

    var body: some View {
        let layout = OnboardingLayout.symbolRow(for: dynamicTypeSize)
        layout {
            Image(systemName: systemName)
                .font(Tokens.Typography.headline.font)
                .foregroundStyle(Tokens.Color.accent.color)
                .frame(width: dynamicTypeSize.isAccessibilitySize ? nil : iconWidth)
                .accessibilityHidden(true)
            Text(text)
                .font(Tokens.Typography.body.font)
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

/// One numbered instruction. The number is a localized numeral; at accessibility text sizes it sits
/// above the text (`OnboardingLayout.symbolRow`).
struct NumberedStep: View {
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

/// A column of text links (buttons in the `.tertiary` style) that line up with the heading, text or
/// card above them: on the leading edge, which is the right edge in right-to-left languages. The style
/// pads each title by `Spacing.sm` on both sides, which set the titles in from that edge; here that
/// padding reaches into the screen margin instead, so the touch area and the press state stay the
/// style's. The style also centers a title's wrapped lines: give each title
/// `.multilineTextAlignment(.leading)`.
struct OnboardingLinkColumn<Content: View>: View {
    private let content: Content

    init(@ViewBuilder content: () -> Content) {
        self.content = content()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            content
        }
        .buttonStyle(.tertiary)
        .padding(.horizontal, -Tokens.Spacing.sm)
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

/// Choices of equal weight, for a consent: side by side at the same width when every label fits
/// on one line that way, otherwise stacked at full width (long translations, large text). Neither
/// choice gets more room than the other.
struct EqualChoicesLayout: Layout {
    var spacing: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard !subviews.isEmpty else { return .zero }
        let width = proposal.width ?? idealRowWidth(of: subviews)
        if let itemWidth = rowItemWidth(for: subviews, in: width) {
            return CGSize(width: width, height: rowHeight(of: subviews, itemWidth: itemWidth))
        }
        let heights = subviews.map { $0.sizeThatFits(ProposedViewSize(width: width, height: nil)).height }
        return CGSize(width: width, height: heights.reduce(0, +) + spacing * CGFloat(subviews.count - 1))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        guard !subviews.isEmpty else { return }
        if let itemWidth = rowItemWidth(for: subviews, in: bounds.width) {
            let height = rowHeight(of: subviews, itemWidth: itemWidth)
            for (index, subview) in subviews.enumerated() {
                let x = bounds.minX + CGFloat(index) * (itemWidth + spacing)
                subview.place(
                    at: CGPoint(x: x, y: bounds.minY),
                    proposal: ProposedViewSize(width: itemWidth, height: height)
                )
            }
            return
        }
        var y = bounds.minY
        for subview in subviews {
            let height = subview.sizeThatFits(ProposedViewSize(width: bounds.width, height: nil)).height
            subview.place(
                at: CGPoint(x: bounds.minX, y: y),
                proposal: ProposedViewSize(width: bounds.width, height: height)
            )
            y += height + spacing
        }
    }

    /// The width of each choice in a row, or nil when the widest label would not fit on one line.
    private func rowItemWidth(for subviews: Subviews, in width: CGFloat) -> CGFloat? {
        let count = CGFloat(subviews.count)
        let itemWidth = (width - spacing * (count - 1)) / count
        return itemWidth >= widestIdealWidth(of: subviews) ? itemWidth : nil
    }

    private func rowHeight(of subviews: Subviews, itemWidth: CGFloat) -> CGFloat {
        subviews.map { $0.sizeThatFits(ProposedViewSize(width: itemWidth, height: nil)).height }.max() ?? 0
    }

    private func idealRowWidth(of subviews: Subviews) -> CGFloat {
        let count = CGFloat(subviews.count)
        return widestIdealWidth(of: subviews) * count + spacing * (count - 1)
    }

    private func widestIdealWidth(of subviews: Subviews) -> CGFloat {
        subviews.map { $0.sizeThatFits(.unspecified).width }.max() ?? 0
    }
}
