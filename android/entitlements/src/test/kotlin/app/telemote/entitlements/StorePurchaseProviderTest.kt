@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.entitlements

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Port of the iOS suite `StorePurchaseProviderTests`: the provider keeps the store SDK to backend user ids, and
 * away from the time when nobody is signed in (decision 4). iOS `logOut()` is `unlink()` here, which closes the
 * SDK instead of moving it to an anonymous id.
 */
class StorePurchaseProviderTest {
    private val sdk = FakeStoreSDK()
    private val signedOutOffers = SignedOutOfferSpy()

    private fun makeProvider(signedInUserId: String? = null): StorePurchaseProvider =
        StorePurchaseProvider(sdk, signedInUserId, signedOutOffer = { signedOutOffers.offer() })

    /** Each call that needs an account fails with [PurchaseError.Unavailable]. */
    private suspend fun expectNoAccountCalls(provider: StorePurchaseProvider) {
        assertEquals("premiumStatus", PurchaseError.Unavailable, failureOf { provider.premiumStatus() })
        assertEquals("restore", PurchaseError.Unavailable, failureOf { provider.restore() })
        assertEquals("purchase", PurchaseError.Unavailable, failureOf { provider.purchase(Fixtures.annualOffer) })
    }

    // Configuration

    @Test
    fun signedOutLaunchLeavesTheSDKAlone() = runTest {
        val provider = makeProvider()
        backgroundScope.launch { provider.premiumStatusUpdates().collect {} }

        val offer = provider.currentOffer()
        expectNoAccountCalls(provider)
        provider.unlink()
        provider.pause()
        runCurrent()

        assertEquals(Fixtures.annualOffer, offer)
        assertEquals("The sign-in screen's price comes from the signed-out source", 1, signedOutOffers.reads)
        assertTrue(sdk.calls.isEmpty())
        assertEquals(0, sdk.subscriberCount)
    }

    @Test
    fun firstSignInConfiguresWithTheBackendID() = runTest {
        val provider = makeProvider()

        val status = provider.logIn("user-1")
        provider.currentOffer()

        assertEquals(PremiumStatus.inactive(checkedAt = TestTime.signIn), status)
        assertEquals(listOf("configure(user-1)", "logIn(user-1)", "currentOffer"), sdk.calls)
        assertEquals(0, sdk.callsBeforeConfigure)
        assertEquals(0, signedOutOffers.reads)
    }

    @Test
    fun launchWithAnAccountConfiguresAtOnce() = runTest {
        sdk.setStatus(Fixtures.activePremium, userId = "user-1")
        val provider = makeProvider(signedInUserId = "user-1")
        assertEquals(listOf("configure(user-1)"), sdk.calls)

        val status = provider.premiumStatus()

        assertEquals(Fixtures.activePremium, status)
        assertEquals(listOf("configure(user-1)", "premiumStatus"), sdk.calls)
    }

    // Sign-out that keeps the link

    @Test
    fun pauseKeepsEverythingAwayFromTheSDK() = runTest {
        val provider = makeProvider(signedInUserId = "user-1")
        backgroundScope.launch { provider.premiumStatusUpdates().collect {} }
        runCurrent()
        assertEquals(1, sdk.subscriberCount)

        provider.pause()
        runCurrent()
        assertEquals("The SDK's status updates end at sign-out", 0, sdk.subscriberCount)
        val callsAtSignOut = sdk.calls

        provider.currentOffer()
        expectNoAccountCalls(provider)
        sdk.refreshCurrentCustomer()
        runCurrent()

        assertEquals(callsAtSignOut, sdk.calls)
        assertEquals(1, signedOutOffers.reads)
        assertEquals("The SDK stays on the account until the next sign-in", "user-1", sdk.currentUserId)

        // Android: an unlink while paused closes the SDK (iOS left it alone); neither makes an anonymous customer.
        provider.unlink()
        runCurrent()
        assertEquals(callsAtSignOut + "close", sdk.calls)
        assertNull(sdk.currentUserId)
    }

    @Test
    fun nextSignInSwitchesWithoutAnAnonymousID() = runTest {
        val provider = makeProvider(signedInUserId = "user-1")
        provider.pause()

        provider.logIn("user-2")
        provider.premiumStatus()

        assertEquals(listOf("configure(user-1)", "logIn(user-2)", "premiumStatus"), sdk.calls)
        assertEquals("user-2", sdk.currentUserId)
    }

    @Test
    fun failedSwitchKeepsThePause() = runTest {
        val provider = makeProvider(signedInUserId = "user-1")
        provider.pause()
        sdk.failLogIns(PurchaseError.Network)

        assertEquals(PurchaseError.Network, failureOf { provider.logIn("user-2") })

        // The SDK is still on user-1: nothing may reach it for user-2.
        expectNoAccountCalls(provider)
        provider.currentOffer()
        assertEquals(1, signedOutOffers.reads)

        sdk.failLogIns(null)
        provider.logIn("user-2")
        provider.premiumStatus()
        assertEquals(listOf("logIn(user-2)", "premiumStatus"), sdk.calls.takeLast(2))
    }

    @Test
    fun logInThatEndsAfterASignOutStaysPaused() = runTest {
        val provider = makeProvider(signedInUserId = "user-1")
        provider.pause()
        sdk.holdLogIns()
        val switching = async { provider.logIn("user-2") }
        runCurrent()
        assertTrue(sdk.isHoldingLogIn)

        provider.pause()
        sdk.releaseLogIns()
        switching.await()

        expectNoAccountCalls(provider)
        assertEquals(listOf("configure(user-1)", "logIn(user-2)"), sdk.calls)
    }

    // Unlinking (account deletion, an ended session)

    @Test
    fun logOutUnlinksOnceAndNeverReadsTheAccountAgain() = runTest {
        val provider = makeProvider(signedInUserId = "user-1")

        provider.unlink()
        provider.unlink()
        expectNoAccountCalls(provider)
        provider.currentOffer()

        assertEquals(listOf("configure(user-1)", "close"), sdk.calls)
        assertNull("The closed SDK is on no account", sdk.currentUserId)
        assertEquals(1, signedOutOffers.reads)
    }

    @Test
    fun accountUnlinkedWhileItsLogInRunsIsUnlinkedWhenItEnds() = runTest {
        val provider = makeProvider(signedInUserId = "user-1")
        provider.pause()
        sdk.holdLogIns()
        val switching = async { failureOf { provider.logIn("user-2") } }
        runCurrent()
        assertTrue(sdk.isHoldingLogIn)

        // user-2 deletes the account before the switch ends. Android closes the SDK at once, whichever account it
        // is on (iOS unlinked it once the switch ended), and the closed SDK fails the switch.
        provider.unlink()
        assertEquals(listOf("configure(user-1)", "logIn(user-2)", "close"), sdk.calls)
        sdk.releaseLogIns()

        assertEquals(PurchaseError.Unavailable, switching.await())
        assertEquals(listOf("configure(user-1)", "logIn(user-2)", "close"), sdk.calls)
        assertNull("The deleted account is never read again", sdk.currentUserId)
        expectNoAccountCalls(provider)
    }

    // Android only: the SDK is closed, not logged out

    /** Android only: the SDK answered the switch, and the account was unlinked before the provider's `logIn` ended. */
    @Test
    fun accountUnlinkedAfterTheSDKSwitchedIsNotLinked() = runTest {
        val provider = makeProvider(signedInUserId = "user-1")
        provider.pause()
        sdk.holdLogIns()
        val switching = async { failureOf { provider.logIn("user-2") } }
        runCurrent()

        // The SDK switches to user-2 and answers; user-2 deletes the account before the provider's `logIn` resumes.
        sdk.releaseLogIns()
        provider.unlink()

        assertEquals(PurchaseError.Unavailable, switching.await())
        assertEquals("No other SDK call", listOf("configure(user-1)", "logIn(user-2)", "close"), sdk.calls)
        assertNull("The deleted account is never read again", sdk.currentUserId)
        expectNoAccountCalls(provider)
    }

    /** Android only: an unlink closes the SDK, so the next sign-in configures it again with its own id. */
    @Test
    fun nextSignInAfterAnUnlinkConfiguresAgain() = runTest {
        val provider = makeProvider(signedInUserId = "user-1")
        provider.unlink()

        provider.logIn("user-2")
        provider.premiumStatus()

        assertEquals(
            listOf("configure(user-1)", "close", "configure(user-2)", "logIn(user-2)", "premiumStatus"),
            sdk.calls,
        )
        assertEquals("user-2", sdk.currentUserId)
        assertEquals(0, sdk.callsBeforeConfigure)
    }

    /** Android only: without a signed-out source of the app's own, there is no offer while nobody is signed in. */
    @Test
    fun signedOutOfferIsUnavailableByDefault() = runTest {
        val provider = StorePurchaseProvider(sdk, signedInUserId = null)

        assertEquals(PurchaseError.Unavailable, failureOf { provider.currentOffer() })
        assertTrue(sdk.calls.isEmpty())
    }
}

/** The [PurchaseError] [block] fails with; null when it returns. */
private suspend fun failureOf(block: suspend () -> Unit): PurchaseError? = try {
    block()
    null
} catch (failure: PurchaseException) {
    failure.error
}
