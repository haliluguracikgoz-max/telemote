import DesignSystem
import SwiftUI

/// Phase 0 shell screen. It proves the localization pipeline end to end (five languages, CLDR
/// plural forms, right-to-left Arabic) and the physical-direction rule. Onboarding replaces it in
/// Phase 1.
struct HelloView: View {
    /// Counts that hit every CLDR plural category our languages use (Arabic needs all six).
    private static let pluralSamples = [0, 1, 2, 3, 11, 100]

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Tokens.Spacing.xl) {
                header
                localizationCard
                physicalDirectionSample
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(Tokens.Spacing.xl)
        }
        .background {
            Tokens.Color.background.color.ignoresSafeArea()
        }
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: Tokens.Spacing.sm) {
            Image(systemName: "av.remote.fill")
                .font(.system(size: Tokens.Size.iconLarge))
                .foregroundStyle(Tokens.Color.accent.color)
                .accessibilityHidden(true)
            Text(L10n.Hello.title)
                .font(Tokens.Typography.largeTitle.font)
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("hello.title")
            Text(L10n.Hello.subtitle)
                .font(Tokens.Typography.body.font)
                .foregroundStyle(Tokens.Color.textSecondary.color)
                .accessibilityIdentifier("hello.subtitle")
        }
    }

    private var localizationCard: some View {
        VStack(alignment: .leading, spacing: Tokens.Spacing.md) {
            InfoRow(
                label: L10n.Hello.languageLabel,
                value: L10n.Hello.languageName,
                identifier: "hello.language"
            )
            InfoRow(
                label: L10n.Hello.directionLabel,
                value: L10n.Hello.directionValue,
                identifier: "hello.direction"
            )
            Divider()
            ForEach(Self.pluralSamples, id: \.self) { count in
                Text(L10n.Hello.tvCount(count))
                    .font(Tokens.Typography.callout.font)
                    .foregroundStyle(Tokens.Color.textPrimary.color)
                    .accessibilityIdentifier("hello.tvCount.\(count)")
            }
        }
        .padding(Tokens.Spacing.lg)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            Tokens.Color.surface.color,
            in: RoundedRectangle(cornerRadius: Tokens.Radius.lg, style: .continuous)
        )
    }

    /// Arrow keys keep their physical direction in every language, including Arabic.
    private var physicalDirectionSample: some View {
        VStack(alignment: .leading, spacing: Tokens.Spacing.sm) {
            HStack(spacing: Tokens.Spacing.xl) {
                Image(systemName: "arrow.left")
                    .accessibilityLabel(Text(L10n.Common.arrowLeft))
                    .accessibilityIdentifier("hello.arrow.left")
                Image(systemName: "arrow.right")
                    .accessibilityLabel(Text(L10n.Common.arrowRight))
                    .accessibilityIdentifier("hello.arrow.right")
            }
            .font(Tokens.Typography.title2.font)
            .foregroundStyle(Tokens.Color.accent.color)
            .physicalDirection()
            Text(L10n.Hello.arrowsCaption)
                .font(Tokens.Typography.footnote.font)
                .foregroundStyle(Tokens.Color.textSecondary.color)
        }
    }
}

/// A label and value on one line; the row mirrors in right-to-left languages.
private struct InfoRow: View {
    let label: LocalizedStringResource
    let value: LocalizedStringResource
    let identifier: String

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: Tokens.Spacing.md) {
            Text(label)
                .foregroundStyle(Tokens.Color.textSecondary.color)
                .accessibilityIdentifier("\(identifier).label")
            Spacer(minLength: Tokens.Spacing.md)
            Text(value)
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .accessibilityIdentifier(identifier)
        }
        .font(Tokens.Typography.body.font)
    }
}

#Preview {
    HelloView()
}
