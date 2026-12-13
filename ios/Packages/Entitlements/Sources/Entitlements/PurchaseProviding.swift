import Foundation

/// The store, as the access service and the paywall see it. The app implements it with
/// `StorePurchaseProvider` over RevenueCat (`RevenueCatStore`: StoreKit 2, entitlement `premium`, the
/// annual package of the current offering); tests and previews use fakes. Every failure is a
/// `PurchaseError`.
public protocol PurchaseProviding: Sendable {
    /// Links purchases to the signed-in account (the backend user id is the RevenueCat app user id)
    /// and returns its `premium` status. Calling it again with the same id is cheap.
    func logIn(appUserID: String) async throws(PurchaseError) -> PremiumStatus

    /// Unlinks the account: after account deletion or an ended session.
    func logOut() async throws(PurchaseError)

    /// The user signed out, and the store stays on the account until the next sign-in's `logIn` switches
    /// it (`AccessService.signOut(keepsStoreLinked:)`): unlinking would make the store create an
    /// anonymous account in between. Until that `logIn`, nothing reaches the store.
    func pause() async

    /// The annual offer with its price from the App Store.
    func currentOffer() async throws(PurchaseError) -> SubscriptionOffer

    /// Buys `offer` through the App Store sheet.
    func purchase(_ offer: SubscriptionOffer) async throws(PurchaseError) -> PurchaseOutcome

    /// Restores earlier purchases of the device's Apple Account and returns the resulting status.
    func restore() async throws(PurchaseError) -> PremiumStatus

    /// The current `premium` status (cached by the SDK, refreshed when outdated).
    func premiumStatus() async throws(PurchaseError) -> PremiumStatus

    /// Every `premium` status change, starting with the latest known status. Renewals, expiry,
    /// refunds and purchases approved later (Ask to Buy) arrive here.
    func premiumStatusUpdates() -> AsyncStream<PremiumStatus>

    /// Opens Apple's subscription management sheet (or its page in the App Store).
    func showManageSubscriptions() async throws(PurchaseError)
}

extension PurchaseProviding {
    /// A provider without a store account has nothing to pause. A wrapper passes the call on.
    public func pause() async {}
}
