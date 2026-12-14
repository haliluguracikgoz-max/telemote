import Entitlements

/// The purchase provider the paywall gets: the app's own, with `purchase_completed` recorded for
/// each purchase the App Store completes there (ADR 0004). A purchase approved later (Ask to Buy)
/// and a restore are not purchases completed in the paywall. Everything passes through unchanged.
struct PurchaseRecorder: PurchaseProviding {
    let base: any PurchaseProviding
    let record: @MainActor @Sendable (UsageEvent) -> Void

    func logIn(appUserID: String) async throws(PurchaseError) -> PremiumStatus {
        try await base.logIn(appUserID: appUserID)
    }

    func logOut() async throws(PurchaseError) {
        try await base.logOut()
    }

    func pause() async {
        await base.pause()
    }

    func currentOffer() async throws(PurchaseError) -> SubscriptionOffer {
        try await base.currentOffer()
    }

    func purchase(_ offer: SubscriptionOffer) async throws(PurchaseError) -> PurchaseOutcome {
        let outcome = try await base.purchase(offer)
        if case .purchased = outcome {
            await record(.purchaseCompleted)
        }
        return outcome
    }

    func restore() async throws(PurchaseError) -> PremiumStatus {
        try await base.restore()
    }

    func premiumStatus() async throws(PurchaseError) -> PremiumStatus {
        try await base.premiumStatus()
    }

    func premiumStatusUpdates() -> AsyncStream<PremiumStatus> {
        base.premiumStatusUpdates()
    }

    func showManageSubscriptions() async throws(PurchaseError) {
        try await base.showManageSubscriptions()
    }
}
