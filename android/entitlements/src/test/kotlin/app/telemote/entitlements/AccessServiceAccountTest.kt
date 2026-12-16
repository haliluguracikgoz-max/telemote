@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.entitlements

import kotlin.time.Duration.Companion.days
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of the iOS suite `AccessServiceAccountTests`: store accounts across sign-ins on one phone (decision 4). */
class AccessServiceAccountTest : AccessServiceTesting {
    override val purchases = FakePurchaseProvider()
    override val clock = ManualAccessClock()

    /** The statuses the paywall hands to the access service (iOS `StatusRecorder`). */
    private val statuses = mutableListOf<PremiumStatus>()

    /**
     * The store calls that link, pause or unlink a store account, in order. RevenueCat makes up an anonymous
     * customer only when it is configured without a user id or on its `logOut()`, and `StorePurchaseProvider`
     * does neither (`unlink` closes the SDK).
     */
    private val accountCalls: List<String>
        get() = purchases.calls.filter { it.startsWith("logIn") || it == "unlink" || it == "pause" }

    /** The paywall of [service], wired as the app wires it. */
    private fun makePaywall(service: AccessService): PaywallModel = PaywallModel(
        purchases = purchases,
        onEntitlementChange = { status ->
            statuses += status
            service.apply(status)
        },
        linkPurchases = { service.linkPurchases() },
    )

    /** The failure [AccessService.linkPurchases] throws; null when it links. */
    private suspend fun linkFailure(service: AccessService): PurchaseError? = try {
        service.linkPurchases()
        null
    } catch (failure: PurchaseException) {
        failure.error
    }

    // Fresh installation

    @Test
    fun freshInstallationSignInLinksOnceAndNeverUnlinks() = runTest {
        val service = makeService()
        service.start()
        runCurrent()
        assertEquals(1, purchases.subscriberCount)
        assertTrue("Nothing may reach the store before the first sign-in", purchases.calls.isEmpty())

        service.signIn(userId = "user-1", freeWindow = Fixtures.standardWindow, serverTime = signInSample)
        service.refresh()
        try {
            service.linkPurchases()
        } catch (ignored: PurchaseException) {
            // As on iOS (`try?`): only the store calls count here.
        }

        assertEquals(listOf("logIn(user-1)"), accountCalls)
        assertEquals("user-1", purchases.loggedInUserId)
    }

    // Sign-out and the next account

    @Test
    fun signOutKeepsTheStoreOnItsAccountUntilTheNextSignIn() = runTest {
        val service = signedInService()

        service.signOut(keepsStoreLinked = true)

        val signedOut = service.status.value
        assertNull(signedOut.userId)
        assertNull(signedOut.premium)
        assertEquals(AccessState.Unknown, signedOut.state)
        assertEquals("user-1", purchases.loggedInUserId)

        service.signIn(userId = "user-2", freeWindow = Fixtures.standardWindow, serverTime = signInSample)

        assertEquals(listOf("logIn(user-1)", "pause", "logIn(user-2)"), accountCalls)
        assertEquals("user-2", purchases.loggedInUserId)
    }

    @Test
    fun nextAccountNeverGetsThePreviousAccountsEntitlement() = runTest {
        val service = signedInService()
        service.receive(Fixtures.activePremium)
        assertEquals(AccessState.Subscribed, service.status.value.state)

        service.signOut(keepsStoreLinked = true)
        // The next account's link fails (offline): the store stays on user-1, which is subscribed.
        purchases.logIn = Answer.Fails(PurchaseError.Network)
        service.signIn(userId = "user-2", freeWindow = Fixtures.standardWindow, serverTime = signInSample)

        service.receive(Fixtures.activePremium)
        service.refresh()

        assertNull(service.status.value.premium)
        assertEquals(AccessState.InFreeWindow(TestTime.after(1.days)), service.status.value.state)
        assertFalse(purchases.calls.contains("premiumStatus"))
        assertEquals(PurchaseError.Network, linkFailure(service))
        // iOS also expects `showManageSubscriptions()` to fail the same way without reaching the store.
        // Android has no such call: Google Play's subscription page is a link.
    }

    @Test
    fun paywallRestoresOnlyOnceTheStoreIsOnTheAccount() = runTest {
        val service = signedInService()
        service.signOut(keepsStoreLinked = true)
        purchases.logIn = Answer.Fails(PurchaseError.Network)
        service.signIn(userId = "user-2", freeWindow = Fixtures.standardWindow, serverTime = signInSample)
        val paywall = makePaywall(service)

        paywall.restore()

        assertEquals(
            PaywallModel.Phase.Failed(PaywallModel.Failure.Restore(PurchaseError.Network)),
            paywall.state.value.phase,
        )
        assertFalse("A restore on user-1's store account", purchases.calls.contains("restore"))
        assertTrue(statuses.isEmpty())

        purchases.logIn = Answer.Ok(PremiumStatus.inactive(checkedAt = TestTime.signIn))
        paywall.restore()

        assertEquals(
            listOf("logIn(user-1)", "pause", "logIn(user-2)", "logIn(user-2)", "logIn(user-2)"),
            accountCalls,
        )
        assertEquals("restore", purchases.calls.lastOrNull())
        assertEquals(PaywallModel.Phase.Succeeded(PaywallModel.Success.Restored), paywall.state.value.phase)
        assertEquals(AccessState.Subscribed, service.status.value.state)
    }

    @Test
    fun statusesFollowOnceTheNextAccountIsLinked() = runTest {
        val service = signedInService()
        service.signOut(keepsStoreLinked = true)
        purchases.logIn = Answer.Fails(PurchaseError.Network)
        service.signIn(userId = "user-2", freeWindow = Fixtures.standardWindow, serverTime = signInSample)

        purchases.logIn = Answer.Ok(PremiumStatus.inactive(checkedAt = TestTime.signIn))
        service.refresh()
        service.receive(Fixtures.activePremium)

        assertEquals("user-2", purchases.loggedInUserId)
        assertEquals(AccessState.Subscribed, service.status.value.state)
    }

    // Launch and account deletion

    @Test
    fun launchStoreStatusCountsWhileTheLinkIsOffline() = runTest {
        // At launch the store is configured with the signed-in account, so its statuses are that account's.
        purchases.logIn = Answer.Fails(PurchaseError.Network)
        val service = makeService(signedInUserId = "user-1")
        service.start()
        runCurrent()
        assertTrue(purchases.calls.contains("logIn(user-1)"))
        service.refresh()

        service.receive(Fixtures.activePremium)

        assertEquals(AccessState.Subscribed, service.status.value.state)
    }

    @Test
    fun accountDeletionUnlinksTheStore() = runTest {
        val service = signedInService()

        service.signOut()

        assertEquals(listOf("logIn(user-1)", "unlink"), accountCalls)
        assertNull(purchases.loggedInUserId)

        service.signIn(userId = "user-2", freeWindow = Fixtures.standardWindow, serverTime = signInSample)
        assertEquals("user-2", purchases.loggedInUserId)
    }
}
