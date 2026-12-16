package app.telemote.features.remote

import app.telemote.core.CodeFormat
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.PairingPrompt
import app.telemote.core.RemoteKey
import app.telemote.core.SessionState
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.core.needsPairing
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * #21: a paired TV stays paired. Pair Again appears only when the TV explicitly refused this phone's
 * pairing; while the TV shows its own prompt, the remote asks the user to answer it there.
 */
class RemotePairingTest {
    private companion object {
        /** Every error a TV can report. */
        val everyError: List<TVError> = listOf(
            TVError.Unreachable, TVError.ConnectionRefused, TVError.TimedOut, TVError.PairingRequired,
            TVError.PairingRejected, TVError.PairingTimedOut, TVError.InvalidPairingCode, TVError.Unauthorized,
            TVError.Unsupported, TVError.LimitedMode, TVError.CertificateChanged, TVError.UntrustedHost,
            TVError.ProtocolViolation("Bad frame"), TVError.DisabledRemotely, TVError.Cancelled,
        )

        /**
         * The errors that mean the TV refused this phone's stored pairing, or there is none: core's
         * `TVError.needsPairing`, which `SessionState.needsPairing` reports (checked below).
         */
        val lostPairing: Set<TVError> = setOf(TVError.Unauthorized, TVError.PairingRequired, TVError.PairingRejected)

        /** Pairing errors that are not an explicit refusal of the stored pairing. */
        val otherPairingErrors: List<TVError> = listOf(
            TVError.PairingRequired, TVError.PairingRejected, TVError.PairingTimedOut, TVError.InvalidPairingCode,
        ).filter { it !in lostPairing }
    }

    private val sink = RecordingSink()

    private fun tv(tvProtocol: TVProtocol): TVDevice = Fixtures.device.copy(tvProtocol = tvProtocol)

    @Test
    fun pairAgainIsOfferedOnlyWhenThePairingIsLost() = runTest {
        for (error in everyError) {
            val isLost = error in lostPairing
            val failed = makeModel(sink, connection = ConnectionState.Failed(error))
            assertEquals("$error", isLost, failed.screen.chip.action == ConnectionChip.Action.PairAgain)
            assertEquals("$error", isLost, failed.screen.panel?.action == ConnectionChip.Action.PairAgain)
            assertEquals("$error", isLost, failed.screen.panel == RemotePanel.PairingLost)

            val failing = RecordingSink().also { it.fail(tap(RemoteKey.Home), error) }
            val connected = makeModel(failing)
            connected.activate(RemoteKey.Home)
            settle()
            assertEquals("$error", isLost, connected.screen.toast?.action == RemoteIssueAction.PairAgain)
        }
    }

    /** The remote offers Pair Again for exactly the errors core stops the session on (#21). */
    @Test
    fun pairAgainFollowsTheSessionsNeedsPairing() {
        for (error in everyError) {
            val session = SessionState(device = Fixtures.device, controller = ControllerState(connection = ConnectionState.Failed(error)))
            assertEquals("$error", error in lostPairing, error.needsPairing)
            assertEquals("$error", RemoteIssue.of(error) == RemoteIssue.PairingLost, session.needsPairing)
        }
    }

    @Test
    fun otherPairingErrorsKeepThePairingAndOfferToReconnect() = runTest {
        assertTrue(otherPairingErrors.isNotEmpty())
        for (error in otherPairingErrors) {
            val model = makeModel(sink, connection = ConnectionState.Failed(error))
            assertNotEquals("$error", RemoteIssueAction.PairAgain, RemoteIssue.of(error)?.action)
            assertEquals("$error", ConnectionChip.Action.Reconnect, model.screen.panel?.action)
            assertEquals("$error", true, model.screen.panel?.offersHelp)
            assertEquals("$error", ConnectionChip.Action.Reconnect, model.screen.chip.action)
        }
    }

    /**
     * The session stops when no one answers the TV's prompt and does not ask again by itself: the panel
     * says so and names the button to choose on the TV after Try Again.
     */
    @Test
    fun anUnansweredPromptNamesTheButtonToChooseAfterTryAgain() = runTest {
        val samsung = makeModel(sink, connection = ConnectionState.Failed(TVError.PairingTimedOut), device = tv(TVProtocol.SamsungTizen))
        assertEquals(RemotePanel.UnansweredPrompt(TVPromptButton.Allow), samsung.screen.panel)
        assertEquals(ConnectionChip.Action.Reconnect, samsung.screen.panel?.action)
        assertEquals(true, samsung.screen.panel?.offersHelp)
        assertEquals(ConnectionChip.Status.Failed, samsung.screen.chip.status)
        assertEquals(ConnectionChip.Action.Reconnect, samsung.screen.chip.action)

        val lg = makeModel(sink, connection = ConnectionState.Failed(TVError.PairingTimedOut), device = tv(TVProtocol.LgWebOs))
        assertEquals(RemotePanel.UnansweredPrompt(TVPromptButton.Accept), lg.screen.panel)
    }

    @Test
    fun aTryAgainThatGoesUnansweredSaysSoInTheToast() = runTest {
        sink.fail(RecordingSink.Call.Reconnect, TVError.PairingTimedOut)
        val model = makeModel(sink, connection = ConnectionState.Failed(TVError.PairingTimedOut))
        model.performPanelAction()
        settle()
        assertEquals(listOf(RecordingSink.Call.Reconnect), sink.calls)
        assertEquals(RemoteIssue.UnansweredPrompt, model.screen.toast?.issue)
        assertEquals(RemoteIssueAction.Troubleshoot, model.screen.toast?.action)
    }

    @Test
    fun aLostPairingAlsoOffersHelp() = runTest {
        val model = makeModel(sink, connection = ConnectionState.Failed(TVError.Unauthorized))
        assertEquals(RemotePanel.PairingLost, model.screen.panel)
        assertEquals(true, model.screen.panel?.offersHelp)
    }

    @Test
    fun theTvsPromptAsksToChooseAllowOnSamsung() = runTest {
        val model = makeModel(sink, connection = ConnectionState.Pairing(PairingPrompt.AcceptOnTV), device = tv(TVProtocol.SamsungTizen))
        assertEquals(RemotePanel.AcceptOnTv(TVPromptButton.Allow), model.screen.panel)
        assertNull(model.screen.panel?.action)
        assertEquals(true, model.screen.panel?.offersHelp)
        assertEquals(ConnectionChip.Status.AcceptOnTv, model.screen.chip.status)
        assertNull(model.screen.chip.action)
        assertEquals(ConnectionChip.Tone.Attention, model.screen.chip.tone)
        assertEquals(RemoteAvailability.Unavailable, model.screen.availability)
        assertFalse(model.screen.canPress(RemoteKey.Home))
    }

    @Test
    fun otherTvsPromptsAskToChooseAccept() = runTest {
        val model = makeModel(sink, connection = ConnectionState.Pairing(PairingPrompt.AcceptOnTV), device = tv(TVProtocol.LgWebOs))
        assertEquals(RemotePanel.AcceptOnTv(TVPromptButton.Accept), model.screen.panel)
        assertEquals(TVPromptButton.Allow, TVPromptButton.of(TVProtocol.SamsungTizen))
        assertEquals(TVPromptButton.Accept, TVPromptButton.of(TVProtocol.LgWebOs))
        assertEquals(TVPromptButton.Accept, TVPromptButton.of(TVProtocol.RokuEcp))
    }

    @Test
    fun thePromptOutranksAWakeOrReconnectTheUserAskedFor() {
        val prompt = ConnectionState.Pairing(PairingPrompt.AcceptOnTV)
        val reconnecting = ConnectionChip(prompt, canWake = true, isReconnecting = true)
        assertEquals(ConnectionChip.Status.AcceptOnTv, reconnecting.status)
        assertNull(reconnecting.action)
        val waking = ConnectionChip(prompt, canWake = true, isWaking = true)
        assertEquals(ConnectionChip.Status.AcceptOnTv, waking.status)
    }

    @Test
    fun aCodeBeingEnteredWaitsForPairingWithoutPairAgain() = runTest {
        val code = PairingPrompt.EnterCode(CodeFormat(length = 6, alphabet = CodeFormat.Alphabet.Hexadecimal))
        val model = makeModel(sink, connection = ConnectionState.Pairing(code))
        assertEquals(ConnectionChip.Status.Pairing, model.screen.chip.status)
        assertNull(model.screen.chip.action)
        assertEquals(RemotePanel.Connecting, model.screen.panel)
    }

    @Test
    fun aReconnectThroughTheTvsPromptNeverOffersPairAgain() = runTest {
        val model = makeModel(sink, device = tv(TVProtocol.SamsungTizen))
        val states = listOf(
            ConnectionState.Reconnecting(attempt = 1),
            ConnectionState.Pairing(PairingPrompt.AcceptOnTV),
            ConnectionState.Reconnecting(attempt = 2),
            ConnectionState.Connected,
        )
        for (connection in states) {
            model.apply(ControllerState(connection = connection, supportedKeys = Fixtures.typicalKeys))
            assertNotEquals(ConnectionChip.Action.PairAgain, model.screen.chip.action)
            assertNotEquals(ConnectionChip.Action.PairAgain, model.screen.panel?.action)
        }
        assertNull(model.screen.panel)
        assertTrue(model.screen.canPress(RemoteKey.Home))
    }
}
