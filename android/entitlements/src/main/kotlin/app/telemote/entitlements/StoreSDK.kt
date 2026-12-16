package app.telemote.entitlements

import kotlinx.coroutines.flow.Flow

/**
 * The store SDK's calls (RevenueCat in the app: [RevenueCatStore]), each made straight through.
 * [StorePurchaseProvider] decides when each may run: none before the SDK is configured with a backend user
 * id, and none while no account is signed in. Every failure is a [PurchaseException].
 */
interface StoreSDK {
    /**
     * Configures the SDK for [appUserId], a backend user id. [StorePurchaseProvider] calls it before every
     * other call, and again after [close] for the next account.
     */
    fun configure(appUserId: String)

    /**
     * Stops the SDK and forgets its account (account deletion, an ended session): no refresh reaches the
     * store any more, and calls still running fail with [PurchaseError.Unavailable]. RevenueCat's
     * `logOut()` is never called, because it would make up an anonymous customer.
     */
    fun close()

    /** Switches the SDK to [appUserId], a backend user id, and returns that account's `premium` status. */
    suspend fun logIn(appUserId: String): PremiumStatus

    /** The annual offer of the current offering, with its price from Google Play. */
    suspend fun currentOffer(): SubscriptionOffer

    /** Buys [offer]'s product through Google Play's purchase sheet. */
    suspend fun purchase(offer: SubscriptionOffer): PurchaseOutcome

    /** Restores the Google account's purchases into the current account. */
    suspend fun restore(): PremiumStatus

    /** The current account's `premium` status. */
    suspend fun premiumStatus(): PremiumStatus

    /** The current account's `premium` status after every change, starting with the latest known one. */
    fun premiumStatusUpdates(): Flow<PremiumStatus>
}
