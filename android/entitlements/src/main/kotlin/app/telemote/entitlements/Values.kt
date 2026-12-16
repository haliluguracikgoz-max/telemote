// Entitlements: subscription access (ADR 0002, ADR 0005 §7). One auto-renewable annual subscription
// (entitlement `premium`), free for 24 hours after the account's first sign-in, then a hard paywall.
// Ported from ios/Packages/Entitlements (issue #44).
//
// - `AccessPolicy`: the pure decision (free window, server clock, `premium` status -> `AccessState`).
// - `ServerClock`: server time estimated from the last backend response, robust to device clock changes.
// - `AccessService`: the app's access state, cached for offline launches.
// - `PaywallModel`: the paywall's state machine (offer, purchase, restore).
// - `PurchaseProviding`: the store; `StorePurchaseProvider` over RevenueCat (`RevenueCatStore`) in the app.
@file:UseSerializers(InstantSecondsSerializer::class)

package app.telemote.entitlements

import java.math.BigDecimal
import java.time.Instant
import kotlin.time.Duration
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/**
 * The account's free window (ADR 0002): 24 hours from the first successful sign-in, as the backend
 * reports it. Both instants are server time.
 */
@Serializable
data class FreeWindow(
    /** The account's first successful sign-in (`firstLoginAt`); null when the server did not send it. */
    val startsAt: Instant? = null,
    /** When the window ends (`trialEndsAt`). Access is allowed strictly before this instant. */
    val endsAt: Instant,
)

/** The server's clock as one backend response showed it. */
data class ServerTimeSample(
    /** `serverTime` from the response body. */
    val serverTime: Instant,
    /** The device's wall clock when the response arrived. */
    val receivedAt: Instant,
) {
    /** Server time minus device time. */
    val offset: Duration get() = serverTime.durationSince(receivedAt)
}

/** The `premium` entitlement as the purchase provider (RevenueCat) last reported it. */
@Serializable
data class PremiumStatus(
    /**
     * RevenueCat's verdict (`EntitlementInfo.isActive`): true during a billing grace period, false
     * during the account hold or billing retry after it, false after expiry, refund or revocation, and
     * false when the entitlement is missing.
     */
    val isActive: Boolean,
    /**
     * The end of the current period (`expirationDate`; during a billing grace period, the end of the
     * grace period). Null for an entitlement that never expires, or when there is none.
     */
    val expiresAt: Instant? = null,
    /** The subscription renews at [expiresAt] (`willRenew`). */
    val willRenew: Boolean = false,
    /** The store reported a billing problem (`billingIssueDetectedAt`). */
    val hasBillingIssue: Boolean = false,
    /** Server time of the response this status comes from (`CustomerInfo.requestDate`). */
    val checkedAt: Instant? = null,
) {
    /** Active while the store retries a failed renewal (a billing grace period). */
    val isInBillingGracePeriod: Boolean get() = isActive && hasBillingIssue

    /** A subscription existed at some point (an expired, refunded or revoked one keeps its end date). */
    internal val hadSubscription: Boolean get() = expiresAt != null

    companion object {
        /** No `premium` entitlement at all (never subscribed, or nothing to restore). */
        fun inactive(checkedAt: Instant? = null): PremiumStatus = PremiumStatus(isActive = false, checkedAt = checkedAt)
    }
}

/** Whether the signed-in account may use the app (ADR 0002). */
sealed interface AccessState {
    /** True when the app's features may be used. */
    val allowsAccess: Boolean

    /**
     * Nothing is known yet: no cached state and no response since sign-in. The app shows a neutral
     * progress state, not the paywall.
     */
    data object Unknown : AccessState {
        override val allowsAccess: Boolean get() = false
    }

    /**
     * Inside the free window, which ends at [endsAt] (server time). The time left is
     * `AccessStatus.freeTimeRemaining`.
     */
    data class InFreeWindow(val endsAt: Instant) : AccessState {
        override val allowsAccess: Boolean get() = true
    }

    /** The `premium` entitlement is active (a billing grace period counts as active). */
    data object Subscribed : AccessState {
        override val allowsAccess: Boolean get() = true
    }

    /** No access: the app shows the hard paywall. */
    data class Locked(val reason: LockReason) : AccessState {
        override val allowsAccess: Boolean get() = false
    }
}

/** Why access is locked, so the paywall can say it honestly. */
enum class LockReason {
    /** The free window ended and there is no active subscription. */
    FreeWindowEnded,

    /** A subscription existed and ended (expired, refunded or revoked). */
    SubscriptionEnded,
}

/** The subscription the paywall offers: the annual package of the current RevenueCat offering. */
data class SubscriptionOffer(
    /** Identifies the offer: the RevenueCat package identifier (`$rc_annual`). */
    val id: String,
    /** The store product, `app.telemote.premium.annual:annual` (subscription and base plan). */
    val productId: String,
    /**
     * The subscription's name as Google Play shows it (its name in Play Console, localized by Play);
     * null when the store gives none.
     */
    val title: String? = null,
    /**
     * The price as Google Play formats it for the user, for example "3,99 €". Never build a price
     * string yourself; inside a sentence use [inlinePrice].
     */
    val localizedPrice: String,
    /** The price as a number, in [currencyCode]. */
    val price: BigDecimal,
    /** ISO 4217 currency code, for example "EUR"; null when the store does not say. */
    val currencyCode: String? = null,
    /** How long one subscription period lasts (one year). */
    val period: SubscriptionPeriod = SubscriptionPeriod.ONE_YEAR,
)

/** The length of one subscription period. */
data class SubscriptionPeriod(val value: Int, val unit: PeriodUnit) {
    enum class PeriodUnit { Day, Week, Month, Year }

    companion object {
        /** One year, the only period Telemote sells. */
        val ONE_YEAR: SubscriptionPeriod = SubscriptionPeriod(1, PeriodUnit.Year)
    }
}

/** How a purchase ended. */
sealed interface PurchaseOutcome {
    /** Google Play charged the user; the entitlement as RevenueCat reports it after the purchase. */
    data class Purchased(val status: PremiumStatus) : PurchaseOutcome

    /** The user closed Google Play's purchase sheet. Not an error. */
    data object Cancelled : PurchaseOutcome

    /**
     * The payment is not complete yet (a parent's approval, a cash payment); the status updates report
     * the result.
     */
    data object Pending : PurchaseOutcome
}

/** Why a store operation failed. The paywall maps each case to a localized message. */
enum class PurchaseError {
    /** Purchases are not set up in this build (no RevenueCat API key), or no account is linked yet. */
    Unavailable,

    /** Google Play purchases are not possible on this device (no Play Store account, restrictions). */
    NotAllowed,

    /** The store has no annual offer to show (offering, package or product missing or not active). */
    OfferUnavailable,

    /** No connection to Google Play or to RevenueCat. */
    Network,

    /** Google Play reported a problem; trying again later may work. */
    StoreProblem,

    /** The payment did not go through (payment method declined or invalid). */
    PaymentFailed,

    /** The purchases of this Google account belong to another Telemote account. */
    OwnedByAnotherAccount,

    /** The purchase went through but the `premium` entitlement is not active yet; Restore may fix it. */
    ActivationFailed,

    /** Another purchase or restore is still running. */
    Busy,

    /** Anything else. */
    Unknown,
}

/** A store operation failed with [error]. Every [PurchaseProviding] call throws only this. */
class PurchaseException(val error: PurchaseError) : Exception("Store operation failed: $error")
