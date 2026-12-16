package app.telemote.features.remote

import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.RemoteKey
import app.telemote.core.TVDevice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteSavedKeysTest {
    private val sink = RecordingSink()

    /** The keys a TV reported at its last connection (`TVDevice.supportedKeys`). */
    private val savedKeys = setOf(
        RemoteKey.Up, RemoteKey.Down, RemoteKey.Left, RemoteKey.Right, RemoteKey.Select, RemoteKey.Back,
        RemoteKey.Home, RemoteKey.VolumeUp, RemoteKey.VolumeDown,
    )

    private fun knownTv(base: TVDevice = Fixtures.device, saved: Set<RemoteKey>): TVDevice = base.copy(supportedKeys = saved)

    @Test
    fun aKnownTvShowsItsSavedKeysAtLaunch() = runTest {
        val model = makeModel(sink, keys = emptySet(), connection = ConnectionState.Connecting, device = knownTv(saved = savedKeys))
        assertEquals(RemoteControls(savedKeys), model.screen.controls)
        assertNull(model.screen.panel)
        // A press before the connection is ready goes to the session, which holds or fails it.
        model.activate(RemoteKey.Home)
        settle()
        assertEquals(listOf(tap(RemoteKey.Home)), sink.calls)
    }

    @Test
    fun savedKeysComeBeforeTheKeysItsCapabilitiesImply() = runTest {
        val device = knownTv(Fixtures.wakeableDevice, saved = setOf(RemoteKey.Home, RemoteKey.Back))
        val model = makeModel(sink, keys = emptySet(), connection = ConnectionState.Disconnected, device = device)
        assertEquals(RemoteControls(setOf(RemoteKey.Home, RemoteKey.Back)), model.screen.controls)
    }

    @Test
    fun theLiveKeysWinOnceTheTvReportsThem() = runTest {
        val live = setOf(RemoteKey.Up, RemoteKey.Down, RemoteKey.Left, RemoteKey.Right, RemoteKey.Select, RemoteKey.PlayPause)
        val model = makeModel(sink, keys = emptySet(), connection = ConnectionState.Connecting, device = knownTv(saved = savedKeys))
        model.apply(ControllerState(connection = ConnectionState.Connected, supportedKeys = live))
        assertEquals(RemoteControls(live), model.screen.controls)
        // A newer saved set, or a dropped connection that reports no keys, keeps the live set.
        model.update(knownTv(saved = savedKeys + RemoteKey.Mute))
        model.apply(ControllerState(connection = ConnectionState.Reconnecting(attempt = 1)))
        assertEquals(RemoteControls(live), model.screen.controls)
    }

    @Test
    fun aTvWithoutSavedKeysKeepsTheConnectingPanel() = runTest {
        val model = makeModel(sink, keys = emptySet(), connection = ConnectionState.Connecting, device = knownTv(saved = emptySet()))
        assertEquals(RemoteControls.EMPTY, model.screen.controls)
        assertEquals(RemotePanel.Connecting, model.screen.panel)
    }

    @Test
    fun savedKeysThatArriveWithTheDeviceShowAtOnce() = runTest {
        val model = makeModel(sink, keys = emptySet(), connection = ConnectionState.Connecting)
        assertEquals(RemotePanel.Connecting, model.screen.panel)
        model.update(knownTv(saved = savedKeys))
        assertEquals(RemoteControls(savedKeys), model.screen.controls)
        assertNull(model.screen.panel)
    }
}
