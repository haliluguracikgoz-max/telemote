import DesignSystem
import SwiftUI

/// One line of what the subscription includes on the paywall: a symbol, a title and a short description.
///
/// At the default text sizes the symbol stands in a column beside the text. At accessibility text sizes
/// it sits above the text instead, which then gets the card's full width: beside the scaled symbol
/// column, long words such as "telefonunuzda" or "télécommande" broke in the middle at AX3.
struct ValuePointRow: View {
    let symbol: String
    let title: LocalizedStringResource
    let detail: LocalizedStringResource

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .headline) private var symbolWidth: CGFloat = 28

    var body: some View {
        Group {
            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: Tokens.Spacing.xs) {
                    symbolImage
                    texts
                }
            } else {
                HStack(alignment: .firstTextBaseline, spacing: Tokens.Spacing.md) {
                    symbolImage
                        .frame(width: symbolWidth)
                    texts
                }
            }
        }
        .accessibilityElement(children: .combine)
    }

    private var symbolImage: some View {
        Image(systemName: symbol)
            .font(Tokens.Typography.headline.font)
            .foregroundStyle(Tokens.Color.accent.color)
            .accessibilityHidden(true)
    }

    private var texts: some View {
        VStack(alignment: .leading, spacing: Tokens.Spacing.xxs) {
            Text(title)
                .font(Tokens.Typography.headline.font)
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .fixedSize(horizontal: false, vertical: true)
            Text(detail)
                .font(Tokens.Typography.subheadline.font)
                .foregroundStyle(Tokens.Color.textSecondary.color)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
