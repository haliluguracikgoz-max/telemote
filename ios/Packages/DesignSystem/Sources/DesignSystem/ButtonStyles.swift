#if canImport(SwiftUI)
import SwiftUI

/// The main call to action of a screen: a full-width accent button (danger for a destructive
/// role). With `isLoading` it shows a spinner in place of its title; also apply
/// `.disabled(isLoading)` so it cannot be pressed twice.
///
/// ```swift
/// Button { model.submit() } label: { Text(L10n.Auth.Email.ctaContinue) }
///     .buttonStyle(.primary(isLoading: model.isSubmitting))
///     .disabled(model.isSubmitting)
/// ```
public struct PrimaryButtonStyle: ButtonStyle {
    private let isLoading: Bool

    public init(isLoading: Bool = false) {
        self.isLoading = isLoading
    }

    public func makeBody(configuration: Configuration) -> some View {
        ActionButtonBody(configuration: configuration, kind: .primary, isLoading: isLoading)
    }
}

/// A secondary action beside a primary one: a full-width glass button (material before iOS 26)
/// with accent text (danger for a destructive role).
public struct SecondaryButtonStyle: ButtonStyle {
    private let isLoading: Bool

    public init(isLoading: Bool = false) {
        self.isLoading = isLoading
    }

    public func makeBody(configuration: Configuration) -> some View {
        ActionButtonBody(configuration: configuration, kind: .secondary, isLoading: isLoading)
    }
}

/// A low-emphasis text action ("Resend code"): accent text without a background, at least 44
/// points tall.
public struct TertiaryButtonStyle: ButtonStyle {
    public init() {}

    public func makeBody(configuration: Configuration) -> some View {
        TertiaryButtonBody(configuration: configuration)
    }
}

extension ButtonStyle where Self == PrimaryButtonStyle {
    /// A primary button: `PrimaryButtonStyle()`.
    public static var primary: PrimaryButtonStyle { PrimaryButtonStyle() }

    /// A primary button that shows a spinner while `isLoading`.
    public static func primary(isLoading: Bool) -> PrimaryButtonStyle {
        PrimaryButtonStyle(isLoading: isLoading)
    }
}

extension ButtonStyle where Self == SecondaryButtonStyle {
    /// A secondary button: `SecondaryButtonStyle()`.
    public static var secondary: SecondaryButtonStyle { SecondaryButtonStyle() }

    /// A secondary button that shows a spinner while `isLoading`.
    public static func secondary(isLoading: Bool) -> SecondaryButtonStyle {
        SecondaryButtonStyle(isLoading: isLoading)
    }
}

extension ButtonStyle where Self == TertiaryButtonStyle {
    /// A text button: `TertiaryButtonStyle()`.
    public static var tertiary: TertiaryButtonStyle { TertiaryButtonStyle() }
}

private enum ActionButtonKind {
    case primary
    case secondary
}

private struct ActionButtonBody: View {
    let configuration: ButtonStyleConfiguration
    let kind: ActionButtonKind
    let isLoading: Bool

    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ScaledMetric(relativeTo: .headline) private var minimumHeight: CGFloat = 52

    private var shape: RoundedRectangle {
        RoundedRectangle(cornerRadius: Tokens.Radius.lg, style: .continuous)
    }

    private var isDestructive: Bool {
        configuration.role == .destructive
    }

    private var foreground: Color {
        switch kind {
        case .primary:
            Tokens.Color.onAccent.color
        case .secondary:
            (isDestructive ? Tokens.Color.danger : Tokens.Color.accent).color
        }
    }

    var body: some View {
        ZStack {
            configuration.label
                .opacity(isLoading ? 0 : 1)
            if isLoading {
                ProgressView()
                    .tint(foreground)
            }
        }
        .font(Tokens.Typography.headline.font)
        .foregroundStyle(foreground)
        .multilineTextAlignment(.center)
        .padding(.horizontal, Tokens.Spacing.lg)
        .padding(.vertical, Tokens.Spacing.md)
        .frame(maxWidth: .infinity, minHeight: minimumHeight)
        .background {
            background
        }
        .overlay {
            if configuration.isPressed {
                shape.fill(Tokens.Color.pressedOverlay.color)
            }
        }
        .contentShape(shape)
        .scaleEffect(configuration.isPressed && !reduceMotion ? 0.98 : 1)
        .opacity(isEnabled ? 1 : 0.45)
        .animation(.easeOut(duration: Tokens.Motion.fast), value: configuration.isPressed)
    }

    @ViewBuilder
    private var background: some View {
        switch kind {
        case .primary:
            shape.fill((isDestructive ? Tokens.Color.danger : Tokens.Color.accent).color)
        case .secondary:
            Color.clear.glassSurface(in: shape)
        }
    }
}

private struct TertiaryButtonBody: View {
    let configuration: ButtonStyleConfiguration

    @Environment(\.isEnabled) private var isEnabled

    private var opacity: Double {
        if configuration.isPressed {
            return 0.55
        }
        return isEnabled ? 1 : 0.45
    }

    var body: some View {
        configuration.label
            .font(Tokens.Typography.headline.font)
            .foregroundStyle((configuration.role == .destructive ? Tokens.Color.danger : Tokens.Color.accent).color)
            .multilineTextAlignment(.center)
            .padding(.horizontal, Tokens.Spacing.sm)
            .frame(minHeight: Tokens.Size.minTouchTarget)
            .contentShape(Rectangle())
            .opacity(opacity)
            .animation(.easeOut(duration: Tokens.Motion.fast), value: configuration.isPressed)
    }
}
#endif
