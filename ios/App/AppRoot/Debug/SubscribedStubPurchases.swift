#if DEBUG
import Entitlements
import Foundation

/// The store of an account that already subscribes (`--stub-subscribed`), for the App Store
/// screenshots: `StubPurchaseProvider`'s fixed offer, bought before linking the account reports the
/// status. Once the account links, a moment after launch, the app shows what it shows after a
/// purchase: no free-window banner. DEBUG builds only.
final class SubscribedStubPurchases: PurchaseProviding {
    private let store = StubPurchaseProvider()

    func logIn(appUserID: String) async throws(PurchaseError) -> PremiumStatus {
        _ = try await store.logIn(appUserID: appUserID)
        return try await subscribe()
    }

    func logOut() async throws(PurchaseError) {
        try await store.logOut()
    }

    func pause() async {
        await store.pause()
    }

    func currentOffer() async throws(PurchaseError) -> SubscriptionOffer {
        try await store.currentOffer()
    }

    func purchase(_ offer: SubscriptionOffer) async throws(PurchaseError) -> PurchaseOutcome {
        try await store.purchase(offer)
    }

    func restore() async throws(PurchaseError) -> PremiumStatus {
        try await subscribe()
    }

    func premiumStatus() async throws(PurchaseError) -> PremiumStatus {
        try await subscribe()
    }

    func premiumStatusUpdates() -> AsyncStream<PremiumStatus> {
        store.premiumStatusUpdates()
    }

    func showManageSubscriptions() async throws(PurchaseError) {
        try await store.showManageSubscriptions()
    }

    /// Buys the stub's offer unless the account subscribes already, and returns the status.
    private func subscribe() async throws(PurchaseError) -> PremiumStatus {
        let status = try await store.premiumStatus()
        guard !status.isActive else { return status }
        let offer = try await store.currentOffer()
        _ = try await store.purchase(offer)
        return try await store.premiumStatus()
    }
}
#endif
