package app.telemote.approot

import app.telemote.analytics.UsageEvent
import app.telemote.core.Bytes
import app.telemote.core.DeviceCredentials
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.SessionManager
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.core.testing.ConnectStep
import app.telemote.core.testing.FakeFactory
import app.telemote.core.testing.FakeKillSwitches
import app.telemote.core.testing.FakePairing
import app.telemote.core.testing.FakeTVController
import app.telemote.features.pairing.PairingFailure
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pairing on screen: one controller for every attempt, and its usage events. */
class PairingAttemptTest {
    private val tv = TVDevice(tvProtocol = TVProtocol.LgWebOs, name = "Bedroom", host = "192.168.1.30")
    private val events = mutableListOf<UsageEvent>()
    private val credentials = InMemoryCredentialStore()

    @Test
    fun everyAttemptUsesTheSameController() = runTest {
        val controller = FakeTVController(tv, steps = listOf(ConnectStep.Fail(TVError.PairingRejected)))
        val attempt = attempt(controller)
        assertNull(attempt.controller())

        runCatching { attempt.connection.connect(FakePairing()) }
        val first = attempt.controller()
        attempt.connection.connect(FakePairing())

        assertSame(controller, first)
        assertSame(first, attempt.controller())
        assertEquals(2, controller.pairingFlags.size)
    }

    @Test
    fun recordsTheOutcomeOfEachAttempt() = runTest {
        val time = TestTimeSource()
        val controller = FakeTVController(
            tv,
            steps = listOf(
                ConnectStep.Fail(TVError.PairingRejected),
                ConnectStep.Pair { _, _ -> time += 12.seconds },
            ),
        )
        val attempt = attempt(controller, time)

        runCatching { attempt.connection.connect(FakePairing()) }
        attempt.connection.connect(FakePairing())

        assertEquals(
            listOf(
                UsageEvent.PairingFailed(TVProtocol.LgWebOs, PairingFailure.from(TVError.PairingRejected)?.reason ?: error("no reason")),
                UsageEvent.PairingSucceeded(TVProtocol.LgWebOs, 12.seconds),
            ),
            events,
        )
    }

    @Test
    fun aCancelledAttemptRecordsNothing() = runTest {
        val attempt = attempt(FakeTVController(tv, steps = listOf(ConnectStep.Fail(TVError.Cancelled))))

        runCatching { attempt.connection.connect(FakePairing()) }

        assertTrue(events.isEmpty())
    }

    @Test
    fun theTroubleshootingCheckConnectsWithoutPairingUi() = runTest {
        val controller = FakeTVController(tv)
        val attempt = attempt(controller)

        attempt.connectWithoutPairing()

        assertEquals(listOf(false), controller.pairingFlags)
        assertSame(controller, attempt.controller())
    }

    @Test
    fun forgettingTheCertificateKeepsTheTvsOtherSecrets() = runTest {
        val pin = Bytes.of(ByteArray(32) { 7 })
        credentials.setCredentials(DeviceCredentials(clientKey = "key", pinnedCertificateSha256 = pin), tv.id)
        val attempt = attempt(FakeTVController(tv))

        attempt.connection.forgetCredentials()

        assertEquals(DeviceCredentials(clientKey = "key"), credentials.credentials(tv.id))
    }

    @Test
    fun aPinThatWasTheOnlySecretLeavesNothing() = runTest {
        credentials.setCredentials(DeviceCredentials(pinnedCertificateSha256 = Bytes.of(ByteArray(32))), tv.id)

        credentials.forgetCertificatePin(tv.id)

        assertNull(credentials.credentials(tv.id))
    }

    private fun TestScope.attempt(controller: FakeTVController, time: TestTimeSource = TestTimeSource()): PairingAttempt {
        val factory = FakeFactory().also { it.register(controller) }
        val sessions = SessionManager(factory, FakeKillSwitches(), backgroundScope)
        return PairingAttempt(tv, sessions, credentials, record = events::add, timeSource = time)
    }
}
