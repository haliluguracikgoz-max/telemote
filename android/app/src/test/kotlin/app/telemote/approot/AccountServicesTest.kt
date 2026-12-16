@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.approot

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.telemote.backend.BackendClient
import app.telemote.backend.BackendConfiguration
import app.telemote.backend.BackendUser
import app.telemote.backend.InMemoryTokenStore
import app.telemote.backend.ServerTimeObservation
import app.telemote.backend.StoredSession
import app.telemote.entitlements.AccessClock
import app.telemote.entitlements.AccessState
import app.telemote.entitlements.ClockReading
import app.telemote.entitlements.FreeWindow
import app.telemote.entitlements.ServerTimeSample
import app.telemote.entitlements.UnavailablePurchases
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.toJavaDuration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The store and the account's access, made from the session stored at launch (ADR 0002, decision 4). */
@RunWith(RobolectricTestRunner::class)
class AccountServicesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val now: Instant = Instant.now()
    private val clock = FixedAccessClock(ClockReading(wallTime = now, uptime = 5.hours))

    @Test
    fun aBuildWithoutTheKeyHasNoStore() {
        for (key in listOf(null, "", "  ", "sk_secret", "test_key")) {
            val purchases = PurchaseServices.make(context, key, allowsTestStore = false, appUserId = "user-1") { null }
            assertTrue("$key", purchases is UnavailablePurchases)
        }
    }

    @Test
    fun theStoredSessionStartsTheAccountsFreeWindowOffline() = runTest {
        val endsAt = now.plus(23.hours.toJavaDuration())
        val environment = environment(storedUser(trialEndsAt = endsAt))

        val account = environment.account()
        runCurrent()

        val status = account.access.status.value
        assertEquals("user-1", status.userId)
        assertEquals(FreeWindow(startsAt = now.minus(1.hours.toJavaDuration()), endsAt = endsAt), status.freeWindow)
        assertEquals(AccessState.InFreeWindow(endsAt), status.state)
        assertTrue(account.purchases is UnavailablePurchases)
    }

    @Test
    fun aSignedOutLaunchHasAnAccessServiceWithoutAnAccount() = runTest {
        val account = environment(user = null).account()
        runCurrent()

        assertNull(account.access.status.value.userId)
    }

    @Test
    fun theServicesAreMadeOnce() = runTest {
        val environment = environment(user = null)
        assertSame(environment.account(), environment.account())
    }

    @Test
    fun usageEventsTakeTheServerClockOnceItIsKnown() = runTest {
        val environment = environment(storedUser(trialEndsAt = now.plus(1.hours.toJavaDuration())))
        // Before: the device clock.
        val before = ServerTime(Clock.fixed(now, ZoneOffset.UTC))
        assertEquals(now, before.now())

        val account = environment.account()
        runCurrent()
        // The stored observation says the server runs ten minutes ahead of this device.
        assertEquals(now.plus(10.minutes.toJavaDuration()), account.access.serverNow())
        assertEquals(account.access.serverNow(), environment.serverTime.now())
    }

    @Test
    fun theBackendsValuesMapToTheAccessServices() {
        val user = BackendUser(id = "user-1", email = "a@example.com", firstLoginAt = now, trialEndsAt = now.plusSeconds(60))
        assertEquals(FreeWindow(startsAt = now, endsAt = now.plusSeconds(60)), user.freeWindow)
        // No free window before the backend sends its end.
        assertNull(user.copy(trialEndsAt = null).freeWindow)
        assertEquals(
            ServerTimeSample(serverTime = now, receivedAt = now.minusSeconds(3)),
            ServerTimeObservation(serverTime = now, receivedAt = now.minusSeconds(3)).sample,
        )
    }

    private fun storedUser(trialEndsAt: Instant): BackendUser = BackendUser(
        id = "user-1",
        email = "a@example.com",
        firstLoginAt = now.minus(1.hours.toJavaDuration()),
        trialEndsAt = trialEndsAt,
    )

    /** The services over a backend that has [user]'s session stored and never reaches the network. */
    private fun TestScope.environment(user: BackendUser?): AppEnvironment {
        val session = user?.let {
            StoredSession(
                accessToken = "access",
                refreshToken = "refresh",
                accessTokenExpiresAt = now.plusSeconds(600),
                refreshTokenExpiresAt = now.plusSeconds(86_400),
                user = it,
                serverTime = ServerTimeObservation(serverTime = now.plus(10.minutes.toJavaDuration()), receivedAt = now),
            )
        }
        val backend = BackendClient(
            BackendConfiguration(baseUrl = "", appVersion = "0.1.0", build = "1"),
            InMemoryTokenStore(session),
        )
        return testEnvironment(
            context,
            backend = backend,
            accessClock = clock,
            scope = backgroundScope,
            io = StandardTestDispatcher(testScheduler),
        )
    }

    /** The device's clocks, stopped at [reading]: the evaluations see the same time on every call. */
    class FixedAccessClock(private val reading: ClockReading) : AccessClock {
        override fun reading(): ClockReading = reading

        override suspend fun sleep(duration: Duration) {
            delay(duration)
        }
    }
}
