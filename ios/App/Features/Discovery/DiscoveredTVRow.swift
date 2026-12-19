import DesignSystem
import OnboardingFeature
import SwiftUI

/// One TV in the discovery list: its name, brand and model as the TV reports them (plain text,
/// never a logo) and what connecting will ask of the user.
struct DiscoveredTVRow: View {
    let tv: DiscoveredTV

    var body: some View {
        DiscoveryCardLabel(systemName: "tv") {
            Text(verbatim: tv.name)
                .font(Tokens.Typography.headline.font)
                .foregroundStyle(Tokens.Color.textPrimary.color)
            if let details {
                Text(verbatim: details)
                    .font(Tokens.Typography.subheadline.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
            }
            if let hint = tv.hint {
                Label {
                    Text(hint.message)
                } icon: {
                    Image(systemName: hint.symbolName)
                        .accessibilityHidden(true)
                }
                .font(Tokens.Typography.footnote.font)
                .foregroundStyle(Tokens.Color.accent.color)
                .padding(.top, Tokens.Spacing.xxs)
            }
        }
    }

    /// Brand and model, both data from the TV, side by side.
    private var details: String? {
        let parts = [tv.brand, tv.model].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }
}

extension PairingHint {
    /// The short line under a TV's name.
    var message: LocalizedStringResource {
        switch self {
        case .confirmOnTV:
            return L10n.Discovery.Hint.confirmOnTv
        case .codeOnTV:
            return L10n.Discovery.Hint.codeOnTv
        case .noPairing:
            return L10n.Discovery.Hint.noPairing
        }
    }

    var symbolName: String {
        switch self {
        case .confirmOnTV:
            return "checkmark.circle"
        case .codeOnTV:
            return "number.square"
        case .noPairing:
            return "bolt"
        }
    }
}

/// A tappable card: a symbol, lines of text and a forward chevron (it mirrors in Arabic). At
/// accessibility text sizes the symbol sits above the text (`OnboardingLayout.symbolRow`). Read by
/// VoiceOver as one element; wrap it in a `Button` with `DiscoveryCardButtonStyle`.
struct DiscoveryCardLabel<Content: View>: View {
    private let systemName: String
    private let content: Content

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    init(systemName: String, @ViewBuilder content: () -> Content) {
        self.systemName = systemName
        self.content = content()
    }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Tokens.Radius.lg, style: .continuous)
        let symbolAndText = OnboardingLayout.symbolRow(for: dynamicTypeSize, alignment: .center)
        HStack(spacing: Tokens.Spacing.md) {
            symbolAndText {
                DiscoveryCardSymbol(systemName: systemName)
                VStack(alignment: .leading, spacing: Tokens.Spacing.xxs) {
                    content
                }
                .multilineTextAlignment(.leading)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            Image(systemName: "chevron.forward")
                .font(Tokens.Typography.footnote.font.weight(.semibold))
                .foregroundStyle(Tokens.Color.textSecondary.color)
                .accessibilityHidden(true)
        }
        .padding(Tokens.Spacing.lg)
        .frame(minHeight: Tokens.Size.minTouchTarget)
        .background(Tokens.Color.surface.color, in: shape)
        .overlay {
            shape.stroke(Tokens.Color.separator.color.opacity(0.6), lineWidth: 0.5)
        }
        .contentShape(shape)
        .accessibilityElement(children: .combine)
    }
}

/// The symbol of a discovery card in a tinted rounded square. Decorative.
struct DiscoveryCardSymbol: View {
    let systemName: String
    var tint = Tokens.Color.accent.color

    @ScaledMetric(relativeTo: .title2) private var size: CGFloat = 44

    var body: some View {
        Image(systemName: systemName)
            .font(Tokens.Typography.title2.font)
            .foregroundStyle(tint)
            .frame(width: size, height: size)
            .background(tint.opacity(0.12), in: RoundedRectangle(cornerRadius: Tokens.Radius.md, style: .continuous))
            .accessibilityHidden(true)
    }
}

/// The press state of a discovery card: a darker overlay and a slight shrink (no shrink with
/// Reduce Motion).
struct DiscoveryCardButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        DiscoveryCardButtonBody(configuration: configuration)
    }
}

private struct DiscoveryCardButtonBody: View {
    let configuration: ButtonStyleConfiguration

    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        configuration.label
            .overlay {
                if configuration.isPressed {
                    RoundedRectangle(cornerRadius: Tokens.Radius.lg, style: .continuous)
                        .fill(Tokens.Color.pressedOverlay.color)
                }
            }
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.98 : 1)
            .opacity(isEnabled ? 1 : 0.45)
            .animation(.easeOut(duration: Tokens.Motion.fast), value: configuration.isPressed)
    }
}
