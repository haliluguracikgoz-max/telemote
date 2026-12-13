import Foundation

/// The store SDK's calls (RevenueCat in the app: `RevenueCatStore`), each made straight through.
/// `StorePurchaseProvider` decides when each may run: none before the SDK is configured with a backend
/// user id, and none while no account is signed in. Every failure is a `PurchaseError`.
public protocol StoreSDK: Sendable {
    /// Configures the SDK for `appUserID`, a backend user id. `StorePurchaseProvider` calls it at most
    /// once, before every other call.
    @MainActor func configure(appUserID: String)

    /// Switches the SDK to `appUserID`, a backend user id, and returns that account's `premium` status.
    func logIn(appUserID: String) async throws(PurchaseError) -> PremiumStatus

    /// Unlinks the account: the SDK moves to an anonymous id of its own.
    func logOut() async throws(PurchaseError)

    /// The annual offer of the current offering, with its price from the App Store.
    func currentOffer() async throws(PurchaseError) -> SubscriptionOffer

    /// Buys `offer`'s product through the App Store sheet.
    func purchase(_ offer: SubscriptionOffer) async throws(PurchaseError) -> PurchaseOutcome

    /// Restores the Apple Account's purchases into the current account.
    func restore() async throws(PurchaseError) -> PremiumStatus

    /// The current account's `premium` status.
    func premiumStatus() async throws(PurchaseError) -> PremiumStatus

    /// The current account's `premium` status after every change, starting with the latest known one.
    func premiumStatusUpdates() -> AsyncStream<PremiumStatus>

    /// Opens Apple's subscription management sheet.
    func showManageSubscriptions() async throws(PurchaseError)

    /// Lets the SDK collect the Apple Ads attribution token for the current account (#23).
    @MainActor func enableAttribution()
}
