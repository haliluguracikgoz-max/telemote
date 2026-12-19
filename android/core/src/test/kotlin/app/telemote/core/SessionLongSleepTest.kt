package app.telemote.core

import app.telemote.core.testing.ConnectStep
import app.telemote.core.testing.FakePairing
import app.telemote.core.testing.FakePresence
import app.telemote.core.testing.FakeTVController
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * The phone slept for an hour. Only Android has these tests: there every delay stands still in deep
 * sleep, while the session manager's clock goes on. Nothing from before the sleep may hold up the
 * session after it, happen twice, or reach the TV an hour late.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionLongSleepTest {
    private val mac = checkNotNull(MacAddress.parse("02:00:00:00:00:48"))

    // The connection

    @Test
    fun aConnectedTVIsConnectedAgainOnce() = runTest {
        val phone = Phone(this)
        val (manager, fake) = phone.harness.connected()
        manager.enterBackground()
        advance(60.seconds)
        phone.sleepForAnHour()
        assertTrue(manager.state.value.isConnected)
        manager.enterForeground()
        runCurrent()
        assertTrue(manager.state.value.isConnected)
        assertEquals(2, fake.connects.value)
        val closed = fake.disconnects.value
        // The timer from before the sleep had four minutes left. It leaves the new connection alone.
        advance(600.seconds)
        assertTrue(manager.state.value.isConnected)
        assertEquals(2, fake.connects.value)
        assertEquals(closed, fake.disconnects.value)
    }

    /** The timer from before the sleep had four minutes left. It does not end the next stay early. */
    @Test
    fun theNextTimeInTheBackgroundIsNotShorter() = runTest {
        val phone = Phone(this)
        val (manager, fake) = phone.harness.connected()
        manager.enterBackground()
        advance(60.seconds)
        phone.sleepForAnHour()
        manager.enterForeground()
        runCurrent()
        manager.enterBackground()
        advance(299.seconds)
        assertTrue(manager.state.value.isConnected)
        advance(1.seconds)
        assertEquals(ConnectionState.Disconnected, manager.state.value.connection)
        assertEquals(2, fake.connects.value)
    }

    @Test
    fun aDropNoticedAfterTheSleepWaitsForTheForeground() = runTest {
        val phone = Phone(this)
        val (manager, fake) = phone.harness.connected()
        manager.enterBackground()
        phone.sleepForAnHour()
        fake.simulateDrop()
        runCurrent()
        assertEquals(ConnectionState.Disconnected, manager.state.value.connection)
        manager.enterForeground()
        runCurrent()
        assertTrue(manager.state.value.isConnected)
        expectNoAttempt(fake)
        assertEquals(2, fake.connects.value)
    }

    // What the session was trying

    /** The user is back: the first attempt does not wait for the rest of a pause from an hour ago. */
    @ParameterizedTest
    @EnumSource(Trying::class)
    fun triesAtOnceWhenTheAppIsOpenAgain(trying: Trying) = runTest {
        val phone = Phone(this)
        val (manager, fake, waiting) = pausedWhile(trying, phone, then = listOf(ConnectStep.Succeed))
        manager.enterBackground()
        phone.sleepForAnHour()
        val before = fake.connects.value
        manager.enterForeground()
        runCurrent()
        assertTrue(manager.state.value.isConnected)
        assertEquals(before + 1, fake.connects.value)
        // Only once: nothing happens when the old pause would have ended.
        expectNoAttempt(fake)
        assertTrue(manager.state.value.isConnected)
        // Whoever still waited hears that another attempt took over, which no screen shows as a failure.
        if (waiting != null) assertEquals(TVError.Cancelled, waiting.await().exceptionOrNull())
    }

    /** The TV may be off again since then. It must not switch on by surprise. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun anOldWakeDoesNotSwitchTheTVOn(isAwakeBefore: Boolean) = runTest {
        val phone = Phone(this)
        val (manager, fake) = pausedWhile(Trying.ToWakeIt, phone, then = failures(2))
        assertEquals(2, phone.harness.waker.wakes.value)
        manager.enterBackground()
        phone.sleepForAnHour()
        // A notification wakes the phone before the user does, and the rest of the old pause passes.
        if (isAwakeBefore) expectPause(fake, 2.seconds)
        manager.enterForeground()
        runCurrent()
        assertEquals(if (isAwakeBefore) 4 else 3, fake.connects.value)
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        expectNoAttempt(fake)
        assertEquals(2, phone.harness.waker.wakes.value)
    }

    /** The user looked at another app for a moment, and still waits for the TV. */
    @Test
    fun aWakeGoesOnAfterAShortTimeAway() = runTest {
        val phone = Phone(this)
        val (manager, fake, waking) = pausedWhile(Trying.ToWakeIt, phone, then = failures(1) + ConnectStep.Succeed)
        manager.enterBackground()
        advance(1.seconds)
        manager.enterForeground()
        expectPause(fake, 1.seconds)
        assertEquals(3, phone.harness.waker.wakes.value)
        expectPause(fake, 2.seconds)
        assertTrue(manager.state.value.isConnected)
        assertEquals(Result.success(Unit), waking?.await())
    }

    /** An hour ago it was starting up. That says nothing about how long it takes this time. */
    @Test
    fun aTVThatStartsUpGetsItsWholeTimeAgain() = runTest {
        val phone = Phone(this)
        val (manager, fake) = phone.harness.connected(
            configuration = testingConfiguration(attempts = 1).copy(startupWindow = 10.seconds),
        )
        fake.script(failures(6, TVError.ConnectionRefused) + ConnectStep.Succeed)
        fake.simulateDrop()
        runCurrent()
        expectPauses(fake, 1, 3)
        manager.enterBackground()
        phone.sleepForAnHour()
        manager.enterForeground()
        runCurrent()
        assertEquals(4, fake.connects.value)
        expectPauses(fake, 3, 3, 3, 3)
        assertTrue(manager.state.value.isConnected)
    }

    /** Right after the phone woke up, an attempt may fail because its Wi-Fi is not back yet. */
    @Test
    fun theTVIsNotCalledUnreachableAtOnce() = runTest {
        val phone = Phone(this, FakePresence(isAnnouncing = true))
        val (manager, fake) = pausedWhile(Trying.AfterOpeningTheApp, phone, then = failures(5))
        manager.enterBackground()
        phone.sleepForAnHour()
        manager.enterForeground()
        runCurrent()
        val shown = connections(manager, until = UNREACHABLE)
        // The 8 s begin when the app is open again.
        expectPauses(fake, 1, 2, 3, 3)
        assertEquals((1..5).map { ConnectionState.Reconnecting(it) } + UNREACHABLE, shown.await())
    }

    // What waits for the user

    /** The app never takes the TV's prompt away, and never asks for approval again by itself (#21). */
    @Test
    fun aPromptOnTheTVIsLeftAlone() = runTest {
        val phone = Phone(this)
        val (manager, fake) = phone.harness.connected()
        fake.script(listOf(ConnectStep.Hang))
        fake.simulateDrop()
        runCurrent()
        expectPause(fake, 1.seconds)
        fake.publishState(ControllerState(connection = ASKING))
        runCurrent()
        manager.enterBackground()
        phone.sleepForAnHour()
        manager.enterForeground()
        runCurrent()
        assertEquals(ASKING, manager.state.value.connection)
        assertEquals(2, fake.connects.value)
        fake.finishConnect()
        runCurrent()
        assertTrue(manager.state.value.isConnected)
    }

    @Test
    fun aPairingScreenKeepsItsAttempt() = runTest {
        val phone = Phone(this)
        val device = sampleDevice()
        val fake = FakeTVController(device, steps = listOf(ConnectStep.Hang))
        phone.harness.factory.register(fake)
        val manager = phone.harness.makeManager()
        val pairing = attempt { manager.connect(device, FakePairing()) }
        runCurrent()
        manager.enterBackground()
        phone.sleepForAnHour()
        manager.enterForeground()
        runCurrent()
        assertEquals(1, fake.connects.value)
        fake.finishConnect()
        assertTrue(pairing.await().isSuccess)
    }

    // What the user pressed. The phone may fall asleep before the app hears that it is in the background.

    /** Nobody wants the TV to switch off because of a key press from an hour ago. */
    @Test
    fun anOldCommandNeverReachesTheTV() = runTest {
        val phone = Phone(this)
        val (manager, fake) = phone.harness.connected()
        fake.simulateDrop()
        runCurrent()
        val pressing = attempt { manager.send(Command.PowerOff) }
        runCurrent()
        phone.sleepForAnHour()
        // Connected again within the 2 s that a command waits, which stood still as well.
        expectPause(fake, 1.seconds)
        assertTrue(manager.state.value.isConnected)
        assertEquals(TVError.TimedOut, pressing.await().exceptionOrNull())
        assertTrue(fake.performed.isEmpty())
    }

    /** A press whose end got lost must not turn the volume up in the middle of the night. */
    @Test
    fun aHeldKeyIsOver() = runTest {
        val phone = Phone(this)
        val (manager, fake) = phone.harness.connected()
        manager.keyDown(RemoteKey.VolumeUp)
        advance(1.seconds)
        val taps = fake.performed.size
        assertTrue(taps > 1)
        phone.sleepForAnHour()
        advance(60.seconds)
        assertEquals(taps, fake.performed.size)
    }

    // The TV's announcements

    @Test
    fun anAnswerThatCameAnHourLaterKeepsThePace() = runTest {
        val presence = FakePresence()
        val phone = Phone(this, presence)
        val (manager, fake) = phone.harness.asleep(
            sampleDevice(),
            failures(2) + ConnectStep.Succeed,
            testingConfiguration(attempts = 1, keepsTrying = true),
        )
        val answer = presence.holdNextAnswer()
        expectPause(fake, 2.seconds)
        assertTrue(manager.isWaitingForPresence)
        phone.sleepForAnHour()
        answer.resume()
        runCurrent()
        // The pause is long over. The one after it has its normal length again.
        assertEquals(3, fake.connects.value)
        expectPause(fake, 8.seconds)
        assertTrue(manager.state.value.isConnected)
    }

    /** What the session was trying, in a pause of 2 s after a failed attempt, when the phone fell asleep. */
    enum class Trying {
        ToConnect,
        AfterOpeningTheApp,
        AfterADrop,
        ToWakeIt,
    }

    /** [waiting] is the result of the call that still waits for the connection, if there is one. */
    private data class Paused(
        val manager: SessionManager,
        val fake: FakeTVController,
        val waiting: Deferred<Result<Unit>>? = null,
    )

    private suspend fun TestScope.pausedWhile(trying: Trying, phone: Phone, then: List<ConnectStep>): Paused {
        val device = sampleDevice(mac = mac)
        when (trying) {
            Trying.ToConnect -> {
                val fake = FakeTVController(device, steps = failures(2) + then)
                phone.harness.factory.register(fake)
                val manager = phone.harness.makeManager()
                val connecting = attempt { manager.connect(device) }
                runCurrent()
                expectPause(fake, 1.seconds)
                return Paused(manager, fake, connecting)
            }
            Trying.AfterOpeningTheApp -> {
                val (manager, fake) = phone.harness.connected(device)
                manager.enterBackground()
                fake.script(failures(2) + then)
                fake.simulateDrop()
                runCurrent()
                manager.enterForeground()
                runCurrent()
                expectPause(fake, 1.seconds)
                return Paused(manager, fake)
            }
            Trying.AfterADrop -> {
                val (manager, fake) = phone.harness.connected(device)
                fake.script(failures(1) + then)
                fake.simulateDrop()
                runCurrent()
                expectPause(fake, 1.seconds)
                return Paused(manager, fake)
            }
            Trying.ToWakeIt -> {
                val (manager, fake) = phone.harness.asleep(device, failures(1) + then)
                val waking = attempt { manager.wake() }
                runCurrent()
                expectPause(fake, 2.seconds)
                return Paused(manager, fake, waking)
            }
        }
    }

    /** A phone whose clock goes on while it sleeps, unlike the delays of [test]. */
    private class Phone(test: TestScope, presence: TVPresence? = null) {
        private val time = SkewedTimeSource(test.testScheduler)
        val harness = SessionHarness(test, presence, time)

        fun sleepForAnHour() {
            time.skew += 1.hours
        }
    }

    private companion object {
        val UNREACHABLE = ConnectionState.Failed(TVError.Unreachable)
        val ASKING = ConnectionState.Pairing(PairingPrompt.AcceptOnTV)
    }
}
