package app.telemote.core

import app.telemote.core.testing.ConnectStep
import app.telemote.core.testing.FakeTVController
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * Ported from RemoteCoreTests/SessionReconnectTests.swift. Where iOS checks that no timer is left
 * (`sleeperCount == 0`), these tests let a minute of virtual time pass and check that nothing
 * happened.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionReconnectTest {
    private val select = Command.Key(RemoteKey.Select, KeyAction.Tap)

    @Test
    fun reconnectsWithBackoffAfterADrop() = runTest {
        val (manager, fake) = SessionHarness(this).connected()
        fake.script(listOf(ConnectStep.Fail(TVError.Unreachable), ConnectStep.Succeed))
        fake.simulateDrop()
        val reconnecting = manager.waitForState { it.connection == ConnectionState.Reconnecting(1) }
        // The remote keeps its layout while it reconnects.
        assertEquals(FakeTVController.CONNECTED.capabilities, reconnecting.controller.capabilities)
        advance(999.milliseconds)
        assertEquals(1, fake.connects.value)
        advance(1.milliseconds)
        assertEquals(2, fake.connects.value)
        advance(1_999.milliseconds)
        assertEquals(2, fake.connects.value)
        advance(1.milliseconds)
        manager.waitForState { it.isConnected }
        assertEquals(3, fake.connects.value)
    }

    @Test
    fun showsTheTVAsleepWhenTheAttemptsRunOut() = runTest {
        val (manager, fake) = SessionHarness(this).connected(configuration = testingConfiguration(attempts = 3))
        fake.script(List(3) { ConnectStep.Fail(TVError.Unreachable) })
        fake.simulateDrop()
        runCurrent()
        // Backoff: 1 s, 2 s, 4 s.
        for ((expected, pause) in listOf(2 to 1.seconds, 3 to 2.seconds, 4 to 4.seconds)) {
            advance(pause)
            assertEquals(expected, fake.connects.value)
        }
        manager.waitForState { it.connection == ConnectionState.Asleep }
        assertEquals(TVError.Unreachable, assertFailsWith<TVError> { manager.send(select) })
    }

    @Test
    fun aPermanentErrorStopsReconnecting() = runTest {
        val (manager, fake) = SessionHarness(this).connected()
        fake.script(listOf(ConnectStep.Fail(TVError.Unauthorized)))
        fake.simulateDrop()
        runCurrent()
        advance(1.seconds)
        manager.waitForState { it.connection == ConnectionState.Failed(TVError.Unauthorized) }
        assertEquals(2, fake.connects.value)
        advance(60.seconds)
        assertEquals(2, fake.connects.value)
    }

    @Test
    fun aFailedControllerIsNotRetried() = runTest {
        val (manager, fake) = SessionHarness(this).connected()
        fake.simulateDrop(ConnectionState.Failed(TVError.Unauthorized))
        manager.waitForState { it.connection == ConnectionState.Failed(TVError.Unauthorized) }
        assertEquals(1, fake.connects.value)
        advance(60.seconds)
        assertEquals(1, fake.connects.value)
    }

    @Test
    fun lateUpdatesAreNotMistakenForADrop() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice()
        val fake = FakeTVController(device)
        fake.setNoise(
            listOf(
                ControllerState(connection = ConnectionState.Disconnected),
                ControllerState(connection = ConnectionState.Failed(TVError.TimedOut)),
            ),
        )
        harness.factory.register(fake)
        val manager = harness.makeManager()
        manager.connect(device)
        // A state flow never delivers an update older than the latest one, so once the marker
        // shows, no noise can follow.
        fake.publishState(FakeTVController.CONNECTED.copy(volume = VolumeState(level = 42)))
        manager.waitForState { it.controller.volume?.level == 42 }
        assertTrue(manager.state.value.isConnected)
        assertEquals(1, fake.connects.value)
        advance(60.seconds)
        assertTrue(manager.state.value.isConnected)
        assertEquals(1, fake.connects.value)
    }

    @Test
    fun commandsWaitForAReconnect() = runTest {
        val (manager, fake) = SessionHarness(this).connected()
        fake.simulateDrop()
        manager.waitForState { it.connection == ConnectionState.Reconnecting(1) }
        val sending = attempt { manager.send(select) }
        runCurrent()
        // The backoff (1 s) ends within the command's grace period (2 s).
        advance(1.seconds)
        assertTrue(sending.await().isSuccess)
        assertEquals(listOf<Command>(select), fake.performed)
    }

    @Test
    fun commandsGiveUpAfterTheGracePeriod() = runTest {
        val (manager, fake) = SessionHarness(this).connected(
            configuration = testingConfiguration(initialBackoff = 5.seconds),
        )
        fake.simulateDrop()
        manager.waitForState { it.connection == ConnectionState.Reconnecting(1) }
        val sending = attempt { manager.send(select) }
        runCurrent()
        advance(2.seconds)
        assertEquals(TVError.TimedOut, sending.await().exceptionOrNull())
        advance(3.seconds)
        manager.waitForState { it.isConnected }
        assertTrue(fake.performed.isEmpty())
    }

    @Test
    fun tryAgainConnectsAtOnce() = runTest {
        val (manager, fake) = SessionHarness(this).asleep(sampleDevice(), listOf(ConnectStep.Succeed))
        manager.reconnect()
        assertTrue(manager.state.value.isConnected)
        assertEquals(2, fake.connects.value)
    }
}
