// Ported from NWWebSocketIntegrationTests in
// ios/Packages/Transport/Tests/TransportTests/Integration/AppleTransportIntegrationTests.swift.
package app.telemote.transport

import app.telemote.core.Bytes
import java.net.Inet6Address
import java.net.URI
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.measureTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

@LoopbackIntegration
@Timeout(60)
class OkHttpWebSocketTest {
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val servers = mutableListOf<AutoCloseable>()

    @AfterEach
    fun tearDown() {
        background.cancel()
        servers.forEach { it.close() }
    }

    private fun server(silent: Boolean = false, tls: Boolean = false): Pair<WebSocketTestServer, okhttp3.tls.HeldCertificate?> {
        val certificate = if (tls) TestCertificates.server() else null
        val server = WebSocketTestServer(silent, certificate?.let(TestCertificates::serverContext))
        servers += server
        server.start()
        return server to certificate
    }

    private suspend fun open(
        server: WebSocketTestServer,
        scheme: String = "ws",
        host: String = "127.0.0.1",
        trust: ServerTrust = ServerTrust.System,
        options: OkHttpWebSocketConnector.Options = OkHttpWebSocketConnector.Options(),
    ): WebSocketConnection {
        val request = WebSocketRequest(URI("$scheme://$host:${server.port}/api/v2"), trust, mapOf("X-Telemote-Test" to "1"))
        return OkHttpWebSocketConnector(options).connect(request)
    }

    @Test
    fun echoesTextAndBinaryAndSendsHeaders(): Unit = runBlocking {
        val (server) = server()
        val connection = open(server)
        val replies = MessageWatcher(connection, background)
        connection.send(WebSocketMessage.Text("hello"))
        assertEquals(WebSocketMessage.Text("hello"), replies.next())
        connection.send(WebSocketMessage.Binary(Bytes.of(0, 1, 2, 255)))
        assertEquals(WebSocketMessage.Binary(Bytes.of(0, 1, 2, 255)), replies.next())
        val headers = server.requestHeaders
        assertEquals("1", headers["x-telemote-test"])
        assertNull(headers["origin"])
        assertNull(headers["sec-websocket-extensions"], "no extension is offered")
        assertEquals("127.0.0.1:${server.port}", headers["host"])
        assertNull(connection.peerCertificate)
        connection.close()
        assertEquals(Result.success(Unit), replies.ended(2.seconds))
    }

    @Test
    fun sendStaysWithinTheLatencyBudget(): Unit = runBlocking {
        val (server) = server()
        val connection = open(server)
        val replies = MessageWatcher(connection, background)
        val durations = (0 until 50).map { index ->
            val elapsed = measureTime { connection.send(WebSocketMessage.Text("{\"key\":$index}")) }
            replies.next()
            elapsed
        }
        val p95 = durations.sorted()[durations.size * 95 / 100 - 1]
        assertTrue(p95 < 30.milliseconds, "p95 send time $p95")
        connection.close()
    }

    @Test
    fun answersPingsFromTheTV(): Unit = runBlocking {
        val (server) = server()
        val connection = open(server)
        val replies = MessageWatcher(connection, background)
        connection.send(WebSocketMessage.Text("ready"))
        replies.next()
        assertTrue(server.pingFirstClient(2.seconds), "no pong; the server saw ${server.events}")
        connection.close()
    }

    @Test
    fun silenceFailsTheConnection(): Unit = runBlocking {
        val (server) = server(silent = true)
        val request = WebSocketRequest(URI("ws://127.0.0.1:${server.port}/"), idleTimeout = 600.milliseconds)
        val connection = OkHttpWebSocketConnector().connect(request)
        val start = TimeSource.Monotonic.markNow()
        val end = MessageWatcher(connection, background).ended(5.seconds)
        assertEquals(TransportError.TimedOut, end?.exceptionOrNull(), "the messages ended with $end")
        assertTrue(start.elapsedNow() < 2.seconds, "took ${start.elapsedNow()}")
    }

    @Test
    fun pongsKeepAQuietConnectionOpen(): Unit = runBlocking {
        val (server) = server(silent = true)
        // The silence timeout stays well above the delays a busy runner adds to pongs, and the quiet
        // time exceeds it: only pongs can keep the connection open. OkHttp also fails a connection
        // whose pong is not back by the next ping, so the interval is longer than on iOS (250 ms).
        val keepAlive = WebSocketKeepAlive(pingInterval = 400.milliseconds, silenceTimeout = 2.seconds)
        val connection = open(server, options = OkHttpWebSocketConnector.Options(keepAlive = keepAlive))
        val watcher = MessageWatcher(connection, background)
        delay(3.seconds)
        try {
            connection.send(WebSocketMessage.Text("still here"))
        } catch (error: TransportError) {
            val ending = watcher.ended(1.seconds) ?: "had not ended a second later"
            fail("the send failed with $error; the connection $ending; the server saw ${server.events}")
        }
        watcher.ending?.let { fail("the quiet connection $it; the server saw ${server.events}") }
        connection.close()
    }

    @Test
    fun trustsOnFirstUseAndPins(): Unit = runBlocking {
        val (server, held) = server(tls = true)
        val serverCertificate = Bytes.wrap(assertNotNull(held).certificate.encoded)

        val first = open(server, "wss", trust = ServerTrust.TrustOnFirstUse(pinnedSha256 = null))
        val certificate = assertNotNull(first.peerCertificate)
        assertEquals(serverCertificate, certificate.der)
        assertEquals(Hashing.sha256(serverCertificate), certificate.sha256)
        val replies = MessageWatcher(first, background)
        first.send(WebSocketMessage.Text("secure"))
        assertEquals(WebSocketMessage.Text("secure"), replies.next())
        first.close()

        val pinned = open(server, "wss", trust = ServerTrust.TrustOnFirstUse(pinnedSha256 = certificate.sha256))
        assertEquals(certificate, pinned.peerCertificate)
        pinned.close()

        val changed = assertFailsWith<TransportError> {
            open(server, "wss", trust = ServerTrust.TrustOnFirstUse(pinnedSha256 = Bytes.wrap(ByteArray(32))))
        }
        assertEquals(TransportError.Tls(TofuFailure.CertificateChanged), changed)
        val named = assertFailsWith<TransportError> {
            open(server, "wss", host = "localhost", trust = ServerTrust.TrustOnFirstUse(pinnedSha256 = null))
        }
        assertEquals(TransportError.Tls(TofuFailure.UntrustedHost), named)
        assertFailsWith<TransportError> { open(server, "wss", trust = ServerTrust.System) }
    }

    @Test
    fun refusesBadRequestsBeforeConnecting(): Unit = runBlocking {
        val connector = OkHttpWebSocketConnector()
        for (url in listOf("http://127.0.0.1:1/", "ws://127.0.0.1:0/")) {
            assertEquals(TransportError.InvalidUrl, assertFailsWith<TransportError> { connector.connect(WebSocketRequest(URI(url))) })
        }
        val injected = WebSocketRequest(URI("ws://127.0.0.1:1/"), headers = mapOf("X-Name" to "a\r\nHost: evil"))
        assertEquals(TransportError.InvalidUrl, assertFailsWith<TransportError> { connector.connect(injected) })
        assertEquals(
            TransportError.ConnectionRefused,
            assertFailsWith<TransportError> { connector.connect(WebSocketRequest(URI("ws://127.0.0.1:1/"))) },
        )
    }

    @Test
    fun aSendAfterCloseFailsAsClosed(): Unit = runBlocking {
        val (server) = server()
        val connection = open(server)
        connection.close()
        assertEquals(TransportError.Closed, assertFailsWith<TransportError> { connection.send(WebSocketMessage.Text("late")) })
        connection.close() // a second close is harmless
    }

    @Test
    fun theServerClosingEndsTheMessagesNormally(): Unit = runBlocking {
        val server = HandshakeBreaker.started(HandshakeBreaker.Behavior.UpgradeThenSend(Frames.server(0x88, byteArrayOf(0x03, 0xE8.toByte()))))
        servers += server
        val connection = OkHttpWebSocketConnector().connect(WebSocketRequest(URI("ws://127.0.0.1:${server.port}/")))
        assertEquals(Result.success(Unit), MessageWatcher(connection, background).ended(5.seconds))
    }
}

class OkHttpRouteTest {
    @Test
    fun literalsAndNamesGoIntoTheUrl() {
        for (host in listOf("192.168.1.20", "fe80::1", "tv.example.com")) {
            val route = OkHttpRoute.of(UrlEndpoint(host, 80, usesTls = false))
            assertEquals(host, route.urlHost)
            assertNull(route.dns)
        }
    }

    @Test
    fun zonedLiteralsResolveOnlyThroughTheirOwnResolver() {
        val route = OkHttpRoute.of(UrlEndpoint("fe80::1%1", 3_000, usesTls = false))
        val resolver = assertNotNull(route.dns)
        val address = assertIs<Inet6Address>(resolver.lookup(route.urlHost).single())
        assertEquals(1, address.scopeId)
        assertFailsWith<java.net.UnknownHostException> { resolver.lookup("tv.example.com") }
        assertEquals(TransportError.InvalidUrl, assertFailsWith<TransportError> { OkHttpRoute.of(UrlEndpoint("fe80::+1%1", 80, false)) })
    }
}

/** Reads a connection's messages from a coroutine of its own. */
class MessageWatcher(connection: WebSocketConnection, scope: CoroutineScope) {
    private val received = Channel<WebSocketMessage>(Channel.UNLIMITED)
    private val end = CompletableDeferred<Result<Unit>>()

    /** How the messages ended ("completed" or "failed with …"); null while they go on. */
    @Volatile
    var ending: String? = null
        private set

    init {
        scope.launch {
            val result = try {
                connection.messages.collect { received.send(it) }
                Result.success(Unit)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Result.failure(error)
            }
            ending = result.exceptionOrNull()?.let { "failed with $it" } ?: "completed"
            end.complete(result)
            received.close()
        }
    }

    /** The next message; throws when none comes within [limit]. */
    suspend fun next(limit: Duration = 5.seconds): WebSocketMessage = withTimeout(limit) { received.receive() }

    /** How the messages ended, waiting up to [limit]; null when they still go on. */
    suspend fun ended(limit: Duration): Result<Unit>? = withTimeoutOrNull(limit) { end.await() }
}
