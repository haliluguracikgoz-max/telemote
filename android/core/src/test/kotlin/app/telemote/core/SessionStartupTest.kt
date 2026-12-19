package app.telemote.core

import app.telemote.core.SessionPersistenceTest.Nudge
import app.telemote.core.testing.ConnectStep
import app.telemote.core.testing.FakePairing
import app.telemote.core.testing.FakePresence
import app.telemote.core.testing.FakeTVController
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * Ported from RemoteCoreTests/SessionStartupTests.swift. A TV that refuses the connection is starting up
 * (#28): the session shows it as reconnecting, not as off, until it accepts the connection or its time is
 * over. Right after the TV was switched off a refusal means nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionStartupTest {
    private val mac = checkNotNull(MacAddress.parse("02:00:00:00:00:28"))

    // While it refuses connections

    @Test
    fun triesEvery3SecondsUntilTheTVAcceptsTheConnection() = runTest {
        val (manager, fake) = SessionHarness(this).connected(configuration = testingConfiguration(attempts = 3))
        fake.script(refusals(5) + ConnectStep.Succeed)
        fake.simulateDrop()
        runCurrent()
        val shown = connections(manager, until = ConnectionState.Connected)
        // Neither the growing backoff, nor the end after 3 attempts.
        expectPauses(fake, 1, 2, 3, 3, 3, 3)
        assertEquals(states(attempts = 6, end = ConnectionState.Connected), shown.await())
    }

    @Test
    fun aTVThatRefusesFor2MinutesHasAProblem() = runTest {
        assertEquals(120.seconds, SessionManager.Configuration().startupWindow)
        val (manager, fake) = SessionHarness(this).connected(configuration = testingConfiguration(keepsTrying = true))
        fake.script(refusals(44) + ConnectStep.Succeed)
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 2)
        repeat(39) { expectPause(fake, 3.seconds) }
        // It refused for the first time 119 s ago, so it gets one more attempt.
        assertEquals(120_000L, testScheduler.currentTime)
        assertEquals(ConnectionState.Reconnecting(41), manager.state.value.connection)
        expectPause(fake, 3.seconds)
        assertEquals(REFUSED, manager.state.value.connection)
        assertFalse(manager.state.value.needsPairing)
        // From then on the normal backoff. More refusals do not bring "reconnecting" back.
        val shown = connections(manager, until = ConnectionState.Connected)
        expectPauses(fake, 8, 8, 8)
        assertEquals(listOf(REFUSED, ConnectionState.Connected), shown.await())
    }

    /** It may be the moment when the TV begins to accept connections. */
    @ParameterizedTest
    @MethodSource("answers")
    fun oneAttemptWithoutAnAnswerIsNotTheEnd(answer: TVError) = runTest {
        val (manager, fake) = SessionHarness(this).connected(configuration = testingConfiguration(attempts = 1))
        fake.script(
            refusals(1) + failures(1) + failures(1, answer) + failures(1, TVError.TimedOut) + ConnectStep.Succeed,
        )
        fake.simulateDrop()
        runCurrent()
        val shown = connections(manager, until = ConnectionState.Connected)
        expectPauses(fake, 1, 3, 3, 3, 3)
        assertEquals(states(attempts = 5, end = ConnectionState.Connected), shown.await())
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun twoAttemptsWithoutAnAnswerMeanTheTVIsOff(canAsk: Boolean) = runTest {
        val harness = SessionHarness(this, if (canAsk) FakePresence() else null)
        val (manager, fake) = harness.connected(configuration = testingConfiguration(attempts = 1))
        fake.script(refusals(1) + failures(2))
        val shown = connections(manager, until = ConnectionState.Asleep)
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 3, 3)
        assertEquals(states(ConnectionState.Connected, attempts = 3, end = ConnectionState.Asleep), shown.await())
    }

    @Test
    fun aTVThatStartsUpIsNotUnreachableYet() = runTest {
        val harness = SessionHarness(this, FakePresence(isAnnouncing = true))
        val (manager, fake) = harness.connected(configuration = SHORT_WINDOW)
        fake.script(refusals(1) + failures(4))
        val shown = connections(manager, until = UNREACHABLE)
        fake.simulateDrop()
        runCurrent()
        // It announces itself but does not answer. Nobody is asked to restart it before its 10 s are over,
        // which began with the refusal 1 s after the drop.
        expectPauses(fake, 1, 3, 3, 3, 3)
        assertEquals(states(ConnectionState.Connected, attempts = 5, end = UNREACHABLE), shown.await())
    }

    // A TV that was off

    @Test
    fun aSleepingTVThatRefusesIsComingBack() = runTest {
        val (manager, fake) = SessionHarness(this).asleep(
            sampleDevice(),
            failures(1) + refusals(2) + ConnectStep.Succeed,
            KEEPS_TRYING,
        )
        val shown = connections(manager, until = ConnectionState.Connected)
        // The second attempt in its sleep is refused, and a reconnect begins.
        expectPauses(fake, 2, 4, 1, 3)
        assertEquals(states(ConnectionState.Asleep, attempts = 2, end = ConnectionState.Connected), shown.await())
    }

    /** It was starting up before, but went off again: the time from back then does not count. */
    @Test
    fun aTVThatWasOffInBetweenGetsItsWholeTimeAgain() = runTest {
        val (manager, fake) = SessionHarness(this).connected(
            configuration = KEEPS_TRYING.copy(startupWindow = 10.seconds),
        )
        fake.script(refusals(1) + failures(4) + refusals(1) + ConnectStep.Succeed)
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 3, 3)
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        val shown = connections(manager, until = ConnectionState.Connected)
        // Refused again 20 s after the first time.
        expectPauses(fake, 2, 4, 8, 1)
        assertEquals(states(ConnectionState.Asleep, attempts = 1, end = ConnectionState.Connected), shown.await())
    }

    /** What the app shows while the user restarts a TV that could not be reached. */
    @Test
    fun aRestartedTVIsOffAndThenComesBack() = runTest {
        val presence = FakePresence(isAnnouncing = true)
        val (manager, fake) = SessionHarness(this, presence).connected(
            configuration = testingConfiguration(attempts = 2, keepsTrying = true),
        )
        fake.script(failures(7) + refusals(3) + ConnectStep.Succeed)
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 2, 3, 3)
        assertEquals(UNREACHABLE, manager.state.value.connection)
        val shown = connections(manager, until = ConnectionState.Connected)
        presence.isAnnouncing = false
        // It goes silent, so the backoff starts over, and the session soon notices that it is back.
        expectPauses(fake, 3, 1, 2, 4)
        // The last of these attempts was refused: a reconnect.
        expectPauses(fake, 1, 2, 3)
        assertEquals(
            states(UNREACHABLE, ConnectionState.Asleep, attempts = 3, end = ConnectionState.Connected),
            shown.await(),
        )
    }

    @ParameterizedTest
    @EnumSource(Nudge::class)
    fun aNudgeTriesATVThatComesBackAtOnce(nudge: Nudge) = runTest {
        val (manager, fake) = SessionHarness(this).asleep(
            sampleDevice(),
            refusals(1) + ConnectStep.Succeed,
            KEEPS_TRYING,
        )
        runCurrent()
        expectPause(fake, 2.seconds)
        assertEquals(ConnectionState.Reconnecting(1), manager.state.value.connection)
        nudge.apply(manager)
        runCurrent()
        assertTrue(manager.state.value.isConnected)
        assertEquals(3, fake.connects.value)
        assertEquals(2_000L, testScheduler.currentTime)
    }

    // A TV that goes off

    /** Until it was silent once. After that a refusal means that it comes back. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun aTVSwitchedOffFromTheAppMayRefuseForAMoment(canAsk: Boolean) = runTest {
        val harness = SessionHarness(this, if (canAsk) FakePresence() else null)
        val (manager, fake) = harness.connected(configuration = KEEPS_TRYING)
        manager.send(Command.PowerOff)
        fake.script(refusals(2) + failures(1) + refusals(1) + ConnectStep.Succeed)
        fake.simulateDrop()
        runCurrent()
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        val shown = connections(manager, until = ConnectionState.Connected)
        expectPauses(fake, 2, 4, 8, 8, 1)
        assertEquals(states(ConnectionState.Asleep, attempts = 1, end = ConnectionState.Connected), shown.await())
    }

    @Test
    fun aTVThatSaysItWasSwitchedOffMayRefuseToo() = runTest {
        val (manager, fake) = SessionHarness(this).connected(configuration = testingConfiguration(attempts = 2))
        fake.script(refusals(2))
        val shown = connections(manager, until = ConnectionState.Asleep)
        // With its own remote: the adapter heard it from the TV.
        fake.simulateDrop(ConnectionState.Asleep)
        runCurrent()
        expectPauses(fake, 1, 2)
        assertEquals(states(ConnectionState.Connected, attempts = 2, end = ConnectionState.Asleep), shown.await())
    }

    /** Once connected it is up, so the refusals from before mean nothing any more. */
    @Test
    fun aTVSwitchedOffSoonAfterItStartedUpIsAsleep() = runTest {
        val (manager, fake) = SessionHarness(this).connected(configuration = KEEPS_TRYING)
        fake.script(refusals(1) + ConnectStep.Succeed + failures(1))
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 3)
        assertTrue(manager.state.value.isConnected)
        manager.send(Command.PowerOff)
        fake.simulateDrop()
        runCurrent()
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        expectPause(fake, 2.seconds)
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
    }

    // When someone waits for the TV

    @Test
    fun aTVThatWokeUpGetsMoreTime() = runTest {
        val harness = SessionHarness(this)
        val (manager, fake) = harness.connected(
            sampleDevice(mac = mac),
            testingConfiguration(attempts = 1, wakeRetryWindow = 6.seconds),
        )
        // Switched off with the app, and on again at once: from now on a refusal counts.
        manager.send(Command.PowerOff)
        fake.script(failures(1) + refusals(4) + ConnectStep.Succeed)
        fake.simulateDrop()
        runCurrent()
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        val waking = attempt { manager.wake() }
        runCurrent()
        expectPauses(fake, 2, 2, 2, 1, 3, 3)
        assertTrue(manager.state.value.isConnected)
        assertTrue(waking.await().isSuccess)
        // No more wake signals once the TV is up.
        assertEquals(4, harness.waker.wakes.value)
    }

    @Test
    fun aWakeEndsWhenTheTVNeverFinishesStarting() = runTest {
        val (manager, fake) = SessionHarness(this).asleep(sampleDevice(mac = mac), refusals(6), SHORT_WINDOW)
        val waking = attempt { manager.wake() }
        runCurrent()
        // Its 10 s began with the first refusal, 2 s after the wake signal.
        expectPauses(fake, 2, 2, 2, 1, 3, 3)
        assertEquals(REFUSED, manager.state.value.connection)
        assertEquals(TVError.ConnectionRefused, waking.await().exceptionOrNull())
    }

    @Test
    fun tryAgainGivesTheTVItsWholeTimeAgain() = runTest {
        val (manager, fake) = SessionHarness(this).connected(configuration = SHORT_WINDOW)
        fake.script(refusals(6) + ConnectStep.Succeed)
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 3, 3, 3, 3)
        assertEquals(REFUSED, manager.state.value.connection)
        val trying = attempt { manager.reconnect() }
        runCurrent()
        expectPause(fake, 3.seconds)
        assertTrue(manager.state.value.isConnected)
        assertTrue(trying.await().isSuccess)
    }

    @Test
    fun thePairingScreenHearsOfTheRefusalAtOnce() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice()
        val fake = FakeTVController(device, steps = refusals(1))
        harness.factory.register(fake)
        val manager = harness.makeManager(testingConfiguration(keepsTrying = true))
        assertEquals(
            TVError.ConnectionRefused,
            assertFailsWith<TVError> { manager.connect(device, FakePairing()) },
        )
        // The screen offers to try again, so the session does not do it by itself.
        assertEquals(REFUSED, manager.state.value.connection)
        expectNoAttempt(fake)
    }

    // The background

    @Test
    fun theBackgroundEndsTheRunWithItsAttempts() = runTest {
        val (manager, fake) = SessionHarness(this).connected(configuration = KEEPS_TRYING)
        fake.script(refusals(2) + ConnectStep.Succeed)
        fake.simulateDrop()
        runCurrent()
        expectPause(fake, 1.seconds)
        manager.enterBackground()
        // The attempt after this pause is the last one.
        expectPause(fake, 3.seconds)
        assertEquals(REFUSED, manager.state.value.connection)
        expectNoAttempt(fake)
        manager.enterForeground()
        runCurrent()
        assertTrue(manager.state.value.isConnected)
        assertEquals(4, fake.connects.value)
    }

    /** The process was frozen between two attempts, so the second one came late. */
    @Test
    fun theTimeInTheBackgroundDoesNotCount() = runTest {
        val harness = SessionHarness(this)
        val time = SkewedTimeSource(testScheduler)
        val device = sampleDevice()
        val fake = FakeTVController(device, steps = refusals(3) + ConnectStep.Succeed)
        harness.factory.register(fake)
        val manager = harness.makeManager(testingConfiguration(attempts = 3), timeSource = time)
        val connecting = attempt { manager.connect(device) }
        runCurrent()
        manager.enterBackground()
        time.skew += 200.seconds
        // The second attempt is refused too, long after the first. The third one is the last, unless the TV
        // gets its whole time again.
        expectPause(fake, 1.seconds)
        manager.enterForeground()
        expectPauses(fake, 2, 3)
        assertTrue(manager.state.value.isConnected)
        assertTrue(connecting.await().isSuccess)
    }

    private fun refusals(count: Int) = failures(count, TVError.ConnectionRefused)

    /** What the session shows: [before], then [attempts] to reconnect, then [end]. */
    private fun states(vararg before: ConnectionState, attempts: Int, end: ConnectionState): List<ConnectionState> =
        before.toList() + (1..attempts).map { ConnectionState.Reconnecting(it) } + end

    companion object {
        private val UNREACHABLE = ConnectionState.Failed(TVError.Unreachable)
        private val REFUSED = ConnectionState.Failed(TVError.ConnectionRefused)

        /** Keeps trying after one attempt (the app does after six): pauses of 2 s, 4 s, then 8 s. */
        private val KEEPS_TRYING = testingConfiguration(attempts = 1, keepsTrying = true)

        /** One attempt, and 10 s for a TV that starts up instead of the app's 2 minutes. */
        private val SHORT_WINDOW =
            testingConfiguration(attempts = 1, wakeRetryWindow = 6.seconds).copy(startupWindow = 10.seconds)

        @JvmStatic
        fun answers(): List<TVError> =
            listOf(TVError.ConnectionRefused, TVError.ProtocolViolation("starting up"))
    }
}
