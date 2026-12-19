package app.telemote.transport

import app.telemote.core.encodeUtf8
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.SocketFactory
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * A TV that vanishes without a word (unplugged, or off the Wi-Fi) ends an open connection with
 * ETIMEDOUT, as soon as `:transport-android` has it. Plain and over TLS, that has to arrive as a
 * connection lost to a timeout, which the session manager restores silently, and never as a TLS
 * failure, which the Android TV adapter takes for a lost pairing.
 */
@LoopbackIntegration
@Timeout(60)
class VanishedPeerTest {
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val record = TlsHandshakeRecord()
    private val raw = VanishingSocket()

    @AfterEach
    fun tearDown() {
        background.cancel()
        raw.close()
    }

    private fun serverTls(secure: Boolean) = if (secure) TestCertificates.serverContext(TestCertificates.server()) else null

    /** The transports' own socket, over the one whose peer vanishes. */
    private fun socket(port: Int, secure: Boolean): Socket {
        val tls = TlsClientSetup(ServerTrust.TrustOnFirstUse(pinnedSha256 = null), HOST, port, keyManager = null, record = record)
        return LayeredSocket(SocketBinding.SYSTEM, tls.takeIf { secure }, TIMEOUT_MILLIS, raw) { input -> input }
    }

    @ParameterizedTest(name = "tls={0}")
    @ValueSource(booleans = [false, true])
    fun aStreamIsLost(secure: Boolean): Unit = runBlocking {
        EchoServer.started(serverTls(secure)).use { server ->
            val socket = socket(server.port, secure)
            socket.connect(InetSocketAddress(HOST, server.port), TIMEOUT_MILLIS)
            val connection = SocketStreamConnection(socket, record.accepted, TransportTiming.SEND_TIMEOUT, Dispatchers.IO)
            connection.start(socket.getInputStream(), socket.getOutputStream())
            connection.send("key".encodeUtf8())
            assertEquals("key".encodeUtf8(), withTimeout(5.seconds) { connection.incoming.first() })
            raw.vanish()
            connection.send("lost".encodeUtf8())
            val end = assertFailsWith<TransportError> { withTimeout(5.seconds) { connection.incoming.collect {} } }
            assertEquals(TransportError.TimedOut, end)
            assertEquals(TransportError.TimedOut, assertFailsWith<TransportError> { connection.send("late".encodeUtf8()) })
            connection.close()
        }
    }

    @ParameterizedTest(name = "tls={0}")
    @ValueSource(booleans = [false, true])
    fun aWebSocketIsLost(secure: Boolean): Unit = runBlocking {
        WebSocketTestServer(tls = serverTls(secure)).use { server ->
            server.start()
            val connection = OkHttpWebSocketConnection(
                WebSocketKeepAlive.NONE,
                TransportTiming.SEND_TIMEOUT,
                record,
                Dispatchers.IO,
            )
            val client = SharedOkHttp.client.newBuilder().socketFactory(OneSocket(socket(server.port, secure))).build()
            // Over TLS too, OkHttp sees plain http: the socket does the handshake itself.
            connection.open(client, Request.Builder().url("http://$HOST:${server.port}/").build(), 5.seconds)
            val replies = MessageWatcher(connection, background)
            connection.send(WebSocketMessage.Text("key"))
            assertEquals(WebSocketMessage.Text("key"), replies.next())
            raw.vanish()
            connection.send(WebSocketMessage.Text("lost"))
            val end = replies.ended(5.seconds)
            assertEquals(TransportError.TimedOut, end?.exceptionOrNull(), "the connection ended with $end")
            val late = assertFailsWith<TransportError> { connection.send(WebSocketMessage.Text("late")) }
            assertEquals(TransportError.TimedOut, late)
            connection.close()
        }
    }

    /** Gives OkHttp [socket] for its one connection. */
    private class OneSocket(private val socket: Socket) : SocketFactory() {
        override fun createSocket(): Socket = socket

        override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()

        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            throw UnsupportedOperationException()

        override fun createSocket(host: InetAddress?, port: Int): Socket = throw UnsupportedOperationException()

        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            throw UnsupportedOperationException()
    }

    private companion object {
        const val HOST = "127.0.0.1"
        const val TIMEOUT_MILLIS = 5_000
    }
}
