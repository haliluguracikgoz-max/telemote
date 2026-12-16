// Ported from ios/Packages/Transport/Tests/TransportTests/KeepAliveTests.swift.
package app.telemote.transport

import app.telemote.transport.KeepAliveMonitor.Action
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import org.junit.jupiter.api.Test

class KeepAliveTest {
    private val start = TestTimeSource().markNow()

    private fun at(duration: Duration): ComparableTimeMark = start + duration

    @Test
    fun offByDefault() {
        assertFalse(WebSocketKeepAlive.NONE.isEnabled)
        assertNull(WebSocketKeepAlive.NONE.tickInterval)
        assertFalse(WebSocketKeepAlive(pingInterval = Duration.ZERO, silenceTimeout = (-1).seconds).isEnabled)
        assertTrue(WebSocketKeepAlive(silenceTimeout = 12.seconds).isEnabled)
    }

    @Test
    fun tickIntervals() {
        assertEquals(10.seconds, WebSocketKeepAlive(pingInterval = 10.seconds).tickInterval)
        assertEquals(3.seconds, WebSocketKeepAlive(silenceTimeout = 12.seconds).tickInterval)
        assertEquals(3_750.milliseconds, WebSocketKeepAlive(pingInterval = 10.seconds, silenceTimeout = 15.seconds).tickInterval)
        assertEquals(100.milliseconds, WebSocketKeepAlive(pingInterval = 10.milliseconds).tickInterval)
    }

    @Test
    fun silenceTimesOut() {
        val monitor = KeepAliveMonitor(WebSocketKeepAlive(silenceTimeout = 12.seconds), start)
        assertEquals(Action.Wait, monitor.action(at(11.seconds)))
        monitor.noteActivity(at(11.seconds))
        assertEquals(Action.Wait, monitor.action(at(22.seconds)))
        assertEquals(Action.TimeOut, monitor.action(at(23.seconds)))
    }

    @Test
    fun pingsOnSchedule() {
        val monitor = KeepAliveMonitor(WebSocketKeepAlive(pingInterval = 10.seconds), start)
        assertEquals(Action.Wait, monitor.action(at(9.seconds)))
        assertEquals(Action.Ping, monitor.action(at(10.seconds)))
        assertEquals(Action.Wait, monitor.action(at(11.seconds)))
        assertEquals(Action.Ping, monitor.action(at(20.seconds)))
        // Without a silence timeout a quiet peer is never timed out.
        assertEquals(Action.Ping, monitor.action(at(1_000.seconds)))
    }

    @Test
    fun pongsKeepAPingedConnectionAlive() {
        val monitor = KeepAliveMonitor(WebSocketKeepAlive(pingInterval = 10.seconds, silenceTimeout = 15.seconds), start)
        assertEquals(Action.Ping, monitor.action(at(10.seconds)))
        monitor.noteActivity(at(10_050.milliseconds)) // the pong
        assertEquals(Action.Ping, monitor.action(at(20.seconds)))
        assertEquals(Action.Wait, monitor.action(at(25.seconds)))
        assertEquals(Action.TimeOut, monitor.action(at(26.seconds))) // the second ping got no pong
    }

    @Test
    fun aLateCheckWaitsOneTickBeforeJudgingSilence() {
        // Checks are due every 200 ms, but this process did not run for 850 ms.
        val keepAlive = WebSocketKeepAlive(silenceTimeout = 800.milliseconds)
        val quiet = KeepAliveMonitor(keepAlive, start)
        assertEquals(Action.Wait, quiet.action(at(850.milliseconds)))
        assertEquals(Action.TimeOut, quiet.action(at(1_050.milliseconds)))
        // A message that waited for the process to run counts before the next check judges.
        val talkative = KeepAliveMonitor(keepAlive, start)
        assertEquals(Action.Wait, talkative.action(at(850.milliseconds)))
        talkative.noteActivity(at(860.milliseconds))
        assertEquals(Action.Wait, talkative.action(at(1_050.milliseconds)))
    }

    @Test
    fun aLatePingGetsAsLongToBeAnsweredAsOneOnSchedule() {
        val keepAlive = WebSocketKeepAlive(pingInterval = 200.milliseconds, silenceTimeout = 800.milliseconds)
        val monitor = KeepAliveMonitor(keepAlive, start)
        assertEquals(Action.Ping, monitor.action(at(200.milliseconds)))
        monitor.noteActivity(at(210.milliseconds)) // the pong
        // The check due at 400 ms runs at 1 s, so the next ping goes out 600 ms late.
        assertEquals(Action.Ping, monitor.action(at(1.seconds)))
        assertEquals(Action.Ping, monitor.action(at(1_200.milliseconds)))
        assertEquals(Action.Ping, monitor.action(at(1_400.milliseconds)))
        assertEquals(Action.Wait, monitor.action(at(1_599.milliseconds)))
        assertEquals(Action.TimeOut, monitor.action(at(1_600.milliseconds)))
    }

    @Test
    fun activityNeverMovesBackwards() {
        val monitor = KeepAliveMonitor(WebSocketKeepAlive(silenceTimeout = 5.seconds), start)
        monitor.noteActivity(at(4.seconds))
        monitor.noteActivity(at(1.seconds))
        assertEquals(at(4.seconds), monitor.lastActivity)
        assertEquals(Action.Wait, monitor.action(at(8.seconds)))
        assertEquals(Action.TimeOut, monitor.action(at(9.seconds)))
    }
}
