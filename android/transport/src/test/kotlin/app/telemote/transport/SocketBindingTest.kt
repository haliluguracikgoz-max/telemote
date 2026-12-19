package app.telemote.transport

import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.util.Collections
import javax.net.ssl.SSLSocket
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * Every TCP connection to a TV passes through the [SocketBinding] twice, whichever transport opens
 * it: unconnected, to be bound, and once connected, for its options. Both times it is the TCP socket
 * itself, never the TLS layer.
 */
@LoopbackIntegration
@Timeout(60)
class SocketBindingTest {
    private class Recorder : SocketBinding {
        val bound: MutableList<Socket> = Collections.synchronizedList(ArrayList())
        val connected: MutableList<Socket> = Collections.synchronizedList(ArrayList())

        override fun bind(socket: Socket) {
            assertFalse(socket.isConnected, "bound after it connected")
            bound += socket
        }

        override fun bind(socket: DatagramSocket) = Unit

        override fun connected(socket: Socket) {
            assertTrue(socket.isConnected, "not connected yet")
            connected += socket
        }

        fun assertOneConnection() {
            assertEquals(1, bound.size, "bound sockets")
            assertEquals(1, connected.size, "connected sockets")
            assertSame(bound.single(), connected.single())
            assertFalse(connected.single() is SSLSocket, "the TLS layer, not the TCP socket")
        }
    }

    private val recorder = Recorder()
    private val trust = ServerTrust.TrustOnFirstUse(pinnedSha256 = null)

    private fun serverTls(secure: Boolean) = if (secure) TestCertificates.serverContext(TestCertificates.server()) else null

    @ParameterizedTest(name = "tls={0}")
    @ValueSource(booleans = [false, true])
    fun streams(secure: Boolean): Unit = runBlocking {
        EchoServer.started(serverTls(secure)).use { server ->
            val request = StreamRequest(host = HOST, port = server.port, tls = trust.takeIf { secure })
            SocketStreamConnector(sockets = recorder).connect(request).close()
            recorder.assertOneConnection()
        }
    }

    @ParameterizedTest(name = "tls={0}")
    @ValueSource(booleans = [false, true])
    fun webSockets(secure: Boolean): Unit = runBlocking {
        WebSocketTestServer(tls = serverTls(secure)).use { server ->
            server.start()
            val url = URI("${if (secure) "wss" else "ws"}://$HOST:${server.port}/")
            OkHttpWebSocketConnector(sockets = recorder).connect(WebSocketRequest(url = url, trust = trust)).close()
            recorder.assertOneConnection()
        }
    }

    /** Plain requests share a kept connection, which counts once. */
    @ParameterizedTest(name = "tls={0}")
    @ValueSource(booleans = [false, true])
    fun http(secure: Boolean): Unit = runBlocking {
        MockWebServer().use { server ->
            serverTls(secure)?.let { server.useHttps(it.socketFactory) }
            server.start(InetAddress.getByName(HOST), 0)
            val client = OkHttpHttpClient(sockets = recorder)
            val url = URI("${if (secure) "https" else "http"}://$HOST:${server.port}/")
            repeat(if (secure) 1 else 2) {
                server.enqueue(MockResponse(body = "ok"))
                assertEquals(200, client.send(HttpRequest(url = url, trust = trust)).status)
            }
            recorder.assertOneConnection()
        }
    }

    /** The options come before the TLS handshake, which already counts on them. */
    @Test
    fun optionsComeBeforeTheHandshake(): Unit = runBlocking {
        HandshakeBreaker.started(HandshakeBreaker.Behavior.Close).use { server ->
            val request = StreamRequest(host = HOST, port = server.port, tls = trust)
            assertFailsWith<TransportError> { SocketStreamConnector(sockets = recorder).connect(request) }
            recorder.assertOneConnection()
        }
    }

    private companion object {
        const val HOST = "127.0.0.1"
    }
}
