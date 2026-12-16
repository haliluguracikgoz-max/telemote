@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.features.paywall

import app.cash.turbine.test
import app.telemote.entitlements.PaywallModel
import app.telemote.entitlements.PlaySubscriptions
import app.telemote.entitlements.PremiumStatus
import app.telemote.entitlements.PurchaseError
import app.telemote.entitlements.PurchaseException
import app.telemote.entitlements.PurchaseProviding
import app.telemote.entitlements.StubPurchaseProvider
import app.telemote.entitlements.UnavailablePurchases
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The paywall's view model runs [PaywallModel] (tested in `:entitlements`) in its own scope: these tests check
 * the wiring with the store of UI tests and with a build that has no store.
 */
class PaywallViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val entitlementChanges = mutableListOf<PremiumStatus>()
    private var links = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun makeModel(
        purchases: PurchaseProviding = StubPurchaseProvider(Locale.US),
        linkGate: CompletableDeferred<Unit>? = null,
    ) = PaywallViewModel(
        purchases = purchases,
        onEntitlementChange = { entitlementChanges += it },
        linkPurchases = {
            links += 1
            linkGate?.await()
        },
    )

    @Test
    fun theOfferComesFromTheStoreAlreadyFormatted() = runTest(dispatcher) {
        val model = makeModel()
        assertEquals(PaywallModel.State(), model.state.value)
        model.load()
        runCurrent()
        val state = model.state.value
        assertEquals(PaywallModel.Phase.Offer, state.phase)
        assertEquals("$3.99", state.offer?.localizedPrice)
        assertEquals(PlaySubscriptions.PRODUCT_ID, state.offer?.productId)
        assertTrue(state.canSubscribe)
    }

    @Test
    fun withoutAStoreThePaywallSaysPurchasesAreUnavailable() = runTest(dispatcher) {
        val model = makeModel(purchases = UnavailablePurchases())
        model.load()
        runCurrent()
        val state = model.state.value
        assertEquals(
            PaywallModel.Phase.Failed(PaywallModel.Failure.OfferUnavailable(PurchaseError.Unavailable)),
            state.phase,
        )
        assertFalse(state.canSubscribe)
        assertTrue(state.phase.let { it is PaywallModel.Phase.Failed && it.failure.canRetryLoading })
    }

    @Test
    fun subscribeLinksTheAccountBuysAndUnlocks() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val model = makeModel(linkGate = gate)
        model.load()
        runCurrent()
        model.state.test {
            assertEquals(PaywallModel.Phase.Offer, awaitItem().phase)
            model.subscribe()
            assertEquals(PaywallModel.Phase.Purchasing, awaitItem().phase)
            gate.complete(Unit)
            assertEquals(PaywallModel.Phase.Succeeded(PaywallModel.Success.Purchased), awaitItem().phase)
        }
        assertEquals(1, links)
        assertEquals(1, entitlementChanges.size)
        assertTrue(entitlementChanges.single().isActive)
    }

    @Test
    fun restoreWithoutASubscriptionSaysSo() = runTest(dispatcher) {
        val model = makeModel()
        model.load()
        runCurrent()
        model.restore()
        runCurrent()
        assertEquals(PaywallModel.Phase.Failed(PaywallModel.Failure.NothingToRestore), model.state.value.phase)
        assertEquals(listOf(false), entitlementChanges.map { it.isActive })
        assertEquals(1, links)
    }

    @Test
    fun restoreFindsWhatTheAccountBought() = runTest(dispatcher) {
        val store = StubPurchaseProvider(Locale.US)
        val first = makeModel(purchases = store)
        first.load()
        runCurrent()
        first.subscribe()
        runCurrent()
        val second = makeModel(purchases = store)
        second.load()
        runCurrent()
        second.restore()
        runCurrent()
        assertEquals(PaywallModel.Phase.Succeeded(PaywallModel.Success.Restored), second.state.value.phase)
        assertEquals(listOf(true, true), entitlementChanges.map { it.isActive })
    }

    @Test
    fun aFailedLoadCanBeTriedAgain() = runTest(dispatcher) {
        var available = false
        val store = StubPurchaseProvider(Locale.US)
        val flaky = object : PurchaseProviding by store {
            override suspend fun currentOffer() = if (available) {
                store.currentOffer()
            } else {
                throw PurchaseException(PurchaseError.Network)
            }
        }
        val model = makeModel(purchases = flaky)
        model.load()
        runCurrent()
        assertEquals(
            PaywallModel.Phase.Failed(PaywallModel.Failure.OfferUnavailable(PurchaseError.Network)),
            model.state.value.phase,
        )
        available = true
        model.load()
        runCurrent()
        assertEquals(PaywallModel.Phase.Offer, model.state.value.phase)
    }
}
