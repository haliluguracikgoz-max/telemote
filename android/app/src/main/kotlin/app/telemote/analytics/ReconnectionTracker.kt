package app.telemote.analytics

import app.telemote.core.ConnectionState
import app.telemote.core.DeviceId
import app.telemote.core.SessionState
import app.telemote.core.TVProtocol
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration

/**
 * Measures reconnections for `reconnected` (ADR 0004), as on iOS: from the moment the session starts
 * connecting again to a TV it was connected to in this run (after a drop, or on the way back from the
 * background) until it is connected. A first connection, a pairing, a TV that falls asleep or fails, a
 * switch to another TV and a trip to the background end the measurement without an event, so time
 * spent away from the app is never counted. Used on the main thread.
 */
class ReconnectionTracker {
    /** A finished reconnection. */
    data class Reconnection(val tvProtocol: TVProtocol, val duration: Duration)

    private class Measurement(val device: DeviceId, val start: ComparableTimeMark)

    private val connectedBefore = mutableSetOf<DeviceId>()
    private var measurement: Measurement? = null
    private var isInBackground = false

    /** The reconnection that [state], seen at [now], completes, if any. */
    fun update(state: SessionState, now: ComparableTimeMark): Reconnection? {
        val device = state.device
        if (device == null) {
            measurement = null
            return null
        }
        return when (state.connection) {
            ConnectionState.Connecting, is ConnectionState.Reconnecting -> {
                if (!isInBackground && device.id in connectedBefore && measurement?.device != device.id) {
                    measurement = Measurement(device.id, now)
                }
                null
            }
            ConnectionState.Connected -> {
                val current = measurement
                measurement = null
                connectedBefore += device.id
                if (current != null && current.device == device.id) {
                    Reconnection(device.tvProtocol, now - current.start)
                } else {
                    null
                }
            }
            ConnectionState.Disconnected, is ConnectionState.Pairing, ConnectionState.Asleep, is ConnectionState.Failed -> {
                measurement = null
                null
            }
        }
    }

    /** The app went to the background: a reconnection under way is not measured, and none starts. */
    fun enterBackground() {
        isInBackground = true
        measurement = null
    }

    /** The app is in the foreground again with the session in [state]: a reconnection under way is measured from [now]. */
    fun enterForeground(state: SessionState, now: ComparableTimeMark) {
        isInBackground = false
        update(state, now)
    }
}
