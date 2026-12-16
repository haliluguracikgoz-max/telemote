package app.telemote.core

import app.telemote.core.testing.ConnectStep
import app.telemote.core.testing.FakePairing
import app.telemote.core.testing.FakeTVController
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** Ported from RemoteCoreTests/SessionAdoptionTests.swift: adopting a paired controller. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionAdoptionTest {
    private val select = Command.Key(RemoteKey.Select, KeyAction.Tap)

    /** A controller that a pairing flow connected. */
    private suspend fun paired(device: TVDevice = sampleDevice()): FakeTVController {
        val fake = FakeTVController(device)
        fake.connect(FakePairing())
        return fake
    }

    @Test
    fun aPairingControllerComesFromTheFactoryUnconnected() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice()
        val fake = FakeTVController(device)
        harness.factory.register(fake)
        val manager = harness.makeManager()
        val controller = manager.makePairingController(device)
        assertSame(fake, controller)
        assertEquals(0, fake.connects.value)
        assertEquals(SessionState.IDLE, manager.state.value)
    }

    @Test
    fun adoptsTheConnectionWithoutConnectingAgain() = runTest {
        val device = sampleDevice()
        val fake = paired(device)
        val manager = SessionHarness(this).makeManager()
        manager.adopt(fake)
        val state = manager.state.value
        assertEquals(device.withFakeKeys(), state.device)
        assertTrue(state.isConnected)
        assertEquals(FakeTVController.CONNECTED.capabilities, state.controller.capabilities)
        assertEquals(1, fake.connects.value)
        assertEquals(listOf(true), fake.pairingFlags)
        manager.send(select)
        assertEquals(listOf<Command>(select), fake.performed)
    }

    @Test
    fun adoptingTheActiveControllerAgainKeepsTheConnection() = runTest {
        val fake = paired()
        val manager = SessionHarness(this).makeManager()
        manager.adopt(fake)
        manager.adopt(fake)
        assertTrue(manager.state.value.isConnected)
        assertEquals(1, fake.connects.value)
        assertEquals(0, fake.disconnects.value)
    }

    @Test
    fun adoptingClosesThePreviousSession() = runTest {
        val first = sampleDevice(name = "Bedroom", host = "192.168.1.21")
        val second = sampleDevice(name = "Kitchen", host = "192.168.1.22")
        val (manager, oldTV) = SessionHarness(this).connected(first)
        val newTV = paired(second)
        manager.adopt(newTV)
        assertEquals(second.withFakeKeys(), manager.state.value.device)
        assertTrue(manager.state.value.isConnected)
        assertTrue(oldTV.disconnects.value >= 1)
        manager.send(select)
        assertEquals(listOf<Command>(select), newTV.performed)
        assertTrue(oldTV.performed.isEmpty())
    }

    @Test
    fun aKillSwitchBlocksPairingAndAdoptionUntilLifted() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice()
        harness.killSwitches.disabled = setOf(device.tvProtocol)
        val manager = harness.makeManager()
        assertEquals(
            TVError.DisabledRemotely,
            assertFailsWith<TVError> { manager.makePairingController(device) },
        )

        val fake = paired(device)
        assertEquals(TVError.DisabledRemotely, assertFailsWith<TVError> { manager.adopt(fake) })
        assertEquals(ConnectionState.Failed(TVError.DisabledRemotely), manager.state.value.connection)
        assertTrue(fake.disconnects.value >= 1)
        assertEquals(ConnectionState.Disconnected, fake.state.value.connection)

        harness.killSwitches.disabled = emptySet()
        manager.killSwitchesDidChange()
        manager.waitForState { it.isConnected }
        assertEquals(listOf(true, false), fake.pairingFlags)
    }

    @Test
    fun aDropAfterAdoptionReconnectsWithoutPairing() = runTest {
        val fake = paired()
        val manager = SessionHarness(this).makeManager()
        manager.adopt(fake)
        fake.simulateDrop()
        runCurrent()
        advance(1.seconds)
        manager.waitForState { it.isConnected }
        assertEquals(2, fake.connects.value)
        assertEquals(listOf(true, false), fake.pairingFlags)
    }

    @Test
    fun aControllerThatLostItsConnectionIsConnectedAgain() = runTest {
        val fake = paired()
        fake.simulateDrop()
        val manager = SessionHarness(this).makeManager()
        manager.adopt(fake)
        assertTrue(manager.state.value.isConnected)
        assertEquals(2, fake.connects.value)
        assertEquals(listOf(true, false), fake.pairingFlags)
    }

    @Test
    fun aControllerThatCannotReconnectFailsTheAdoption() = runTest {
        val fake = paired()
        fake.simulateDrop()
        fake.script(listOf(ConnectStep.Fail(TVError.PairingRequired)))
        val manager = SessionHarness(this).makeManager()
        assertEquals(TVError.PairingRequired, assertFailsWith<TVError> { manager.adopt(fake) })
        assertEquals(ConnectionState.Failed(TVError.PairingRequired), manager.state.value.connection)
    }

    @Test
    fun anAdoptedTVThatStopsAnsweringIsNotWoken() = runTest {
        val harness = SessionHarness(this)
        val fake = paired(sampleDevice(mac = checkNotNull(MacAddress.parse("AA:BB:CC:DD:EE:01"))))
        fake.simulateDrop()
        fake.script(listOf(ConnectStep.Fail(TVError.Unreachable)))
        val manager = harness.makeManager(testingConfiguration(attempts = 1, wakesOnConnect = true))
        assertEquals(TVError.Unreachable, assertFailsWith<TVError> { manager.adopt(fake) })
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        assertEquals(0, harness.waker.wakes.value)
    }
}
