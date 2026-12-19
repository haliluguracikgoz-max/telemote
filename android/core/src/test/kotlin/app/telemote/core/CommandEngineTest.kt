package app.telemote.core

import app.telemote.core.testing.FakeTVController
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** Ported from RemoteCoreTests/CommandEngineTests.swift. */
@OptIn(ExperimentalCoroutinesApi::class)
class CommandEngineTest {
    /** An engine in front of a connected fake TV. */
    private suspend fun TestScope.makeEngine(
        keyRepeat: KeyRepeatTiming = KeyRepeatTiming(),
    ): Pair<CommandEngine, FakeTVController> {
        val fake = FakeTVController(sampleDevice())
        fake.connect(null)
        return CommandEngine(fake, backgroundScope, testScheduler.timeSource, keyRepeat) to fake
    }

    /** An engine whose commands wait at [gate] for up to two seconds. */
    private suspend fun TestScope.makeEngine(gate: ConnectionGate): Pair<CommandEngine, FakeTVController> {
        val fake = FakeTVController(sampleDevice())
        fake.connect(null)
        val engine = CommandEngine(fake, gate, backgroundScope, testScheduler.timeSource, KeyRepeatTiming(), 2.seconds)
        return engine to fake
    }

    private fun tap(key: RemoteKey) = Command.Key(key, KeyAction.Tap)

    @Test
    fun sendsCommandsToTheController() = runTest {
        val (engine, fake) = makeEngine()
        engine.send(tap(RemoteKey.Select))
        engine.send(Command.SetVolume(12))
        assertEquals(listOf(tap(RemoteKey.Select), Command.SetVolume(12)), fake.performed)
    }

    @Test
    fun failuresComeBackAsTVError() = runTest {
        val (engine, fake) = makeEngine()
        fake.failPerform(TVError.Unsupported)
        assertEquals(TVError.Unsupported, assertFailsWith<TVError> { engine.send(tap(RemoteKey.Select)) })
    }

    @Test
    fun commandsRunInTheOrderTheyArrive() = runTest {
        val (engine, fake) = makeEngine()
        val commands = (0 until 20).map { Command.SetVolume(it) }
        val first = fake.holdNextPerform()
        val sends = mutableListOf(async { engine.send(commands[0]) })
        fake.performCalls.waitFor(1)
        for ((index, command) in commands.withIndex().drop(1)) {
            sends += async { engine.send(command) }
            eventually { engine.waitingCount == index }
        }
        first.resume()
        sends.awaitAll()
        assertEquals(commands, fake.performed)
    }

    @Test
    fun nativeHoldSendsDownThenUp() = runTest {
        val (engine, fake) = makeEngine()
        engine.setHoldableKeys(setOf(RemoteKey.VolumeUp))
        engine.keyDown(RemoteKey.VolumeUp)
        engine.keyUp(RemoteKey.VolumeUp)
        advance(5.seconds)
        val expected = listOf(
            Command.Key(RemoteKey.VolumeUp, KeyAction.Down),
            Command.Key(RemoteKey.VolumeUp, KeyAction.Up),
        )
        assertEquals(expected, fake.performed)
    }

    @Test
    fun heldKeyRepeatsAfterTheInitialDelay() = runTest {
        val (engine, fake) = makeEngine()
        engine.keyDown(RemoteKey.VolumeUp)
        assertEquals(1, fake.performed.size)
        runCurrent()
        advance(399.milliseconds)
        assertEquals(1, fake.performed.size)
        advance(1.milliseconds)
        assertEquals(2, fake.performs.value)
        for (expected in 3..5) {
            advance(119.milliseconds)
            assertEquals(expected - 1, fake.performed.size)
            advance(1.milliseconds)
            assertEquals(expected, fake.performs.value)
        }
        engine.keyUp(RemoteKey.VolumeUp)
        advance(5.seconds)
        assertEquals(List(5) { tap(RemoteKey.VolumeUp) }, fake.performed)
    }

    @Test
    fun otherKeysTapOnce() = runTest {
        val (engine, fake) = makeEngine()
        engine.keyDown(RemoteKey.Select)
        engine.keyUp(RemoteKey.Select)
        advance(5.seconds)
        assertEquals(listOf(tap(RemoteKey.Select)), fake.performed)
        assertTrue(engine.heldKeys.isEmpty())
    }

    @Test
    fun cancellingHoldsStopsTheRepeats() = runTest {
        val (engine, fake) = makeEngine()
        engine.keyDown(RemoteKey.ChannelUp)
        runCurrent()
        advance(400.milliseconds)
        assertEquals(2, fake.performs.value)
        engine.cancelHolds()
        advance(5.seconds)
        engine.keyUp(RemoteKey.ChannelUp)
        assertEquals(2, fake.performed.size)
        assertTrue(engine.heldKeys.isEmpty())
    }

    @Test
    fun repeatsStopAtTheSafetyCap() = runTest {
        val timing = KeyRepeatTiming(
            initialDelay = 400.milliseconds,
            interval = 200.milliseconds,
            maximumHold = 1.seconds,
        )
        val (engine, fake) = makeEngine(timing)
        engine.keyDown(RemoteKey.VolumeDown)
        runCurrent()
        // Repeats at 0.4, 0.6, 0.8 and 1.0 s held.
        for ((index, step) in listOf(400, 200, 200, 200).withIndex()) {
            advance(step.milliseconds)
            assertEquals(index + 2, fake.performs.value)
        }
        advance(200.milliseconds)
        eventually { engine.heldKeys.isEmpty() }
        advance(5.seconds)
        engine.keyUp(RemoteKey.VolumeDown)
        assertEquals(5, fake.performed.size)
    }

    @Test
    fun aFailedRepeatIsReportedOnRelease() = runTest {
        val (engine, fake) = makeEngine()
        engine.keyDown(RemoteKey.VolumeUp)
        fake.failPerform(TVError.TimedOut)
        runCurrent()
        advance(400.milliseconds)
        eventually { engine.holdFailure(RemoteKey.VolumeUp) != null }
        advance(5.seconds)
        assertEquals(TVError.TimedOut, assertFailsWith<TVError> { engine.keyUp(RemoteKey.VolumeUp) })
        assertEquals(1, fake.performed.size)
    }

    @Test
    fun aLostTouchUpEndsTheOldPressFirst() = runTest {
        val (engine, fake) = makeEngine()
        engine.setHoldableKeys(setOf(RemoteKey.Right))
        engine.keyDown(RemoteKey.Right)
        engine.keyDown(RemoteKey.Right)
        engine.keyUp(RemoteKey.Right)
        val down = Command.Key(RemoteKey.Right, KeyAction.Down)
        val up = Command.Key(RemoteKey.Right, KeyAction.Up)
        assertEquals(listOf(down, up, down, up), fake.performed)
    }

    @Test
    fun commandsWaitForTheGateToOpen() = runTest {
        val gate = ConnectionGate(ConnectionGate.Status.Waiting)
        val (engine, fake) = makeEngine(gate)
        val sending = async { engine.send(tap(RemoteKey.Select)) }
        runCurrent()
        gate.set(ConnectionGate.Status.Open)
        sending.await()
        assertEquals(listOf(tap(RemoteKey.Select)), fake.performed)
    }

    @Test
    fun waitingCommandsTimeOut() = runTest {
        val (engine, fake) = makeEngine(ConnectionGate(ConnectionGate.Status.Waiting))
        val sending = attempt { engine.send(tap(RemoteKey.Select)) }
        runCurrent()
        advance(2.seconds)
        // Waiting for it would let the time run on, so check the moment first.
        assertTrue(sending.isCompleted)
        assertEquals(TVError.TimedOut, sending.await().exceptionOrNull())
        assertTrue(fake.performed.isEmpty())
    }

    @Test
    fun queuedCommandsCountTheirWaitFromWhenTheyWereSent() = runTest {
        val (engine, _) = makeEngine(ConnectionGate(ConnectionGate.Status.Waiting))
        val first = attempt { engine.send(Command.SetVolume(1)) }
        runCurrent()
        advance(1.seconds)
        val second = attempt { engine.send(Command.SetVolume(2)) }
        eventually { engine.waitingCount == 1 }
        advance(1.seconds)
        assertEquals(TVError.TimedOut, first.await().exceptionOrNull())
        // The second command already waited one of its two seconds.
        advance(999.milliseconds)
        assertFalse(second.isCompleted)
        advance(1.milliseconds)
        assertTrue(second.isCompleted)
        assertEquals(TVError.TimedOut, second.await().exceptionOrNull())
    }

    @Test
    fun aClosedGateFailsAtOnce() = runTest {
        val (engine, fake) = makeEngine(ConnectionGate(ConnectionGate.Status.Closed(TVError.Unauthorized)))
        assertEquals(TVError.Unauthorized, assertFailsWith<TVError> { engine.send(tap(RemoteKey.Select)) })
        assertTrue(fake.performed.isEmpty())
    }

    @Test
    fun aGateThatOpensBrieflyStillReleasesItsWaiters() = runTest {
        val gate = ConnectionGate(ConnectionGate.Status.Waiting)
        val (engine, fake) = makeEngine(gate)
        val sending = async { engine.send(tap(RemoteKey.Select)) }
        runCurrent()
        gate.set(ConnectionGate.Status.Open)
        gate.set(ConnectionGate.Status.Waiting)
        sending.await()
        assertEquals(listOf(tap(RemoteKey.Select)), fake.performed)
    }

    @Test
    fun tapsReachTheControllerWithinTheLatencyBudget() = runTest {
        val (engine, fake) = makeEngine()
        val p95 = tapLatency95(count = 500) { engine.send(tap(RemoteKey.Select)) }
        assertTrue(p95 < 30.milliseconds, "$p95")
        assertEquals(500, fake.performs.value)
    }
}
