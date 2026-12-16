package app.telemote.features.remote

import app.telemote.core.Capability
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.DeviceId
import app.telemote.core.RemoteKey
import app.telemote.core.SessionState
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteConnectionTest {
    private val sink = RecordingSink()

    @Test
    fun aSleepingTvOffersWake() = runTest {
        val model = makeModel(sink, connection = ConnectionState.Asleep, device = Fixtures.wakeableDevice)
        assertEquals(RemoteAvailability.Asleep, model.screen.availability)
        assertTrue(model.screen.canWake)
        assertEquals(PowerButton.Wake, model.screen.powerButton)
        assertEquals(ConnectionChip.Action.Wake, model.screen.chip.action)
        assertFalse(model.screen.canPress(RemoteKey.Up))
        model.activatePowerButton()
        assertTrue(model.screen.isWaking)
        assertEquals(ConnectionChip.Status.Waking, model.screen.chip.status)
        settle()
        assertFalse(model.screen.isWaking)
        assertEquals(listOf(RecordingSink.Call.Wake), sink.calls)
    }

    @Test
    fun aSleepingTvWithoutWakeOnLanOffersToTryAgain() = runTest {
        val model = makeModel(sink, connection = ConnectionState.Asleep)
        assertFalse(model.screen.canWake)
        assertNull(model.screen.powerButton)
        assertEquals(ConnectionChip.Action.Reconnect, model.screen.chip.action)
        model.performChipAction()
        assertTrue(model.screen.isReconnecting)
        settle()
        assertFalse(model.screen.isReconnecting)
        assertEquals(listOf(RecordingSink.Call.Reconnect), sink.calls)
    }

    @Test
    fun aFailedWakeShowsAToast() = runTest {
        sink.fail(RecordingSink.Call.Wake, TVError.Unreachable)
        val model = makeModel(sink, connection = ConnectionState.Asleep, device = Fixtures.wakeableDevice)
        model.wakeTv()
        settle()
        assertEquals(RemoteIssue.Unreachable, model.screen.toast?.issue)
        assertEquals(1, model.screen.failureCount)
    }

    @Test
    fun aRevokedPairingSendsTheUserToPairing() = runTest {
        val model = makeModel(sink, connection = ConnectionState.Failed(TVError.Unauthorized))
        val recorder = RouteRecorder().also { it.attach(model) }
        assertEquals(RemoteAvailability.Unavailable, model.screen.availability)
        assertNull(model.screen.powerButton)
        assertFalse(model.screen.canPress(RemoteKey.Home))
        model.performChipAction()
        assertEquals(listOf(RemoteRoute.PairAgain(Fixtures.device.id)), recorder.routes)
    }

    @Test
    fun troubleshootingCarriesTheConnectionError() = runTest {
        val model = makeModel(sink, connection = ConnectionState.Failed(TVError.LimitedMode))
        val recorder = RouteRecorder().also { it.attach(model) }
        model.performChipAction()
        assertEquals(listOf(RemoteRoute.Troubleshooting(TVProtocol.RokuEcp, TVError.LimitedMode)), recorder.routes)
    }

    // Following the TV

    @Test
    fun controlsFollowTheTv() = runTest {
        val model = makeModel(sink)
        model.toggleNumberPad()
        assertTrue(model.screen.isNumberPadShown)
        val navigationOnly = setOf(RemoteKey.Up, RemoteKey.Down, RemoteKey.Left, RemoteKey.Right, RemoteKey.Select, RemoteKey.Back)
        model.apply(ControllerState(connection = ConnectionState.Connected, supportedKeys = navigationOnly))
        assertTrue(model.screen.controls.hasDPad)
        assertFalse(model.screen.controls.hasVolume)
        assertFalse(model.screen.isNumberPadShown)
        model.toggleNumberPad()
        assertFalse(model.screen.isNumberPadShown)
    }

    @Test
    fun aSavedTvDrawsItsRemoteBeforeItConnects() = runTest {
        val device = TVDevice(
            id = DeviceId("kitchen"),
            tvProtocol = TVProtocol.SamsungTizen,
            name = "Kitchen TV",
            host = "10.0.0.7",
            capabilities = setOf(Capability.Dpad, Capability.Volume, Capability.Mute),
        )
        val model = makeModel(sink, keys = emptySet(), connection = ConnectionState.Connecting, device = device)
        assertTrue(model.screen.controls.hasDPad)
        assertTrue(model.screen.controls.hasVolume)
        assertTrue(model.screen.controls.hasMute)
        // Keys the TV reported stay while it reconnects.
        model.apply(ControllerState(connection = ConnectionState.Connected, supportedKeys = setOf(RemoteKey.Home, RemoteKey.Back)))
        model.apply(ControllerState(connection = ConnectionState.Reconnecting(attempt = 1)))
        assertEquals(listOf(RemoteKey.Back, RemoteKey.Home), model.screen.controls.navigationKeys)
        assertFalse(model.screen.controls.hasDPad)
    }

    @Test
    fun followingAppliesEverySnapshot() = runTest {
        val model = makeModel(sink, connection = ConnectionState.Connecting)
        model.follow(flowOf(ControllerState(connection = ConnectionState.Connected, supportedKeys = setOf(RemoteKey.Home))))
        assertEquals(ConnectionState.Connected, model.screen.controller.connection)
        assertEquals(listOf(RemoteKey.Home), model.screen.controls.navigationKeys)
    }

    @Test
    fun followingTheSessionIgnoresOtherTvs() = runTest {
        val model = makeModel(sink, connection = ConnectionState.Connecting)
        val renamed = Fixtures.device.copy(customName = "Den")
        val otherTv = SessionState(device = Fixtures.wakeableDevice, controller = ControllerState(connection = ConnectionState.Asleep))
        model.followSession(
            flowOf(
                otherTv,
                SessionState(device = renamed, controller = ControllerState(connection = ConnectionState.Connected)),
            ),
        )
        assertEquals(ConnectionState.Connected, model.screen.controller.connection)
        assertEquals("Den", model.screen.device.displayName)
    }
}
