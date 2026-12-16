package app.telemote.protocols.support

import app.telemote.transport.TransportError
import kotlin.test.assertEquals
import kotlin.time.AbstractLongTimeSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** Ported from the "Keep-alive supervisor" suite of ProtocolSupportTests/ConnectionHelperTests.swift. */
@OptIn(ExperimentalCoroutinesApi::class)
class KeepAliveSupervisorTest {
    @Test
    fun pingsEveryIntervalWhileTheTVAnswers() = runTest {
        var pings = 0
        var timeouts = 0
        val supervisor = KeepAliveSupervisor(
            backgroundScope,
            interval = 10.seconds,
            timeout = 15.seconds,
            timeSource = testScheduler.timeSource,
            ping = { pings += 1 },
            onTimeout = { timeouts += 1 },
        )
        supervisor.start()
        runCurrent()
        for (round in 1..4) {
            advance(10.seconds)
            assertEquals(round, pings)
            supervisor.noteActivity()
        }
        supervisor.stop()
        advance(60.seconds)
        assertEquals(4, pings)
        assertEquals(0, timeouts)
    }

    @Test
    fun silenceTriggersTheTimeoutOnce() = runTest {
        var timeouts = 0
        val supervisor = KeepAliveSupervisor(
            backgroundScope,
            interval = 5.seconds,
            timeout = 16.seconds,
            timeSource = testScheduler.timeSource,
            onTimeout = { timeouts += 1 },
        )
        supervisor.start()
        runCurrent()
        repeat(3) { advance(5.seconds) }
        assertEquals(0, timeouts)
        advance(5.seconds)
        assertEquals(1, timeouts)
        advance(60.seconds)
        assertEquals(1, timeouts)
    }

    @Test
    fun messagesFromTheTVKeepTheConnectionAlive() = runTest {
        var timeouts = 0
        val supervisor = KeepAliveSupervisor(
            backgroundScope,
            interval = 5.seconds,
            timeout = 16.seconds,
            timeSource = testScheduler.timeSource,
            onTimeout = { timeouts += 1 },
        )
        supervisor.start()
        runCurrent()
        repeat(10) {
            supervisor.noteActivity()
            advance(5.seconds)
        }
        supervisor.stop()
        assertEquals(0, timeouts)
    }

    @Test
    fun aLateCheckWaitsOneMoreIntervalForQueuedMessages() = runTest {
        var timeouts = 0
        val time = SkewedTimeSource(testScheduler)
        val supervisor = KeepAliveSupervisor(
            backgroundScope,
            interval = 2.seconds,
            timeout = 16.seconds,
            timeSource = time,
            onTimeout = { timeouts += 1 },
        )
        supervisor.start()
        runCurrent()
        // This process ran late (busy, or frozen in the background): the first check comes 20 s on.
        time.skew += 18.seconds
        advance(2.seconds)
        assertEquals(0, timeouts)
        // The TV's messages queued meanwhile arrive before the next check.
        supervisor.noteActivity()
        advance(2.seconds)
        supervisor.stop()
        assertEquals(0, timeouts)
    }

    @Test
    fun aLateCheckStillFindsADeadConnection() = runTest {
        var timeouts = 0
        val time = SkewedTimeSource(testScheduler)
        val supervisor = KeepAliveSupervisor(
            backgroundScope,
            interval = 2.seconds,
            timeout = 16.seconds,
            timeSource = time,
            onTimeout = { timeouts += 1 },
        )
        supervisor.start()
        runCurrent()
        time.skew += 18.seconds
        advance(2.seconds)
        assertEquals(0, timeouts)
        // Nothing arrives: the next check, on time, judges the silence.
        advance(2.seconds)
        assertEquals(1, timeouts)
    }

    @Test
    fun aFailingPingTriggersTheTimeout() = runTest {
        var timeouts = 0
        val supervisor = KeepAliveSupervisor(
            backgroundScope,
            interval = 10.seconds,
            timeout = 15.seconds,
            timeSource = testScheduler.timeSource,
            ping = { throw TransportError.Closed },
            onTimeout = { timeouts += 1 },
        )
        supervisor.start()
        runCurrent()
        advance(10.seconds)
        assertEquals(1, timeouts)
        advance(60.seconds)
        assertEquals(1, timeouts)
    }

    @Test
    fun stopCancelsTheWatch() = runTest {
        var timeouts = 0
        val supervisor = KeepAliveSupervisor(
            backgroundScope,
            interval = 5.seconds,
            timeout = 5.seconds,
            timeSource = testScheduler.timeSource,
            onTimeout = { timeouts += 1 },
        )
        supervisor.start()
        runCurrent()
        supervisor.stop()
        advance(60.seconds)
        assertEquals(0, timeouts)
    }

    /** An adapter's timeout handler stops the supervisor and then closes its socket: both happen. */
    @Test
    fun theTimeoutHandlerMayStopTheSupervisorAndFinish() = runTest {
        var closed = false
        lateinit var supervisor: KeepAliveSupervisor
        supervisor = KeepAliveSupervisor(
            backgroundScope,
            interval = 5.seconds,
            timeout = 5.seconds,
            timeSource = testScheduler.timeSource,
            onTimeout = {
                supervisor.stop()
                kotlinx.coroutines.delay(1.seconds)
                closed = true
            },
        )
        supervisor.start()
        runCurrent()
        advance(5.seconds)
        advance(1.seconds)
        assertEquals(true, closed)
    }

    @Test
    fun restartingStartsTheSilenceTimerAgain() = runTest {
        var timeouts = 0
        val supervisor = KeepAliveSupervisor(
            backgroundScope,
            interval = 5.seconds,
            timeout = 10.seconds,
            timeSource = testScheduler.timeSource,
            onTimeout = { timeouts += 1 },
        )
        supervisor.start()
        runCurrent()
        advance(5.seconds)
        supervisor.start()
        runCurrent()
        advance(5.seconds)
        assertEquals(0, timeouts)
        advance(5.seconds)
        assertEquals(1, timeouts)
    }

    private fun TestScope.advance(duration: Duration) {
        testScheduler.advanceTimeBy(duration)
        runCurrent()
    }
}

/** The test scheduler's time plus [skew]: time that passed while this process was not running. */
@OptIn(ExperimentalCoroutinesApi::class)
class SkewedTimeSource(
    private val scheduler: TestCoroutineScheduler,
) : AbstractLongTimeSource(DurationUnit.MILLISECONDS) {
    var skew: Duration = Duration.ZERO

    override fun read(): Long = scheduler.currentTime + skew.inWholeMilliseconds
}
