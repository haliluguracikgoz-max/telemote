// Ported from ios/Packages/Protocols/Sources/ProtocolSupport/KeepAliveSupervisor.swift.
package app.telemote.protocols.support

import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Watches a long-lived TV connection. Every [interval] it checks how long the TV has been silent
 * and, when a [ping] is given, sends one. Once nothing has arrived for [timeout] (or a ping fails),
 * it calls [onTimeout] once and stops: the adapter then closes its socket and publishes
 * `Disconnected`, and the session manager reconnects.
 *
 * Call [noteActivity] for every message from the TV, pongs included. Two common setups:
 * - The TV pings us (Android TV every 5 s): no `ping`, `timeout` about 16 s.
 * - We ping the TV (LG every 10 s): `ping` sends a cheap request, `timeout` about 15 s.
 *
 * The silence check runs once per [interval], so a dead connection is noticed between `timeout`
 * and `timeout + interval` after the last message. Time this process spent not running (busy, or
 * frozen in the background) is not held against the TV: a check that comes more than two intervals
 * after the previous one waits one more interval before it judges silence, so messages queued
 * meanwhile count first (#21).
 *
 * The watch runs in [scope] (the adapter's connection scope); cancelling the scope stops it.
 * [onTimeout] runs detached from the watch, so it may call [stop] or [start] and still finish.
 */
class KeepAliveSupervisor(
    private val scope: CoroutineScope,
    private val interval: Duration,
    private val timeout: Duration,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
    private val ping: (suspend () -> Unit)? = null,
    private val onTimeout: suspend () -> Unit,
) {
    private val lock = Any()
    private var job: Job? = null
    private var started: ComparableTimeMark? = null
    private var lastActivity: Duration = Duration.ZERO

    /** Starts watching, or restarts: the silence timer starts now. */
    fun start() {
        val previous = synchronized(lock) {
            started = timeSource.markNow()
            lastActivity = Duration.ZERO
            val old = job
            job = scope.launch { watch() }
            old
        }
        previous?.cancel()
    }

    /** Records a message from the TV. */
    fun noteActivity() {
        synchronized(lock) {
            started?.let { lastActivity = it.elapsedNow() }
        }
    }

    /** Stops watching; [onTimeout] is not called. */
    fun stop() {
        val current = synchronized(lock) {
            val old = job
            job = null
            old
        }
        current?.cancel()
    }

    private val silence: Duration
        get() = synchronized(lock) {
            val mark = started ?: return@synchronized Duration.ZERO
            mark.elapsedNow() - lastActivity
        }

    private suspend fun watch() {
        val stopwatch = timeSource.markNow()
        var lastCheck = Duration.ZERO
        while (true) {
            delay(interval)
            val now = stopwatch.elapsedNow()
            val isLate = now - lastCheck > interval * 2
            lastCheck = now
            if (!isLate && silence >= timeout) {
                timedOut()
                return
            }
            val ping = ping ?: continue
            try {
                ping()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                timedOut()
                return
            }
        }
    }

    /**
     * Calls [onTimeout] unless this watch was stopped or replaced meanwhile. The watch lets go of
     * its slot first, so [stop] from inside [onTimeout] does not cancel the handler halfway.
     */
    private suspend fun timedOut() {
        val self = currentCoroutineContext()[Job]
        val isCurrent = synchronized(lock) {
            if (job === self) {
                job = null
                true
            } else {
                false
            }
        }
        if (isCurrent && currentCoroutineContext().isActive) onTimeout()
    }
}
