@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.entitlements

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A store that fails with something other than a [PurchaseException] (a bug in the SDK or its wrapper): like
 * iOS's `try?`, a foreground refresh keeps the current state and a sign-out still signs out, and neither
 * throws into the app.
 */
class AccessServiceFailureTest {
    private val fake = FakePurchaseProvider()
    private val broken = BrokenStore(fake)

    @Test
    fun anUnexpectedStoreFailureNeverEscapesARefreshOrASignOut() = runTest {
        val service = makeAccessService(broken, SpyAccessCache(), ManualAccessClock(), signedInUserId = null)
        service.start()
        service.signIn(
            "user-1",
            Fixtures.standardWindow,
            ServerTimeSample(serverTime = TestTime.signIn, receivedAt = TestTime.signIn),
        )
        runCurrent()
        val before = service.status.value
        assertTrue(before.state is AccessState.InFreeWindow)

        broken.fails = true
        service.refresh()
        runCurrent()
        assertEquals(before.state, service.status.value.state)
        assertEquals("user-1", service.status.value.userId)

        service.signOut()
        runCurrent()
        assertNull(service.status.value.userId)
        assertEquals(AccessState.Unknown, service.status.value.state)
    }

    /** [FakePurchaseProvider] whose status read and unlink throw what no store should. */
    private class BrokenStore(private val inner: FakePurchaseProvider) : PurchaseProviding by inner {
        @Volatile var fails = false

        override suspend fun premiumStatus(): PremiumStatus =
            if (fails) throw IllegalStateException("store bug") else inner.premiumStatus()

        override suspend fun unlink() {
            if (fails) throw IllegalStateException("store bug")
            inner.unlink()
        }
    }
}
