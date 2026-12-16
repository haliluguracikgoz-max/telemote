@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.entitlements

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals

/**
 * Shared set-up of the access service suites (iOS `AccessServiceTesting`): a fake store and a manual clock per
 * test. JUnit makes a new instance of the test class for every test, so no two tests share them.
 */
interface AccessServiceTesting {
    val purchases: FakePurchaseProvider
    val clock: ManualAccessClock

    /** The sign-in response arrived at [TestTime.signIn] with the server's time. */
    val signInSample: ServerTimeSample
        get() = ServerTimeSample(serverTime = TestTime.signIn, receivedAt = TestTime.signIn)

    /** The server clock as the sign-in at [TestTime.signIn] recorded it. */
    val syncedClock: ServerClock
        get() = ServerClock().recording(
            signInSample,
            ClockReading(wallTime = TestTime.signIn, uptime = 1_000.seconds),
        )

    /** An access service with this test's store and clock, whose work runs on the test's scheduler. */
    fun TestScope.makeService(
        cache: AccessCacheStoring = InMemoryAccessCache(),
        signedInUserId: String? = null,
    ): AccessService = makeAccessService(purchases, cache, clock, signedInUserId)

    /** A started service with "user-1" signed in at [TestTime.signIn]. */
    suspend fun TestScope.signedInService(cache: AccessCacheStoring = InMemoryAccessCache()): AccessService {
        val service = makeService(cache = cache)
        service.start()
        runCurrent()
        service.signIn(userId = "user-1", freeWindow = Fixtures.standardWindow, serverTime = signInSample)
        return service
    }

    /**
     * Runs the service's pending work until its timer sleeps on the clock, then lets [by] of real time pass and
     * runs what woke up. (The timer coroutine registers its sleep only when it runs; advancing the clock before
     * that would be lost.)
     */
    fun TestScope.advanceWhenArmed(by: Duration) {
        runCurrent()
        assertEquals("The service's timer is not armed", 1, clock.sleeperCount)
        clock.advance(by)
        runCurrent()
    }
}
