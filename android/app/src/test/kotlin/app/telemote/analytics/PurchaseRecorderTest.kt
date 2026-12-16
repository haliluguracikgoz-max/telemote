package app.telemote.analytics

import app.telemote.entitlements.PremiumStatus
import app.telemote.entitlements.PurchaseOutcome
import app.telemote.entitlements.PurchaseProviding
import app.telemote.entitlements.StubPurchaseProvider
import app.telemote.entitlements.SubscriptionOffer
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** `purchase_completed` (ADR 0004) is recorded for purchases Google Play completes in the paywall, and only for those. */
class PurchaseRecorderTest {
    private val offer = StubPurchaseProvider.offer(Locale.US)
    private val recorded = mutableListOf<UsageEvent>()

    @Test
    fun aCompletedPurchaseIsRecorded() = runTest {
        val purchased = PurchaseOutcome.Purchased(PremiumStatus(isActive = true))
        val recorder = PurchaseRecorder(FakeStore(purchased), recorded::add)

        assertEquals(purchased, recorder.purchase(offer))
        assertEquals(listOf<UsageEvent>(UsageEvent.PurchaseCompleted), recorded)
    }

    @Test
    fun aCancelledOrPendingPurchaseIsNot() = runTest {
        for (outcome in listOf(PurchaseOutcome.Cancelled, PurchaseOutcome.Pending)) {
            assertEquals(outcome, PurchaseRecorder(FakeStore(outcome), recorded::add).purchase(offer))
        }
        assertTrue(recorded.isEmpty())
    }

    @Test
    fun everythingElsePassesThrough() = runTest {
        val store = FakeStore(PurchaseOutcome.Cancelled)
        val recorder = PurchaseRecorder(store, recorded::add)

        assertSame(store.status, recorder.restore())
        assertSame(store.status, recorder.premiumStatus())
        assertSame(offer, recorder.currentOffer())
        recorder.pause()
        assertEquals(listOf("restore", "premiumStatus", "currentOffer", "pause"), store.calls)
        assertTrue(recorded.isEmpty())
    }

    private inner class FakeStore(private val outcome: PurchaseOutcome) : PurchaseProviding {
        val status = PremiumStatus(isActive = false)
        val calls = mutableListOf<String>()

        override suspend fun logIn(appUserId: String): PremiumStatus = status.also { calls += "logIn" }

        override suspend fun unlink() {
            calls += "unlink"
        }

        override suspend fun pause() {
            calls += "pause"
        }

        override suspend fun currentOffer(): SubscriptionOffer = offer.also { calls += "currentOffer" }

        override suspend fun purchase(offer: SubscriptionOffer): PurchaseOutcome = outcome

        override suspend fun restore(): PremiumStatus = status.also { calls += "restore" }

        override suspend fun premiumStatus(): PremiumStatus = status.also { calls += "premiumStatus" }

        override fun premiumStatusUpdates(): Flow<PremiumStatus> = emptyFlow()
    }
}
