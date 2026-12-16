// The iOS HTTP client is checked against the Roku mock TV and hostile servers only
// (AppleTransportIntegrationTests.swift, HostileServerTests.swift; ported in MockTvTest and
// HostileServerTest). These loopback tests pin the rest of OkHttpHttpClient: the request as sent,
// kept connections, timeouts, size limits and trust on first use over https.
package app.telemote.transport

import app.telemote.core.Bytes
import app.telemote.core.encodeUtf8
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okio.Buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

@LoopbackIntegration
@Timeout(60)
class OkHttpHttpClientTest {
    private val server = MockWebServer()
    private val client = OkHttpHttpClient()

    @BeforeEach
    fun setUp() {
        server.start(LOOPBACK, 0)
    }

    @AfterEach
    fun tearDown() {
        server.close()
    }

    private fun url(path: String): URI = URI("http://127.0.0.1:${server.port}$path")

    private suspend fun failure(request: HttpRequest): TransportError =
        assertFailsWith<TransportError> { client.send(request) }

    @Test
    fun sendsTheRequestAndReadsTheResponse(): Unit = runBlocking {
        server.enqueue(
            MockResponse.Builder()
                .code(201)
                .addHeader("X-Reply", "one")
                .addHeader("x-reply", "two")
                .addHeader("Content-Type", "text/xml; charset=utf-8")
                .body("<ok/>")
                .build(),
        )
        val response = client.send(
            HttpRequest(
                method = HttpRequest.Method.Post,
                url = url("/launch/12?contentId=a%20b"),
                headers = mapOf("X-Telemote" to "1", "Content-Type" to "application/json"),
                body = """{"key":"Home"}""".encodeUtf8(),
            ),
        )
        assertEquals(201, response.status)
        assertEquals("one, two", response.headers["x-reply"])
        assertEquals("text/xml; charset=utf-8", response.headers["content-type"])
        assertTrue(response.headers.keys.all { it == it.lowercase() }, "${response.headers}")
        assertEquals("<ok/>", response.body.decodeUtf8())

        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals("/launch/12?contentId=a%20b", sent.target)
        assertEquals("127.0.0.1:${server.port}", sent.headers["Host"])
        assertEquals("1", sent.headers["X-Telemote"])
        assertEquals("application/json", sent.headers["Content-Type"])
        assertEquals("""{"key":"Home"}""", sent.body?.utf8())
    }

    @Test
    fun sendsBodilessPostsAndDeletes(): Unit = runBlocking {
        server.enqueue(MockResponse.Builder().code(202).build()) // Roku answers key presses with 202
        server.enqueue(MockResponse.Builder().code(204).build())
        assertEquals(202, client.send(HttpRequest(method = HttpRequest.Method.Post, url = url("/keypress/Home"))).status)
        val press = server.takeRequest()
        assertEquals("POST", press.method)
        assertEquals("0", press.headers["Content-Length"])
        val removed = client.send(HttpRequest(method = HttpRequest.Method.Delete, url = url("/pairing")))
        assertEquals(204, removed.status)
        assertEquals(Bytes.EMPTY, removed.body)
        assertEquals("DELETE", server.takeRequest().method)
    }

    @Test
    fun returnsRedirectsAndKeepsNoCookies(): Unit = runBlocking {
        server.enqueue(
            MockResponse.Builder().code(302).addHeader("Location", "/elsewhere").addHeader("Set-Cookie", "session=1").build(),
        )
        server.enqueue(MockResponse.Builder().body("next").build())
        val redirect = client.send(HttpRequest(url = url("/query/device-info")))
        assertEquals(302, redirect.status)
        assertEquals("/elsewhere", redirect.headers["location"])
        assertEquals("next", client.send(HttpRequest(url = url("/query/apps"))).body.decodeUtf8())
        assertEquals(2, server.requestCount)
        server.takeRequest()
        assertNull(server.takeRequest().headers["Cookie"])
    }

    @Test
    fun keepsConnectionsAliveAndReplacesClosedOnes(): Unit = runBlocking {
        server.enqueue(MockResponse.Builder().body("a").build())
        server.enqueue(MockResponse.Builder().body("b").onResponseEnd(SocketEffect.CloseSocket()).build())
        server.enqueue(MockResponse.Builder().body("c").build())
        assertEquals("a", client.send(HttpRequest(url = url("/1"))).body.decodeUtf8())
        assertEquals("b", client.send(HttpRequest(url = url("/2"))).body.decodeUtf8())
        // The server closed the kept connection after "b": the key press goes out on a new one.
        val press = client.send(HttpRequest(method = HttpRequest.Method.Post, url = url("/keypress/Up")))
        assertEquals("c", press.body.decodeUtf8())
        val first = server.takeRequest()
        val second = server.takeRequest()
        val third = server.takeRequest()
        assertEquals(first.connectionIndex, second.connectionIndex)
        assertNotEquals(second.connectionIndex, third.connectionIndex)
        assertEquals("/keypress/Up", third.target)
    }

    @Test
    fun boundsTheWholeExchange(): Unit = runBlocking {
        server.enqueue(MockResponse.Builder().headersDelay(2, TimeUnit.SECONDS).body("late").build())
        server.enqueue(MockResponse.Builder().body("a".repeat(1_000)).throttleBody(10, 1, TimeUnit.SECONDS).build())
        for (path in listOf("/slow-head", "/slow-body")) {
            val started = TimeSource.Monotonic.markNow()
            assertEquals(TransportError.TimedOut, failure(HttpRequest(url = url(path), timeout = 300.milliseconds)), path)
            assertTrue(started.elapsedNow() < 1.5.seconds, "$path took ${started.elapsedNow()}")
        }
    }

    @Test
    fun cancellingTheCallerEndsTheExchange(): Unit = runBlocking {
        // Short enough for MockWebServer.close(), which waits for a response still sleeping in its delay.
        server.enqueue(MockResponse.Builder().headersDelay(3, TimeUnit.SECONDS).build())
        val sending = launch(Dispatchers.IO) { client.send(HttpRequest(url = url("/slow"), timeout = 30.seconds)) }
        assertTrue(Waiting.poll(5.seconds) { server.requestCount == 1 }, "the request never arrived")
        val started = TimeSource.Monotonic.markNow()
        sending.cancelAndJoin()
        assertTrue(started.elapsedNow() < 1.seconds, "cancelling took ${started.elapsedNow()}")
    }

    @Test
    fun stopsReadingAtTheSizeLimit(): Unit = runBlocking {
        val limit = 1_024
        server.enqueue(MockResponse.Builder().body("a".repeat(limit)).build())
        server.enqueue(MockResponse.Builder().body("a".repeat(limit + 1)).build())
        server.enqueue(MockResponse.Builder().chunkedBody("a".repeat(limit + 1), 100).build())
        server.enqueue(MockResponse.Builder().addHeader("Content-Encoding", "gzip").body(gzip(limit * 64)).build())
        server.enqueue(MockResponse.Builder().addHeader("Content-Encoding", "gzip").body(gzip(limit)).build())
        server.enqueue(MockResponse.Builder().body("a").build())

        suspend fun get(path: String, maximum: Int = limit) =
            client.send(HttpRequest(url = url(path), maximumResponseBytes = maximum))

        assertEquals(limit, get("/at-the-limit").body.size)
        assertEquals(TransportError.ResponseTooLarge, assertFailsWith<TransportError> { get("/declared") })
        assertEquals(TransportError.ResponseTooLarge, assertFailsWith<TransportError> { get("/chunked") })
        // A small compressed body must not unpack past the limit.
        assertEquals(TransportError.ResponseTooLarge, assertFailsWith<TransportError> { get("/compressed-bomb") })
        assertEquals(limit, get("/compressed").body.size)
        assertEquals(TransportError.ResponseTooLarge, assertFailsWith<TransportError> { get("/no-room", maximum = 0) })
    }

    @Test
    fun reportsRefusalsAndRejectsBadRequests(): Unit = runBlocking {
        assertEquals(TransportError.ConnectionRefused, failure(HttpRequest(url = URI("http://127.0.0.1:1/"))))
        val badUrls = listOf(
            "ws://127.0.0.1:${server.port}/",
            "ftp://127.0.0.1:${server.port}/",
            "http:/no-host",
            "http://127.0.0.1:0/",
            "http://127.0.0.1:65536/",
        )
        for (bad in badUrls) assertEquals(TransportError.InvalidUrl, failure(HttpRequest(url = URI(bad))), bad)
        val badRequests = listOf(
            HttpRequest(url = url("/"), headers = mapOf("X-Test" to "a\r\nX-Injected: b")),
            HttpRequest(url = url("/"), headers = mapOf("Bad Name" to "x")),
            HttpRequest(url = url("/"), headers = mapOf("X-Nul" to "a\u0000b")),
            HttpRequest(url = url("/"), body = "a GET has no body".encodeUtf8()),
        )
        for (bad in badRequests) assertEquals(TransportError.InvalidUrl, failure(bad), "$bad")
        assertEquals(0, server.requestCount)
    }

    @Test
    fun trustsOnFirstUseOverHttps(): Unit = runBlocking {
        val held = TestCertificates.server()
        MockWebServer().use { tls ->
            tls.useHttps(TestCertificates.serverContext(held).socketFactory)
            tls.start(LOOPBACK, 0)
            repeat(2) { tls.enqueue(MockResponse.Builder().body("secure").build()) }
            val url = URI("https://127.0.0.1:${tls.port}/query/device-info")
            val pin = Hashing.sha256(Bytes.wrap(held.certificate.encoded))

            val first = client.send(HttpRequest(url = url, trust = ServerTrust.TrustOnFirstUse(pinnedSha256 = null)))
            assertEquals("secure", first.body.decodeUtf8())
            val pinned = client.send(HttpRequest(url = url, trust = ServerTrust.TrustOnFirstUse(pinnedSha256 = pin)))
            assertEquals("secure", pinned.body.decodeUtf8())
            val sent = tls.takeRequest()
            assertNotNull(sent.handshake, "the request did not go over TLS")
            assertEquals("127.0.0.1:${tls.port}", sent.headers["Host"])

            val otherPin = ServerTrust.TrustOnFirstUse(pinnedSha256 = Bytes.wrap(ByteArray(32)))
            assertEquals(TransportError.Tls(TofuFailure.CertificateChanged), failure(HttpRequest(url = url, trust = otherPin)))
            val named = HttpRequest(url = URI("https://localhost:${tls.port}/"), trust = ServerTrust.TrustOnFirstUse(null))
            assertEquals(TransportError.Tls(TofuFailure.UntrustedHost), failure(named))
            // System trust does not take a self-signed certificate.
            assertEquals(TransportError.TlsHandshakeFailed, failure(HttpRequest(url = url)))
            assertEquals(2, tls.requestCount)
        }
    }

    private companion object {
        val LOOPBACK: InetAddress = InetAddress.getByName("127.0.0.1")

        /** [size] zero bytes, gzip-compressed (a few dozen bytes). */
        fun gzip(size: Int): Buffer {
            val out = ByteArrayOutputStream()
            GZIPOutputStream(out).use { it.write(ByteArray(size)) }
            return Buffer().write(out.toByteArray())
        }
    }
}
