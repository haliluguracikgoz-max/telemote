package app.telemote.entitlements

import java.math.BigDecimal
import java.text.NumberFormat
import java.time.Clock
import java.time.Instant
import java.util.Currency
import java.util.Locale
import kotlin.time.Duration.Companion.days
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * The purchase provider of a build without a usable RevenueCat key: every store call fails with
 * [PurchaseError.Unavailable], so the paywall says purchases are unavailable and nothing crashes.
 */
class UnavailablePurchases : PurchaseProviding {
    override suspend fun logIn(appUserId: String): PremiumStatus = throw PurchaseException(PurchaseError.Unavailable)

    override suspend fun unlink() {}

    override suspend fun currentOffer(): SubscriptionOffer = throw PurchaseException(PurchaseError.Unavailable)

    override suspend fun purchase(offer: SubscriptionOffer): PurchaseOutcome =
        throw PurchaseException(PurchaseError.Unavailable)

    override suspend fun restore(): PremiumStatus = throw PurchaseException(PurchaseError.Unavailable)

    override suspend fun premiumStatus(): PremiumStatus = throw PurchaseException(PurchaseError.Unavailable)

    override fun premiumStatusUpdates(): Flow<PremiumStatus> = emptyFlow()
}

/**
 * The store of UI tests, screenshots and previews: one annual offer at 3.99 USD formatted for [locale],
 * purchases that succeed at once and a restore that finds what this process bought. Made-up accounts
 * never reach RevenueCat or Google Play. The app uses it in debug builds only.
 */
class StubPurchaseProvider(
    private val locale: Locale = Locale.getDefault(),
    private val clock: Clock = Clock.systemUTC(),
) : PurchaseProviding {
    private val status = MutableStateFlow(PremiumStatus.inactive())

    override suspend fun logIn(appUserId: String): PremiumStatus = status.value

    /** The stub keeps no accounts: a sign-out forgets what this process bought. */
    override suspend fun unlink() {
        status.value = PremiumStatus.inactive(checkedAt = Instant.now(clock))
    }

    /** The stub keeps no accounts: a sign-out forgets what this process bought, also when it keeps the link. */
    override suspend fun pause() {
        status.value = PremiumStatus.inactive(checkedAt = Instant.now(clock))
    }

    override suspend fun currentOffer(): SubscriptionOffer = offer(locale)

    override suspend fun purchase(offer: SubscriptionOffer): PurchaseOutcome {
        val now = Instant.now(clock)
        val purchased = PremiumStatus(isActive = true, expiresAt = now + 365.days, willRenew = true, checkedAt = now)
        status.value = purchased
        return PurchaseOutcome.Purchased(purchased)
    }

    override suspend fun restore(): PremiumStatus = status.value

    override suspend fun premiumStatus(): PremiumStatus = status.value

    override fun premiumStatusUpdates(): Flow<PremiumStatus> = status

    companion object {
        /** The offer's price, 3.99 in [CURRENCY_CODE]. */
        val PRICE: BigDecimal = BigDecimal("3.99")
        const val CURRENCY_CODE: String = "USD"

        /** The stub's offer with its price formatted for [locale]. */
        fun offer(locale: Locale): SubscriptionOffer {
            val format = NumberFormat.getCurrencyInstance(locale)
            format.currency = Currency.getInstance(CURRENCY_CODE)
            return SubscriptionOffer(
                id = PlaySubscriptions.PACKAGE_ID,
                productId = PlaySubscriptions.PRODUCT_ID,
                localizedPrice = format.format(PRICE),
                price = PRICE,
                currencyCode = CURRENCY_CODE,
            )
        }
    }
}
