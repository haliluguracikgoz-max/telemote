package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import app.telemote.core.ConnectionState
import app.telemote.core.TVError
import app.telemote.transport.PeerCertificate
import app.telemote.transport.ServerTrust
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeStreamConnection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * A paired TV stays paired until the user removes it (issue #21). Only a TLS alert from the TV, which
 * rejects this remote's certificate, means "pairing required", then the re-pair flow. A TV that is
 * slow, restarting or drops the connection is `Unreachable` or `TimedOut`, which the session manager
 * retries, and nothing stored is deleted (§9).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ControllerReconnectTest {
    /** Another TV's certificate, for a control port that does not show the pairing port's. */
    private fun otherCertificate(): PeerCertificate {
        val der = AndroidTvFixtures.vector("tronikos_profile_client__dnqualifier_tv").serverCertificate
        return PeerCertificate(der = der, sha256 = Bytes.wrap(ByteArray(32) { 0xC3.toByte() }))
    }

    /** The TV's stored credentials and this install's client certificate are untouched. */
    private suspend fun assertNothingDeleted(harness: ControllerHarness) {
        assertEquals(ControllerHarness.PAIRED, harness.storedCredentials())
        assertTrue(harness.identities.deletedLabels.isEmpty())
    }

    /** Nothing is left that could try again: no reader, no silence watch and no open connection. */
    private fun assertNothingRunning(harness: ControllerHarness) {
        assertNull(harness.controller.readerJob)
        assertFalse(harness.controller.isWatchingSilence)
        assertTrue(harness.tv.controlConnections.all { it.closed })
    }

    @ParameterizedTest
    @EnumSource(names = ["AlertInHandshake", "AlertAfterHandshake"])
    fun aTlsAlertMeansPairingIsNeeded(refusal: ControlRefusal) = runTest {
        assertTrue(refusal.isAlert)
        val harness = ControllerHarness(this, FakeAndroidTv.Script(refusal = refusal), ControllerHarness.PAIRED)
        assertTvError(TVError.PairingRequired) { harness.controller.connect(null) }
        assertEquals(ConnectionState.Failed(TVError.PairingRequired), harness.connection)
        assertEquals(listOf(6_466), harness.tv.ports)
        assertNothingRunning(harness)
        // The secrets stay until a new pairing succeeds.
        assertNothingDeleted(harness)
        // The re-pair flow: refused again, then a new code, and the pin is taken anew.
        harness.controller.connect(ScriptedPairing(listOf("FCA1B2")))
        assertEquals(ConnectionState.Connected, harness.connection)
        assertEquals(listOf(6_466, 6_466, 6_467, 6_466), harness.tv.ports)
        assertEquals(ServerTrust.TrustOnFirstUse(pinnedSha256 = null), harness.tv.requests.last().tls)
        assertEquals(harness.tv.certificate.sha256, harness.storedCredentials()?.pinnedCertificateSha256)
    }

    @ParameterizedTest
    @EnumSource(names = ["AlertInHandshake", "AlertAfterHandshake"], mode = EnumSource.Mode.EXCLUDE)
    fun aDroppedConnectionIsNotLostPairing(refusal: ControlRefusal) = runTest {
        assertFalse(refusal.isAlert)
        val harness = ControllerHarness(this, FakeAndroidTv.Script(refusal = refusal), ControllerHarness.PAIRED)
        assertTvError(TVError.Unreachable) { harness.controller.connect(null) }
        // Tried once more, then left to the session manager, which retries `Unreachable`.
        assertEquals(ConnectionState.Failed(TVError.Unreachable), harness.connection)
        assertEquals(listOf(6_466, 6_466), harness.tv.ports)
        assertNothingRunning(harness)
        assertNothingDeleted(harness)
        // Not even with a pairing screen at hand: the TV never said that it forgot this remote.
        val pairing = ScriptedPairing(listOf("FCA1B2"))
        assertTvError(TVError.Unreachable) { harness.controller.connect(pairing) }
        assertTrue(pairing.prompts.isEmpty())
        assertEquals(List(4) { 6_466 }, harness.tv.ports)
        assertNothingDeleted(harness)
    }

    @Test
    fun aSlowTvTimesOutAndStaysPaired() = runTest {
        val script = FakeAndroidTv.Script(knowsClient = true, staysQuiet = true)
        val harness = ControllerHarness(this, script, ControllerHarness.PAIRED)
        val pairing = ScriptedPairing(listOf("FCA1B2"))
        // No `remote_start` within the ready timeout.
        assertTvError(TVError.TimedOut) { harness.controller.connect(pairing) }
        assertEquals(AndroidTvRemoteController.READY_TIMEOUT.inWholeMilliseconds, testScheduler.currentTime)
        assertEquals(ConnectionState.Failed(TVError.TimedOut), harness.connection)
        assertEquals(listOf(6_466), harness.tv.ports)
        assertTrue(pairing.prompts.isEmpty())
        assertNothingRunning(harness)
        assertNothingDeleted(harness)
    }

    @Test
    fun oneSilentCloseIsRetried() = runTest {
        val script = FakeAndroidTv.Script(knowsClient = true, silentControlCloses = 1)
        val harness = ControllerHarness(this, script, ControllerHarness.PAIRED)
        harness.controller.connect(null)
        assertEquals(ConnectionState.Connected, harness.connection)
        assertEquals(listOf(6_466, 6_466), harness.tv.ports)
    }

    @Test
    fun disconnectingDuringTheHandshakeCancels() = runTest {
        val script = FakeAndroidTv.Script(knowsClient = true, holdsControlConnect = true)
        val harness = ControllerHarness(this, script, ControllerHarness.PAIRED)
        // The caller's failure is its result: a failed child would end the test's scope.
        val connecting = async { runCatching { harness.controller.connect(null) } }
        runCurrent()
        assertEquals(1, harness.tv.requests.size)
        harness.controller.disconnect()
        // Not taken for a dropped connection: no second try, and no pairing lost.
        assertEquals(TVError.Cancelled, connecting.await().exceptionOrNull())
        assertEquals(ConnectionState.Disconnected, harness.connection)
        assertEquals(listOf(6_466), harness.tv.ports)
        assertNothingDeleted(harness)
    }

    /**
     * The app went to the background and came straight back: the connect that `disconnect()` ended is
     * still finishing when the next one arrives. The next one waits for it, then starts anew, instead
     * of reporting the old cancellation.
     */
    @Test
    fun aConnectRightAfterDisconnectStartsAnew() = runTest {
        val harness = ControllerHarness(this)
        val first = async { runCatching { harness.controller.connect(ManualPairing()) } }
        runCurrent()
        assertEquals(1, harness.tv.pairingConnections.size)
        harness.controller.disconnect()
        harness.controller.connect(ScriptedPairing(listOf("FCA1B2")))
        assertEquals(ConnectionState.Connected, harness.connection)
        assertEquals(TVError.Cancelled, first.await().exceptionOrNull())
        assertEquals(2, harness.tv.pairingConnections.size)
        assertTrue(harness.tv.pairingConnections.first().closed)
    }

    /** A reader for a connection that `disconnect()` already ended never starts. */
    @Test
    fun noReaderStartsForAnEndedConnection() = runTest {
        val harness = ControllerHarness(this)
        val ended = FakeStreamConnection(peerCertificate = harness.tv.certificate)
        harness.controller.startReading(ended, generation = 1)
        assertNull(harness.controller.readerJob)
    }

    @Test
    fun aRemoteForgottenWhileConnectedNeedsPairing() = runTest {
        val harness = ControllerHarness(this, FakeAndroidTv.Script(knowsClient = true), ControllerHarness.PAIRED)
        harness.controller.connect(null)
        harness.tv.forgetClient()
        harness.control().fail(TransportError.TlsHandshakeFailed)
        runCurrent()
        assertEquals(ConnectionState.Disconnected, harness.connection)
        // The session manager reconnects; the TV refuses, so the user is asked to pair again.
        assertTvError(TVError.PairingRequired) { harness.controller.connect(null) }
        assertEquals(ConnectionState.Failed(TVError.PairingRequired), harness.connection)
        assertEquals(listOf(6_466, 6_466), harness.tv.ports)
        assertNothingDeleted(harness)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun theControlPortsOwnCertificateIsPinned(differentFromPairing: Boolean) = runTest {
        val script = FakeAndroidTv.Script(controlCertificate = if (differentFromPairing) otherCertificate() else null)
        val harness = ControllerHarness(this, script)
        harness.controller.connect(ScriptedPairing(listOf("FCA1B2")))
        val pin = (script.controlCertificate ?: harness.tv.certificate).sha256
        assertEquals(pin, harness.storedCredentials()?.pinnedCertificateSha256)
        // The next connection requires that pin.
        harness.controller.disconnect()
        harness.controller.connect(null)
        assertEquals(ConnectionState.Connected, harness.connection)
        assertEquals(ServerTrust.TrustOnFirstUse(pinnedSha256 = pin), harness.tv.requests.last().tls)
    }

    @Test
    fun aNewCertificateNeedsTheUserBeforePairingAgain() = runTest {
        // A factory reset: a new certificate, and the TV no longer knows this remote.
        val script = FakeAndroidTv.Script(controlCertificate = otherCertificate())
        val harness = ControllerHarness(this, script, ControllerHarness.PAIRED)
        val pairing = ScriptedPairing(listOf("FCA1B2"))
        assertTvError(TVError.CertificateChanged) { harness.controller.connect(pairing) }
        assertEquals(ConnectionState.Failed(TVError.CertificateChanged), harness.connection)
        // Never a silent re-pair past a changed certificate: the old pin stays until the user decides.
        assertEquals(listOf(6_466), harness.tv.ports)
        assertTrue(pairing.prompts.isEmpty())
        assertEquals(ControllerHarness.PAIRED, harness.storedCredentials())
        // The user chose to pair again, so the app forgot the TV's credentials.
        harness.store.setCredentials(null, harness.device.id)
        harness.controller.connect(pairing)
        assertEquals(ConnectionState.Connected, harness.connection)
        assertEquals(script.controlCertificate?.sha256, harness.storedCredentials()?.pinnedCertificateSha256)
    }
}
