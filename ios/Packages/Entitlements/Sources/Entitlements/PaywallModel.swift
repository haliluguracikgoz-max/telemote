import Foundation
import Observation

/// The paywall's state machine: load the annual offer, buy it, restore earlier purchases.
///
/// `loading` -> `offer` -> `purchasing` or `restoring` -> `success`, `pending` or `failed`. A cancelled
/// purchase returns to `offer` without an error. After a failure the offer (if it loaded) stays on
/// screen and both actions work again. Statuses from purchases and restores go to
/// `onEntitlementChange` (the app passes `AccessService.apply`), so access follows at once. Before
/// either action, `linkPurchases` links the store to the signed-in account (the app passes
/// `AccessService.linkPurchases`): neither ever runs on the account of an earlier sign-in.
@MainActor
@Observable
public final class PaywallModel {
    public enum Phase: Hashable, Sendable {
        /// Loading the offer from the App Store.
        case loading
        /// The offer is on screen, ready to buy.
        case offer
        /// The App Store purchase sheet is up.
        case purchasing
        /// Restoring earlier purchases of the device's Apple Account.
        case restoring
        /// Access is active: purchased or restored.
        case success(Success)
        /// The purchase waits for approval (Ask to Buy) or for extra authentication.
        case pending
        /// The last step failed; `offer` stays on screen when it loaded.
        case failed(Failure)
    }

    public enum Success: Hashable, Sendable {
        case purchased
        case restored
    }

    public enum Failure: Hashable, Sendable {
        /// The offer could not be loaded; `load()` tries again.
        case offerUnavailable(PurchaseError)
        case purchase(PurchaseError)
        case restore(PurchaseError)
        /// The Apple Account has no active subscription to restore.
        case nothingToRestore
    }

    public private(set) var phase: Phase = .loading
    /// The loaded offer, kept across phases so the price stays visible.
    public private(set) var offer: SubscriptionOffer?

    @ObservationIgnored private let purchases: any PurchaseProviding
    @ObservationIgnored private let onEntitlementChange: @MainActor (PremiumStatus) -> Void
    @ObservationIgnored private let linkPurchases: @MainActor () async throws(PurchaseError) -> Void
    @ObservationIgnored private var isFetchingOffer = false

    public init(
        purchases: any PurchaseProviding,
        onEntitlementChange: @escaping @MainActor (PremiumStatus) -> Void,
        linkPurchases: @escaping @MainActor () async throws(PurchaseError) -> Void
    ) {
        self.purchases = purchases
        self.onEntitlementChange = onEntitlementChange
        self.linkPurchases = linkPurchases
    }

    /// True while a purchase or restore runs.
    public var isTransacting: Bool {
        switch phase {
        case .purchasing, .restoring:
            return true
        case .loading, .offer, .success, .pending, .failed:
            return false
        }
    }

    /// True once access is active; the paywall shows the confirmation and no more actions.
    public var isSucceeded: Bool {
        if case .success = phase {
            return true
        }
        return false
    }

    /// Subscribe can be tapped: an offer is loaded and nothing else runs.
    public var canSubscribe: Bool { offer != nil && !isTransacting && !isSucceeded }

    /// Restore can be tapped; it does not need the offer.
    public var canRestore: Bool { !isTransacting && !isSucceeded }

    /// Loads the offer (again after a failure). Does nothing while a load, purchase or restore runs.
    public func load() async {
        guard !isFetchingOffer, !isTransacting, !isSucceeded else { return }
        isFetchingOffer = true
        defer { isFetchingOffer = false }
        if offer == nil {
            phase = .loading
        }
        do throws(PurchaseError) {
            let loaded = try await purchases.currentOffer()
            offer = loaded
            if showsLoadingOrLoadFailure {
                phase = .offer
            }
        } catch {
            if offer == nil, showsLoadingOrLoadFailure {
                phase = .failed(.offerUnavailable(error))
            }
        }
    }

    /// Buys the loaded offer.
    public func subscribe() async {
        guard let offer, canSubscribe else { return }
        phase = .purchasing
        do throws(PurchaseError) {
            try await linkPurchases()
            switch try await purchases.purchase(offer) {
            case .purchased(let status):
                onEntitlementChange(status)
                phase = status.isActive ? .success(.purchased) : .failed(.purchase(.activationFailed))
            case .cancelled:
                phase = .offer
            case .pending:
                phase = .pending
            }
        } catch {
            phase = .failed(.purchase(error))
        }
    }

    /// Restores earlier purchases.
    public func restore() async {
        guard canRestore else { return }
        phase = .restoring
        do throws(PurchaseError) {
            try await linkPurchases()
            let status = try await purchases.restore()
            onEntitlementChange(status)
            phase = status.isActive ? .success(.restored) : .failed(.nothingToRestore)
        } catch {
            phase = .failed(.restore(error))
        }
    }

    /// The phase still belongs to the offer load (nothing else started meanwhile).
    private var showsLoadingOrLoadFailure: Bool {
        switch phase {
        case .loading, .failed(.offerUnavailable):
            return true
        case .offer, .purchasing, .restoring, .success, .pending, .failed:
            return false
        }
    }
}
