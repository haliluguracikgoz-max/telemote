package app.telemote.core

import app.telemote.core.testing.ConnectStep
import app.telemote.core.testing.FakePresence
import app.telemote.core.testing.FakeTVController
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * Ported from RemoteCoreTests/SessionPresenceTests.swift. A TV that does not answer but announces itself
 * is on, not asleep (#28): the session says so, not for a hiccup, and tries again every 3 s until the TV
 * answers or goes silent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionPresenceTest {
    private val presence = FakePresence(isAnnouncing = true)
    private val select = Command.Key(RemoteKey.Select, KeyAction.Tap)

    @Test
    fun theAppSaysSoAfter8SecondsAndTriesEvery3() {
        val configuration = SessionManager.Configuration()
        assertEquals(8.seconds, configuration.unreachableDelay)
        assertEquals(3.seconds, configuration.awakeRetryInterval)
    }

    // While the session connects

    @Test
    fun saysSoWhenTheSecondAttemptFails() = runTest {
        val harness = harness()
        val device = sampleDevice()
        val fake = FakeTVController(device, steps = listOf(ConnectStep.Hang, ConnectStep.Hang))
        harness.factory.register(fake)
        val manager = harness.makeManager(testingConfiguration(initialBackoff = 250.milliseconds))
        val connecting = attempt { manager.connect(device) }
        runCurrent()
        timeOut(fake, after = 5.seconds)
        expectPause(fake, 250.milliseconds)
        // The question runs beside the second attempt, so its answer is there when that one fails.
        assertEquals(1, presence.questions.value)
        assertEquals(ConnectionState.Reconnecting(2), manager.state.value.connection)
        timeOut(fake, after = 5.seconds)
        assertEquals(UNREACHABLE, manager.state.value.connection)
        assertEquals(TVError.Unreachable, connecting.await().exceptionOrNull())
        assertEquals(10_250L, testScheduler.currentTime)
        assertEquals(listOf(device), presence.asked)
        // It is not about the pairing (#21), and a command says why it goes nowhere.
        assertFalse(manager.state.value.needsPairing)
        assertEquals(TVError.Unreachable, assertFailsWith<TVError> { manager.send(select) })
    }

    @Test
    fun doesNotSaySoForAHiccup() = runTest {
        val (manager, fake) = harness().connected()
        fake.script(failures(4))
        val shown = connections(manager, until = UNREACHABLE)
        fake.simulateDrop()
        runCurrent()
        // The attempts fail at once, 1, 3, 6 and 9 s after the drop. No pause is longer than 3 s, because
        // the TV is on.
        expectPauses(fake, 1, 2, 3, 3)
        assertEquals(drop(attempts = 4, end = UNREACHABLE), shown.await())
        assertEquals(9_000L, testScheduler.currentTime)
    }

    /**
     * Nothing changes without a presence check, and nothing for a TV that stays silent either: the wait
     * for the answers takes no extra time.
     */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun aSilentTVLooksAsleepAtTheSameTime(canAsk: Boolean) = runTest {
        presence.isAnnouncing = false
        val (manager, fake) = SessionHarness(this, presence.takeIf { canAsk }).connected()
        fake.script(failures(6))
        val shown = connections(manager, until = ConnectionState.Asleep)
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 2, 4, 8, 8, 8)
        assertEquals(drop(attempts = 6, end = ConnectionState.Asleep), shown.await())
        assertEquals(31_000L, testScheduler.currentTime)
        // Neither with the first attempt, nor with the last: the screen would wait for the answer.
        assertEquals(if (canAsk) 4 else 0, presence.questions.value)
    }

    /** On Android the app's check may fail: no Wi-Fi, no permission, a timeout of its own. */
    @ParameterizedTest
    @EnumSource(Fault::class)
    fun aCheckThatFailsHeardNothing(fault: Fault) = runTest {
        val failing = object : TVPresence {
            override suspend fun isAnnouncing(device: TVDevice): Boolean = fault.happen()
        }
        val (manager, fake) = SessionHarness(this, failing).connected()
        fake.script(failures(6))
        val shown = connections(manager, until = ConnectionState.Asleep)
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 2, 4, 8, 8, 8)
        assertEquals(drop(attempts = 6, end = ConnectionState.Asleep), shown.await())
    }

    @Test
    fun theWaitForTheAnswerIsPartOfThePause() = runTest {
        val (manager, fake) = harness().connected()
        fake.script(failures(2) + ConnectStep.Succeed)
        val answer = presence.holdNextAnswer()
        presence.isAnnouncing = false
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 2)
        assertTrue(manager.isWaitingForPresence)
        // The pause of 4 s began when the attempt failed.
        advance(3.seconds)
        answer.resume()
        expectPause(fake, 1.seconds)
        assertTrue(manager.state.value.isConnected)
        assertEquals(7_000L, testScheduler.currentTime)
    }

    @Test
    fun aQuestionOutlivesAnAttemptThatFailsAtOnce() = runTest {
        val harness = harness()
        val device = sampleDevice()
        val fake = FakeTVController(device, steps = failures(5))
        harness.factory.register(fake)
        val manager = harness.makeManager(testingConfiguration(initialBackoff = 250.milliseconds))
        val connecting = attempt { manager.connect(device) }
        runCurrent()
        // The second attempt asks, 0.25 s after the first. Nobody needs the answer until the pause would
        // be longer than 3 s, so the next three attempts do not ask again.
        for (pause in listOf(250, 500, 1_000, 2_000)) expectPause(fake, pause.milliseconds)
        assertEquals(1, presence.questions.value)
        expectPause(fake, 3.seconds)
        assertTrue(manager.state.value.isConnected)
        assertTrue(connecting.await().isSuccess)
    }

    @Test
    fun anOldAnswerDoesNotCount() = runTest {
        val harness = harness()
        val device = sampleDevice()
        val fake = FakeTVController(device, otherwise = ConnectStep.Hang)
        harness.factory.register(fake)
        val manager = harness.makeManager(testingConfiguration(initialBackoff = 250.milliseconds))
        val connecting = attempt { manager.connect(device) }
        runCurrent()
        timeOut(fake, after = 2_400.milliseconds)
        expectPause(fake, 250.milliseconds)
        assertEquals(1, presence.questions.value)
        timeOut(fake, after = 2_400.milliseconds)
        expectPause(fake, 500.milliseconds)
        timeOut(fake, after = 2_400.milliseconds)
        // The TV is switched off. Its "yes" is more than 5 s old when the next attempt starts.
        presence.isAnnouncing = false
        expectPause(fake, 1.seconds)
        timeOut(fake, after = 2_400.milliseconds)
        assertEquals(ConnectionState.Reconnecting(4), manager.state.value.connection)
        assertEquals(2, presence.questions.value)
        manager.disconnect()
        assertEquals(TVError.Cancelled, connecting.await().exceptionOrNull())
    }

    @Test
    fun announcementsThatStartMeanATVThatWasJustSwitchedOn() = runTest {
        presence.isAnnouncing = false
        val (manager, fake) = harness().connected()
        fake.script(failures(5))
        val shown = connections(manager, until = UNREACHABLE)
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 2, 4)
        presence.isAnnouncing = true
        expectPause(fake, 8.seconds)
        // It may answer in a moment, so the session tries once more before it calls it unreachable.
        expectPause(fake, 3.seconds)
        assertEquals(drop(attempts = 5, end = UNREACHABLE), shown.await())
        assertEquals(18_000L, testScheduler.currentTime)
    }

    @Test
    fun announcementsThatStopLeadBackToTheBackoff() = runTest {
        val (manager, fake) = harness().connected()
        fake.script(failures(6))
        val shown = connections(manager, until = ConnectionState.Asleep)
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 2)
        presence.isAnnouncing = false
        expectPauses(fake, 3, 8, 8, 8)
        assertEquals(drop(attempts = 6, end = ConnectionState.Asleep), shown.await())
    }

    @Test
    fun announcementsThatStopAfterTheLastAttemptEndTheRun() = runTest {
        val (manager, fake) = harness().connected(configuration = testingConfiguration(attempts = 2))
        fake.script(failures(3))
        val shown = connections(manager, until = ConnectionState.Asleep)
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 2)
        // Out of attempts, but the TV is on: one more, and then it is silent.
        presence.isAnnouncing = false
        expectPause(fake, 3.seconds)
        assertEquals(drop(attempts = 3, end = ConnectionState.Asleep), shown.await())
        expectNoAttempt(fake)
    }

    @Test
    fun tryAgainForgetsTheSilenceBefore() = runTest {
        presence.isAnnouncing = false
        val (manager, fake) = harness().connected(configuration = testingConfiguration(attempts = 2))
        fake.script(failures(7))
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 2)
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        // Switched on since then, but it cannot be reached.
        presence.isAnnouncing = true
        val trying = attempt { manager.reconnect() }
        runCurrent()
        expectPauses(fake, 1, 3, 3, 3)
        assertEquals(UNREACHABLE, manager.state.value.connection)
        assertEquals(TVError.Unreachable, trying.await().exceptionOrNull())
    }

    // While the session keeps trying

    @Test
    fun triesAgainEvery3SecondsUntilTheTVAnswers() = runTest {
        val harness = harness()
        val (manager, fake) = unreachable(
            harness,
            then = listOf(TVError.Unreachable, TVError.TimedOut, TVError.Unreachable).map { ConnectStep.Fail(it) } +
                ConnectStep.Succeed,
        )
        val shown = connections(manager, until = ConnectionState.Connected)
        expectPauses(fake, 3, 3, 3, 3)
        // No flicker while it tries, no prompt on the TV, and no wake signal: the TV is on.
        assertEquals(listOf(UNREACHABLE, ConnectionState.Connected), shown.await())
        assertFalse(true in fake.pairingFlags)
        assertEquals(0, harness.waker.wakes.value)
    }

    @Test
    fun theWaitForTheAnswerIsPartOfThisPauseToo() = runTest {
        presence.isAnnouncing = false
        val (manager, fake) = harness().asleep(
            sampleDevice(),
            failures(1) + ConnectStep.Succeed,
            testingConfiguration(attempts = 1, keepsTrying = true),
        )
        val answer = presence.holdNextAnswer()
        expectPause(fake, 2.seconds)
        assertTrue(manager.isWaitingForPresence)
        // The pause of 4 s began when the attempt failed.
        advance(3.seconds)
        answer.resume()
        expectPause(fake, 1.seconds)
        assertTrue(manager.state.value.isConnected)
    }

    @Test
    fun aTVThatGoesSilentLooksAsleep() = runTest {
        val (manager, fake) = unreachable(harness(), then = failures(2) + ConnectStep.Succeed)
        val shown = connections(manager, until = ConnectionState.Connected)
        presence.isAnnouncing = false
        // The user may be restarting it, so the backoff starts over.
        expectPauses(fake, 3, 1, 2)
        assertEquals(listOf(UNREACHABLE, ConnectionState.Asleep, ConnectionState.Connected), shown.await())
    }

    @Test
    fun aTVThatComesOnButDoesNotAnswerIsNotAsleepAnyMore() = runTest {
        presence.isAnnouncing = false
        val (manager, fake) = harness().asleep(
            sampleDevice(),
            failures(3) + ConnectStep.Succeed,
            testingConfiguration(attempts = 1, keepsTrying = true),
        )
        val shown = connections(manager, until = ConnectionState.Connected)
        expectPause(fake, 2.seconds)
        presence.isAnnouncing = true
        expectPause(fake, 4.seconds)
        // Just switched on, so it may answer in a moment.
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        expectPauses(fake, 3, 3)
        assertEquals(listOf(ConnectionState.Asleep, UNREACHABLE, ConnectionState.Connected), shown.await())
    }

    @Test
    fun aTVThatStartsUpIsNeverCalledUnreachable() = runTest {
        presence.isAnnouncing = false
        val (manager, fake) = harness().asleep(
            sampleDevice(),
            failures(2) + ConnectStep.Succeed,
            testingConfiguration(attempts = 1, keepsTrying = true),
        )
        val shown = connections(manager, until = ConnectionState.Connected)
        expectPause(fake, 2.seconds)
        presence.isAnnouncing = true
        expectPauses(fake, 4, 3)
        assertEquals(listOf(ConnectionState.Asleep, ConnectionState.Connected), shown.await())
    }

    @Test
    fun aTVThatAnswersSomethingIsNotUnreachable() = runTest {
        val answer = TVError.ProtocolViolation("bad frame")
        val (manager, fake) = unreachable(harness(), then = listOf(ConnectStep.Fail(answer), ConnectStep.Succeed))
        val shown = connections(manager, until = ConnectionState.Connected)
        expectPauses(fake, 3, 4)
        assertEquals(
            listOf(UNREACHABLE, ConnectionState.Failed(answer), ConnectionState.Connected),
            shown.await(),
        )
    }

    @Test
    fun aTVThatRefusesIsStartingUp() = runTest {
        val (manager, fake) = unreachable(
            harness(),
            then = listOf(ConnectStep.Fail(TVError.ConnectionRefused), ConnectStep.Succeed),
        )
        val shown = connections(manager, until = ConnectionState.Connected)
        expectPauses(fake, 3, 1)
        assertEquals(
            listOf(UNREACHABLE, ConnectionState.Reconnecting(1), ConnectionState.Connected),
            shown.await(),
        )
    }

    @Test
    fun aRefusalStillMeansTheLostPairing() = runTest {
        val (manager, fake) = unreachable(harness(), then = listOf(ConnectStep.Fail(TVError.Unauthorized)))
        expectPause(fake, 3.seconds)
        assertEquals(ConnectionState.Failed(TVError.Unauthorized), manager.state.value.connection)
        assertTrue(manager.state.value.needsPairing)
        assertEquals(6, fake.connects.value)
        expectNoAttempt(fake)
    }

    /** How a check fails. */
    enum class Fault {
        NoNetwork,
        OwnTimeout,
        ;

        suspend fun happen(): Boolean = when (this) {
            NoNetwork -> throw IOException("no network")
            OwnTimeout -> withTimeout(1.milliseconds) { awaitCancellation() }
        }
    }

    private fun TestScope.harness() = SessionHarness(this, presence)

    /**
     * A session that lost its TV and cannot reach it, while the TV announces itself. Its two attempts run
     * out after 3 s, which is too early to say so: it goes on until 9 s. [then] scripts the connects after
     * that.
     */
    private suspend fun TestScope.unreachable(
        harness: SessionHarness,
        then: List<ConnectStep>,
    ): Pair<SessionManager, FakeTVController> {
        val (manager, fake) = harness.connected(
            configuration = testingConfiguration(attempts = 2, keepsTrying = true),
        )
        fake.script(failures(4) + then)
        val shown = connections(manager, until = UNREACHABLE)
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 2, 3, 3)
        assertEquals(drop(attempts = 4, end = UNREACHABLE), shown.await())
        return manager to fake
    }

    /** The attempt in progress, which hangs, runs into a timeout. */
    private fun TestScope.timeOut(fake: FakeTVController, after: Duration) {
        advance(after)
        fake.failConnect(TVError.TimedOut)
        runCurrent()
    }

    /** What the session shows from a drop until it gives up: [attempts], then [end]. */
    private fun drop(attempts: Int, end: ConnectionState): List<ConnectionState> =
        listOf(ConnectionState.Connected) + (1..attempts).map { ConnectionState.Reconnecting(it) } + end

    private companion object {
        val UNREACHABLE = ConnectionState.Failed(TVError.Unreachable)
    }
}
