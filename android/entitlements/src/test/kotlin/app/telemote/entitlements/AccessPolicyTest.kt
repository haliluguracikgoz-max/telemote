package app.telemote.entitlements

import java.time.Instant
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of the iOS suite `AccessPolicyTests`: the access decision of ADR 0002. */
class AccessPolicyTest {
    private val policy = AccessPolicy()

    /** The decision with the standard window (signed in at [TestTime.signIn]) at [serverNow]. */
    private fun evaluate(premium: PremiumStatus?, serverNow: Instant): AccessEvaluation =
        policy.evaluate(freeWindow = Fixtures.standardWindow, premium = premium, serverNow = serverNow)

    // Free window boundaries

    @Test
    fun accessAt23h59m59sAfterTheFirstSignIn() {
        val evaluation = policy.evaluate(
            freeWindow = Fixtures.standardWindow,
            premium = PremiumStatus.inactive(checkedAt = TestTime.signIn),
            serverNow = TestTime.after(1.days - 1.seconds),
        )
        assertEquals(AccessState.InFreeWindow(endsAt = TestTime.after(1.days)), evaluation.state)
        assertEquals(1.seconds, evaluation.freeTimeRemaining)
        assertEquals(TestTime.after(1.days), evaluation.nextChange)
    }

    @Test
    fun lockedAtExactly24Hours() {
        val evaluation = policy.evaluate(
            freeWindow = Fixtures.standardWindow,
            premium = PremiumStatus.inactive(checkedAt = TestTime.signIn),
            serverNow = TestTime.after(1.days),
        )
        assertEquals(AccessState.Locked(LockReason.FreeWindowEnded), evaluation.state)
        assertNull(evaluation.freeTimeRemaining)
        assertNull(evaluation.nextChange)
    }

    @Test
    fun fullWindowRightAfterTheFirstSignIn() {
        val evaluation = evaluate(null, TestTime.signIn)
        assertEquals(AccessState.InFreeWindow(endsAt = TestTime.after(1.days)), evaluation.state)
        assertEquals(1.days, evaluation.freeTimeRemaining)
    }

    @Test
    fun windowEndingAtItsStartMeansNoWindow() {
        val window = FreeWindow(startsAt = TestTime.signIn, endsAt = TestTime.signIn)
        val evaluation = policy.evaluate(freeWindow = window, premium = null, serverNow = TestTime.signIn)
        assertEquals(AccessState.Locked(LockReason.FreeWindowEnded), evaluation.state)
    }

    // Server clock

    @Test
    fun deviceClockAheadDoesNotEndTheWindowEarly() {
        // The device clock runs 2 hours ahead of the server.
        val syncReading = ClockReading(wallTime = TestTime.after(2.hours), uptime = 500.seconds)
        val clock = ServerClock().recording(
            ServerTimeSample(serverTime = TestTime.signIn, receivedAt = syncReading.wallTime),
            syncReading,
        )

        // 23 hours later the device shows 25 hours after the sign-in: one hour is still left.
        val later = ClockReading(wallTime = TestTime.after(25.hours), uptime = 500.seconds + 23.hours)
        val evaluation = policy.evaluate(
            freeWindow = Fixtures.standardWindow,
            premium = null,
            clock = clock,
            reading = later,
        )
        assertEquals(AccessState.InFreeWindow(endsAt = TestTime.after(1.days)), evaluation.state)
        assertEquals(1.hours, evaluation.freeTimeRemaining)
    }

    @Test
    fun deviceClockBehindTheServerDoesNotExtendTheWindow() {
        // The device clock runs 2 hours behind the server.
        val syncReading = ClockReading(wallTime = TestTime.after(-(2.hours)), uptime = 500.seconds)
        val clock = ServerClock().recording(
            ServerTimeSample(serverTime = TestTime.signIn, receivedAt = syncReading.wallTime),
            syncReading,
        )

        // 24 hours later the device shows 22 hours after the sign-in, but the window is over.
        val later = ClockReading(wallTime = TestTime.after(22.hours), uptime = 500.seconds + 1.days)
        val evaluation = policy.evaluate(
            freeWindow = Fixtures.standardWindow,
            premium = null,
            clock = clock,
            reading = later,
        )
        assertEquals(AccessState.Locked(LockReason.FreeWindowEnded), evaluation.state)
    }

    @Test
    fun clockSetBackAfterTheSyncDoesNotExtendTheWindow() {
        val syncReading = ClockReading(wallTime = TestTime.signIn, uptime = 500.seconds)
        val clock = ServerClock().recording(
            ServerTimeSample(serverTime = TestTime.signIn, receivedAt = TestTime.signIn),
            syncReading,
        )

        // 25 hours later the user has set the clock back by two days, without a reboot.
        val later = ClockReading(
            wallTime = TestTime.after(25.hours - 2.days),
            uptime = 500.seconds + 25.hours,
        )
        val evaluation = policy.evaluate(
            freeWindow = Fixtures.standardWindow,
            premium = null,
            clock = clock,
            reading = later,
        )
        assertEquals(AccessState.Locked(LockReason.FreeWindowEnded), evaluation.state)
    }

    // Premium

    @Test
    fun activeSubscriptionAfterTheWindow() {
        val evaluation = policy.evaluate(
            freeWindow = Fixtures.standardWindow,
            premium = Fixtures.activePremium,
            serverNow = TestTime.after(30.days),
        )
        assertEquals(AccessState.Subscribed, evaluation.state)
        assertNull(evaluation.freeTimeRemaining)
        assertEquals(TestTime.after(365.days), evaluation.nextChange)
    }

    @Test
    fun subscribingDuringTheWindowWins() {
        val evaluation = evaluate(Fixtures.activePremium, TestTime.after(1.hours))
        assertEquals(AccessState.Subscribed, evaluation.state)
    }

    @Test
    fun billingGracePeriodStaysActive() {
        // Google Play's grace period: the renewal failed, RevenueCat keeps the entitlement active and moves
        // the expiry to the end of the grace period.
        val grace = PremiumStatus(
            isActive = true,
            expiresAt = TestTime.after(400.days),
            willRenew = false,
            hasBillingIssue = true,
            checkedAt = TestTime.after(366.days),
        )
        assertTrue(grace.isInBillingGracePeriod)
        val evaluation = evaluate(grace, TestTime.after(367.days))
        assertEquals(AccessState.Subscribed, evaluation.state)
    }

    @Test
    fun billingRetryAfterTheGracePeriodLocks() {
        // The grace period ended without a payment: Google Play keeps retrying during the account hold, and
        // RevenueCat reports the entitlement inactive with the billing issue still set.
        val retrying = PremiumStatus(
            isActive = false,
            expiresAt = TestTime.after(381.days),
            willRenew = false,
            hasBillingIssue = true,
            checkedAt = TestTime.after(382.days),
        )
        assertFalse(retrying.isInBillingGracePeriod)
        val evaluation = evaluate(retrying, TestTime.after(382.days))
        assertEquals(AccessState.Locked(LockReason.SubscriptionEnded), evaluation.state)
    }

    @Test
    fun expiryLocksWithReasonSubscriptionEnded() {
        // RevenueCat reports the cancelled subscription as inactive after its end.
        val expired = PremiumStatus(
            isActive = false,
            expiresAt = TestTime.after(365.days),
            willRenew = false,
            checkedAt = TestTime.after(366.days),
        )
        val evaluation = evaluate(expired, TestTime.after(366.days))
        assertEquals(AccessState.Locked(LockReason.SubscriptionEnded), evaluation.state)
    }

    @Test
    fun refundLocksImmediately() {
        // A refund: RevenueCat ends the entitlement at the refund time, before the paid period was over.
        val refunded = PremiumStatus(
            isActive = false,
            expiresAt = TestTime.after(40.days),
            willRenew = true,
            checkedAt = TestTime.after(40.days + 60.seconds),
        )
        val evaluation = evaluate(refunded, TestTime.after(40.days + 60.seconds))
        assertEquals(AccessState.Locked(LockReason.SubscriptionEnded), evaluation.state)
    }

    @Test
    fun revokedEntitlementLocks() {
        // Revoked (on iOS, Family Sharing ended): the entitlement disappears from the customer info.
        val evaluation = policy.evaluate(
            freeWindow = Fixtures.standardWindow,
            premium = PremiumStatus.inactive(checkedAt = TestTime.after(50.days)),
            serverNow = TestTime.after(50.days),
        )
        assertEquals(AccessState.Locked(LockReason.FreeWindowEnded), evaluation.state)
    }

    @Test
    fun cachedStatusCountsForThreeDaysAfterTheCheck() {
        // Checked an hour before the period ended (a renewal is not known yet), then offline.
        val checkedAt = TestTime.after(365.days - 1.hours)
        val cached = PremiumStatus(
            isActive = true,
            expiresAt = TestTime.after(365.days),
            willRenew = true,
            checkedAt = checkedAt,
        )
        val threeDaysLater = checkedAt + 3.days
        assertTrue(policy.isPremiumActive(cached, threeDaysLater))
        assertFalse(policy.isPremiumActive(cached, threeDaysLater + 1.seconds))
        val evaluation = evaluate(cached, TestTime.after(366.days))
        assertEquals(AccessState.Subscribed, evaluation.state)
        assertEquals(threeDaysLater, evaluation.nextChange)
    }

    @Test
    fun outdatedCachedStatusLocksAfterExpiry() {
        // Checked 10 days ago, expired yesterday: the cached verdict no longer counts.
        val cached = PremiumStatus(
            isActive = true,
            expiresAt = TestTime.after(9.days),
            willRenew = false,
            checkedAt = TestTime.signIn,
        )
        val evaluation = evaluate(cached, TestTime.after(10.days))
        assertEquals(AccessState.Locked(LockReason.SubscriptionEnded), evaluation.state)
    }

    @Test
    fun entitlementWithoutExpiryStaysActive() {
        val lifetime = PremiumStatus(isActive = true, expiresAt = null, checkedAt = TestTime.signIn)
        val evaluation = evaluate(lifetime, TestTime.after(1_000.days))
        assertEquals(AccessState.Subscribed, evaluation.state)
        assertNull(evaluation.nextChange)
    }

    // Unknown

    @Test
    fun unknownBeforeTheFirstSync() {
        fun state(premium: PremiumStatus?): AccessState =
            policy.evaluate(freeWindow = null, premium = premium, serverNow = TestTime.signIn).state
        assertEquals(AccessState.Unknown, state(null))
        val inactive = PremiumStatus.inactive(checkedAt = TestTime.signIn)
        assertEquals(AccessState.Unknown, state(inactive))
        assertEquals(AccessState.Subscribed, state(Fixtures.activePremium))
    }

    @Test
    fun accessFlags() {
        assertTrue(AccessState.InFreeWindow(endsAt = TestTime.signIn).allowsAccess)
        assertTrue(AccessState.Subscribed.allowsAccess)
        assertFalse(AccessState.Locked(LockReason.FreeWindowEnded).allowsAccess)
        assertFalse(AccessState.Unknown.allowsAccess)
    }
}
