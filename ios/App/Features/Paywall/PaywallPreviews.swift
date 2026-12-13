#if DEBUG
import DesignSystem
import Entitlements
import SwiftUI

#Preview("Paywall, free window ended") {
    PaywallView(
        purchases: PaywallPreviewData.purchases,
        access: PaywallPreviewData.access(),
        presentation: .locked(.freeWindowEnded, signOut: {}, deleteAccount: {}),
        links: PaywallPreviewData.links
    )
}

#Preview("Paywall, during the free window") {
    PaywallView(
        purchases: PaywallPreviewData.purchases,
        access: PaywallPreviewData.access(),
        presentation: .dismissible(close: {}),
        links: PaywallPreviewData.links
    )
}

#Preview("Paywall, purchases unavailable") {
    PaywallView(
        purchases: UnavailablePurchases(),
        access: PaywallPreviewData.access(),
        presentation: .locked(.subscriptionEnded, signOut: {}, deleteAccount: {}),
        links: PaywallPreviewData.links
    )
}

#Preview("Free window banner") {
    VStack(spacing: Tokens.Spacing.lg) {
        FreeWindowBanner(remaining: 5 * 60 * 60, onSubscribe: {})
        FreeWindowBanner(remaining: 12 * 60, onSubscribe: {})
    }
    .padding(Tokens.Spacing.lg)
}

#Preview("Free window notice") {
    FreeWindowNotice(hours: 24, purchases: PaywallPreviewData.purchases)
        .padding(Tokens.Spacing.lg)
}

/// Preview data: the in-process store and placeholder links.
@MainActor
private enum PaywallPreviewData {
    static let purchases = StubPurchaseProvider()

    static let links = PaywallLinks(
        terms: URL(string: "https://example.com/terms"),
        privacy: URL(string: "https://example.com/privacy"),
        support: URL(string: "mailto:support@example.com")
    )

    static func access() -> AccessService {
        AccessService(
            purchases: purchases,
            cache: InMemoryAccessCache(),
            clock: SystemAccessClock(),
            signedInUserID: nil
        )
    }
}
#endif
