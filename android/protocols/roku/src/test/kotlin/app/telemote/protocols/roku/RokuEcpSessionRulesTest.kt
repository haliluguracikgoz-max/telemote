// Ported from ios/Packages/Protocols/Tests/RokuECPTests/RokuECPSessionRulesTests.swift.
package app.telemote.protocols.roku

import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.KeyAction
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * What the session manager relies on: the controller never connects on its own, a drop publishes
 * `Disconnected` and a refusal `Failed(LimitedMode)`, a cancelled caller gets its
 * `CancellationException`, and `disconnect` ends a `connect` still running.
 */
class RokuEcpSessionRulesTest {
    @Test
    fun commandsListsAndQueriesNeedAConnection() = runTest {
        val tv = fixtureTv()
        val controller = tv.controller()
        assertThrowsError(TVError.Unreachable) { controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap)) }
        assertThrowsError(TVError.Unreachable) { controller.apps() }
        assertThrowsError(TVError.Unreachable) { controller.inputs() }
        assertThrowsError(TVError.Unreachable) { controller.channels() }
        assertThrowsError(TVError.Unreachable) { controller.iconData("12") }
        assertThrowsError(TVError.Unreachable) { controller.activeApp() }
        assertThrowsError(TVError.Unreachable) { controller.mediaPlayer() }
        assertTrue(tv.log.isEmpty())
        assertEquals(ConnectionState.Disconnected, controller.state.value.connection)
    }

    @Test
    fun aTvThatStopsAnsweringDropsTheConnection() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        tv.setMode(FixtureTv.Mode.Unreachable)
        assertThrowsError(TVError.Unreachable) { controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap)) }
        // A drop, not a failure: the session manager reconnects, or offers Wake TV.
        assertEquals(ConnectionState.Disconnected, controller.state.value.connection)
        assertThrowsError(TVError.Unreachable) { controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap)) }
        assertThrowsError(TVError.Unreachable) { controller.connect(null) }
        assertEquals(ConnectionState.Disconnected, controller.state.value.connection)
        tv.setMode(FixtureTv.Mode.Enabled)
        controller.connect(null)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
    }

    @Test
    fun limitedModeDuringASessionHidesTheControls() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        tv.setMode(FixtureTv.Mode.Limited)
        assertThrowsError(TVError.LimitedMode) { controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap)) }
        assertEquals(ControllerState(connection = ConnectionState.Failed(TVError.LimitedMode)), controller.state.value)
        assertEquals(RokuControlMode.Limited, controller.controlMode)
        // Nothing goes out until a new connection (the session manager re-tests on foreground).
        tv.clearLog()
        assertThrowsError(TVError.Unreachable) { controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap)) }
        assertTrue(tv.log.isEmpty())
        tv.setMode(FixtureTv.Mode.Enabled)
        controller.connect(null)
        controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap))
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        assertEquals("GET /query/device-info", tv.log.first())
        assertEquals("POST /keypress/Home", tv.log.last())
    }

    /** iOS throws `TVError.cancelled` here; in Kotlin a cancelled caller ends with its CancellationException. */
    @Test
    fun connectHonoursCancellation() = runTest {
        val tv = fixtureTv(FixtureTv.Configuration(latency = 30.seconds))
        val controller = tv.controller()
        var thrown: Throwable? = null
        val connecting = launch { thrown = thrownBy { controller.connect(null) } }
        while (tv.log.isEmpty()) {
            delay(2.milliseconds)
        }
        connecting.cancelAndJoin()
        assertTrue(thrown is CancellationException, "$thrown")
        assertEquals(ConnectionState.Disconnected, controller.state.value.connection)
        assertEquals(listOf("GET /query/device-info"), tv.log)
    }

    @Test
    fun disconnectEndsARunningConnect() = runTest {
        val tv = fixtureTv(FixtureTv.Configuration(latency = 30.seconds))
        val controller = tv.controller()
        val connecting = async { thrownBy { controller.connect(null) } }
        while (tv.log.isEmpty()) {
            delay(2.milliseconds)
        }
        controller.disconnect()
        assertEquals(TVError.Cancelled, connecting.await())
        assertEquals(ControllerState(connection = ConnectionState.Disconnected), controller.state.value)
        assertEquals(listOf("GET /query/device-info"), tv.log)
    }

    @Test
    fun aConnectAfterDisconnectStartsAfresh() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        controller.disconnect()
        assertThrowsError(TVError.Unreachable) { controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap)) }
        controller.connect(null)
        controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap))
        assertEquals("POST /keypress/Home", tv.log.last())
    }

    /** Kotlin only: a command whose caller is cancelled ends with its CancellationException, and the connection stays. */
    @Test
    fun aCancelledCommandKeepsTheConnection() = runTest {
        val tv = fixtureTv(FixtureTv.Configuration(latency = 30.seconds))
        val controller = tv.connectedController()
        var thrown: Throwable? = null
        val pressing = launch { thrown = thrownBy { controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap)) } }
        while (tv.log.isEmpty()) {
            delay(2.milliseconds)
        }
        pressing.cancelAndJoin()
        assertTrue(thrown is CancellationException, "$thrown")
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
    }

    /** Kotlin only: `disconnect` in a cancelled coroutine (a `finally` block) still runs to the end. */
    @Test
    fun disconnectFinishesInACancelledCaller() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        controller.perform(Command.Key(RemoteKey.Right, KeyAction.Down))
        // Undispatched: it is waiting in `awaitCancellation` before the cancel below.
        val owner = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                controller.disconnect()
            }
        }
        owner.cancelAndJoin()
        assertEquals(listOf("POST /keydown/Right", "POST /keyup/Right"), tv.log)
        assertEquals(ControllerState(connection = ConnectionState.Disconnected), controller.state.value)
    }
}
