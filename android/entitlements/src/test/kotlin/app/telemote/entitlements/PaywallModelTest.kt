@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.entitlements

import app.telemote.entitlements.PaywallModel.Failure
import app.telemote.entitlements.PaywallModel.Phase
import app.telemote.entitlements.PaywallModel.Success
import java.math.BigDecimal
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of the iOS suite `PaywallModelTests`: the paywall's offer, purchase and restore steps. */
class PaywallModelTest {
    private val purchases = FakePurchaseProvider()

    /** The statuses the paywall hands to the access service (iOS `StatusRecorder`). */
    private val statuses = mutableListOf<PremiumStatus>()

    private fun makeModel(): PaywallModel = PaywallModel(
        purchases = purchases,
        onEntitlementChange = { statuses += it },
        linkPurchases = {},
    )

    private suspend fun loadedModel(): PaywallModel {
        val model = makeModel()
        model.load()
        return model
    }

    // Offer

    @Test
    fun loadShowsTheOfferWithTheStorePrice() = runTest {
        val model = makeModel()
        assertEquals(Phase.Loading, model.state.value.phase)
        assertFalse(model.state.value.canSubscribe)

        model.load()

        val state = model.state.value
        assertEquals(Phase.Offer, state.phase)
        assertEquals(Fixtures.annualOffer, state.offer)
        assertEquals("Google Play's name for the subscription", "Telemote Premium", state.offer?.title)
        assertEquals("$3.99", state.offer?.localizedPrice)
        assertEquals(SubscriptionPeriod.ONE_YEAR, state.offer?.period)
        assertTrue(state.canSubscribe)
        assertTrue(state.canRestore)
    }

    @Test
    fun offerWithoutAStoreNameHasNoTitle() = runTest {
        val unnamed = SubscriptionOffer(
            id = "\$rc_annual",
            productId = "app.telemote.premium.annual:annual",
            localizedPrice = "$3.99",
            price = BigDecimal("3.99"),
        )
        purchases.offer = Answer.Ok(unnamed)
        val model = loadedModel()
        assertEquals(Phase.Offer, model.state.value.phase)
        assertNull("The paywall shows its own name for the subscription", model.state.value.offer?.title)
    }

    @Test
    fun failedLoadCanBeRetried() = runTest {
        purchases.offer = Answer.Fails(PurchaseError.Network)
        val model = loadedModel()
        assertEquals(Phase.Failed(Failure.OfferUnavailable(PurchaseError.Network)), model.state.value.phase)
        assertNull(model.state.value.offer)
        assertFalse(model.state.value.canSubscribe)
        assertTrue(model.state.value.canRestore)

        purchases.offer = Answer.Ok(Fixtures.annualOffer)
        model.load()
        assertEquals(Phase.Offer, model.state.value.phase)
        assertTrue(model.state.value.canSubscribe)
    }

    @Test
    fun purchasesUnavailableIsReported() = runTest {
        purchases.offer = Answer.Fails(PurchaseError.Unavailable)
        val model = loadedModel()
        assertEquals(Phase.Failed(Failure.OfferUnavailable(PurchaseError.Unavailable)), model.state.value.phase)
    }

    // Purchase

    @Test
    fun purchaseUnlocksAccess() = runTest {
        val model = loadedModel()
        model.subscribe()
        assertEquals(Phase.Succeeded(Success.Purchased), model.state.value.phase)
        assertEquals(listOf(Fixtures.activePremium), statuses)
        assertTrue(purchases.calls.contains("purchase(\$rc_annual)"))
        assertFalse(model.state.value.canSubscribe)
        assertFalse(model.state.value.canRestore)
    }

    @Test
    fun cancelledPurchaseReturnsToTheOfferWithoutAnError() = runTest {
        purchases.purchase = Answer.Ok(PurchaseOutcome.Cancelled)
        val model = loadedModel()
        model.subscribe()
        assertEquals(Phase.Offer, model.state.value.phase)
        assertTrue(statuses.isEmpty())
        assertTrue(model.state.value.canSubscribe)
    }

    @Test
    fun pendingPurchaseWaitsForApproval() = runTest {
        purchases.purchase = Answer.Ok(PurchaseOutcome.Pending)
        val model = loadedModel()
        model.subscribe()
        assertEquals(Phase.Pending, model.state.value.phase)
        assertTrue(statuses.isEmpty())
        assertTrue(model.state.value.canRestore)
    }

    @Test
    fun failedPurchaseKeepsTheOffer() = runTest {
        purchases.purchase = Answer.Fails(PurchaseError.PaymentFailed)
        val model = loadedModel()
        model.subscribe()
        assertEquals(Phase.Failed(Failure.Purchase(PurchaseError.PaymentFailed)), model.state.value.phase)
        assertEquals(Fixtures.annualOffer, model.state.value.offer)
        assertTrue(model.state.value.canSubscribe)
    }

    @Test
    fun purchaseWithoutAnActiveEntitlementIsReported() = runTest {
        val inactive = PremiumStatus.inactive(checkedAt = TestTime.signIn)
        purchases.purchase = Answer.Ok(PurchaseOutcome.Purchased(inactive))
        val model = loadedModel()
        model.subscribe()
        assertEquals(Phase.Failed(Failure.Purchase(PurchaseError.ActivationFailed)), model.state.value.phase)
        assertEquals(listOf(inactive), statuses)
    }

    @Test
    fun secondTapWhilePurchasingDoesNothing() = runTest {
        purchases.holdsPurchases = true
        val model = loadedModel()
        val first = launch { model.subscribe() }
        runCurrent()
        assertTrue(purchases.isHoldingPurchase)
        assertEquals(Phase.Purchasing, model.state.value.phase)
        assertFalse(model.state.value.canSubscribe)
        assertFalse(model.state.value.canRestore)

        model.subscribe()
        model.restore()
        model.load()

        purchases.releasePurchase()
        first.join()
        assertEquals(Phase.Succeeded(Success.Purchased), model.state.value.phase)
        assertEquals(1, purchases.calls.count { it.startsWith("purchase") })
        assertFalse(purchases.calls.contains("restore"))
    }

    @Test
    fun subscribeWithoutAnOfferDoesNothing() = runTest {
        purchases.offer = Answer.Fails(PurchaseError.OfferUnavailable)
        val model = loadedModel()
        model.subscribe()
        assertFalse(purchases.calls.any { it.startsWith("purchase") })
        assertEquals(Phase.Failed(Failure.OfferUnavailable(PurchaseError.OfferUnavailable)), model.state.value.phase)
    }

    // Restore

    @Test
    fun restoreWithAnActiveSubscription() = runTest {
        val model = loadedModel()
        model.restore()
        assertEquals(Phase.Succeeded(Success.Restored), model.state.value.phase)
        assertEquals(listOf(Fixtures.activePremium), statuses)
    }

    @Test
    fun restoreWithoutASubscription() = runTest {
        val inactive = PremiumStatus.inactive(checkedAt = TestTime.signIn)
        purchases.restore = Answer.Ok(inactive)
        val model = loadedModel()
        model.restore()
        assertEquals(Phase.Failed(Failure.NothingToRestore), model.state.value.phase)
        assertEquals(listOf(inactive), statuses)
        assertTrue(model.state.value.canSubscribe)
    }

    @Test
    fun failedRestoreIsReported() = runTest {
        purchases.restore = Answer.Fails(PurchaseError.Network)
        val model = loadedModel()
        model.restore()
        assertEquals(Phase.Failed(Failure.Restore(PurchaseError.Network)), model.state.value.phase)
        assertTrue(model.state.value.canRestore)
    }

    @Test
    fun restoreWorksBeforeTheOfferLoaded() = runTest {
        purchases.offer = Answer.Fails(PurchaseError.Network)
        val model = loadedModel()
        model.restore()
        assertEquals(Phase.Succeeded(Success.Restored), model.state.value.phase)
    }

    // Store account

    @Test
    fun purchaseWaitsUntilTheStoreIsOnTheAccount() = runTest {
        val model = PaywallModel(
            purchases = purchases,
            onEntitlementChange = { statuses += it },
            linkPurchases = { throw PurchaseException(PurchaseError.Network) },
        )
        model.load()

        model.subscribe()
        assertEquals(Phase.Failed(Failure.Purchase(PurchaseError.Network)), model.state.value.phase)
        model.restore()
        assertEquals(Phase.Failed(Failure.Restore(PurchaseError.Network)), model.state.value.phase)

        assertEquals(listOf("currentOffer"), purchases.calls)
        assertTrue(statuses.isEmpty())
        assertTrue(model.state.value.canSubscribe)
    }

    @Test
    fun nothingRunsAfterSuccess() = runTest {
        val model = loadedModel()
        model.restore()
        model.subscribe()
        model.load()
        assertEquals(Phase.Succeeded(Success.Restored), model.state.value.phase)
        assertEquals(listOf("currentOffer", "restore"), purchases.calls)
    }
}
