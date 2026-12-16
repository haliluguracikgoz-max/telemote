// Ported from ios/Packages/Transport/Tests/TransportTests/FakesTests.swift and the fake convenience
// tests of ScriptedPeerTests.swift.
package app.telemote.transport.testing

import app.cash.turbine.test
import app.telemote.core.Bytes
import app.telemote.core.encodeUtf8
import app.telemote.transport.HttpRequest
import app.telemote.transport.HttpResponse
import app.telemote.transport.ServerTrust
import app.telemote.transport.StreamRequest
import app.telemote.transport.TransportError
import app.telemote.transport.WebSocketMessage
import app.telemote.transport.WebSocketRequest
import java.net.URI
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class FakesTest {
    @Test
    fun webSocketFakeRecordsAndAnswers() = runTest {
        val connection = FakeWebSocketConnection { message ->
            if (message is WebSocketMessage.Text) listOf(WebSocketMessage.Text("echo:${message.text}")) else emptyList()
        }
        connection.send(WebSocketMessage.Text("ping"))
        connection.messages.test {
            assertEquals(WebSocketMessage.Text("echo:ping"), awaitItem())
            assertEquals(listOf("ping"), connection.sentText)
            connection.close()
            awaitComplete()
        }
        assertFailsWith<TransportError.Closed> { connection.send(WebSocketMessage.Text("late")) }
    }

    @Test
    fun aFailedFakeEndsItsMessagesWithTheError() = runTest {
        val connection = FakeWebSocketConnection()
        connection.receive(WebSocketMessage.Binary(Bytes.of(1)))
        connection.fail(TransportError.ConnectionFailed)
        connection.messages.test {
            assertEquals(WebSocketMessage.Binary(Bytes.of(1)), awaitItem())
            assertEquals(TransportError.ConnectionFailed, awaitError())
        }
    }

    @Test
    fun connectorRecordsRequests() = runTest {
        val connection = FakeWebSocketConnection()
        val connector = FakeWebSocketConnector { connection }
        val url = URI("wss://192.168.1.20:8002/api/v2/channels/samsung.remote.control")
        connector.connect(WebSocketRequest(url = url, trust = ServerTrust.TrustOnFirstUse(pinnedSha256 = null)))
        assertEquals(listOf(url), connector.requests.map { it.url })
    }

    @Test
    fun httpFakeEnforcesTheResponseLimit() = runTest {
        val client = FakeHttpClient { HttpResponse(status = 200, body = Bytes.wrap(ByteArray(11))) }
        val url = URI("http://192.168.1.30:8060/query/device-info")
        assertFailsWith<TransportError.ResponseTooLarge> {
            client.send(HttpRequest(url = url, maximumResponseBytes = 10))
        }
        assertEquals(1, client.requests.size)
    }

    @Test
    fun streamFakeRecordsAnswersAndFails() = runTest {
        val connection = FakeStreamConnection { data -> listOf(data + Bytes.of(0xFF)) }
        connection.send(Bytes.of(1, 2))
        connection.receive(Bytes.of(9))
        connection.fail(TransportError.TimedOut)
        connection.incoming.test {
            assertEquals(Bytes.of(1, 2, 0xFF), awaitItem())
            assertEquals(Bytes.of(9), awaitItem())
            assertEquals(TransportError.TimedOut, awaitError())
        }
        assertEquals(listOf(Bytes.of(1, 2)), connection.sent)
        connection.close()
        assertTrue(connection.closed)
        assertFailsWith<TransportError.Closed> { connection.send(Bytes.of(3)) }
    }

    @Test
    fun fixturesResolveFromTheRepositoryRoot() {
        assertTrue(Fixtures.file("CLAUDE.md").isFile)
        assertTrue(Fixtures.file("shared/protocol-fixtures").isDirectory)
    }

    @Test
    fun fixtureHelpersReadHexAndPem() {
        assertEquals(Bytes.of(0xAB, 0x01, 0xFF), Fixtures.hexBytes("ab:01 ff"))
        assertFailsWith<IllegalArgumentException> { Fixtures.hexBytes("abc") }
        assertFailsWith<IllegalArgumentException> { Fixtures.hexBytes("zz") }
        val der = Fixtures.pemCertificate("tools/mock-tvs/androidtv/certs/server-a.cert.pem")
        assertEquals(0x30, der.unsigned(0), "a DER certificate is a SEQUENCE")
        assertTrue(der.size > 300)
    }
}

class ClientIdentityFakesTest {
    @Test
    fun identitiesAreCreatedOncePerLabelAndDeleted() = runTest {
        var made = 0
        val provider = FakeClientIdentityProvider { label, _ ->
            made += 1
            FakeClientIdentity(certificateDer = label.encodeUtf8())
        }
        val first = provider.identity(label = "tv-1", commonName = "Telemote")
        val again = provider.identity(label = "tv-1", commonName = "ignored")
        assertEquals(first.certificateDer, again.certificateDer)
        assertEquals(1, made)
        provider.deleteIdentity(label = "tv-1")
        assertEquals(listOf("tv-1"), provider.deletedLabels)
        provider.identity(label = "tv-1", commonName = "Telemote")
        assertEquals(2, made, "a deleted identity is made again")
    }
}

class FakeConvenienceTest {
    private val url = URI("ws://192.168.1.2:8001/api/v2/channels/samsung.remote.control")

    @Test
    fun connectorsHandOutConnectionsInOrder() = runTest {
        val request = WebSocketRequest(url = url)
        val first = FakeWebSocketConnection()
        val second = FakeWebSocketConnection()
        val connector = FakeWebSocketConnector(connections = listOf(first, second))
        assertSame(first, connector.connect(request))
        assertSame(second, connector.connect(request))
        assertFailsWith<TransportError.ConnectionRefused> { connector.connect(request) }
        assertEquals(3, connector.requests.size)

        val refusing = FakeStreamConnector(failingWith = TransportError.TimedOut)
        assertFailsWith<TransportError.TimedOut> {
            refusing.connect(StreamRequest(host = "192.168.1.3", port = 6466, tls = ServerTrust.System))
        }
        assertEquals(listOf(6466), refusing.requests.map { it.port })
        assertEquals(listOf("192.168.1.3:6466"), refusing.requestedEndpoints)

        val single = FakeStreamConnection()
        val always = FakeStreamConnector(connection = single)
        assertSame(single, always.connect(StreamRequest(host = "192.168.1.3", port = 6467)))
        assertSame(single, always.connect(StreamRequest(host = "192.168.1.3", port = 6467)))
    }

    @Test
    fun routesAnswerByMethodAndPath() = runTest {
        val client = FakeHttpClient(
            routes = listOf(
                HttpRoute(HttpRequest.Method.Get, "/query/device-info", text = "<device-info/>"),
                HttpRoute(HttpRequest.Method.Post, "/keypress/Lit_%20"),
                HttpRoute(HttpRequest.Method.Post, "*", status = 403, text = "ECP command not allowed in Limited mode."),
            ),
        )
        val info = client.send(HttpRequest(url = URI("http://192.168.1.5:8060/query/device-info")))
        assertEquals(200, info.status)
        assertEquals("<device-info/>".encodeUtf8(), info.body)
        val space = URI("http://192.168.1.5:8060/keypress/Lit_%20")
        assertEquals(200, client.send(HttpRequest(method = HttpRequest.Method.Post, url = space)).status)
        val home = URI("http://192.168.1.5:8060/keypress/Home")
        assertEquals(403, client.send(HttpRequest(method = HttpRequest.Method.Post, url = home)).status)
        val missing = URI("http://192.168.1.5:8060/query/apps")
        assertEquals(404, client.send(HttpRequest(url = missing)).status)
        assertEquals(4, client.requests.size)
    }

    @Test
    fun latencyWrappersPauseWhereAsked() = runTest {
        val pauses = mutableListOf<Duration>()
        val pause: LatencyPause = { pauses.add(it) }
        val latency = InjectedLatency(connect = 30.milliseconds, send = 5.milliseconds, receive = 7.milliseconds)
        val echo = FakeWebSocketConnection { message -> listOf(message) }
        val connector = LatencyWebSocketConnector(FakeWebSocketConnector(connection = echo), latency, pause)
        val connection = connector.connect(WebSocketRequest(url = url))
        connection.send(WebSocketMessage.Text("ping"))
        connection.messages.test {
            assertEquals(WebSocketMessage.Text("ping"), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(listOf(30.milliseconds, 5.milliseconds, 7.milliseconds), pauses)

        val datagrams = FakeDatagramSender(broadcastAddresses = mapOf("192.168.1.20" to "192.168.1.255"))
        val slow = LatencyDatagramSender(datagrams, latency, pause)
        assertEquals("192.168.1.255", slow.directedBroadcastAddress("192.168.1.20"))
        slow.send(Bytes.of(1), host = "192.168.1.20", port = 9)
        assertEquals(1, datagrams.sent.size)
        assertEquals(35.milliseconds, pauses.last())
        slow.sendBroadcast(Bytes.of(1), address = "192.168.1.255", port = 9)
        assertEquals(listOf("192.168.1.255"), datagrams.broadcasts.map { it.host })
    }

    @Test
    fun latencyWrappersCoverStreamsHttpAndPlainSenders() = runTest {
        val pauses = mutableListOf<Duration>()
        val pause: LatencyPause = { pauses.add(it) }
        val latency = InjectedLatency(connect = 10.milliseconds, send = 2.milliseconds, receive = 3.milliseconds)
        val echo = FakeStreamConnection { data -> listOf(data) }
        val streams = LatencyStreamConnector(FakeStreamConnector(connection = echo), latency, pause)
        val stream = streams.connect(StreamRequest(host = "192.168.1.3", port = 6466))
        stream.send(Bytes.of(4))
        stream.incoming.test {
            assertEquals(Bytes.of(4), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(listOf(10.milliseconds, 2.milliseconds, 3.milliseconds), pauses)

        pauses.clear()
        val http = LatencyHttpClient(FakeHttpClient { HttpResponse(status = 204) }, latency, pause)
        assertEquals(204, http.send(HttpRequest(url = URI("http://192.168.1.5:8060/"))).status)
        assertEquals(listOf(12.milliseconds, 3.milliseconds), pauses)

        val plain = LatencyDatagramSender(
            object : app.telemote.transport.DatagramSending {
                override suspend fun send(payload: Bytes, host: String, port: Int) = Unit
            },
            InjectedLatency(),
            pause,
        )
        assertEquals(null, plain.directedBroadcastAddress("192.168.1.20"))
        assertFailsWith<TransportError.UnsupportedOnThisPlatform> {
            plain.sendBroadcast(Bytes.of(1), address = "192.168.1.255", port = 9)
        }
    }
}
