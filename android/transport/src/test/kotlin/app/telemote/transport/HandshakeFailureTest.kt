// Ported from ios/Packages/Transport/Tests/TransportTests/Integration/HandshakeFailureTests.swift.
// A TV that refuses a connection during the TLS or WebSocket handshake must show the error at once,
// not at the connect timeout: the 2 s reconnect budget and quick pairing errors depend on it.
package app.telemote.transport

import app.telemote.transport.HandshakeBreaker.Behavior
import java.net.URI
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

@LoopbackIntegration
@Timeout(60)
class HandshakeFailureTest {
    /** How the server refuses, and the error the connector must report. */
    data class Refusal(val behavior: Behavior, val expected: TransportError) {
        override fun toString(): String = "$behavior: $expected"
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tlsRefusals")
    fun tlsStreams(refusal: Refusal): Unit = runBlocking {
        HandshakeBreaker.started(refusal.behavior).use { server ->
            val request = StreamRequest(
                host = "127.0.0.1",
                port = server.port,
                tls = ServerTrust.TrustOnFirstUse(pinnedSha256 = null),
                connectTimeout = CONNECT_TIMEOUT,
            )
            expectQuickFailure(refusal, server) { SocketStreamConnector().connect(request).close() }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tlsRefusals")
    fun secureWebSockets(refusal: Refusal): Unit = runBlocking {
        HandshakeBreaker.started(refusal.behavior).use { server ->
            val request = WebSocketRequest(
                URI("wss://127.0.0.1:${server.port}/api/v2"),
                trust = ServerTrust.TrustOnFirstUse(pinnedSha256 = null),
                connectTimeout = CONNECT_TIMEOUT,
            )
            expectQuickFailure(refusal, server) { OkHttpWebSocketConnector().connect(request).close() }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("upgradeRefusals")
    fun webSocketUpgrades(refusal: Refusal): Unit = runBlocking {
        HandshakeBreaker.started(refusal.behavior).use { server ->
            val request = WebSocketRequest(URI("ws://127.0.0.1:${server.port}/api/v2"), connectTimeout = CONNECT_TIMEOUT)
            expectQuickFailure(refusal, server) { OkHttpWebSocketConnector().connect(request).close() }
        }
    }

    /** The test server answers the upgrade with RFC 6455's own example (section 1.3). */
    @Test
    fun theUpgradeAnswerFollowsRfc6455() {
        val request = "GET /chat HTTP/1.1\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n"
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", HttpHeads.webSocketAccept(request.toByteArray()))
    }

    companion object {
        /** Long, so that only a failure the connector noticed by itself can beat it. */
        val CONNECT_TIMEOUT = 10.seconds

        /** The reconnect budget (reconnect after foreground < 2 s). */
        val BUDGET = 2.seconds

        /**
         * Answers to a ClientHello. A dropped connection is Closed and an alert is a failed handshake,
         * which the Android TV adapter tells apart (docs/protocols/androidtv.md section 9).
         */
        @JvmStatic
        fun tlsRefusals(): List<Refusal> = listOf(
            Refusal(Behavior.TlsAlert, TransportError.TlsHandshakeFailed),
            Refusal(Behavior.Close, TransportError.Closed),
            Refusal(Behavior.Abort, TransportError.Closed),
        )

        /** Answers to a WebSocket upgrade request. */
        @JvmStatic
        fun upgradeRefusals(): List<Refusal> = listOf(403, 404, 500, 503).map {
            Refusal(Behavior.HttpStatus(it), TransportError.ConnectionRefused)
        } + Refusal(Behavior.Close, TransportError.Closed)

        /**
         * Runs [connect], which must fail with the refusal's error well within the budget, after the
         * server answered as told.
         */
        suspend fun expectQuickFailure(refusal: Refusal, server: HandshakeBreaker, connect: suspend () -> Unit) {
            val start = TimeSource.Monotonic.markNow()
            val failure = try {
                connect()
                null
            } catch (error: TransportError) {
                error
            }
            val elapsed = start.elapsedNow()
            val seen = server.events
            assertTrue(server.reacted, "the server saw $seen")
            assertEquals(refusal.expected, failure, "${failure ?: "connected"}; the server saw $seen")
            assertTrue(elapsed < BUDGET, "took $elapsed; the server saw $seen")
        }
    }
}
