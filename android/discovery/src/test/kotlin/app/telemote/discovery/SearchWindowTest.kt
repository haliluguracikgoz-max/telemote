// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/SearchWindowTests.swift.
package app.telemote.discovery

import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The active search (issue #28): `isSearching` for `searchDuration` of running time; searches and
 * sweeps on their schedules, dense at first, then at a calm pace.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchWindowTest {
    /** Search rounds start on the schedule, then every interval (a minute here); each round searches the saved TV twice. */
    @Test
    fun searchRoundsFollowTheScheduleThenTheInterval() = runTest {
        val network = TestNetwork()
        network.interfaces = smallNetwork()
        val configuration = TestConfiguration.FAST.copy(
            searchSchedule = listOf(Duration.ZERO, 200.milliseconds, 500.milliseconds, 900.milliseconds),
        )
        val saved = TVDevice(tvProtocol = TVProtocol.RokuEcp, name = "Den", host = "192.168.1.9")
        record(network.service(this, configuration).discover(listOf(saved)))

        val channel = network.channel
        val searches = { channel.sent.count { it.host == saved.host && it.text.contains("\r\nST: roku:ecp\r\n") } }
        assertTrue(eventually { searches() == 8 })
        delay(800.milliseconds)
        assertEquals(8, searches())
    }

    /** Where multicast works, the rounds after the schedule come sooner. */
    @Test
    fun theIntervalDependsOnWhetherMulticastWorks() = runTest {
        for (isMulticastWorking in listOf(true, false)) {
            val network = TestNetwork()
            network.makeMulticastLock = { FakeMulticastLock() }
            network.channel = FakeDatagramChannel(failsMulticast = !isMulticastWorking)
            val configuration = TestConfiguration.FAST.copy(
                sweepDelay = 60.seconds,
                multicastSearchInterval = 2.seconds,
                unicastSearchInterval = 5.seconds,
            )
            val saved = TVDevice(tvProtocol = TVProtocol.RokuEcp, name = "Den", host = "192.168.1.9")
            val recorder = record(network.service(this, configuration).discover(listOf(saved)))
            delay(9.seconds)
            val rounds = network.channel.sent.count { it.host == saved.host } / (2 * Ssdp.SearchTarget.ALL.size)
            assertEquals(if (isMulticastWorking) 5 else 2, rounds)
            recorder.stop()
        }
    }

    /**
     * A sweep never starts sooner after the last one ended than that one took, whatever the schedule
     * says: on a large subnet sweeping takes at most half the time.
     */
    @Test
    fun aSweepRestsAtLeastAsLongAsTheLastOneTook() {
        val start = TestTimeSource().markNow()
        // A short sweep keeps the schedule.
        assertEquals(start + 20.seconds, ScanSchedule.nextSweepStart(start, start + 5.seconds, gap = 20.seconds))
        // A 40 s sweep (a /24 of silent hosts) rests 40 s.
        assertEquals(start + 80.seconds, ScanSchedule.nextSweepStart(start, start + 40.seconds, gap = 20.seconds))
        // The 90 s pace holds for it.
        assertEquals(start + 90.seconds, ScanSchedule.nextSweepStart(start, start + 40.seconds, gap = 90.seconds))
    }

    @Test
    fun schedulesGiveTheirGapsThenTheInterval() {
        val schedule = listOf(Duration.ZERO, 20.seconds, 45.seconds, 90.seconds)
        val gaps = (0..5).map { ScanSchedule.gap(it, schedule, 90.seconds) }
        assertEquals(listOf(Duration.ZERO, 20.seconds, 25.seconds, 45.seconds, 90.seconds, 90.seconds), gaps)
        assertEquals(45.seconds, ScanSchedule.gap(1, emptyList(), 45.seconds))
        assertEquals(10.milliseconds, ScanSchedule.gap(1, listOf(Duration.ZERO), Duration.ZERO))
    }

    @Test
    fun isSearchingForTheWholeWindow() = runTest {
        val configuration = TestConfiguration.FAST.copy(searchDuration = 4.seconds)
        val started = testScheduler.timeSource.markNow()
        val recorder = record(TestNetwork().service(this, configuration).discover())

        val first = recorder.wait { true }
        assertTrue(first?.isSearching == true)
        assertNotNull(recorder.wait { !it.isSearching })
        assertTrue(started.elapsedNow() >= 4.seconds)
    }

    /** The window starts with the permission: time spent waiting for it does not count. */
    @Test
    fun theWindowStartsWhenThePermissionIsGranted() = runTest {
        val permission = TestFlag()
        val network = TestNetwork()
        network.permission = permission
        val configuration = TestConfiguration.FAST.copy(searchDuration = 1.seconds)
        val recorder = record(network.service(this, configuration).discover())

        assertNotNull(recorder.wait { it.access == DiscoverySnapshot.Access.PermissionNeeded })
        assertNull(recorder.wait(timeout = 3.seconds) { !it.isSearching })
        permission.set()
        val granted = testScheduler.timeSource.markNow()
        assertTrue(recorder.wait { it.access == DiscoverySnapshot.Access.Granted }?.isSearching == true)
        assertNotNull(recorder.wait { !it.isSearching })
        assertTrue(granted.elapsedNow() >= 1.seconds)
    }

    // region Running time

    @Test
    fun runningTimeLeavesOutSuspensions() {
        val start = TestTimeSource().markNow()
        val time = RunningTime(start, longestGap = 5.seconds)
        assertFalse(time.tick(start + 2.seconds))
        assertEquals(3.seconds, time.elapsed(start + 3.seconds))
        // 60 s frozen in the background: only the longest gap counts.
        assertTrue(time.tick(start + 62.seconds))
        assertEquals(7.seconds, time.elapsed(start + 62.seconds))
        assertEquals(8.seconds, time.elapsed(start + 63.seconds))
        assertEquals(12.seconds, time.elapsed(start + 100.seconds))
    }

    // endregion

    // region Probe ledger

    @Test
    fun aProbeWithoutAnAnswerHoldsNothingBack() {
        val now = TestTimeSource().markNow()
        val ledger = ProbeLedger(reprobeInterval = 60.seconds)
        val sweep = required(ledger.sweepTicket(HOST, now = now))
        assertEquals(ProbeBrand.EVERY_BRAND, sweep.brands)
        assertFalse(sweep.isTargeted)
        ledger.finish(sweep, answered = emptySet(), now = now)
        assertEquals(ProbeBrand.EVERY_BRAND, ledger.sweepTicket(HOST, now = now + 1.seconds)?.brands)
        val targeted = ledger.targetedTicket(HOST, setOf(ProbeBrand.Samsung), now + 1.seconds)
        assertEquals(setOf(ProbeBrand.Samsung), targeted?.brands)
    }

    @Test
    fun anAnswerHoldsBackTheSweepButNotATargetedProbe() {
        val now = TestTimeSource().markNow()
        val ledger = ProbeLedger(reprobeInterval = 60.seconds)
        val sweep = required(ledger.sweepTicket(HOST, now = now))
        ledger.finish(sweep, answered = setOf(ProbeBrand.Samsung, ProbeBrand.Roku), now = now)
        assertEquals(setOf(ProbeBrand.Lg, ProbeBrand.AndroidTv), ledger.sweepTicket(HOST, now = now + 59.seconds)?.brands)
        assertEquals(ProbeBrand.EVERY_BRAND, ledger.sweepTicket(HOST, now = now + 60.seconds)?.brands)
        val targeted = ledger.targetedTicket(HOST, setOf(ProbeBrand.Samsung), now + 1.seconds)
        assertEquals(setOf(ProbeBrand.Samsung), targeted?.brands)
        assertTrue(targeted?.isTargeted == true)
    }

    @Test
    fun aTargetedProbeRunsOnceAtATime() {
        val now = TestTimeSource().markNow()
        val ledger = ProbeLedger(reprobeInterval = 60.seconds)
        val first = required(ledger.targetedTicket(HOST, setOf(ProbeBrand.Samsung), now))
        assertNull(ledger.targetedTicket(HOST, setOf(ProbeBrand.Samsung), now))
        assertEquals(setOf(ProbeBrand.Lg, ProbeBrand.Roku, ProbeBrand.AndroidTv), ledger.sweepTicket(HOST, now = now)?.brands)
        ledger.finish(first, answered = setOf(ProbeBrand.Samsung), now = now)
        assertNull(ledger.targetedTicket(HOST, setOf(ProbeBrand.Samsung), now + 59.seconds))
        assertNotNull(ledger.targetedTicket(HOST, setOf(ProbeBrand.Samsung), now + 60.seconds))
    }

    @Test
    fun aNewNetworkForgetsEverything() {
        val now = TestTimeSource().markNow()
        val ledger = ProbeLedger(reprobeInterval = 60.seconds)
        val ticket = required(ledger.targetedTicket(HOST, setOf(ProbeBrand.Samsung), now))
        ledger.forget()
        // A probe from the old network records nothing.
        ledger.finish(ticket, answered = setOf(ProbeBrand.Samsung), now = now)
        assertEquals(ProbeBrand.EVERY_BRAND, ledger.sweepTicket(HOST, now = now)?.brands)
        assertNotNull(ledger.targetedTicket(HOST, setOf(ProbeBrand.Samsung), now))
    }

    // endregion

    private companion object {
        const val HOST = "192.168.1.20"

        /** A /28: 13 hosts besides the phone. */
        fun smallNetwork() = TestInterfaces(listOf(NetworkInterface(name = "wlan0", address = "192.168.1.10", netmask = "255.255.255.240")))
    }
}
