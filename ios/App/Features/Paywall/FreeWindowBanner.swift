import DesignSystem
import Entitlements
import SwiftUI

/// The non-blocking banner shown during the free window (ADR 0002): the time left, in whole hours
/// and in minutes during the last hour, and a Subscribe action that opens the paywall early. It shows
/// nothing once no time is left. Feed it `AccessService.freeTimeRemaining`, which changes exactly
/// when the displayed value does. Neutral wording, no countdown in seconds, no urgency.
struct FreeWindowBanner: View {
    /// Seconds left in the free window; nil outside it.
    let remaining: TimeInterval?
    let onSubscribe: @MainActor () -> Void

    var body: some View {
        if let remaining, let timeLeft = FreeTimeLeft(remaining: remaining) {
            HStack(spacing: Tokens.Spacing.md) {
                Image(systemName: "clock")
                    .font(Tokens.Typography.subheadline.font)
                    .foregroundStyle(Tokens.Color.accent.color)
                    .accessibilityHidden(true)
                Text(timeLeft.bannerText)
                    .font(Tokens.Typography.subheadline.font)
                    .foregroundStyle(Tokens.Color.textPrimary.color)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("paywall.banner.timeLeft")
                Button {
                    HapticEngine.shared.play(.keyPress)
                    onSubscribe()
                } label: {
                    Text(L10n.Paywall.Action.subscribe)
                        .font(Tokens.Typography.subheadline.font.weight(.semibold))
                }
                .buttonStyle(.tertiary)
                .accessibilityIdentifier("paywall.banner.subscribe")
            }
            .padding(.leading, Tokens.Spacing.lg)
            .padding(.trailing, Tokens.Spacing.sm)
            .padding(.vertical, Tokens.Spacing.xs)
            .glassSurface(in: RoundedRectangle(cornerRadius: Tokens.Radius.lg, style: .continuous))
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("paywall.banner")
        }
    }
}
