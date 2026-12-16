package app.telemote.features.remote

import app.telemote.core.ConnectionState
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemotePanelTest {
    private val sink = RecordingSink()

    @Test
    fun aConnectedTvShowsItsControls() = runTest {
        assertNull(makeModel(sink).screen.panel)
        assertNull(makeModel(sink, connection = ConnectionState.Reconnecting(attempt = 1)).screen.panel)
    }

    @Test
    fun aTvWithoutKnownKeysShowsThatItConnects() = runTest {
        val model = makeModel(sink, keys = emptySet(), connection = ConnectionState.Connecting)
        assertEquals(RemotePanel.Connecting, model.screen.panel)
        assertNull(model.screen.panel?.action)
        assertEquals(false, model.screen.panel?.offersHelp)
    }

    @Test
    fun aSleepingTvOffersToWakeItOnlyWhenItCan() = runTest {
        val asleep = makeModel(sink, connection = ConnectionState.Asleep)
        assertEquals(RemotePanel.Asleep(canWake = false), asleep.screen.panel)
        assertEquals(ConnectionChip.Action.Reconnect, asleep.screen.panel?.action)
        assertEquals(true, asleep.screen.panel?.offersHelp)
        val wakeable = makeModel(sink, connection = ConnectionState.Asleep, device = Fixtures.wakeableDevice)
        assertEquals(RemotePanel.Asleep(canWake = true), wakeable.screen.panel)
        assertEquals(ConnectionChip.Action.Wake, wakeable.screen.panel?.action)
    }

    @Test
    fun eachFailureHasItsPanel() = runTest {
        val cases = listOf(
            TVError.Unreachable to RemotePanel.Unreachable,
            TVError.TimedOut to RemotePanel.Unreachable,
            TVError.Cancelled to RemotePanel.Unreachable,
            TVError.Unauthorized to RemotePanel.PairingLost,
            TVError.PairingRequired to RemotePanel.PairingLost,
            TVError.PairingTimedOut to RemotePanel.UnansweredPrompt(TVPromptButton.Accept),
            TVError.ProtocolViolation("Bad frame") to RemotePanel.Problem(RemoteIssue.UnexpectedReply),
            TVError.DisabledRemotely to RemotePanel.Paused,
            TVError.CertificateChanged to RemotePanel.Problem(RemoteIssue.CertificateChanged),
            TVError.LimitedMode to RemotePanel.Problem(RemoteIssue.LimitedMode),
        )
        for ((error, panel) in cases) {
            assertEquals("$error", panel, makeModel(sink, connection = ConnectionState.Failed(error)).screen.panel)
        }
    }

    @Test
    fun pairingAsksToPairAgain() = runTest {
        val model = makeModel(sink, connection = ConnectionState.Failed(TVError.PairingRejected))
        val routes = RouteRecorder().also { it.attach(model) }
        assertEquals(ConnectionChip.Action.PairAgain, model.screen.panel?.action)
        model.performPanelAction()
        assertEquals(listOf(RemoteRoute.PairAgain(Fixtures.device.id)), routes.routes)
    }

    @Test
    fun theButtonWakesASleepingTv() = runTest {
        val model = makeModel(sink, connection = ConnectionState.Asleep, device = Fixtures.wakeableDevice)
        model.performPanelAction()
        assertTrue(model.screen.isBusy)
        settle()
        assertFalse(model.screen.isBusy)
        assertEquals(listOf(RecordingSink.Call.Wake), sink.calls)
    }

    @Test
    fun theButtonTriesAgainWhenTheTvDoesNotAnswer() = runTest {
        val model = makeModel(sink, connection = ConnectionState.Failed(TVError.Unreachable))
        model.performPanelAction()
        assertTrue(model.screen.isBusy)
        settle()
        assertEquals(listOf(RecordingSink.Call.Reconnect), sink.calls)
    }

    @Test
    fun anUnexpectedReplyOffersToTryAgainThenHelp() = runTest {
        val model = makeModel(sink, connection = ConnectionState.Failed(TVError.ProtocolViolation("Bad frame")))
        assertEquals(ConnectionChip.Action.Reconnect, model.screen.panel?.action)
        assertEquals(true, model.screen.panel?.offersHelp)
        model.performPanelAction()
        settle()
        assertEquals(listOf(RecordingSink.Call.Reconnect), sink.calls)
    }

    @Test
    fun helpOpensTroubleshootingWithTheFailure() = runTest {
        val model = makeModel(sink, connection = ConnectionState.Failed(TVError.CertificateChanged))
        val routes = RouteRecorder().also { it.attach(model) }
        model.performPanelAction()
        model.troubleshoot()
        val expected = RemoteRoute.Troubleshooting(Fixtures.device.tvProtocol, TVError.CertificateChanged)
        assertEquals(listOf(expected, expected), routes.routes)
    }

    @Test
    fun aPausedTvHasNoButton() = runTest {
        val model = makeModel(sink, connection = ConnectionState.Failed(TVError.DisabledRemotely))
        val routes = RouteRecorder().also { it.attach(model) }
        model.performPanelAction()
        assertNull(model.screen.panel?.action)
        assertTrue(routes.routes.isEmpty())
        assertFalse(model.screen.isBusy)
    }

    @Test
    fun aSecondTapWhileBusyStartsNothingMore() = runTest {
        val model = makeModel(sink, connection = ConnectionState.Failed(TVError.Unreachable))
        model.performPanelAction()
        model.performPanelAction()
        model.reconnect()
        settle()
        assertEquals(listOf(RecordingSink.Call.Reconnect), sink.calls)
        assertFalse(model.screen.canPress(RemoteKey.Home))
    }
}
