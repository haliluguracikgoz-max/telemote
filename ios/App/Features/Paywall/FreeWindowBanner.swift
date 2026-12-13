import DesignSystem
import Entitlements
import SwiftUI

/// The non-blocking banner shown during the free window (ADR 0002): the time left, in whole hours
/// and in minutes during the last hour, and a Subscribe action that opens the paywall early. It shows
/// nothing once no time is left. Feed it `AccessService.freeTimeRemaining`, which changes exactly
/// when the displayed value does. Neutral wording, no countdown in seconds, no urgency.
///
/// At the default text sizes the time left and Subscribe share one line. At accessibility text sizes
/// Subscribe moves under the text: sharing the width there squeezes both into narrow columns that
/// break words in the middle.
///
/// Like the system's bars, the banner's text stops growing at the first accessibility size (AX1): the
/// banner stays on every signed-in screen, and at AX5 it would cover almost half of it and break long
/// words again. The cap is visual only: VoiceOver reads the whole text, Subscribe keeps its 44-point
/// target, and the paywall itself keeps full Dynamic Type.
struct FreeWindowBanner: View {
    /// Seconds left in the free window; nil outside it.
    let remaining: TimeInterval?
    let onSubscribe: @MainActor () -> Void

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        if let remaining, let timeLeft = FreeTimeLeft(remaining: remaining) {
            Group {
                if dynamicTypeSize.isAccessibilitySize {
                    stacked(timeLeft)
                } else {
                    row(timeLeft)
                }
            }
            .dynamicTypeSize(...DynamicTypeSize.accessibility1)
            .glassSurface(in: RoundedRectangle(cornerRadius: Tokens.Radius.lg, style: .continuous))
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("paywall.banner")
        }
    }

    /// One line: the clock, the time left (wrapping as needed) and Subscribe, which keeps its whole width.
    private func row(_ timeLeft: FreeTimeLeft) -> some View {
        HStack(spacing: Tokens.Spacing.md) {
            clock
            timeLeftText(timeLeft)
            subscribeButton
                .layoutPriority(1)
        }
        .padding(.leading, Tokens.Spacing.lg)
        .padding(.trailing, Tokens.Spacing.sm)
        .padding(.vertical, Tokens.Spacing.xs)
    }

    /// The clock beside a column that holds the time left and, under it, Subscribe: both get its full width.
    private func stacked(_ timeLeft: FreeTimeLeft) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: Tokens.Spacing.md) {
            clock
            VStack(alignment: .leading, spacing: Tokens.Spacing.xxs) {
                timeLeftText(timeLeft)
                // The tertiary style pads its label by `sm` on each side: line the label up with the text.
                subscribeButton
                    .padding(.leading, -Tokens.Spacing.sm)
            }
        }
        .padding(.horizontal, Tokens.Spacing.lg)
        .padding(.vertical, Tokens.Spacing.sm)
    }

    private var clock: some View {
        Image(systemName: "clock")
            .font(Tokens.Typography.subheadline.font)
            .foregroundStyle(Tokens.Color.accent.color)
            .accessibilityHidden(true)
    }

    private func timeLeftText(_ timeLeft: FreeTimeLeft) -> some View {
        Text(timeLeft.bannerText)
            .font(Tokens.Typography.subheadline.font)
            .foregroundStyle(Tokens.Color.textPrimary.color)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityIdentifier("paywall.banner.timeLeft")
    }

    private var subscribeButton: some View {
        Button {
            HapticEngine.shared.play(.keyPress)
            onSubscribe()
        } label: {
            // One line, never broken mid-word: on narrow phones at the largest sizes it shrinks instead.
            Text(L10n.Paywall.Action.subscribe)
                .font(Tokens.Typography.subheadline.font.weight(.semibold))
                .lineLimit(1)
                .minimumScaleFactor(0.7)
        }
        .buttonStyle(.tertiary)
        .accessibilityIdentifier("paywall.banner.subscribe")
    }
}
