package app.telemote.entitlements

import kotlinx.coroutines.flow.Flow

/**
 * The store, as the access service and the paywall see it. The app implements it with
 * [StorePurchaseProvider] over RevenueCat ([RevenueCatStore]: Google Play Billing, entitlement `premium`,
 * the annual package of the current offering); tests and previews use fakes. Every failure is a
 * [PurchaseException].
 */
interface PurchaseProviding {
    /**
     * Links purchases to the signed-in account (the backend user id is the RevenueCat app user id) and
     * returns its `premium` status. Calling it again with the same id is cheap.
     */
    suspend fun logIn(appUserId: String): PremiumStatus

    /**
     * Unlinks the account: after account deletion or an ended session. The store keeps nothing of the
     * account and does not fetch it again, so a deleted account is not created again.
     */
    suspend fun unlink()

    /**
     * The user signed out, and the store stays on the account until the next sign-in's [logIn] switches
     * it (`AccessService.signOut(keepsStoreLinked = true)`). Until that [logIn], nothing reaches the
     * store. A provider without a store account has nothing to pause.
     */
    suspend fun pause() {}

    /** The annual offer with its price from Google Play. */
    suspend fun currentOffer(): SubscriptionOffer

    /** Buys [offer] through Google Play's purchase sheet. */
    suspend fun purchase(offer: SubscriptionOffer): PurchaseOutcome

    /** Restores earlier purchases of the device's Google account and returns the resulting status. */
    suspend fun restore(): PremiumStatus

    /** The current `premium` status (cached by the SDK, refreshed when outdated). */
    suspend fun premiumStatus(): PremiumStatus

    /**
     * Every `premium` status change, starting with the latest known status. Renewals, expiry, refunds and
     * purchases completed later (a pending payment) arrive here.
     */
    fun premiumStatusUpdates(): Flow<PremiumStatus>
}

/** Where Google Play manages the annual subscription (cancel, payment method), as the paywall links it. */
object PlaySubscriptions {
    /** The Play product: subscription `app.telemote.premium.annual`, base plan `annual`. */
    const val SUBSCRIPTION_ID: String = "app.telemote.premium.annual"

    /** The Play Store product id RevenueCat reports for the annual package. */
    const val PRODUCT_ID: String = "$SUBSCRIPTION_ID:annual"

    /** The RevenueCat package of the annual offer in the `default` offering. */
    const val PACKAGE_ID: String = "\$rc_annual"

    /** The RevenueCat entitlement that grants access. */
    const val ENTITLEMENT_ID: String = "premium"

    /** Google Play's page for this subscription ("Manage subscription"). */
    const val MANAGE_URL: String =
        "https://play.google.com/store/account/subscriptions?sku=$SUBSCRIPTION_ID&package=app.telemote"
}
