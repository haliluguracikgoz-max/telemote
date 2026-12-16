// Ported from ios/Packages/Protocols/Sources/ProtocolSupport/PendingReplies.swift.
package app.telemote.protocols.support

import app.telemote.core.TVError
import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout

/**
 * Matches replies from a TV to the requests that asked for them, by key: an SSAP message id, a
 * Samsung event name, a protobuf message type. Every waiter for a key gets the reply.
 *
 * [request] registers before it sends, so a reply that arrives before `send` returns is not lost,
 * and its one deadline holds even when `send` never returns:
 * ```
 * val reply = replies.request("42", timeout = 10.seconds) {
 *     connection.send(WebSocketMessage.Text(frame))
 * }
 * ```
 * The receive loop calls [resolve] for each reply and [failAll] when the socket closes. Every
 * method is safe to call from any thread.
 *
 * @param scope runs each `send` (the adapter's connection scope), so a send that hangs never holds
 *   up the request that started it.
 * @param timeSource measures what is left of a request's timeout once its send has started.
 */
class PendingReplies<K : Any, V>(
    private val scope: CoroutineScope,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) {
    private class Entry<K, V>(val key: K, val outcome: CompletableDeferred<V>)

    private class Reply<V>(val value: V)

    private val lock = Any()
    private var nextId = 0
    private val entries = LinkedHashMap<Int, Entry<K, V>>()

    /** Requests that are waiting for a reply (for tests). */
    val pendingCount: Int get() = synchronized(lock) { entries.size }

    /**
     * Registers a waiter for [key], starts [send] in [scope], and waits for the reply. A reply that
     * comes while `send` runs is kept, and returned once `send` has returned; an error from `send`
     * (mapped to [TVError]) wins over it. The error given to [fail] / [failAll] ends the request at
     * once. The request throws [TVError.TimedOut] once [timeout] has passed since it started (#21),
     * even when `send` never returns: a send can hang. On a failure or a timeout `send` is
     * cancelled, and its late result is dropped.
     *
     * `send` starts at once, before the timer is armed for what is left of [timeout], so it always
     * runs before the request can time out. Cancelling the caller cancels `send` too, and skips it
     * when the caller was cancelled before the request started.
     */
    suspend fun request(key: K, timeout: Duration, send: suspend () -> Unit): V {
        currentCoroutineContext().ensureActive()
        val started = timeSource.markNow()
        val (id, entry) = register(key)
        val sent = CompletableDeferred<Unit>()
        val sender = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                send()
                sent.complete(Unit)
            } catch (cancellation: CancellationException) {
                sent.completeExceptionally(TVError.Cancelled)
                throw cancellation
            } catch (error: Exception) {
                sent.completeExceptionally(error.toTVError())
            }
        }
        try {
            return withDeadline(timeout - started.elapsedNow()) { awaitReply(entry.outcome, sent) }
        } finally {
            sender.cancel()
            discard(id)
        }
    }

    /** Waits for the next reply to [key] without sending anything (an unsolicited event). */
    suspend fun next(key: K, timeout: Duration): V {
        val (id, entry) = register(key)
        try {
            return withDeadline(timeout) { entry.outcome.await() }
        } finally {
            discard(id)
        }
    }

    /** Delivers a reply to every waiter for [key]. Returns false when nobody waits for it. */
    fun resolve(key: K, value: V): Boolean = settle({ it == key }) { it.complete(value) }

    /** Fails every waiter for [key]. Returns false when nobody waits for it. */
    fun fail(key: K, error: TVError): Boolean = settle({ it == key }) { it.completeExceptionally(error) }

    /** Fails every waiter, for example with [TVError.Unreachable] when the socket closed. */
    fun failAll(error: TVError) {
        settle({ true }) { it.completeExceptionally(error) }
    }

    private fun register(key: K): Pair<Int, Entry<K, V>> = synchronized(lock) {
        nextId += 1
        val entry = Entry<K, V>(key, CompletableDeferred())
        entries[nextId] = entry
        nextId to entry
    }

    private fun discard(id: Int) {
        synchronized(lock) { entries.remove(id) }
    }

    /**
     * Takes every entry whose key [matches] out of the table and gives it its outcome through
     * [complete], outside the lock. Returns whether any took it.
     */
    private fun settle(matches: (K) -> Boolean, complete: (CompletableDeferred<V>) -> Boolean): Boolean {
        val matching = synchronized(lock) {
            val ids = entries.filterValues { matches(it.key) }.keys.toList()
            ids.mapNotNull(entries::remove)
        }
        var taken = false
        for (entry in matching) {
            if (complete(entry.outcome)) taken = true
        }
        return taken
    }

    /**
     * Waits for the reply and for the send. Any error ends the wait at once; a reply waits for the
     * send to have returned.
     */
    private suspend fun awaitReply(outcome: Deferred<V>, sent: Deferred<Unit>): V {
        var isSent = false
        var reply: Reply<V>? = null
        while (true) {
            select {
                if (!isSent) sent.onAwait { isSent = true }
                if (reply == null) outcome.onAwait { reply = Reply(it) }
            }
            val received = reply
            if (isSent && received != null) return received.value
        }
    }

    private suspend fun <R> withDeadline(timeout: Duration, block: suspend () -> R): R =
        try {
            withTimeout(timeout) { block() }
        } catch (_: TimeoutCancellationException) {
            throw TVError.TimedOut
        }
}
