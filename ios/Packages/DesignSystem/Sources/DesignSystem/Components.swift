#if canImport(SwiftUI)
import SwiftUI

#if os(iOS)
import UIKit
#endif

/// A titled action in a toast or a status chip ("Troubleshoot", "Wake TV"). For a close button,
/// `title` is the accessibility label.
public struct LabeledAction {
    public let title: LocalizedStringResource
    public let handler: @MainActor () -> Void

    public init(_ title: LocalizedStringResource, handler: @escaping @MainActor () -> Void) {
        self.title = title
        self.handler = handler
    }
}

// MARK: - Card

/// How a card is filled.
public enum CardStyle: Sendable {
    /// The `surface` color: lists, settings, explanations.
    case solid
    /// Liquid Glass on iOS 26 (material before): panels floating over rich content.
    case glass
}

/// A rounded panel that groups related content. Content is leading-aligned (it mirrors in Arabic).
public struct Card<Content: View>: View {
    private let style: CardStyle
    private let padding: CGFloat
    private let content: Content

    public init(style: CardStyle = .solid, padding: CGFloat = Tokens.Spacing.lg, @ViewBuilder content: () -> Content) {
        self.style = style
        self.padding = padding
        self.content = content()
    }

    public var body: some View {
        let shape = RoundedRectangle(cornerRadius: Tokens.Radius.lg, style: .continuous)
        content
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background {
                switch style {
                case .solid:
                    shape.fill(Tokens.Color.surface.color)
                case .glass:
                    Color.clear.glassSurface(in: shape)
                }
            }
    }
}

// MARK: - Inline toast

/// The tone of an inline toast.
public enum ToastStyle: Hashable, Sendable {
    case error
    case warning
    case info
    case success

    var symbolName: String {
        switch self {
        case .error: "exclamationmark.octagon.fill"
        case .warning: "exclamationmark.triangle.fill"
        case .info: "info.circle.fill"
        case .success: "checkmark.circle.fill"
        }
    }

    var tint: ColorToken {
        switch self {
        case .error: Tokens.Color.danger
        case .warning: Tokens.Color.warning
        case .info: Tokens.Color.accent
        case .success: Tokens.Color.success
        }
    }
}

/// A short message shown inline over the content, never a system alert: an icon, the message, an
/// optional action and an optional close button. VoiceOver announces it when it appears. Pair an
/// error toast with `HapticPattern.error`.
public struct InlineToast: View {
    private let style: ToastStyle
    private let message: LocalizedStringResource
    private let action: LabeledAction?
    private let dismiss: LabeledAction?

    /// - Parameters:
    ///   - action: An optional button under the message, such as "Troubleshoot".
    ///   - dismiss: An optional close button; its title is the accessibility label ("Dismiss").
    public init(
        style: ToastStyle,
        message: LocalizedStringResource,
        action: LabeledAction? = nil,
        dismiss: LabeledAction? = nil
    ) {
        self.style = style
        self.message = message
        self.action = action
        self.dismiss = dismiss
    }

    public var body: some View {
        let shape = RoundedRectangle(cornerRadius: Tokens.Radius.lg, style: .continuous)
        HStack(alignment: .firstTextBaseline, spacing: Tokens.Spacing.md) {
            Image(systemName: style.symbolName)
                .font(Tokens.Typography.headline.font)
                .foregroundStyle(style.tint.color)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: Tokens.Spacing.xxs) {
                Text(message)
                    .font(Tokens.Typography.callout.font)
                    .foregroundStyle(Tokens.Color.textPrimary.color)
                    .fixedSize(horizontal: false, vertical: true)
                if let action {
                    Button {
                        action.handler()
                    } label: {
                        Text(action.title)
                            .multilineTextAlignment(.leading)
                    }
                    .buttonStyle(.tertiary)
                    // The style pads its title by `sm` on each side, which set it in from the
                    // message. That padding reaches into the gaps beside the column instead: the
                    // title lines up with the message (the right edge in Arabic), and the touch
                    // area and press state stay the style's.
                    .padding(.horizontal, -Tokens.Spacing.sm)
                    .accessibilityIdentifier("toast.action")
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if let dismiss {
                Button {
                    dismiss.handler()
                } label: {
                    Image(systemName: "xmark")
                        .font(Tokens.Typography.footnote.font.weight(.bold))
                        .foregroundStyle(Tokens.Color.textSecondary.color)
                        .frame(width: Tokens.Size.minTouchTarget, height: Tokens.Size.minTouchTarget)
                        .contentShape(Rectangle())
                        .accessibilityHidden(true)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text(dismiss.title))
                .accessibilityIdentifier("toast.dismiss")
            }
        }
        .padding(.leading, Tokens.Spacing.lg)
        .padding(.trailing, dismiss == nil ? Tokens.Spacing.lg : Tokens.Spacing.xs)
        .padding(.vertical, Tokens.Spacing.md)
        .background {
            shape
                .fill(Tokens.Color.surfaceElevated.color)
                .shadow(color: Tokens.Color.shadow.color, radius: 16, y: 6)
        }
        .overlay {
            shape.stroke(style.tint.color.opacity(0.45), lineWidth: 1)
        }
        .accessibilityElement(children: .contain)
        .onAppear {
            #if os(iOS)
            UIAccessibility.post(notification: .announcement, argument: String(localized: message))
            #endif
        }
    }
}

// MARK: - Status chip

/// What a status chip's indicator says.
public enum StatusTone: Hashable, Sendable {
    /// Working (connected): a success dot.
    case positive
    /// In progress (connecting): a small spinner.
    case progress
    /// Needs attention (reconnecting, limited mode): a warning dot.
    case attention
    /// Failed: a danger dot.
    case critical
    /// Off or idle (asleep, not connected): a neutral dot.
    case inactive

    var dotColor: ColorToken {
        switch self {
        case .positive: Tokens.Color.success
        case .progress: Tokens.Color.accent
        case .attention: Tokens.Color.warning
        case .critical: Tokens.Color.danger
        case .inactive: Tokens.Color.textSecondary
        }
    }
}

/// A compact glass capsule with a status ("Connected") and an optional action ("Wake TV").
public struct StatusChip: View {
    private let title: LocalizedStringResource
    private let tone: StatusTone
    private let action: LabeledAction?

    public init(_ title: LocalizedStringResource, tone: StatusTone, action: LabeledAction? = nil) {
        self.title = title
        self.tone = tone
        self.action = action
    }

    public var body: some View {
        HStack(spacing: Tokens.Spacing.sm) {
            indicator
            Text(title)
                .font(Tokens.Typography.caption.font)
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
            if let action {
                Rectangle()
                    .fill(Tokens.Color.separator.color)
                    .frame(width: 1, height: 16)
                    .accessibilityHidden(true)
                Button {
                    action.handler()
                } label: {
                    Text(action.title)
                        .font(Tokens.Typography.caption.font.weight(.semibold))
                        .foregroundStyle(Tokens.Color.accent.color)
                        .frame(minHeight: Tokens.Size.minTouchTarget)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("statusChip.action")
            }
        }
        .padding(.horizontal, Tokens.Spacing.md)
        .frame(minHeight: action == nil ? 32 : Tokens.Size.minTouchTarget)
        .glassSurface(in: Capsule())
        .accessibilityElement(children: action == nil ? .combine : .contain)
    }

    @ViewBuilder
    private var indicator: some View {
        if tone == .progress {
            ProgressView()
                .controlSize(.mini)
                .tint(tone.dotColor.color)
                .accessibilityHidden(true)
        } else {
            Circle()
                .fill(tone.dotColor.color)
                .frame(width: 8, height: 8)
                .accessibilityHidden(true)
        }
    }
}

// MARK: - Loading state

/// A centered spinner with an optional message, for screens and panels that are loading.
public struct LoadingStateView: View {
    private let message: LocalizedStringResource?

    public init(_ message: LocalizedStringResource? = nil) {
        self.message = message
    }

    public var body: some View {
        VStack(spacing: Tokens.Spacing.md) {
            ProgressView()
                .controlSize(.large)
                .tint(Tokens.Color.accent.color)
            if let message {
                Text(message)
                    .font(Tokens.Typography.callout.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
                    .multilineTextAlignment(.center)
            }
        }
        .padding(Tokens.Spacing.xl)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .combine)
    }
}
#endif
