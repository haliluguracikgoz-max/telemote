import DesignSystem
import Entitlements
import SwiftUI

/// The notice shown before sign-in (ADR 0002, App Review): how long the free access lasts from the
/// first sign-in with an email address, once per address, and the yearly price needed after it.
/// ADR 0003: a re-created account keeps the old window's end, so the text never promises free time
/// to every sign-in. The price comes from the App Store; without it (offline, purchases unavailable)
/// the notice still states the length and that a yearly subscription follows. Nothing is shown when
/// there is no free window (`hours` is 0).
struct FreeWindowNotice: View {
    /// The free window's length (`RemoteConfig.freeWindowHours`, 24 by default).
    let hours: Int
    let purchases: any PurchaseProviding

    @State private var localizedPrice: String?

    var body: some View {
        if hours > 0 {
            HStack(alignment: .firstTextBaseline, spacing: Tokens.Spacing.sm) {
                Image(systemName: "gift")
                    .foregroundStyle(Tokens.Color.accent.color)
                    .accessibilityHidden(true)
                Text(message)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .font(Tokens.Typography.footnote.font)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("paywall.notice")
            .task {
                if let offer = try? await purchases.currentOffer() {
                    localizedPrice = offer.localizedPrice
                }
            }
        }
    }

    private var message: LocalizedStringResource {
        if let localizedPrice {
            return L10n.Paywall.Notice.freeWindow(hours, price: localizedPrice)
        }
        return L10n.Paywall.Notice.freeWindowWithoutPrice(hours)
    }
}
