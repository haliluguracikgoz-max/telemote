import Foundation
import Testing

@testable import Entitlements

/// Collects the statuses the paywall hands to the access service.
@MainActor
final class StatusRecorder {
    var statuses: [PremiumStatus] = []
}

@MainActor
struct PaywallModelTests {
    let purchases = FakePurchaseProvider()
    let recorder = StatusRecorder()

    private func makeModel() -> PaywallModel {
        let recorder = recorder
        return PaywallModel(
            purchases: purchases,
            onEntitlementChange: { recorder.statuses.append($0) },
            linkPurchases: {}
        )
    }

    private func loadedModel() async -> PaywallModel {
        let model = makeModel()
        await model.load()
        return model
    }

    // MARK: - Offer

    @Test func loadShowsTheOfferWithTheStorePrice() async {
        let model = makeModel()
        #expect(model.phase == .loading)
        #expect(!model.canSubscribe)

        await model.load()

        #expect(model.phase == .offer)
        #expect(model.offer == .annual)
        #expect(model.offer?.title == "Telemote Premium", "Guideline 3.1.2: the store's name for the subscription")
        #expect(model.offer?.localizedPrice == "$3.99")
        #expect(model.offer?.period == .oneYear)
        #expect(model.canSubscribe)
        #expect(model.canRestore)
    }

    @Test func offerWithoutAStoreNameHasNoTitle() async {
        let unnamed = SubscriptionOffer(
            id: "$rc_annual",
            productID: "app.telemote.premium.annual",
            localizedPrice: "$3.99",
            price: 3
        )
        purchases.update { $0.offer = .success(unnamed) }
        let model = await loadedModel()
        #expect(model.phase == .offer)
        #expect(model.offer?.title == nil, "The paywall shows its own name for the subscription")
    }

    @Test func failedLoadCanBeRetried() async {
        purchases.update { $0.offer = .failure(.network) }
        let model = await loadedModel()
        #expect(model.phase == .failed(.offerUnavailable(.network)))
        #expect(model.offer == nil)
        #expect(!model.canSubscribe)
        #expect(model.canRestore)

        purchases.update { $0.offer = .success(.annual) }
        await model.load()
        #expect(model.phase == .offer)
        #expect(model.canSubscribe)
    }

    @Test func purchasesUnavailableIsReported() async {
        purchases.update { $0.offer = .failure(.unavailable) }
        let model = await loadedModel()
        #expect(model.phase == .failed(.offerUnavailable(.unavailable)))
    }

    // MARK: - Purchase

    @Test func purchaseUnlocksAccess() async {
        let model = await loadedModel()
        await model.subscribe()
        #expect(model.phase == .success(.purchased))
        #expect(recorder.statuses == [.active])
        #expect(purchases.calls.contains("purchase($rc_annual)"))
        #expect(!model.canSubscribe)
        #expect(!model.canRestore)
    }

    @Test func cancelledPurchaseReturnsToTheOfferWithoutAnError() async {
        purchases.update { $0.purchase = .success(.cancelled) }
        let model = await loadedModel()
        await model.subscribe()
        #expect(model.phase == .offer)
        #expect(recorder.statuses.isEmpty)
        #expect(model.canSubscribe)
    }

    @Test func pendingPurchaseWaitsForApproval() async {
        purchases.update { $0.purchase = .success(.pending) }
        let model = await loadedModel()
        await model.subscribe()
        #expect(model.phase == .pending)
        #expect(recorder.statuses.isEmpty)
        #expect(model.canRestore)
    }

    @Test func failedPurchaseKeepsTheOffer() async {
        purchases.update { $0.purchase = .failure(.paymentFailed) }
        let model = await loadedModel()
        await model.subscribe()
        #expect(model.phase == .failed(.purchase(.paymentFailed)))
        #expect(model.offer == .annual)
        #expect(model.canSubscribe)
    }

    @Test func purchaseWithoutAnActiveEntitlementIsReported() async {
        let inactive = PremiumStatus.inactive(checkedAt: TestTime.signIn)
        purchases.update { $0.purchase = .success(.purchased(inactive)) }
        let model = await loadedModel()
        await model.subscribe()
        #expect(model.phase == .failed(.purchase(.activationFailed)))
        #expect(recorder.statuses == [inactive])
    }

    @Test func secondTapWhilePurchasingDoesNothing() async {
        purchases.update { $0.holdsPurchases = true }
        let model = await loadedModel()
        let first = Task { await model.subscribe() }
        #expect(await eventually { purchases.isHoldingPurchase })
        #expect(model.phase == .purchasing)
        #expect(!model.canSubscribe)
        #expect(!model.canRestore)

        await model.subscribe()
        await model.restore()
        await model.load()

        purchases.releasePurchase()
        await first.value
        #expect(model.phase == .success(.purchased))
        #expect(purchases.calls.filter { $0.hasPrefix("purchase") }.count == 1)
        #expect(!purchases.calls.contains("restore"))
    }

    @Test func subscribeWithoutAnOfferDoesNothing() async {
        purchases.update { $0.offer = .failure(.offerUnavailable) }
        let model = await loadedModel()
        await model.subscribe()
        #expect(!purchases.calls.contains { $0.hasPrefix("purchase") })
        #expect(model.phase == .failed(.offerUnavailable(.offerUnavailable)))
    }

    // MARK: - Restore

    @Test func restoreWithAnActiveSubscription() async {
        let model = await loadedModel()
        await model.restore()
        #expect(model.phase == .success(.restored))
        #expect(recorder.statuses == [.active])
    }

    @Test func restoreWithoutASubscription() async {
        let inactive = PremiumStatus.inactive(checkedAt: TestTime.signIn)
        purchases.update { $0.restore = .success(inactive) }
        let model = await loadedModel()
        await model.restore()
        #expect(model.phase == .failed(.nothingToRestore))
        #expect(recorder.statuses == [inactive])
        #expect(model.canSubscribe)
    }

    @Test func failedRestoreIsReported() async {
        purchases.update { $0.restore = .failure(.network) }
        let model = await loadedModel()
        await model.restore()
        #expect(model.phase == .failed(.restore(.network)))
        #expect(model.canRestore)
    }

    @Test func restoreWorksBeforeTheOfferLoaded() async {
        purchases.update { $0.offer = .failure(.network) }
        let model = await loadedModel()
        await model.restore()
        #expect(model.phase == .success(.restored))
    }

    // MARK: - Store account

    @Test func purchaseWaitsUntilTheStoreIsOnTheAccount() async {
        let recorder = recorder
        let model = PaywallModel(
            purchases: purchases,
            onEntitlementChange: { recorder.statuses.append($0) },
            linkPurchases: { () async throws(PurchaseError) in throw .network }
        )
        await model.load()

        await model.subscribe()
        #expect(model.phase == .failed(.purchase(.network)))
        await model.restore()
        #expect(model.phase == .failed(.restore(.network)))

        #expect(purchases.calls == ["currentOffer"])
        #expect(recorder.statuses.isEmpty)
        #expect(model.canSubscribe)
    }

    @Test func nothingRunsAfterSuccess() async {
        let model = await loadedModel()
        await model.restore()
        await model.subscribe()
        await model.load()
        #expect(model.phase == .success(.restored))
        #expect(purchases.calls == ["currentOffer", "restore"])
    }
}
