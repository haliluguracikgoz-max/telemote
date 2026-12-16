// Ported from ios/Packages/Transport/Sources/Transport/WebSocketKeepAlive.swift.
package app.telemote.transport

import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * How an open WebSocket checks that the TV is still there.
 *
 * - [pingInterval]: send a ping this often (null: never). Some TVs never answer client pings
 *   (Samsung), so pings stay off unless a protocol asks for them (LG: every 10 s).
 * - [silenceTimeout]: fail the connection with [TransportError.TimedOut] when nothing at all
 *   (message, ping or pong) arrived for this long (null: never). Pongs to our pings count, so pings
 *   plus a timeout find a dead TV that answers pings; a timeout alone suits TVs that ping us.
 *   [WebSocketRequest.idleTimeout] sets it per connection. Time this app spent not running does not
 *   count against the TV (see [KeepAliveMonitor]).
 *
 * Without either check a dead peer still shows up through TCP keep-alive or a failed send. Pings from
 * the TV are always answered.
 */
data class WebSocketKeepAlive(val pingInterval: Duration? = null, val silenceTimeout: Duration? = null) {
    /** Whether either check is on. Zero or negative durations count as off. */
    val isEnabled: Boolean get() = activePingInterval != null || activeSilenceTimeout != null

    internal val activePingInterval: Duration? get() = pingInterval?.takeIf { it > Duration.ZERO }

    internal val activeSilenceTimeout: Duration? get() = silenceTimeout?.takeIf { it > Duration.ZERO }

    /**
     * How often the keep-alive loop wakes up: often enough to ping on time and to notice silence
     * within a quarter of the timeout, at most ten times a second. Null when both checks are off.
     */
    internal val tickInterval: Duration?
        get() {
            val shortest = listOfNotNull(activePingInterval, activeSilenceTimeout?.div(4)).minOrNull() ?: return null
            return maxOf(shortest, 100.milliseconds)
        }

    companion object {
        /** No pings and no silence watchdog. */
        val NONE: WebSocketKeepAlive = WebSocketKeepAlive()
    }
}

/**
 * The keep-alive decisions for one connection: a state machine over time marks, not thread-safe.
 *
 * Time this process spent not running does not count against the peer. A check that comes more than
 * a tick late waits one more tick before it judges silence, so that callbacks queued meanwhile (a
 * message, a pong) run first. A ping that went out late gets as long to be answered as one sent on
 * schedule.
 */
internal class KeepAliveMonitor(val keepAlive: WebSocketKeepAlive, now: ComparableTimeMark) {
    enum class Action { Wait, Ping, TimeOut }

    var lastActivity: ComparableTimeMark = now
        private set

    var nextPing: ComparableTimeMark? = keepAlive.activePingInterval?.let { now + it }
        private set

    /** When the first ping since the last activity went out; null while no ping waits for an answer. */
    var firstUnansweredPing: ComparableTimeMark? = null
        private set

    private var lastCheck: ComparableTimeMark = now

    /** Something (a message, a ping or a pong) arrived from the peer. */
    fun noteActivity(now: ComparableTimeMark) {
        lastActivity = maxOf(lastActivity, now)
        val sent = firstUnansweredPing
        if (sent != null && sent <= now) firstUnansweredPing = null
    }

    /**
     * What to do at [now]; the keep-alive loop asks about every tick. A ping that comes due is
     * scheduled again one interval later.
     */
    fun action(now: ComparableTimeMark): Action {
        val tick = keepAlive.tickInterval
        val late = tick != null && now - lastCheck > tick * 2
        lastCheck = maxOf(lastCheck, now)
        val pingDue = nextPing?.let { now >= it } ?: false
        val timeout = keepAlive.activeSilenceTimeout
        if (!late && timeout != null && silence(now, pingDue) >= timeout) return Action.TimeOut
        val interval = keepAlive.activePingInterval
        if (!pingDue || interval == null) return Action.Wait
        nextPing = now + interval
        if (firstUnansweredPing == null) firstUnansweredPing = now
        return Action.Ping
    }

    /**
     * The silence held against the peer at [now]. With pings it starts no earlier than one interval
     * before the first unanswered ping went out (or before now, when a ping is due and none is out):
     * a peer can answer only once it is asked.
     */
    private fun silence(now: ComparableTimeMark, pingDue: Boolean): Duration {
        val interval = keepAlive.activePingInterval ?: return now - lastActivity
        var start = lastActivity
        val sent = firstUnansweredPing
        if (sent != null) {
            start = maxOf(start, sent - interval)
        } else if (pingDue) {
            start = maxOf(start, now - interval)
        }
        return now - start
    }
}
