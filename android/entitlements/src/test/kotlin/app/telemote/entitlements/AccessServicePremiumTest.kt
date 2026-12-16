@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.entitlements

import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of the iOS suite `AccessServicePremiumTests`: `premium` statuses, the store link and sign-out. */
class AccessServicePremiumTest : AccessServiceTesting {
    override val purchases = FakePurchaseProvider()
    override val clock = ManualAccessClock()

    // Premium status

    @Test
    fun premiumUpdatesFollowPurchasesAndRefunds() = runTest {
        val service = signedInService()
        runCurrent()
        assertEquals(1, purchases.subscriberCount)

        purchases.emit(Fixtures.activePremium)
        runCurrent()
        assertEquals(AccessState.Subscribed, service.status.value.state)

        clock.advance(2.days)
        val refunded = PremiumStatus(
            isActive = false,
            expiresAt = TestTime.after(2.days),
            willRenew = false,
            checkedAt = TestTime.after(2.days),
        )
        purchases.emit(refunded)
        runCurrent()
        assertEquals(AccessState.Locked(LockReason.SubscriptionEnded), service.status.value.state)
    }

    @Test
    fun billingGracePeriodKeepsAccess() = runTest {
        val service = signedInService()
        runCurrent()
        assertEquals(1, purchases.subscriberCount)
        advanceWhenArmed(2.days)
        assertEquals(AccessState.Locked(LockReason.FreeWindowEnded), service.status.value.state)

        val grace = PremiumStatus(
            isActive = true,
            expiresAt = TestTime.after(10.days),
            willRenew = false,
            hasBillingIssue = true,
            checkedAt = TestTime.after(2.days),
        )
        purchases.emit(grace)
        runCurrent()
        assertEquals(AccessState.Subscribed, service.status.value.state)
        assertEquals(true, service.status.value.premium?.isInBillingGracePeriod)
    }

    @Test
    fun recoveredRenewalUnlocksAgain() = runTest {
        val service = signedInService()
        runCurrent()
        assertEquals(1, purchases.subscriberCount)
        advanceWhenArmed(2.days)
        assertEquals(AccessState.Locked(LockReason.FreeWindowEnded), service.status.value.state)

        // Billing retry after the grace period: inactive, with the billing issue still set.
        val retrying = PremiumStatus(
            isActive = false,
            expiresAt = TestTime.after(1.days + 1.hours),
            willRenew = false,
            hasBillingIssue = true,
            checkedAt = TestTime.after(2.days),
        )
        purchases.emit(retrying)
        runCurrent()
        assertEquals(AccessState.Locked(LockReason.SubscriptionEnded), service.status.value.state)

        // Google Play collected the payment: RevenueCat reports the renewed period.
        clock.advance(1.hours)
        val recovered = PremiumStatus(
            isActive = true,
            expiresAt = TestTime.after(367.days),
            willRenew = true,
            checkedAt = TestTime.after(2.days + 1.hours),
        )
        purchases.emit(recovered)
        runCurrent()
        assertEquals(AccessState.Subscribed, service.status.value.state)
        assertEquals(false, service.status.value.premium?.hasBillingIssue)
    }

    @Test
    fun subscriptionLapsesWhenTheCachedStatusRunsOut() = runTest {
        val service = signedInService()
        advanceWhenArmed(2.days)
        assertEquals(AccessState.Locked(LockReason.FreeWindowEnded), service.status.value.state)
        // Checked now, ends in 3 days, no renewal known; no newer status arrives (offline).
        val expiring = PremiumStatus(
            isActive = true,
            expiresAt = TestTime.after(5.days),
            willRenew = false,
            checkedAt = TestTime.after(2.days),
        )
        service.apply(expiring)
        assertEquals(AccessState.Subscribed, service.status.value.state)

        // At the end of the 3 days the cached verdict still counts; one second later it does not.
        advanceWhenArmed(3.days)
        runCurrent()
        assertEquals(1, clock.sleeperCount)
        assertEquals(AccessState.Subscribed, service.status.value.state)
        advanceWhenArmed(1.seconds)
        assertEquals(AccessState.Locked(LockReason.SubscriptionEnded), service.status.value.state)
    }

    @Test
    fun olderStatusDoesNotReplaceANewerOne() = runTest {
        val service = signedInService()
        service.apply(Fixtures.activePremium)
        service.apply(PremiumStatus.inactive(checkedAt = TestTime.after(-(1.hours))))
        assertEquals(AccessState.Subscribed, service.status.value.state)
        assertEquals(Fixtures.activePremium, service.status.value.premium)
    }

    @Test
    fun failedLinkIsRetriedOnRefresh() = runTest {
        purchases.logIn = Answer.Fails(PurchaseError.Network)
        val service = signedInService()
        assertNull(purchases.loggedInUserId)
        assertEquals(AccessState.InFreeWindow(TestTime.after(1.days)), service.status.value.state)

        purchases.logIn = Answer.Ok(Fixtures.activePremium)
        service.refresh()

        assertEquals("user-1", purchases.loggedInUserId)
        assertEquals(AccessState.Subscribed, service.status.value.state)
    }

    @Test
    fun refreshReadsTheLatestStatus() = runTest {
        val service = signedInService()
        purchases.status = Answer.Ok(Fixtures.activePremium)
        service.refresh()
        assertEquals(AccessState.Subscribed, service.status.value.state)
        assertTrue(purchases.calls.contains("premiumStatus"))
    }

    // Sign-out

    @Test
    fun signOutForgetsTheAccountAndUnlinksPurchases() = runTest {
        val cache = SpyAccessCache()
        val service = signedInService(cache = cache)
        assertNotNull(cache.snapshot)

        service.signOut()

        val status = service.status.value
        assertEquals(AccessState.Unknown, status.state)
        assertNull(status.userId)
        assertNull(status.premium)
        assertNull(status.freeWindow)
        assertNull(cache.snapshot)
        assertTrue(purchases.calls.contains("unlink"))
        assertNull(purchases.loggedInUserId)
    }

    @Test
    fun statusesAfterSignOutAreIgnored() = runTest {
        val service = signedInService()
        service.signOut()
        service.apply(Fixtures.activePremium)
        assertNull(service.status.value.premium)
        assertEquals(AccessState.Unknown, service.status.value.state)
    }
}
