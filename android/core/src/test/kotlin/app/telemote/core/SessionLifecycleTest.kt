package app.telemote.core

import app.telemote.core.testing.ConnectStep
import app.telemote.core.testing.FakeTVController
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** Ported from RemoteCoreTests/SessionLifecycleTests.swift: background, wake and power. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionLifecycleTest {
    private val mac = checkNotNull(MacAddress.parse("02:00:00:00:00:01"))

    @Test
    fun closesInTheBackgroundAndReconnectsOnForeground() = runTest {
        val (manager, fake) = SessionHarness(this).connected()
        manager.enterBackground()
        advance(299.seconds)
        assertTrue(manager.state.value.isConnected)
        advance(1.seconds)
        val closed = manager.waitForState { it.connection == ConnectionState.Disconnected }
        assertEquals(FakeTVController.CONNECTED.capabilities, closed.controller.capabilities)
        fake.disconnects.waitFor(1)
        manager.enterForeground()
        manager.waitForState { it.isConnected }
        assertEquals(2, fake.connects.value)
        // No backoff before the first attempt.
        assertEquals(300_000L, testScheduler.currentTime)
    }

    @Test
    fun aShortTripToTheBackgroundKeepsTheConnection() = runTest {
        val (manager, fake) = SessionHarness(this).connected()
        manager.enterBackground()
        advance(100.seconds)
        manager.enterForeground()
        advance(600.seconds)
        assertTrue(manager.state.value.isConnected)
        assertEquals(1, fake.connects.value)
    }

    /** Android froze the process, so the background timer did not run. */
    @Test
    fun aLongFreezeStartsOver() = runTest {
        val harness = SessionHarness(this)
        val time = SkewedTimeSource(testScheduler)
        val fake = FakeTVController(sampleDevice())
        harness.factory.register(fake)
        val manager = harness.makeManager(timeSource = time)
        manager.connect(fake.device)
        manager.enterBackground()
        time.skew += 400.seconds
        manager.enterForeground()
        fake.connects.waitFor(2)
        manager.waitForState { it.isConnected }
        assertTrue(fake.disconnects.value >= 1)
        assertEquals(2, fake.connects.value)
    }

    @Test
    fun aDropInTheBackgroundWaitsForTheForeground() = runTest {
        val (manager, fake) = SessionHarness(this).connected()
        manager.enterBackground()
        fake.simulateDrop()
        manager.waitForState { it.connection == ConnectionState.Disconnected }
        assertEquals(1, fake.connects.value)
        manager.enterForeground()
        manager.waitForState { it.isConnected }
        assertEquals(2, fake.connects.value)
    }

    @Test
    fun wakesASleepingTVAndRetries() = runTest {
        val harness = SessionHarness(this)
        val steps = listOf(ConnectStep.Fail(TVError.Unreachable), ConnectStep.Succeed)
        val (manager, fake) = harness.asleep(sampleDevice(mac = mac), steps)
        val waking = attempt { manager.wake() }
        runCurrent()
        assertEquals(1, harness.waker.wakes.value)
        advance(2.seconds)
        // The first attempt fails, so the wake signal goes out again.
        assertEquals(2, harness.waker.wakes.value)
        advance(2.seconds)
        assertTrue(waking.await().isSuccess)
        assertTrue(manager.state.value.isConnected)
        assertEquals(3, fake.connects.value)
    }

    @Test
    fun wakingGivesUpAfterTheRetryWindow() = runTest {
        val harness = SessionHarness(this)
        val (manager, fake) = harness.asleep(
            sampleDevice(mac = mac),
            List(3) { ConnectStep.Fail(TVError.Unreachable) },
            testingConfiguration(attempts = 1, wakeRetryWindow = 6.seconds),
        )
        val waking = attempt { manager.wake() }
        runCurrent()
        for (expected in 2..4) {
            advance(2.seconds)
            assertEquals(expected, fake.connects.value)
        }
        assertEquals(TVError.Unreachable, waking.await().exceptionOrNull())
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        assertEquals(4, harness.waker.wakes.value)
    }

    @Test
    fun wakingNeedsAMacAddress() = runTest {
        val harness = SessionHarness(this)
        val (manager, _) = harness.asleep(sampleDevice(), emptyList())
        assertEquals(TVError.Unsupported, attempt { manager.wake() }.await().exceptionOrNull())
        assertEquals(0, harness.waker.wakes.value)
    }

    @Test
    fun powerOnWakesASleepingTV() = runTest {
        val harness = SessionHarness(this)
        val (manager, _) = harness.asleep(sampleDevice(mac = mac), listOf(ConnectStep.Succeed))
        val powering = attempt { manager.send(Command.PowerOn) }
        runCurrent()
        assertEquals(1, harness.waker.wakes.value)
        advance(2.seconds)
        assertTrue(powering.await().isSuccess)
        assertTrue(manager.state.value.isConnected)
    }

    @Test
    fun powerOnWithoutWakeOnLanTriesAgain() = runTest {
        val harness = SessionHarness(this)
        val (manager, fake) = harness.asleep(sampleDevice(), listOf(ConnectStep.Succeed))
        manager.keyDown(RemoteKey.PowerOn)
        manager.keyUp(RemoteKey.PowerOn)
        assertTrue(manager.state.value.isConnected)
        assertEquals(0, harness.waker.wakes.value)
        assertTrue(fake.performed.isEmpty())
    }

    @Test
    fun switchingTheTVOffShowsItAsleep() = runTest {
        val (manager, fake) = SessionHarness(this).connected()
        manager.send(Command.PowerOff)
        assertEquals(listOf<Command>(Command.PowerOff), fake.performed)
        fake.simulateDrop()
        manager.waitForState { it.connection == ConnectionState.Asleep }
        advance(60.seconds)
        assertEquals(1, fake.connects.value)
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
    }

    @Test
    fun thePowerKeyGoesToAConnectedTV() = runTest {
        val (manager, fake) = SessionHarness(this).connected()
        manager.keyDown(RemoteKey.Power)
        manager.keyUp(RemoteKey.Power)
        assertEquals(listOf<Command>(Command.Key(RemoteKey.Power, KeyAction.Tap)), fake.performed)
    }

    @Test
    fun wakesOnConnectWhenAllowed() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice(mac = mac)
        harness.factory.register(
            FakeTVController(device, steps = listOf(ConnectStep.Fail(TVError.Unreachable), ConnectStep.Succeed)),
        )
        val manager = harness.makeManager(testingConfiguration(attempts = 1, wakesOnConnect = true))
        val connecting = attempt { manager.connect(device) }
        runCurrent()
        assertEquals(1, harness.waker.wakes.value)
        advance(2.seconds)
        assertTrue(connecting.await().isSuccess)
        assertTrue(manager.state.value.isConnected)
    }
}
