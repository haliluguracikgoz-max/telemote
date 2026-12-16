@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.entitlements

import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Port of the iOS suite `AccessServiceTests`: sign-in, the free window, the cache and offline launches. */
class AccessServiceTest : AccessServiceTesting {
    override val purchases = FakePurchaseProvider()
    override val clock = ManualAccessClock()

    // Sign-in and the free window

    @Test
    fun signInStartsTheFreeWindowAndLinksPurchases() = runTest {
        val cache = SpyAccessCache()
        val service = makeService(cache = cache)
        service.start()
        runCurrent()
        assertEquals(AccessState.Unknown, service.status.value.state)

        service.signIn(userId = "user-1", freeWindow = Fixtures.standardWindow, serverTime = signInSample)

        val status = service.status.value
        assertEquals(AccessState.InFreeWindow(TestTime.after(1.days)), status.state)
        assertEquals(1.days, status.freeTimeRemaining)
        assertEquals("user-1", status.userId)
        assertEquals("user-1", purchases.loggedInUserId)
        assertEquals(PremiumStatus.inactive(checkedAt = TestTime.signIn), status.premium)
        assertEquals("user-1", cache.snapshot?.userId)
        assertEquals(Fixtures.standardWindow, cache.snapshot?.freeWindow)
    }

    @Test
    fun reevaluatesByItselfWhenTheWindowEnds() = runTest {
        val service = signedInService()

        advanceWhenArmed(1.days - 30.seconds)
        assertEquals(30.seconds, service.status.value.freeTimeRemaining)
        assertEquals(AccessState.InFreeWindow(TestTime.after(1.days)), service.status.value.state)

        advanceWhenArmed(30.seconds)
        assertEquals(AccessState.Locked(LockReason.FreeWindowEnded), service.status.value.state)
        assertNull(service.status.value.freeTimeRemaining)
    }

    @Test
    fun countdownUpdatesWhenTheDisplayedValueChanges() = runTest {
        val service = signedInService()

        advanceWhenArmed(1.seconds)
        assertEquals(1.days - 1.seconds, service.status.value.freeTimeRemaining)
        advanceWhenArmed(1.hours)
        assertEquals(1.days - 1.seconds - 1.hours, service.status.value.freeTimeRemaining)
    }

    @Test
    fun settingTheDeviceClockBackDoesNotExtendTheWindow() = runTest {
        val service = signedInService()
        advanceWhenArmed(23.hours)
        assertEquals(1.hours, service.status.value.freeTimeRemaining)

        clock.setWallTime(TestTime.after(-(1.days)))
        service.refresh()
        assertEquals(1.hours, service.status.value.freeTimeRemaining)

        advanceWhenArmed(1.hours)
        assertEquals(AccessState.Locked(LockReason.FreeWindowEnded), service.status.value.state)
    }

    @Test
    fun reviewAccountGetsTheNewWindowOfEachSignIn() = runTest {
        val service = signedInService()
        advanceWhenArmed(2.days)
        assertEquals(AccessState.Locked(LockReason.FreeWindowEnded), service.status.value.state)

        val now = TestTime.after(2.days)
        val renewed = FreeWindow(startsAt = TestTime.signIn, endsAt = now + 1.days)
        val sample = ServerTimeSample(serverTime = now, receivedAt = now)
        service.signIn(userId = "user-1", freeWindow = renewed, serverTime = sample)
        assertEquals(AccessState.InFreeWindow(renewed.endsAt), service.status.value.state)
    }

    /**
     * ADR 0003: an account re-created after a deletion inherits the old window's end, so its first sign-in can
     * come after the window ended. The device clock here runs two days behind the server: by the device's clock
     * the window would still be open, by the server's it is over.
     */
    @Test
    fun recreatedAccountIsLockedAtFirstSignIn() = runTest {
        val deviceTime = TestTime.after(-(2.days))
        clock.setWallTime(deviceTime)
        val service = makeService()
        service.start()
        runCurrent()

        // The new account signs in for the first time now; the deleted account's window ended an hour ago.
        val inherited = FreeWindow(startsAt = TestTime.signIn, endsAt = TestTime.after(-(1.hours)))
        val byDeviceClock = AccessPolicy().evaluate(freeWindow = inherited, premium = null, serverNow = deviceTime)
        assertEquals(AccessState.InFreeWindow(inherited.endsAt), byDeviceClock.state)

        val sample = ServerTimeSample(serverTime = TestTime.signIn, receivedAt = deviceTime)
        service.signIn(userId = "user-2", freeWindow = inherited, serverTime = sample)

        val status = service.status.value
        assertEquals(TestTime.signIn, service.serverNow())
        assertEquals(AccessState.Locked(LockReason.FreeWindowEnded), status.state)
        assertNull("No banner: there is no free time left", status.freeTimeRemaining)
        assertEquals("user-2", purchases.loggedInUserId)
    }

    @Test
    fun valuesOfAnotherAccountAreIgnored() = runTest {
        val service = signedInService()
        val other = FreeWindow(endsAt = TestTime.after(10.days))
        service.updateAccount(userId = "user-2", freeWindow = other, serverTime = null)
        assertEquals(Fixtures.standardWindow, service.status.value.freeWindow)

        val moved = FreeWindow(startsAt = TestTime.signIn, endsAt = TestTime.after(2.days))
        service.updateAccount(userId = "user-1", freeWindow = moved, serverTime = null)
        assertEquals(AccessState.InFreeWindow(moved.endsAt), service.status.value.state)
    }

    // Cache and offline launches

    @Test
    fun launchesFromTheCacheWithoutWaiting() = runTest {
        val snapshot = AccessSnapshot(
            userId = "user-1",
            freeWindow = Fixtures.standardWindow,
            premium = PremiumStatus.inactive(checkedAt = TestTime.signIn),
            serverClock = syncedClock,
        )
        purchases.logIn = Answer.Fails(PurchaseError.Network)
        purchases.status = Answer.Fails(PurchaseError.Network)
        clock.advance(2.hours)

        // Nothing runs on the scheduler: the constructor alone decides from the cache.
        val service = makeService(cache = InMemoryAccessCache(snapshot), signedInUserId = "user-1")

        assertEquals(AccessState.InFreeWindow(TestTime.after(1.days)), service.status.value.state)
        assertEquals(22.hours, service.status.value.freeTimeRemaining)
    }

    @Test
    fun cachedSubscriptionWorksOffline() = runTest {
        val snapshot = AccessSnapshot(
            userId = "user-1",
            freeWindow = Fixtures.standardWindow,
            premium = Fixtures.activePremium,
            serverClock = syncedClock,
        )
        purchases.logIn = Answer.Fails(PurchaseError.Network)
        purchases.status = Answer.Fails(PurchaseError.Network)
        clock.advance(30.days)

        val service = makeService(cache = InMemoryAccessCache(snapshot), signedInUserId = "user-1")
        service.start()
        runCurrent()
        service.refresh()

        assertEquals(AccessState.Subscribed, service.status.value.state)
        assertEquals(Fixtures.activePremium, service.status.value.premium)
    }

    @Test
    fun cachedWindowStillEndsOnTimeAfterARelaunch() = runTest {
        val snapshot = AccessSnapshot(
            userId = "user-1",
            freeWindow = Fixtures.standardWindow,
            premium = null,
            serverClock = syncedClock,
        )
        // Relaunched 25 hours later with the device clock set back by two days (same boot).
        clock.advance(25.hours)
        clock.setWallTime(TestTime.after(25.hours - 2.days))

        val service = makeService(cache = InMemoryAccessCache(snapshot), signedInUserId = "user-1")

        assertEquals(AccessState.Locked(LockReason.FreeWindowEnded), service.status.value.state)
    }

    @Test
    fun cacheOfAnotherAccountIsIgnored() = runTest {
        val snapshot = AccessSnapshot(
            userId = "user-1",
            freeWindow = Fixtures.standardWindow,
            premium = Fixtures.activePremium,
        )
        val service = makeService(cache = InMemoryAccessCache(snapshot), signedInUserId = "user-2")
        assertEquals(AccessState.Unknown, service.status.value.state)
        assertNull(service.status.value.premium)
    }

    @Test
    fun unreadableCacheStartsUnknown() = runTest {
        val service = makeService(cache = SpyAccessCache(failsToLoad = true), signedInUserId = "user-1")
        assertEquals(AccessState.Unknown, service.status.value.state)
    }

    @Test
    fun signedOutAtLaunchIsUnknown() = runTest {
        val snapshot = AccessSnapshot(userId = "user-1", premium = Fixtures.activePremium)
        val service = makeService(cache = InMemoryAccessCache(snapshot))
        assertEquals(AccessState.Unknown, service.status.value.state)
        assertNull(service.status.value.userId)
    }
}
