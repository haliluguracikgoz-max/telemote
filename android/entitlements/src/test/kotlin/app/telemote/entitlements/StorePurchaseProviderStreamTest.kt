@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.entitlements

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Port of the iOS suite `StorePurchaseProviderStreamTests`: the status updates follow only a signed-in account. */
class StorePurchaseProviderStreamTest {
    private val sdk = FakeStoreSDK()

    /** Every status the provider sent, in order (iOS `StatusRecorder`). */
    private val statuses = mutableListOf<PremiumStatus>()

    private fun makeProvider(signedInUserId: String? = null): StorePurchaseProvider =
        StorePurchaseProvider(sdk, signedInUserId, signedOutOffer = { Fixtures.annualOffer })

    /** Records every status [provider] sends into [statuses], until the returned job is cancelled. */
    private fun TestScope.listen(provider: StorePurchaseProvider): Job =
        backgroundScope.launch { provider.premiumStatusUpdates().collect { statuses += it } }

    @Test
    fun statusesFollowOnlyTheSignedInAccount() = runTest {
        sdk.setStatus(Fixtures.activePremium, userId = "user-1")
        val provider = makeProvider()
        listen(provider)
        runCurrent()

        provider.logIn("user-1")
        runCurrent()
        assertEquals(Fixtures.activePremium, statuses.lastOrNull())

        val countAtSignOut = statuses.size
        provider.pause()
        // A refresh before the provider stopped following the SDK: not even this one gets through.
        sdk.refreshCurrentCustomer()
        runCurrent()
        assertEquals(0, sdk.subscriberCount)
        sdk.refreshCurrentCustomer()
        runCurrent()
        assertEquals("user-1's statuses after its sign-out", countAtSignOut, statuses.size)

        provider.logIn("user-2")
        runCurrent()
        assertEquals(PremiumStatus.inactive(checkedAt = TestTime.signIn), statuses.lastOrNull())
        assertEquals(1, sdk.subscriberCount)
    }

    @Test
    fun streamEndsWithItsListener() = runTest {
        val provider = makeProvider(signedInUserId = "user-1")
        val listening = listen(provider)
        runCurrent()
        assertEquals(1, sdk.subscriberCount)

        listening.cancel()
        runCurrent()

        assertEquals(0, sdk.subscriberCount)
    }
}
