// Ported from the stream half of NWStreamIntegrationTests in
// ios/Packages/Transport/Tests/TransportTests/Integration/AppleTransportIntegrationTests.swift, plus
// the edge cases of the port: trust on first use, the ways a stream ends, and cancellation.
package app.telemote.transport

import app.telemote.core.Bytes
import app.telemote.core.encodeUtf8
import app.telemote.transport.HandshakeBreaker.Behavior
import java.io.ByteArrayOutputStream
import java.util.Collections
import javax.net.ssl.SSLSocket
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.tls.HandshakeCertificates
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

@LoopbackIntegration
@Timeout(60)
class SocketStreamConnectorTest {
    private val connector = SocketStreamConnector()

    @Test
    fun tcpEchoesAndReportsRefusals(): Unit = runBlocking {
        EchoServer.started().use { server ->
            val connection = connector.connect(StreamRequest(host = "127.0.0.1", port = server.port))
            assertNull(connection.peerCertificate, "plain TCP has no certificate")
            val payload = Bytes.wrap(ByteArray(200_000) { it.toByte() })
            connection.send(payload)
            assertEquals(payload, readAll(payload.size, connection))
            connection.close()
        }
        // Not the port the server freed, which another test's server may take at once: nothing listens
        // on port 1 (tcpmux), and a server that asks for any port gets one from the ephemeral range.
        assertEquals(TransportError.ConnectionRefused, failure(StreamRequest(host = "127.0.0.1", port = 1)))
    }

    @Test
    fun tlsStreamsPresentTheClientCertificate(): Unit = runBlocking {
        val serverCertificate = TestCertificates.server()
        val client = TestCertificates.client("tls-client")
        val presented = Collections.synchronizedList(mutableListOf<Bytes>())
        val context = TestCertificates.recordingServerContext(serverCertificate, presented)
        EchoServer.started(context, needClientCertificate = true).use { server ->
            val request = StreamRequest(
                host = "127.0.0.1",
                port = server.port,
                tls = ServerTrust.TrustOnFirstUse(pinnedSha256 = null),
                clientIdentity = client,
            )
            val connection = connector.connect(request)
            connection.send("pairing".encodeUtf8())
            assertEquals("pairing".encodeUtf8(), readAll(7, connection))
            assertEquals(listOf(client.certificateDer), presented.toList())
            assertEquals(Bytes.wrap(serverCertificate.certificate.encoded), connection.peerCertificate?.der)
            connection.close()
        }
    }

    /** The test server itself: a client that trusts exactly its certificate completes the handshake. */
    @Test
    fun echoServerCompletesTlsHandshakes() {
        val certificate = TestCertificates.server()
        EchoServer.started(TestCertificates.serverContext(certificate)).use { server ->
            val trusting = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
            (trusting.sslSocketFactory().createSocket("127.0.0.1", server.port) as SSLSocket).use { socket ->
                socket.soTimeout = 5_000
                socket.startHandshake()
                assertEquals(certificate.certificate, socket.session.peerCertificates.first())
                socket.outputStream.write(byteArrayOf(1, 2, 3))
                val echoed = ByteArray(3)
                var count = 0
                while (count < echoed.size) {
                    val read = socket.inputStream.read(echoed, count, echoed.size - count)
                    if (read < 0) break
                    count += read
                }
                assertEquals(listOf<Byte>(1, 2, 3), echoed.toList())
            }
        }
    }

    @Test
    fun connectTimeoutsAreHonoured(): Unit = runBlocking {
        val start = TimeSource.Monotonic.markNow()
        val error = failure(StreamRequest(host = "10.255.255.1", port = 9, connectTimeout = 1.seconds))
        assertNotNull(error, "connected to an address that answers nothing")
        assertTrue(start.elapsedNow() < 3.seconds, "took ${start.elapsedNow()}")
    }

    /** Trust on first use accepts any certificate without a pin, then only the pinned one. */
    @Test
    fun pinsTheCertificateOnFirstUse(): Unit = runBlocking {
        val certificate = TestCertificates.server()
        EchoServer.started(TestCertificates.serverContext(certificate)).use { server ->
            val der = Bytes.wrap(certificate.certificate.encoded)
            val pin = Hashing.sha256(der)
            val first = connector.connect(tls(server.port, ServerTrust.TrustOnFirstUse(pinnedSha256 = null)))
            assertEquals(der, first.peerCertificate?.der)
            assertEquals(pin, first.peerCertificate?.sha256)
            first.close()

            val pinned = connector.connect(tls(server.port, ServerTrust.TrustOnFirstUse(pinnedSha256 = pin)))
            pinned.send("ping".encodeUtf8())
            assertEquals("ping".encodeUtf8(), readAll(4, pinned))
            pinned.close()

            val otherPin = ServerTrust.TrustOnFirstUse(pinnedSha256 = Bytes.wrap(ByteArray(32)))
            assertEquals(TransportError.Tls(TofuFailure.CertificateChanged), failure(tls(server.port, otherPin)))
            // System trust does not take a self-signed certificate.
            assertEquals(TransportError.TlsHandshakeFailed, failure(tls(server.port, ServerTrust.System)))
        }
    }

    /**
     * The reader runs ahead of the collector, as on iOS: an echo that piles up while a long send goes
     * out cannot stall that send.
     */
    @Test
    fun aLongSendCompletesWhileItsEchoWaitsUnread(): Unit = runBlocking {
        EchoServer.started().use { server ->
            val connection = connector.connect(StreamRequest(host = "127.0.0.1", port = server.port))
            val payload = Bytes.wrap(ByteArray(8 shl 20) { (it % 251).toByte() })
            connection.send(payload)
            assertEquals(payload, readAll(payload.size, connection))
            connection.close()
        }
    }

    /** close() ends the incoming bytes normally, and sends after it fail as closed. */
    @Test
    fun closeEndsTheStream(): Unit = runBlocking {
        EchoServer.started().use { server ->
            val connection = connector.connect(StreamRequest(host = "127.0.0.1", port = server.port))
            connection.send("one".encodeUtf8())
            assertEquals("one".encodeUtf8(), readAll(3, connection))
            connection.close()
            assertEquals(emptyList<Bytes>(), withTimeout(5.seconds) { connection.incoming.toList() })
            assertEquals(TransportError.Closed, sendFailure(connection, "two".encodeUtf8()))
            connection.close() // a second close does nothing
        }
    }

    /** A peer that closes ends the incoming bytes normally after what it sent; later sends fail as closed. */
    @Test
    fun aPeerThatClosesEndsTheStream(): Unit = runBlocking {
        HandshakeBreaker.started(Behavior.Answer("bye".toByteArray(), thenClose = true)).use { server ->
            val connection = connector.connect(StreamRequest(host = "127.0.0.1", port = server.port))
            connection.send("hello\r\n\r\n".encodeUtf8())
            val received = withTimeout(5.seconds) { connection.incoming.toList() }
            assertEquals("bye", received.fold(Bytes.wrap(ByteArray(0))) { all, chunk -> all + chunk }.decodeUtf8())
            assertEquals(TransportError.Closed, sendFailure(connection, "late".encodeUtf8()))
            connection.close()
        }
    }

    /** A peer that resets the connection fails the incoming bytes as closed. */
    @Test
    fun aPeerThatResetsFailsTheStream(): Unit = runBlocking {
        HandshakeBreaker.started(Behavior.Abort).use { server ->
            val connection = connector.connect(StreamRequest(host = "127.0.0.1", port = server.port))
            connection.send("x".encodeUtf8())
            val end = withTimeout(5.seconds) {
                try {
                    connection.incoming.collect {}
                    null
                } catch (error: TransportError) {
                    error
                }
            }
            assertEquals(TransportError.Closed, end)
            assertEquals(TransportError.Closed, sendFailure(connection, "late".encodeUtf8()))
            connection.close()
        }
    }

    /** A server that never answers the ClientHello fails the connect at the connect timeout. */
    @Test
    fun aSilentTlsServerTimesOut(): Unit = runBlocking {
        HandshakeBreaker.started(Behavior.Ignore).use { server ->
            val request = tls(server.port, ServerTrust.TrustOnFirstUse(pinnedSha256 = null), connectTimeout = 500.milliseconds)
            val start = TimeSource.Monotonic.markNow()
            assertEquals(TransportError.TimedOut, failure(request))
            val elapsed = start.elapsedNow()
            assertTrue(elapsed >= 450.milliseconds && elapsed < 2.seconds, "took $elapsed")
        }
    }

    /** Cancelling a connect that waits for the TLS answer ends it at once, not at the connect timeout. */
    @Test
    fun cancellingAConnectEndsItAtOnce(): Unit = runBlocking {
        HandshakeBreaker.started(Behavior.Ignore).use { server ->
            val request = tls(server.port, ServerTrust.TrustOnFirstUse(pinnedSha256 = null), connectTimeout = 10.seconds)
            val attempt = async(Dispatchers.IO) { connector.connect(request) }
            assertTrue(Waiting.poll(5.seconds) { server.reacted }, "the server saw ${server.events}")
            delay(200.milliseconds)
            val start = TimeSource.Monotonic.markNow()
            attempt.cancel()
            attempt.join()
            assertTrue(attempt.isCancelled, "the connect was not cancelled")
            assertTrue(start.elapsedNow() < 1.seconds, "cancelling took ${start.elapsedNow()}")
        }
    }

    private suspend fun failure(request: StreamRequest): TransportError? = try {
        connector.connect(request).close()
        null
    } catch (error: TransportError) {
        error
    }

    private companion object {
        fun tls(port: Int, trust: ServerTrust, connectTimeout: Duration = 5.seconds) =
            StreamRequest(host = "127.0.0.1", port = port, tls = trust, connectTimeout = connectTimeout)

        /** Collects at least [count] bytes from [connection], within 10 seconds. */
        suspend fun readAll(count: Int, connection: StreamConnection): Bytes {
            val received = ByteArrayOutputStream()
            withTimeout(10.seconds) {
                connection.incoming.first { chunk ->
                    received.write(chunk.toByteArray())
                    received.size() >= count
                }
            }
            return Bytes.wrap(received.toByteArray())
        }

        suspend fun sendFailure(connection: StreamConnection, data: Bytes): TransportError? = try {
            connection.send(data)
            null
        } catch (error: TransportError) {
            error
        }
    }
}
