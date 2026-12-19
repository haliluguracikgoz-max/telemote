package app.telemote.core

import app.telemote.core.testing.ConnectStep
import app.telemote.core.testing.FakePresence
import app.telemote.core.testing.FakeTVController
import app.telemote.core.testing.Suspension
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * Ported from RemoteCoreTests/SessionPresenceLifecycleTests.swift. When the session listens for a TV that
 * does not answer (#28), and what its announcements mean after a power off, in the background and at the
 * end of a wake.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionPresenceLifecycleTest {
    private val presence = FakePresence(isAnnouncing = true)
    private val mac = checkNotNull(MacAddress.parse("02:00:00:00:00:28"))

    // Power off

    @Test
    fun aTVSwitchedOffFromTheAppStaysAsleep() = runTest {
        val (manager, fake) = harness().connected(configuration = KEEPS_TRYING)
        manager.send(Command.PowerOff)
        fake.script(failures(5))
        val shown = connections(manager, until = UNREACHABLE)
        fake.simulateDrop()
        runCurrent()
        // It announces itself a little longer, which means nothing: the normal backoff.
        expectPauses(fake, 2, 4)
        presence.isAnnouncing = false
        expectPause(fake, 8.seconds)
        // Switched on again with its own remote.
        presence.isAnnouncing = true
        expectPauses(fake, 8, 3)
        assertEquals(listOf(ConnectionState.Connected, ConnectionState.Asleep, UNREACHABLE), shown.await())
        assertEquals(5, presence.questions.value)
    }

    @Test
    fun aTVSwitchedOffFromTheAppStaysAsleepOnForeground() = runTest {
        val (manager, fake) = harness().connected(configuration = testingConfiguration(attempts = 3))
        manager.send(Command.PowerOff)
        fake.script(failures(3))
        fake.simulateDrop()
        runCurrent()
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        manager.enterBackground()
        manager.enterForeground()
        assertEquals(ConnectionState.Reconnecting(1), manager.state.value.connection)
        val shown = connections(manager, until = ConnectionState.Asleep)
        runCurrent()
        expectPauses(fake, 1, 2)
        assertFalse(UNREACHABLE in shown.await())
        assertEquals(3_000L, testScheduler.currentTime)
    }

    @Test
    fun aTVThatSaysItWasSwitchedOffLooksAsleep() = runTest {
        val (manager, fake) = harness().connected(configuration = testingConfiguration(attempts = 4))
        fake.script(failures(4))
        val shown = connections(manager, until = ConnectionState.Asleep)
        // With its own remote: the adapter heard it from the TV, which announces itself a little longer.
        fake.simulateDrop(ConnectionState.Asleep)
        runCurrent()
        expectPauses(fake, 1, 2, 4, 8)
        assertFalse(UNREACHABLE in shown.await())
        assertEquals(15_000L, testScheduler.currentTime)
    }

    @Test
    fun aTVSwitchedOffLongAgoMayBeOnAgain() = runTest {
        val (manager, fake) = harness().connected(configuration = testingConfiguration(attempts = 2))
        manager.send(Command.PowerOff)
        fake.script(failures(5))
        fake.simulateDrop()
        runCurrent()
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        manager.enterBackground()
        advance(300.seconds)
        assertEquals(ConnectionState.Disconnected, manager.state.value.connection)
        manager.enterForeground()
        runCurrent()
        expectPauses(fake, 1, 3, 3, 3)
        assertEquals(UNREACHABLE, manager.state.value.connection)
    }

    /** Switched on again with its own remote before it was silent: the connection says that it is on. */
    @Test
    fun aTVThatCameBackMayBeOutOfReachLater() = runTest {
        val (manager, fake) = harness().connected(configuration = KEEPS_TRYING)
        manager.send(Command.PowerOff)
        fake.script(listOf(ConnectStep.Succeed) + failures(2))
        fake.simulateDrop()
        runCurrent()
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        expectPause(fake, 2.seconds)
        assertTrue(manager.state.value.isConnected)
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 2)
        assertEquals(UNREACHABLE, manager.state.value.connection)
    }

    // Background and Demo TV

    @Test
    fun theBackgroundEndsTheQuestionOfARun() = runTest {
        val (manager, fake) = harness().connected(configuration = testingConfiguration(attempts = 2))
        fake.script(failures(2) + ConnectStep.Succeed)
        presence.holdNextAnswer()
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 2)
        assertTrue(manager.isWaitingForPresence)
        manager.enterBackground()
        runCurrent()
        assertEquals(1, presence.cancellations.value)
        // Without an answer the TV looks asleep, until the foreground tries again.
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        manager.enterForeground()
        runCurrent()
        assertTrue(manager.state.value.isConnected)
        assertEquals(1, presence.questions.value)
    }

    @Test
    fun theBackgroundEndsTheQuestionWhileItKeepsTrying() = runTest {
        val (manager, fake) = harness().asleep(sampleDevice(), failures(1) + ConnectStep.Succeed, KEEPS_TRYING)
        presence.holdNextAnswer()
        runCurrent()
        expectPause(fake, 2.seconds)
        assertTrue(manager.isWaitingForPresence)
        manager.enterBackground()
        runCurrent()
        assertEquals(1, presence.cancellations.value)
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        expectNoAttempt(fake)
        manager.enterForeground()
        runCurrent()
        assertTrue(manager.state.value.isConnected)
    }

    @Test
    fun asksNothingInTheBackground() = runTest {
        val (manager, fake) = harness().connected(configuration = testingConfiguration(attempts = 2))
        fake.script(failures(2))
        fake.simulateDrop()
        runCurrent()
        assertEquals(ConnectionState.Reconnecting(1), manager.state.value.connection)
        manager.enterBackground()
        // The reconnect in progress goes on.
        expectPauses(fake, 1, 2)
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        assertEquals(0, presence.questions.value)
    }

    @Test
    fun theDemoTVIsNeverAskedAbout() = runTest {
        val harness = harness()
        val demo = TVDevice(tvProtocol = TVProtocol.Demo, name = "Demo TV", host = "demo")
        val fake = FakeTVController(demo, steps = failures(2))
        harness.factory.register(fake)
        val manager = harness.makeManager(testingConfiguration(attempts = 2))
        val connecting = attempt { manager.connect(demo) }
        runCurrent()
        expectPause(fake, 1.seconds)
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        assertEquals(TVError.Unreachable, connecting.await().exceptionOrNull())
        assertEquals(0, presence.questions.value)
    }

    // Wake

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun aWakeThatFailsSaysWhetherTheTVIsOn(isAnnouncing: Boolean) = runTest {
        presence.isAnnouncing = isAnnouncing
        val harness = harness()
        val (manager, fake) = harness.asleep(
            sampleDevice(mac = mac),
            failures(3),
            testingConfiguration(attempts = 1, wakeRetryWindow = 6.seconds),
        )
        val waking = attempt { manager.wake() }
        runCurrent()
        for (attempt in 1..3) {
            // Not before the window is over: a TV may announce itself before it accepts connections.
            assertEquals(ConnectionState.Reconnecting(attempt), manager.state.value.connection)
            expectPause(fake, 2.seconds)
        }
        assertEquals(if (isAnnouncing) UNREACHABLE else ConnectionState.Asleep, manager.state.value.connection)
        assertEquals(TVError.Unreachable, waking.await().exceptionOrNull())
        assertEquals(4, harness.waker.wakes.value)
    }

    @Test
    fun turningTheTVOnAgainMakesItsAnnouncementsCount() = runTest {
        val (manager, fake) = harness().connected(
            sampleDevice(mac = mac),
            testingConfiguration(attempts = 1, wakeRetryWindow = 2.seconds),
        )
        manager.send(Command.PowerOff)
        fake.script(failures(1))
        fake.simulateDrop()
        runCurrent()
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        val waking = attempt { manager.send(Command.PowerOn) }
        runCurrent()
        expectPause(fake, 2.seconds)
        assertEquals(UNREACHABLE, manager.state.value.connection)
        assertEquals(TVError.Unreachable, waking.await().exceptionOrNull())
    }

    @Test
    fun aTVThatIsOnGetsNoWakeSignal() = runTest {
        val harness = harness()
        val device = sampleDevice(mac = mac)
        val fake = FakeTVController(device, steps = failures(5))
        harness.factory.register(fake)
        val manager = harness.makeManager(testingConfiguration(attempts = 2, wakesOnConnect = true))
        val connecting = attempt { manager.connect(device) }
        runCurrent()
        expectPauses(fake, 1, 3, 3, 3)
        assertEquals(UNREACHABLE, manager.state.value.connection)
        assertEquals(TVError.Unreachable, connecting.await().exceptionOrNull())
        assertEquals(0, harness.waker.wakes.value)
    }

    // The end of a question

    @Test
    fun aConnectionEndsTheQuestion() = runTest {
        val (manager, fake) = harness().connected()
        fake.script(failures(1) + ConnectStep.Hang)
        presence.holdNextAnswer()
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 2)
        assertEquals(1, presence.questions.value)
        fake.finishConnect()
        runCurrent()
        assertTrue(manager.state.value.isConnected)
        assertEquals(1, presence.cancellations.value)
    }

    @Test
    fun leavingTheTVEndsTheQuestion() = runTest {
        val (manager, fake) = harness().connected(configuration = testingConfiguration(attempts = 2))
        fake.script(failures(2))
        presence.holdNextAnswer()
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 2)
        assertTrue(manager.isWaitingForPresence)
        manager.disconnect()
        runCurrent()
        assertEquals(1, presence.cancellations.value)
        assertEquals(SessionState.IDLE, manager.state.value)
    }

    @Test
    fun tryAgainNeverWaitsForTheAnswer() = runTest {
        val stubborn = StubbornPresence()
        val (manager, fake) = SessionHarness(this, stubborn).connected(
            configuration = testingConfiguration(attempts = 2),
        )
        fake.script(failures(2) + ConnectStep.Succeed)
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 2)
        assertTrue(manager.isWaitingForPresence)
        manager.reconnect()
        assertTrue(manager.state.value.isConnected)
        assertEquals(3_000L, testScheduler.currentTime)
        stubborn.end.resume()
    }

    @Test
    fun theBackgroundNeverWaitsForTheAnswer() = runTest {
        val stubborn = StubbornPresence()
        val (manager, fake) = SessionHarness(this, stubborn).connected(
            configuration = testingConfiguration(attempts = 2),
        )
        fake.script(failures(2))
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 2)
        assertTrue(manager.isWaitingForPresence)
        manager.enterBackground()
        runCurrent()
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        stubborn.end.resume()
    }

    @Test
    fun whatTheAnnouncementsMean() {
        assertEquals(Announcements.Unknown, meaning())
        assertEquals(Announcements.Steady, meaning(true))
        assertEquals(Announcements.Silent, meaning(false))
        assertEquals(Announcements.Starting, meaning(false, true))
        assertEquals(Announcements.Steady, meaning(false, true, true))
        assertEquals(Announcements.Silent, meaning(true, false))
        assertEquals(Announcements.Fading, meaning(true, true, after = Announcements.Fading))
        assertEquals(Announcements.Starting, meaning(true, false, true, after = Announcements.Fading))
    }

    @Test
    fun aNewRunForgetsTheAnnouncementsUnlessTheTVWasSwitchedOff() {
        for (announcements in Announcements.entries - Announcements.Fading) {
            assertEquals(Announcements.Unknown, announcements.forgotten())
        }
        assertEquals(Announcements.Fading, Announcements.Fading.forgotten())
    }

    private fun TestScope.harness() = SessionHarness(this, presence)

    private fun meaning(vararg answers: Boolean, after: Announcements = Announcements.Unknown): Announcements =
        answers.fold(after) { announcements, answer -> announcements.hearing(answer) }

    /** Goes on listening when its caller is cancelled, unlike a good [TVPresence]. */
    private class StubbornPresence : TVPresence {
        val end = Suspension()

        override suspend fun isAnnouncing(device: TVDevice): Boolean {
            withContext(NonCancellable) { end.await() }
            return true
        }
    }

    private companion object {
        val UNREACHABLE = ConnectionState.Failed(TVError.Unreachable)

        /** Keeps trying after one attempt (the app does after six): pauses of 2 s, 4 s, then 8 s. */
        val KEEPS_TRYING = testingConfiguration(attempts = 1, keepsTrying = true)
    }
}
