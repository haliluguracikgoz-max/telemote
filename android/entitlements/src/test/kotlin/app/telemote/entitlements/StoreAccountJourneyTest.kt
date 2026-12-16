@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.entitlements

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Port of the iOS suite `StoreAccountJourneyTests`: account journeys on one phone through the access service and
 * the store provider together, with RevenueCat's identity rules ([FakeStoreSDK]): what the RevenueCat dashboard
 * would list afterwards.
 */
class StoreAccountJourneyTest {
    private val sdk = FakeStoreSDK()
    private val signedOutOffers = SignedOutOfferSpy()
    private val clock = ManualAccessClock()

    /** The sign-in response arrived at [TestTime.signIn] with the server's time. */
    private val signInSample = ServerTimeSample(serverTime = TestTime.signIn, receivedAt = TestTime.signIn)

    /** One run of the app: the store provider and the access service, wired and started as the app does. */
    private class Run(val purchases: StorePurchaseProvider, val access: AccessService)

    /** Starts a run. Its coroutines live in the test's background scope and end with the test. */
    private fun TestScope.launchApp(
        signedInUserId: String? = null,
        cache: AccessCacheStoring = InMemoryAccessCache(),
        runSdk: FakeStoreSDK = sdk,
    ): Run {
        val purchases = StorePurchaseProvider(runSdk, signedInUserId, signedOutOffer = { signedOutOffers.offer() })
        val access = makeAccessService(purchases, cache, clock, signedInUserId)
        access.start()
        runCurrent()
        return Run(purchases, access)
    }

    /** The SDK calls that configure, link or close an account, in order. */
    private fun accountCalls(store: FakeStoreSDK): List<String> =
        store.calls.filter { it.startsWith("configure") || it.startsWith("logIn") || it == "close" }

    /** What the signed-out app does: the sign-in screen's price, and a return to the foreground. */
    private suspend fun TestScope.useSignedOut(run: Run) {
        run.purchases.currentOffer()
        run.access.refresh()
        runCurrent()
    }

    private val AccessService.state: AccessState get() = status.value.state

    @Test
    fun freshInstallationAndSignInMakeNoAnonymousCustomer() = runTest {
        val run = launchApp()
        useSignedOut(run)
        assertTrue(sdk.calls.isEmpty())

        run.access.signIn("user-1", freeWindow = Fixtures.standardWindow, serverTime = signInSample)
        run.access.refresh()
        run.access.linkPurchases()

        assertEquals(listOf("configure(user-1)", "logIn(user-1)"), accountCalls(sdk))
        assertEquals(0, sdk.callsBeforeConfigure)
    }

    @Test
    fun nextAccountStaysLockedWhileTheStoreIsStillOnThePreviousOne() = runTest {
        sdk.setStatus(Fixtures.activePremium, userId = "user-A")
        val cache = SpyAccessCache()
        val run = launchApp(cache = cache)
        run.access.signIn("user-A", freeWindow = Fixtures.endedWindow, serverTime = signInSample)
        assertEquals(AccessState.Subscribed, run.access.state)

        run.access.signOut(keepsStoreLinked = true)
        sdk.holdLogIns()
        val signIn = launch {
            run.access.signIn("user-B", freeWindow = Fixtures.endedWindow, serverTime = signInSample)
        }
        runCurrent()
        assertTrue(sdk.isHoldingLogIn)
        assertEquals("Nothing follows user-A's statuses after its sign-out", 0, sdk.subscriberCount)

        // The switch is still running: the SDK is on user-A and refreshes it on its own.
        sdk.refreshCurrentCustomer()
        run.purchases.currentOffer()
        runCurrent()
        assertEquals(AccessState.Locked(LockReason.FreeWindowEnded), run.access.state)

        sdk.releaseLogIns()
        signIn.join()

        assertEquals(AccessState.Locked(LockReason.FreeWindowEnded), run.access.state)
        val userBSnapshots = cache.history.filter { it.userId == "user-B" }
        assertTrue(userBSnapshots.isNotEmpty())
        assertTrue("user-B had user-A's premium", userBSnapshots.all { it.premium?.isActive != true })
        assertEquals(listOf("configure(user-A)", "logIn(user-A)", "logIn(user-B)"), accountCalls(sdk))
    }

    @Test
    fun signedOutTimeBetweenAccountsLeavesTheSDKAlone() = runTest {
        val run = launchApp()
        run.access.signIn("user-1", freeWindow = Fixtures.standardWindow, serverTime = signInSample)

        run.access.signOut(keepsStoreLinked = true)
        runCurrent()
        val callsAtSignOut = sdk.calls
        useSignedOut(run)
        assertEquals(callsAtSignOut, sdk.calls)

        run.access.signIn("user-2", freeWindow = Fixtures.standardWindow, serverTime = signInSample)
        run.access.signOut(keepsStoreLinked = true)
        run.access.signIn("user-1", freeWindow = Fixtures.standardWindow, serverTime = signInSample)

        assertEquals(
            listOf("configure(user-1)", "logIn(user-1)", "logIn(user-2)", "logIn(user-1)"),
            accountCalls(sdk),
        )
    }

    @Test
    fun accountDeletionNeverReadsTheDeletedAccountAgain() = runTest {
        val run = launchApp()
        run.access.signIn("user-1", freeWindow = Fixtures.standardWindow, serverTime = signInSample)
        runCurrent()

        run.access.signOut()
        val callsAtDeletion = sdk.calls
        useSignedOut(run)
        run.access.stop()
        runCurrent()

        assertEquals("close", callsAtDeletion.lastOrNull())
        assertEquals(callsAtDeletion, sdk.calls)
        assertNull("The closed SDK is on no account, and no anonymous one is made", sdk.currentUserId)

        // The next launch is signed out: the SDK stays unconfigured until the next account signs in.
        val nextSdk = FakeStoreSDK()
        val nextRun = launchApp(runSdk = nextSdk)
        useSignedOut(nextRun)
        assertTrue(nextSdk.calls.isEmpty())

        nextRun.access.signIn("user-2", freeWindow = Fixtures.standardWindow, serverTime = signInSample)
        assertEquals(listOf("configure(user-2)", "logIn(user-2)"), accountCalls(nextSdk))
    }

    @Test
    fun launchWithAnAccountLinksOnlyThatAccount() = runTest {
        val run = launchApp(signedInUserId = "user-1")

        assertTrue(sdk.calls.contains("logIn(user-1)"))
        run.access.refresh()

        assertEquals(listOf("configure(user-1)", "logIn(user-1)"), accountCalls(sdk))
    }
}
