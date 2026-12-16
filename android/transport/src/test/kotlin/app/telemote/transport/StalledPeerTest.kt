// Ported from ios/Packages/Transport/Tests/TransportTests/Integration/StalledPeerTests.swift.
// A TV that stops reading must not hold a send or a close for ever: once the buffers between the
// phone and the TV are full, the socket takes no more data, and only the transport's own limits end
// the wait. The session manager then reconnects.
package app.telemote.transport

import app.telemote.core.Bytes
import java.net.URI
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

@LoopbackIntegration
@Timeout(60)
class StalledPeerTest {
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @AfterEach
    fun tearDown() {
        background.cancel()
    }

    /** How the client talks to the peer. */
    enum class Kind {
        Stream,
        WebSocket;

        /** The peer never reads; a WebSocket peer first accepts the upgrade. */
        val peer: HandshakeBreaker.Behavior
            get() = if (this == Stream) HandshakeBreaker.Behavior.Ignore else HandshakeBreaker.Behavior.UpgradeThenIgnore
    }

    /**
     * A send stuck behind full buffers fails with TimedOut at TransportTiming.SEND_TIMEOUT, and the
     * connection ends with the same error, so the session manager reconnects.
     */
    @ParameterizedTest
    @EnumSource(Kind::class)
    fun aStalledSendTimesOut(kind: Kind): Unit = runBlocking {
        HandshakeBreaker.started(kind.peer).use { server ->
            val link = Link.connect(kind, server.port, background)
            val flood = Flood(background, CHUNK, CAP, link.send)
            val limit = TransportTiming.SEND_TIMEOUT
            val finished = Waiting.poll(FILL_ALLOWANCE + limit + SLACK) { flood.outcome != null }
            val outcome = flood.outcome
            if (!finished || outcome == null) {
                background.launch { link.close() }
                fail("a stalled send did not end; the server saw ${server.events}")
            }
            assertTrue(outcome.bytes > 0, "$outcome")
            assertEquals(TransportError.TimedOut, outcome.error, "$outcome")
            assertTrue(outcome.duration >= limit - 50.milliseconds, "$outcome")
            assertTrue(outcome.duration < limit + SLACK, "$outcome")
            val end = link.ended(1.seconds)
            assertEquals(TransportError.TimedOut, end?.exceptionOrNull(), "the connection ended with $end")
            background.launch { link.close() }
        }
    }

    /**
     * close() returns within its own limit while a send is stuck: at once for a stream, after a
     * second's try at a close frame for a WebSocket. The stuck send then fails as closed, before its
     * own limit.
     */
    @ParameterizedTest
    @EnumSource(Kind::class)
    fun closeEndsAStalledSend(kind: Kind): Unit = runBlocking {
        HandshakeBreaker.started(kind.peer).use { server ->
            val link = Link.connect(kind, server.port, background)
            val flood = Flood(background, CHUNK, CAP, link.send)
            val stalled = Waiting.poll(FILL_ALLOWANCE) { flood.pending >= STALLED_AFTER }
            if (!stalled || flood.outcome != null) {
                background.launch { link.close() }
                fail("no send stalled: ${flood.outcome}; the server saw ${server.events}")
            }
            val closeLimit = if (kind == Kind.Stream) Duration.ZERO else 1.seconds
            val start = TimeSource.Monotonic.markNow()
            val closed = CompletableDeferred<Duration>()
            background.launch {
                link.close()
                closed.complete(start.elapsedNow())
            }
            val returned = withTimeoutOrNull(closeLimit + SLACK) { closed.await() }
            assertTrue(returned != null, "close() did not return within ${closeLimit + SLACK}")
            val sendEnded = Waiting.poll(SLACK) { flood.outcome != null }
            assertTrue(sendEnded, "the stalled send did not end after close()")
            val outcome = flood.outcome ?: return@use
            assertEquals(TransportError.Closed, outcome.error, "$outcome")
            assertTrue(outcome.duration < TransportTiming.SEND_TIMEOUT, "$outcome")
        }
    }

    /**
     * Sends one chunk after another from a coroutine of its own, until a send fails or [cap] bytes
     * went out. Tests watch it instead of awaiting it, so a send that never ends cannot hang them.
     */
    class Flood(scope: CoroutineScope, chunk: Bytes, cap: Int, send: suspend (Bytes) -> Unit) {
        data class Outcome(val error: Throwable?, val duration: Duration, val bytes: Long) {
            override fun toString(): String =
                "after $bytes bytes, a send took $duration and " + (error?.let { "failed with $it" } ?: "succeeded")
        }

        /** The last send's result; null while sends go on. */
        @Volatile
        var outcome: Outcome? = null
            private set

        @Volatile
        private var pendingSince: TimeMark? = null

        /** How long the send in flight has waited so far; zero between sends. */
        val pending: Duration get() = pendingSince?.elapsedNow() ?: Duration.ZERO

        init {
            scope.launch {
                var bytes = 0L
                var failure: Throwable? = null
                var duration = Duration.ZERO
                while (failure == null && bytes < cap) {
                    val start = TimeSource.Monotonic.markNow()
                    pendingSince = start
                    try {
                        send(chunk)
                        bytes += chunk.size
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        failure = error
                    }
                    duration = start.elapsedNow()
                    pendingSince = null
                }
                outcome = Outcome(failure, duration, bytes)
            }
        }
    }

    /** A stream or a WebSocket to the peer, behind the same operations. */
    class Link(val send: suspend (Bytes) -> Unit, val close: suspend () -> Unit, incoming: Flow<*>, scope: CoroutineScope) {
        private val end = CompletableDeferred<Result<Unit>>()

        init {
            scope.launch {
                val result = try {
                    incoming.collect {}
                    Result.success(Unit)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Result.failure(error)
                }
                end.complete(result)
            }
        }

        /** How the incoming side ended, waiting up to [limit]; null while it is open. */
        suspend fun ended(limit: Duration): Result<Unit>? = withTimeoutOrNull(limit) { end.await() }

        companion object {
            suspend fun connect(kind: Kind, port: Int, scope: CoroutineScope): Link = when (kind) {
                Kind.Stream -> {
                    val stream = SocketStreamConnector().connect(StreamRequest(host = "127.0.0.1", port = port))
                    Link({ stream.send(it) }, { stream.close() }, stream.incoming, scope)
                }
                Kind.WebSocket -> {
                    val request = WebSocketRequest(URI("ws://127.0.0.1:$port/stall"), connectTimeout = 5.seconds)
                    val socket = OkHttpWebSocketConnector().connect(request)
                    Link({ socket.send(WebSocketMessage.Binary(it)) }, { socket.close() }, socket.messages, scope)
                }
            }
        }
    }

    companion object {
        /** Sent again and again until the buffers between client and peer are full. */
        val CHUNK: Bytes = Bytes.wrap(ByteArray(65_536) { 0x5A })

        /** The buffers hold a few megabytes: a send stalls long before this much went out. */
        const val CAP = 64 shl 20

        /** How long filling the buffers may take on a busy runner. */
        val FILL_ALLOWANCE = 3.seconds

        /** A loopback send takes well under a millisecond: one still waiting after this has stalled. */
        val STALLED_AFTER = 300.milliseconds

        /** Room for a busy runner on top of a limit. */
        val SLACK = 2.seconds
    }
}
