package app.telemote.entitlements

import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Port of the iOS suite `ServerClockTests`: the server time estimated from the last backend response. */
class ServerClockTest {
    /** A sync whose response arrived when the device showed [wallTime] at [uptime]. */
    private fun synced(server: Instant, wallTime: Instant, uptime: Duration): ServerClock {
        val reading = ClockReading(wallTime = wallTime, uptime = uptime)
        return ServerClock().recording(ServerTimeSample(serverTime = server, receivedAt = wallTime), reading)
    }

    @Test
    fun withoutASyncTheDeviceClockCounts() {
        val clock = ServerClock()
        assertFalse(clock.hasSynced)
        val reading = ClockReading(wallTime = TestTime.signIn, uptime = 10.seconds)
        assertEquals(TestTime.signIn, clock.now(reading))
    }

    @Test
    fun offsetIsServerMinusDevice() {
        val sample = ServerTimeSample(serverTime = TestTime.signIn, receivedAt = TestTime.after(-(90.seconds)))
        assertEquals(90.seconds, sample.offset)
    }

    @Test
    fun sameBootFollowsTheUptimeWhateverTheWallClockDoes() {
        val clock = synced(server = TestTime.signIn, wallTime = TestTime.signIn, uptime = 100.seconds)
        // Ten minutes later, with the wall clock set back by a day.
        val reading = ClockReading(wallTime = TestTime.after(600.seconds - 1.days), uptime = 700.seconds)
        assertEquals(TestTime.after(600.seconds), clock.now(reading))
    }

    @Test
    fun wallClockSetForwardOnlyMovesTheEstimateForward() {
        val clock = synced(server = TestTime.signIn, wallTime = TestTime.signIn, uptime = 100.seconds)
        val reading = ClockReading(wallTime = TestTime.after(600.seconds + 1.days), uptime = 700.seconds)
        assertEquals(TestTime.after(600.seconds + 1.days), clock.now(reading))
    }

    @Test
    fun afterARebootTheOffsetCounts() {
        val clock = synced(server = TestTime.signIn, wallTime = TestTime.after(-(30.seconds)), uptime = 5_000.seconds)
        // Rebooted: the uptime is smaller than at the sync; the wall clock is honest.
        val reading = ClockReading(wallTime = TestTime.after(2.hours - 30.seconds), uptime = 60.seconds)
        assertEquals(TestTime.after(2.hours), clock.now(reading))
    }

    @Test
    fun rebootWithLargerUptimeStillUsesTheLaterEstimate() {
        val clock = synced(server = TestTime.signIn, wallTime = TestTime.signIn, uptime = 100.seconds)
        // Rebooted and up for longer than before the reboot: the uptime estimate undercounts, the
        // honest wall clock does not.
        val reading = ClockReading(wallTime = TestTime.after(10.hours), uptime = 3_600.seconds)
        assertEquals(TestTime.after(10.hours), clock.now(reading))
    }

    @Test
    fun timeNeverRunsBackwards() {
        val clock = synced(server = TestTime.signIn, wallTime = TestTime.signIn, uptime = 100.seconds)
            .advanced(ClockReading(wallTime = TestTime.after(5.hours), uptime = 100.seconds + 5.hours))
        // Rebooted and the wall clock set back by a day: the latest known time holds.
        val reading = ClockReading(wallTime = TestTime.after(6.hours - 1.days), uptime = 20.seconds)
        assertEquals(TestTime.after(5.hours), clock.now(reading))
    }

    @Test
    fun freshSyncUndoesAnEstimatePushedAhead() {
        val clock = synced(server = TestTime.signIn, wallTime = TestTime.signIn, uptime = 100.seconds)
        // The wall clock was set a day ahead, then a new response arrives with the real time.
        val pushedAhead = clock.advanced(
            ClockReading(wallTime = TestTime.after(1.days + 60.seconds), uptime = 160.seconds),
        )
        val reading = ClockReading(wallTime = TestTime.after(1.days + 120.seconds), uptime = 220.seconds)
        val resynced = pushedAhead.recording(
            ServerTimeSample(serverTime = TestTime.after(120.seconds), receivedAt = reading.wallTime),
            reading,
        )
        // The wall clock goes back to the right time.
        val corrected = ClockReading(wallTime = TestTime.after(180.seconds), uptime = 280.seconds)
        assertEquals(TestTime.after(180.seconds), resynced.now(corrected))
    }

    @Test
    fun anOlderSampleIsIgnored() {
        val clock = synced(
            server = TestTime.after(600.seconds),
            wallTime = TestTime.after(600.seconds),
            uptime = 700.seconds,
        )
        val reading = ClockReading(wallTime = TestTime.after(610.seconds), uptime = 710.seconds)
        val stale = ServerTimeSample(serverTime = TestTime.after(-(1.days)), receivedAt = TestTime.after(605.seconds))
        val recorded = clock.recording(stale, reading)
        assertEquals(TestTime.after(600.seconds), recorded.syncServerTime)
        assertEquals(clock, recorded)
    }

    @Test
    fun aSampleReceivedAMomentAgoAnchorsTheUptimeAtArrival() {
        // The response arrived 2 seconds before it was recorded.
        val reading = ClockReading(wallTime = TestTime.after(2.seconds), uptime = 102.seconds)
        val clock = ServerClock().recording(
            ServerTimeSample(serverTime = TestTime.signIn, receivedAt = TestTime.signIn),
            reading,
        )
        assertEquals(100.seconds, clock.syncUptime)
        assertEquals(TestTime.after(2.seconds), clock.latestServerTime)
    }

    @Test
    fun anOldSampleOnlyUpdatesTheOffset() {
        // A sample stored an hour ago, recorded at launch: no uptime anchor.
        val reading = ClockReading(wallTime = TestTime.after(1.hours), uptime = 50.seconds)
        val clock = ServerClock().recording(
            ServerTimeSample(serverTime = TestTime.after(120.seconds), receivedAt = TestTime.signIn),
            reading,
        )
        assertNull(clock.syncUptime)
        assertEquals(TestTime.after(1.hours + 120.seconds), clock.now(reading))
    }

    @Test
    fun roundTripsThroughCoding() {
        val clock = synced(server = TestTime.signIn, wallTime = TestTime.after(-(5.seconds)), uptime = 100.seconds)
            .advanced(ClockReading(wallTime = TestTime.after(55.seconds), uptime = 160.seconds))
        val snapshot = AccessSnapshot(
            userId = "u1",
            freeWindow = Fixtures.standardWindow,
            premium = Fixtures.activePremium,
            serverClock = clock,
        )
        val decoded = AccessSnapshotCoding.decode(AccessSnapshotCoding.encode(snapshot))
        assertEquals(snapshot, decoded)
    }
}
