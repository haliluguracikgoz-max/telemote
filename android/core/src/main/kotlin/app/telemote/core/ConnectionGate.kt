package app.telemote.core

import kotlin.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Whether commands can reach the TV right now. The session manager moves it as the connection
 * changes; the command engine passes straight through when it is open, waits (bounded) while a
 * connection is being made, and fails at once when it is closed. Safe to use from any thread.
 */
internal class ConnectionGate(initial: Status) {
    sealed interface Status {
        data object Open : Status

        data object Waiting : Status

        data class Closed(val error: TVError) : Status
    }

    private val lock = Any()
    private var current: Status = initial
    private val waiters = mutableListOf<CompletableDeferred<Status>>()

    val status: Status get() = synchronized(lock) { current }

    val isOpen: Boolean get() = status == Status.Open

    /**
     * Moves the gate. Leaving [Status.Waiting] releases every waiter with the new status, even when
     * the gate moves back to waiting before they run.
     */
    fun set(status: Status) {
        val released = synchronized(lock) {
            current = status
            if (status == Status.Waiting) return
            waiters.toList().also { waiters.clear() }
        }
        for (waiter in released) {
            waiter.complete(status)
        }
    }

    /**
     * Returns when the gate is open. Throws the closing error, or [TVError.TimedOut] after
     * [timeout].
     */
    suspend fun waitUntilOpen(timeout: Duration) {
        val waiter = CompletableDeferred<Status>()
        synchronized(lock) {
            when (val status = current) {
                Status.Open -> return
                is Status.Closed -> throw status.error
                Status.Waiting -> Unit
            }
            if (timeout <= Duration.ZERO) throw TVError.TimedOut
            waiters.add(waiter)
        }
        try {
            val settled = withTimeoutOrNull(timeout) { waiter.await() } ?: throw TVError.TimedOut
            if (settled is Status.Closed) throw settled.error
        } finally {
            synchronized(lock) { waiters.remove(waiter) }
        }
    }
}
