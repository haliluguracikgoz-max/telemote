#if DEBUG
import Entitlements
import Foundation
import Synchronization

/// The store of UI tests and previews (`--stub-purchases`, always on with the stub backend): one
/// annual offer at 3.99 USD formatted for the device's locale, purchases that succeed at once and a
/// restore that finds what this process bought. Made-up accounts never reach RevenueCat or the App
/// Store. DEBUG builds only.
final class StubPurchaseProvider: PurchaseProviding {
    /// The offer's price, 3.99 in `currencyCode`.
    static let price = Decimal(399) / 100
    static let currencyCode = "USD"

    private struct State {
        var status = PremiumStatus.inactive()
        var continuations: [UUID: AsyncStream<PremiumStatus>.Continuation] = [:]
    }

    private let state = Mutex(State())

    func logIn(appUserID: String) async throws(PurchaseError) -> PremiumStatus {
        state.withLock { $0.status }
    }

    func logOut() async throws(PurchaseError) {
        update(.inactive(checkedAt: Date()))
    }

    /// The stub keeps no accounts: a sign-out forgets what this process bought, whether it unlinks
    /// (`logOut()`) or keeps the link, so the next sign-in starts without a subscription either way.
    func pause() async {
        update(.inactive(checkedAt: Date()))
    }

    func currentOffer() async throws(PurchaseError) -> SubscriptionOffer {
        SubscriptionOffer(
            id: "$rc_annual",
            productID: "app.telemote.premium.annual",
            localizedPrice: Self.price.formatted(.currency(code: Self.currencyCode)),
            price: Self.price,
            currencyCode: Self.currencyCode
        )
    }

    func purchase(_ offer: SubscriptionOffer) async throws(PurchaseError) -> PurchaseOutcome {
        let now = Date()
        let status = PremiumStatus(
            isActive: true,
            expiresAt: now.addingTimeInterval(365 * 24 * 60 * 60),
            willRenew: true,
            checkedAt: now
        )
        update(status)
        return .purchased(status)
    }

    func restore() async throws(PurchaseError) -> PremiumStatus {
        state.withLock { $0.status }
    }

    func premiumStatus() async throws(PurchaseError) -> PremiumStatus {
        state.withLock { $0.status }
    }

    func premiumStatusUpdates() -> AsyncStream<PremiumStatus> {
        let (stream, continuation) = AsyncStream.makeStream(of: PremiumStatus.self)
        let id = UUID()
        let current = state.withLock { state in
            state.continuations[id] = continuation
            return state.status
        }
        continuation.yield(current)
        continuation.onTermination = { [weak self] _ in
            self?.removeContinuation(id)
        }
        return stream
    }

    func showManageSubscriptions() async throws(PurchaseError) {}

    private func update(_ status: PremiumStatus) {
        let continuations = state.withLock { state in
            state.status = status
            return Array(state.continuations.values)
        }
        for continuation in continuations {
            continuation.yield(status)
        }
    }

    private func removeContinuation(_ id: UUID) {
        state.withLock { state in
            state.continuations[id] = nil
        }
    }
}
#endif
