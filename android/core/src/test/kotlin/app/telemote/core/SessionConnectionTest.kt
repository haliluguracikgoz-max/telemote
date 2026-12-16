package app.telemote.core

import app.telemote.core.testing.ConnectStep
import app.telemote.core.testing.FakePairing
import app.telemote.core.testing.FakeTVController
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** Ported from RemoteCoreTests/SessionConnectionTests.swift. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionConnectionTest {
    private val select = Command.Key(RemoteKey.Select, KeyAction.Tap)

    @Test
    fun connectsAndPublishesTheState() = runTest {
        val device = sampleDevice()
        val (manager, fake) = SessionHarness(this).connected(device)
        val state = manager.state.value
        assertEquals(device.withFakeKeys(), state.device)
        assertTrue(state.isConnected)
        assertEquals(FakeTVController.CONNECTED.capabilities, state.controller.capabilities)
        assertEquals(listOf(false), fake.pairingFlags)
    }

    @Test
    fun connectingAgainToTheConnectedTVKeepsTheConnection() = runTest {
        val device = sampleDevice()
        val (manager, fake) = SessionHarness(this).connected(device)
        manager.connect(device)
        assertEquals(1, fake.connects.value)
        assertTrue(manager.state.value.isConnected)
    }

    @Test
    fun thePairingUiGoesToTheFirstAttemptOnly() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice()
        val fake = FakeTVController(device)
        harness.factory.register(fake)
        val manager = harness.makeManager()
        manager.connect(device, FakePairing())
        assertEquals(listOf(true), fake.pairingFlags)
    }

    @Test
    fun cancelledPairingJustDisconnects() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice()
        harness.factory.register(FakeTVController(device, steps = listOf(ConnectStep.Fail(TVError.Cancelled))))
        val manager = harness.makeManager()
        assertEquals(TVError.Cancelled, assertFailsWith<TVError> { manager.connect(device, FakePairing()) })
        assertEquals(ConnectionState.Disconnected, manager.state.value.connection)
    }

    /** Cancelling the caller (the pairing screen closed) stops trying. Kotlin keeps it a cancellation. */
    @Test
    fun cancellingConnectStopsTrying() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice()
        val fake = FakeTVController(device, steps = listOf(ConnectStep.Hang))
        harness.factory.register(fake)
        val manager = harness.makeManager()
        val connecting = launch { manager.connect(device, FakePairing()) }
        fake.connects.waitFor(1)
        connecting.cancelAndJoin()
        assertTrue(connecting.isCancelled)
        manager.waitForState { it.connection == ConnectionState.Disconnected }
        assertEquals(1, fake.connects.value)
    }

    /**
     * The caller is cancelled while its run is being started: the run stops instead of going on
     * without anyone waiting for it.
     */
    @Test
    fun aCallerCancelledWhileTheRunStartsStopsIt() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice()
        val fake = FakeTVController(device, steps = listOf(ConnectStep.Hang))
        val caller = AtomicReference<Job?>(null)
        val factory = object : TVControllerFactory {
            override suspend fun makeController(device: TVDevice): TVController {
                // No suspension follows until the run exists, so the cancellation only shows when
                // the caller resumes.
                caller.get()?.cancel()
                return fake
            }
        }
        val manager = SessionManager(
            factory = factory,
            killSwitches = harness.killSwitches,
            scope = backgroundScope,
            timeSource = testScheduler.timeSource,
            configuration = testingConfiguration(),
        )
        val connecting = launch(start = CoroutineStart.LAZY) { manager.connect(device, FakePairing()) }
        caller.set(connecting)
        connecting.start()
        connecting.join()
        assertTrue(connecting.isCancelled)
        runCurrent()
        assertEquals(ConnectionState.Disconnected, manager.state.value.connection)
        assertTrue(fake.disconnects.value >= 1)
    }

    @Test
    fun aKillSwitchBlocksTheConnection() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice()
        val fake = FakeTVController(device)
        harness.factory.register(fake)
        harness.killSwitches.disabled = setOf(device.tvProtocol)
        val manager = harness.makeManager()
        assertEquals(TVError.DisabledRemotely, assertFailsWith<TVError> { manager.connect(device) })
        assertEquals(ConnectionState.Failed(TVError.DisabledRemotely), manager.state.value.connection)
        assertEquals(0, fake.connects.value)
    }

    @Test
    fun aKillSwitchClosesALiveSessionUntilLifted() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice()
        val (manager, fake) = harness.connected(device)
        harness.killSwitches.disabled = setOf(device.tvProtocol)
        manager.killSwitchesDidChange()
        assertEquals(ConnectionState.Failed(TVError.DisabledRemotely), manager.state.value.connection)
        assertTrue(fake.disconnects.value >= 1)
        assertEquals(TVError.DisabledRemotely, assertFailsWith<TVError> { manager.send(select) })
        harness.killSwitches.disabled = emptySet()
        manager.killSwitchesDidChange()
        manager.waitForState { it.isConnected }
        assertEquals(2, fake.connects.value)
    }

    @Test
    fun switchingTVsClosesTheOldSession() = runTest {
        val harness = SessionHarness(this)
        val first = sampleDevice(name = "Bedroom", host = "192.168.1.21")
        val second = sampleDevice(name = "Kitchen", host = "192.168.1.22")
        val (manager, oldTV) = harness.connected(first)
        val newTV = FakeTVController(second)
        harness.factory.register(newTV)
        manager.connect(second)
        assertEquals(second.withFakeKeys(), manager.state.value.device)
        assertTrue(manager.state.value.isConnected)
        assertTrue(oldTV.disconnects.value >= 1)
        manager.send(select)
        assertEquals(listOf<Command>(select), newTV.performed)
        assertTrue(oldTV.performed.isEmpty())
    }

    @Test
    fun disconnectEndsTheSession() = runTest {
        val (manager, fake) = SessionHarness(this).connected()
        manager.disconnect()
        assertEquals(SessionState.IDLE, manager.state.value)
        assertTrue(fake.disconnects.value >= 1)
        assertEquals(TVError.Unreachable, assertFailsWith<TVError> { manager.send(select) })
    }

    @Test
    fun renamingTheActiveTVUpdatesTheState() = runTest {
        val device = sampleDevice()
        val (manager, _) = SessionHarness(this).connected(device)
        manager.update(device.copy(customName = "Den"))
        assertEquals("Den", manager.state.value.device?.displayName)
        assertTrue(manager.state.value.isConnected)
    }

    @Test
    fun queriesNeedAConnectedTV() = runTest {
        val harness = SessionHarness(this)
        val manager = harness.makeManager()
        assertEquals(TVError.Unreachable, assertFailsWith<TVError> { manager.apps() })
        val (connected, _) = harness.connected()
        assertEquals(TVError.Unsupported, assertFailsWith<TVError> { connected.inputs() })
    }

    @Test
    fun tapsReachTheTVWithinTheLatencyBudget() = runTest {
        val (manager, fake) = SessionHarness(this).connected()
        val p95 = tapLatency95(count = 500) { manager.send(select) }
        assertTrue(p95 < 30.milliseconds, "$p95")
        assertEquals(500, fake.performs.value)
    }
}
