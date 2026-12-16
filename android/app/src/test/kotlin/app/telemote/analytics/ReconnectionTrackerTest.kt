package app.telemote.analytics

import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.PairingPrompt
import app.telemote.core.SessionState
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * `reconnected` (ADR 0004) is measured from the session's states: only a TV connected before in this
 * run reconnects, and time in the background never counts. A port of the iOS `ReconnectionTrackerTests`.
 */
class ReconnectionTrackerTest {
    private val hall = TVDevice(tvProtocol = TVProtocol.LgWebOs, name = "Hall", host = "192.168.1.20")
    private val den = TVDevice(tvProtocol = TVProtocol.SamsungTizen, name = "Den", host = "192.168.1.21")
    private val start = TestTimeSource().markNow()

    @Test
    fun theFirstConnectionIsNotAReconnection() {
        val tracker = ReconnectionTracker()
        assertNull(tracker.update(state(hall, ConnectionState.Connecting), start))
        assertNull(tracker.update(state(hall, ConnectionState.Connected), at(800)))
    }

    @Test
    fun aDropIsTimedUntilTheTVIsConnectedAgain() {
        val tracker = ReconnectionTracker()
        tracker.update(state(hall, ConnectionState.Connected), start)
        assertNull(tracker.update(state(hall, ConnectionState.Reconnecting(attempt = 1)), at(1_000)))
        assertNull(tracker.update(state(hall, ConnectionState.Reconnecting(attempt = 2)), at(1_400)))
        val reconnection = tracker.update(state(hall, ConnectionState.Connected), at(1_650))
        assertEquals(ReconnectionTracker.Reconnection(TVProtocol.LgWebOs, 650.milliseconds), reconnection)

        // Measured once: the next connected state is not another reconnection.
        assertNull(tracker.update(state(hall, ConnectionState.Connected), at(1_700)))
    }

    @Test
    fun theWayBackFromTheBackgroundIsTimedFromTheForeground() {
        val tracker = ReconnectionTracker()
        tracker.update(state(hall, ConnectionState.Connected), start)
        tracker.enterBackground()
        // States the session publishes while the app is away start nothing.
        assertNull(tracker.update(state(hall, ConnectionState.Disconnected), at(5_000)))
        assertNull(tracker.update(state(hall, ConnectionState.Connecting), at(6_000)))

        tracker.enterForeground(state(hall, ConnectionState.Connecting), at(60_000))
        val reconnection = tracker.update(state(hall, ConnectionState.Connected), at(60_900))
        assertEquals(900.milliseconds, reconnection?.duration)
    }

    @Test
    fun aReconnectionUnderWayWhenTheAppLeavesIsNotCounted() {
        val tracker = ReconnectionTracker()
        tracker.update(state(hall, ConnectionState.Connected), start)
        tracker.update(state(hall, ConnectionState.Reconnecting(attempt = 1)), at(1_000))
        tracker.enterBackground()
        assertNull(tracker.update(state(hall, ConnectionState.Reconnecting(attempt = 2)), at(2_000)))
        assertNull(tracker.update(state(hall, ConnectionState.Connected), at(90_000)))
    }

    @Test
    fun aConnectionThatSurvivedTheBackgroundIsNoEvent() {
        val tracker = ReconnectionTracker()
        tracker.update(state(hall, ConnectionState.Connected), start)
        tracker.enterBackground()
        tracker.enterForeground(state(hall, ConnectionState.Connected), at(10_000))
        assertNull(tracker.update(state(hall, ConnectionState.Connected), at(10_100)))
    }

    @Test
    fun anInterruptionEndsTheMeasurement() {
        val interruptions = listOf(
            ConnectionState.Disconnected,
            ConnectionState.Asleep,
            ConnectionState.Failed(TVError.Unreachable),
            ConnectionState.Pairing(PairingPrompt.AcceptOnTV),
        )
        for (interruption in interruptions) {
            val tracker = ReconnectionTracker()
            tracker.update(state(hall, ConnectionState.Connected), start)
            tracker.update(state(hall, ConnectionState.Reconnecting(attempt = 1)), at(1_000))
            assertNull("$interruption", tracker.update(state(hall, interruption), at(2_000)))

            // A new attempt is timed from its own start.
            tracker.update(state(hall, ConnectionState.Connecting), at(3_000))
            val reconnection = tracker.update(state(hall, ConnectionState.Connected), at(3_500))
            assertEquals("$interruption", 500.milliseconds, reconnection?.duration)
        }
    }

    @Test
    fun switchingToAnotherTVIsNotAReconnection() {
        val tracker = ReconnectionTracker()
        tracker.update(state(hall, ConnectionState.Connected), start)
        assertNull(tracker.update(state(den, ConnectionState.Connecting), at(1_000)))
        assertNull(tracker.update(state(den, ConnectionState.Connected), at(1_500)))

        // Back to the first TV, connected before in this run.
        tracker.update(state(hall, ConnectionState.Connecting), at(2_000))
        val reconnection = tracker.update(state(hall, ConnectionState.Connected), at(2_300))
        assertEquals(ReconnectionTracker.Reconnection(TVProtocol.LgWebOs, 300.milliseconds), reconnection)
    }

    @Test
    fun noTVEndsTheMeasurement() {
        val tracker = ReconnectionTracker()
        tracker.update(state(hall, ConnectionState.Connected), start)
        tracker.update(state(hall, ConnectionState.Reconnecting(attempt = 1)), at(1_000))
        assertNull(tracker.update(SessionState(), at(1_200)))
        assertNull(tracker.update(state(hall, ConnectionState.Connected), at(1_400)))
    }

    private fun state(device: TVDevice, connection: ConnectionState) =
        SessionState(device = device, controller = ControllerState(connection = connection))

    private fun at(milliseconds: Int): ComparableTimeMark = start + milliseconds.milliseconds
}
