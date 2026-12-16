package app.telemote.analytics

import app.telemote.entitlements.PurchaseOutcome
import app.telemote.entitlements.PurchaseProviding
import app.telemote.entitlements.SubscriptionOffer

/**
 * The purchase provider the paywall gets: the app's own, with `purchase_completed` recorded for each
 * purchase Google Play completes there (ADR 0004). A payment completed later (a pending purchase) and a
 * restore are not purchases completed in the paywall. Everything else passes through unchanged.
 */
class PurchaseRecorder(
    private val base: PurchaseProviding,
    private val record: (UsageEvent) -> Unit,
) : PurchaseProviding by base {
    override suspend fun purchase(offer: SubscriptionOffer): PurchaseOutcome {
        val outcome = base.purchase(offer)
        if (outcome is PurchaseOutcome.Purchased) {
            record(UsageEvent.PurchaseCompleted)
        }
        return outcome
    }
}
