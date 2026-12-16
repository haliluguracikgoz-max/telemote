package app.telemote.entitlements

import android.app.Activity
import android.content.Context
import com.revenuecat.purchases.CustomerInfo
import com.revenuecat.purchases.DeviceIdentifierCollectionMode
import com.revenuecat.purchases.LogLevel
import com.revenuecat.purchases.Offerings
import com.revenuecat.purchases.Package
import com.revenuecat.purchases.PurchaseParams
import com.revenuecat.purchases.Purchases
import com.revenuecat.purchases.PurchasesConfiguration
import com.revenuecat.purchases.PurchasesError
import com.revenuecat.purchases.PurchasesErrorCode
import com.revenuecat.purchases.interfaces.LogInCallback
import com.revenuecat.purchases.interfaces.PurchaseCallback
import com.revenuecat.purchases.interfaces.ReceiveCustomerInfoCallback
import com.revenuecat.purchases.interfaces.ReceiveOfferingsCallback
import com.revenuecat.purchases.interfaces.UpdatedCustomerInfoListener
import com.revenuecat.purchases.models.Period
import com.revenuecat.purchases.models.StoreTransaction
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * [StoreSDK] over RevenueCat `purchases-android` (ADR 0005 §7): Google Play Billing, entitlement
 * `premium`, the annual package (`$rc_annual`) of the current offering (`default`).
 *
 * - Configured only with a backend user id ([StorePurchaseProvider] decides when), never anonymously, and
 *   without automatic device identifier collection; `collectDeviceIdentifiers()` and `logOut()` are never
 *   called.
 * - [close] stops the SDK (account deletion, an ended session): RevenueCat drops its listeners and
 *   foreground refreshes, so it never fetches the account again. Calls still running fail with
 *   [PurchaseError.Unavailable] at once. The next [configure] starts a new instance for the next account.
 * - A purchase needs the visible activity: [activityProvider] gives it ([ResumedActivityTracker]).
 *
 * The app makes one per process, with a key that passed [usableApiKey].
 */
class RevenueCatStore(
    context: Context,
    private val apiKey: String,
    private val activityProvider: () -> Activity?,
) : StoreSDK {
    private val context = context.applicationContext
    private val lock = Any()
    private var purchases: Purchases? = null
    private val pending = mutableSetOf<PendingCall<*>>()

    override fun configure(appUserId: String) {
        synchronized(lock) {
            if (purchases != null) return
            Purchases.logLevel = LogLevel.WARN
            purchases = try {
                Purchases.configure(
                    PurchasesConfiguration.Builder(context, apiKey)
                        .appUserID(appUserId)
                        .deviceIdentifierCollectionMode(DeviceIdentifierCollectionMode.MANUAL_ONLY)
                        .build(),
                )
            } catch (rejected: Exception) {
                // A key RevenueCat refuses: every call fails with `Unavailable` instead of stopping the app.
                null
            }
        }
    }

    override fun close() {
        val running = synchronized(lock) {
            val instance = purchases ?: return
            purchases = null
            instance.removeUpdatedCustomerInfoListener()
            instance.close()
            pending.toList().also { pending.clear() }
        }
        for (call in running) {
            call.fail(PurchaseException(PurchaseError.Unavailable))
        }
    }

    override suspend fun logIn(appUserId: String): PremiumStatus {
        val info = call<CustomerInfo> { instance, pending ->
            instance.logIn(
                appUserId,
                object : LogInCallback {
                    override fun onReceived(customerInfo: CustomerInfo, created: Boolean) =
                        pending.succeed(customerInfo)

                    override fun onError(error: PurchasesError) = pending.fail(RevenueCatFailure(error.code))
                },
            )
        }
        return premiumStatus(info)
    }

    override suspend fun currentOffer(): SubscriptionOffer = offer(annualPackage())

    override suspend fun purchase(offer: SubscriptionOffer): PurchaseOutcome {
        val annual = annualPackage()
        // Matched by product: an offer from elsewhere (a preview, a signed-out source) has no package.
        if (annual.product.id != offer.productId) throw PurchaseException(PurchaseError.OfferUnavailable)
        val activity = activityProvider() ?: throw PurchaseException(PurchaseError.StoreProblem)
        val params = PurchaseParams.Builder(activity, annual).build()
        val info = try {
            rawCall<CustomerInfo> { instance, pending ->
                instance.purchase(
                    params,
                    object : PurchaseCallback {
                        override fun onCompleted(storeTransaction: StoreTransaction, customerInfo: CustomerInfo) =
                            pending.succeed(customerInfo)

                        override fun onError(error: PurchasesError, userCancelled: Boolean) =
                            pending.fail(RevenueCatFailure(error.code, userCancelled))
                    },
                )
            }
        } catch (failure: RevenueCatFailure) {
            return when {
                failure.userCancelled || failure.code == PurchasesErrorCode.PurchaseCancelledError ->
                    PurchaseOutcome.Cancelled
                failure.code == PurchasesErrorCode.PaymentPendingError -> PurchaseOutcome.Pending
                else -> throw PurchaseException(purchaseError(failure.code))
            }
        }
        return PurchaseOutcome.Purchased(premiumStatus(info))
    }

    override suspend fun restore(): PremiumStatus = premiumStatus(
        call<CustomerInfo> { instance, pending -> instance.restorePurchases(customerInfoCallback(pending)) },
    )

    override suspend fun premiumStatus(): PremiumStatus = premiumStatus(
        call<CustomerInfo> { instance, pending -> instance.getCustomerInfo(customerInfoCallback(pending)) },
    )

    /**
     * The latest known status, then every change RevenueCat reports (purchases, renewals, expiry, refunds,
     * pending payments that completed).
     */
    override fun premiumStatusUpdates(): Flow<PremiumStatus> = callbackFlow {
        val instance = synchronized(lock) { purchases }
        val listener = UpdatedCustomerInfoListener { info -> trySend(premiumStatus(info)) }
        if (instance == null) {
            channel.close()
        } else {
            instance.updatedCustomerInfoListener = listener
            launch {
                try {
                    send(premiumStatus())
                } catch (failure: PurchaseException) {
                    // Offline without a cached status: the listener reports the next one.
                }
            }
        }
        awaitClose {
            synchronized(lock) {
                if (instance != null && purchases === instance && instance.updatedCustomerInfoListener === listener) {
                    instance.removeUpdatedCustomerInfoListener()
                }
            }
        }
    }

    // Calls

    /** The annual package of the current offering (or of `default`). */
    private suspend fun annualPackage(): Package {
        val offerings = call<Offerings> { instance, pending ->
            instance.getOfferings(
                object : ReceiveOfferingsCallback {
                    override fun onReceived(offerings: Offerings) = pending.succeed(offerings)

                    override fun onError(error: PurchasesError) = pending.fail(RevenueCatFailure(error.code))
                },
            )
        }
        return (offerings.current ?: offerings.all[OFFERING_ID])?.annual
            ?: throw PurchaseException(PurchaseError.OfferUnavailable)
    }

    /** [rawCall] with RevenueCat's failures mapped to [PurchaseException]. */
    private suspend fun <T> call(start: (Purchases, PendingCall<T>) -> Unit): T = try {
        rawCall(start)
    } catch (failure: RevenueCatFailure) {
        throw PurchaseException(purchaseError(failure.code))
    }

    /**
     * Runs one callback call of the SDK as a cancellable suspension. It fails with [RevenueCatFailure], or
     * with [PurchaseError.Unavailable] when the SDK is not configured or [close] stops it meanwhile.
     */
    private suspend fun <T> rawCall(start: (Purchases, PendingCall<T>) -> Unit): T =
        suspendCancellableCoroutine { continuation ->
            val call = PendingCall(continuation) { finished -> synchronized(lock) { pending.remove(finished) } }
            val instance = synchronized(lock) { purchases?.also { pending.add(call) } }
            if (instance == null) {
                call.fail(PurchaseException(PurchaseError.Unavailable))
                return@suspendCancellableCoroutine
            }
            continuation.invokeOnCancellation { synchronized(lock) { pending.remove(call) } }
            try {
                start(instance, call)
            } catch (refused: Exception) {
                // The SDK refused the call (closed meanwhile, for example).
                call.fail(PurchaseException(PurchaseError.Unavailable))
            }
        }

    private fun customerInfoCallback(pending: PendingCall<CustomerInfo>): ReceiveCustomerInfoCallback =
        object : ReceiveCustomerInfoCallback {
            override fun onReceived(customerInfo: CustomerInfo) = pending.succeed(customerInfo)

            override fun onError(error: PurchasesError) = pending.fail(RevenueCatFailure(error.code))
        }

    companion object {
        /** The offering whose annual package is sold when RevenueCat reports no current offering. */
        const val OFFERING_ID: String = "default"

        /**
         * The key RevenueCat may be configured with, or null. Google Play keys start with `goog_`.
         * RevenueCat Test Store keys (`test_`) are accepted only when [allowsTestStore] (debug builds):
         * the SDK stops a release build that uses one.
         */
        fun usableApiKey(key: String?, allowsTestStore: Boolean): String? {
            val trimmed = key?.trim().orEmpty()
            return when {
                trimmed.startsWith("goog_") -> trimmed
                allowsTestStore && trimmed.startsWith("test_") -> trimmed
                else -> null
            }
        }

        /** The paywall's error for a RevenueCat failure. */
        fun purchaseError(code: PurchasesErrorCode): PurchaseError = when (code) {
            PurchasesErrorCode.NetworkError -> PurchaseError.Network
            PurchasesErrorCode.PurchaseNotAllowedError,
            PurchasesErrorCode.InsufficientPermissionsError,
            -> PurchaseError.NotAllowed
            PurchasesErrorCode.ProductNotAvailableForPurchaseError -> PurchaseError.OfferUnavailable
            PurchasesErrorCode.PurchaseInvalidError -> PurchaseError.PaymentFailed
            PurchasesErrorCode.ReceiptAlreadyInUseError -> PurchaseError.OwnedByAnotherAccount
            PurchasesErrorCode.OperationAlreadyInProgressError -> PurchaseError.Busy
            PurchasesErrorCode.ConfigurationError,
            PurchasesErrorCode.InvalidCredentialsError,
            -> PurchaseError.Unavailable
            PurchasesErrorCode.StoreProblemError,
            PurchasesErrorCode.UnexpectedBackendResponseError,
            PurchasesErrorCode.UnknownBackendError,
            PurchasesErrorCode.InvalidReceiptError,
            PurchasesErrorCode.MissingReceiptFileError,
            PurchasesErrorCode.ProductAlreadyPurchasedError,
            -> PurchaseError.StoreProblem
            else -> PurchaseError.Unknown
        }

        /**
         * The offer the paywall shows. Only a one-year subscription is sold: anything else is reported as
         * unavailable rather than shown with a wrong period.
         */
        internal fun offer(annual: Package): SubscriptionOffer {
            val product = annual.product
            val period = product.period
            if (period == null || period.unit != Period.Unit.YEAR || period.value != 1) {
                throw PurchaseException(PurchaseError.OfferUnavailable)
            }
            val price = product.price
            return SubscriptionOffer(
                id = annual.identifier,
                productId = product.id,
                title = product.name.trim().takeIf { it.isNotEmpty() },
                localizedPrice = price.formatted,
                price = BigDecimal.valueOf(price.amountMicros, MICROS_SCALE),
                currencyCode = price.currencyCode.takeIf { it.isNotBlank() },
            )
        }

        /**
         * The `premium` entitlement of [info]. `requestDate` is the server time of the response, so the
         * access policy can tell a fresh status from an old cached one.
         */
        internal fun premiumStatus(info: CustomerInfo): PremiumStatus {
            val checkedAt = info.requestDate.toInstant()
            val entitlement = info.entitlements.all[PlaySubscriptions.ENTITLEMENT_ID]
                ?: return PremiumStatus.inactive(checkedAt)
            return PremiumStatus(
                isActive = entitlement.isActive,
                expiresAt = entitlement.expirationDate?.toInstant(),
                willRenew = entitlement.willRenew,
                hasBillingIssue = entitlement.billingIssueDetectedAt != null,
                checkedAt = checkedAt,
            )
        }

        private const val MICROS_SCALE = 6
    }
}

/** A RevenueCat failure on its way to [PurchaseException]. */
private class RevenueCatFailure(val code: PurchasesErrorCode, val userCancelled: Boolean = false) :
    Exception("RevenueCat call failed: $code")

/** One SDK call waiting for its callback: it resumes its caller once, whichever comes first. */
private class PendingCall<T>(
    private val continuation: CancellableContinuation<T>,
    private val onFinish: (PendingCall<T>) -> Unit,
) {
    private val finished = AtomicBoolean(false)

    fun succeed(value: T) {
        if (finished.compareAndSet(false, true)) {
            onFinish(this)
            continuation.resume(value)
        }
    }

    fun fail(error: Throwable) {
        if (finished.compareAndSet(false, true)) {
            onFinish(this)
            continuation.resumeWithException(error)
        }
    }
}
