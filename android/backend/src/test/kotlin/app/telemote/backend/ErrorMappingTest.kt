package app.telemote.backend

import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorMappingTest {
    private fun result(status: Int, body: String = "", headers: Headers = Headers.headersOf()) =
        HttpResult(status, headers, body.encodeToByteArray())

    private fun envelope(status: Int, code: String, details: String? = null, headers: Headers = Headers.headersOf()): HttpResult {
        val detailsPart = details?.let { ""","details":$it""" }.orEmpty()
        return result(status, """{"error":{"code":"$code","message":"English text for logs"$detailsPart}}""", headers)
    }

    @Test
    fun responsesMapToTypedErrors() {
        val zeroWait = """{"retryAfterSeconds":0}"""
        val retryHeader = Headers.headersOf("retry-after", "17")
        val cases = listOf(
            envelope(400, "invalid_email") to BackendError.InvalidEmail,
            envelope(400, "invalid_code") to BackendError.InvalidCode(attemptsRemaining = null),
            envelope(410, "code_expired") to BackendError.CodeExpired,
            result(410) to BackendError.CodeExpired,
            envelope(429, "too_many_attempts") to BackendError.TooManyAttempts,
            envelope(429, "rate_limited", headers = retryHeader) to BackendError.RateLimited(retryAfterSeconds = 17),
            envelope(429, "rate_limited", details = zeroWait) to BackendError.RateLimited(retryAfterSeconds = 60),
            result(429) to BackendError.RateLimited(retryAfterSeconds = 60),
            result(429, headers = Headers.headersOf("Retry-After", " 999999 ")) to BackendError.RateLimited(retryAfterSeconds = 86_400),
            result(429, headers = Headers.headersOf("Retry-After", "Wed, 21 Oct 2015 07:28:00 GMT")) to
                BackendError.RateLimited(retryAfterSeconds = 60),
            envelope(503, "email_unavailable") to BackendError.EmailUnavailable,
            envelope(503, "service_unavailable") to BackendError.Server(status = 503),
            envelope(401, "invalid_refresh_token") to BackendError.SessionExpired,
            envelope(401, "unauthorized") to BackendError.SessionExpired,
            result(401) to BackendError.SessionExpired,
            envelope(413, "invalid_request") to BackendError.PayloadTooLarge,
            result(413) to BackendError.PayloadTooLarge,
            envelope(400, "invalid_request", details = """{"issues":["code"]}""") to BackendError.Server(status = 400),
            result(500, "<html>oops</html>") to BackendError.Server(status = 500),
            result(400, """{"error":{"code":42}}""") to BackendError.Server(status = 400),
            result(400, """{"error":"invalid_email"}""") to BackendError.Server(status = 400),
        )
        for ((response, expected) in cases) {
            assertEquals(response.body.decodeToString(), expected, BackendHttp.error(response))
        }
    }

    @Test
    fun onlyPassingFailuresAreRetryable() {
        val retryability = listOf(
            BackendError.Offline to true,
            BackendError.Cancelled to true,
            BackendError.RateLimited(retryAfterSeconds = 30) to true,
            BackendError.EmailUnavailable to true,
            BackendError.Server(status = 500) to true,
            BackendError.Server(status = 503) to true,
            BackendError.Server(status = 400) to false,
            BackendError.Server(status = 404) to false,
            BackendError.PayloadTooLarge to false,
            BackendError.InvalidResponse to false,
            BackendError.InvalidConfiguration to false,
            BackendError.NotSignedIn to false,
            BackendError.SessionExpired to false,
            BackendError.InvalidEmail to false,
            BackendError.InvalidCode(attemptsRemaining = 2) to false,
            BackendError.CodeExpired to false,
            BackendError.TooManyAttempts to false,
        )
        for ((error, isRetryable) in retryability) {
            assertEquals(error.toString(), isRetryable, error.isRetryable)
        }
    }

    @Test
    fun aDroppedConnectionIsOffline() = backendTest {
        val closed = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
        FakeServer { closed }.use { server ->
            assertEquals(BackendError.Offline, backendError { server.client().startEmailSignIn("a@b.co", null) })
        }
    }

    @Test
    fun aTimeoutIsOffline() = backendTest {
        val gate = Gate()
        FakeServer {
            gate.await()
            Fixture.response(202, "{}")
        }.use { server ->
            val client = server.client(requestTimeout = 200.milliseconds)

            val error = backendError { client.startEmailSignIn("a@b.co", null) }
            gate.open()

            assertEquals(BackendError.Offline, error)
        }
    }

    @Test
    fun anUntrustedCertificateIsOffline() = backendTest {
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverCertificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        MockWebServer().use { server ->
            server.useHttps(serverCertificates.sslSocketFactory())
            server.enqueue(Fixture.response(202, "{}"))
            server.start()
            val configuration = BackendConfiguration(server.url("/").toString(), "1.2.3", "45")
            // The system trust store, as in the app: the self-signed certificate is refused.
            val client = BackendClient(configuration, InMemoryTokenStore(), Fixture.clock, Dispatchers.IO, OkHttpClient())

            assertTrue(configuration.baseUrl.startsWith("https://"))
            assertEquals(BackendError.Offline, backendError { client.startEmailSignIn("a@b.co", null) })
        }
    }

    @Test
    fun aCallCancelledUnderneathIsCancelled() = backendTest {
        val gate = Gate()
        val httpClient = OkHttpClient()
        FakeServer {
            gate.await()
            Fixture.response(202, "{}")
        }.use { server ->
            val client = server.client(httpClient = httpClient)

            val call = async(Dispatchers.IO) { backendError { client.startEmailSignIn("a@b.co", null) } }
            val sent = waitUntil { server.requests.isNotEmpty() }
            httpClient.dispatcher.cancelAll()
            val error = call.await()
            gate.open()

            assertTrue(sent)
            assertEquals(BackendError.Cancelled, error)
        }
    }

    @Test
    fun cancellingTheCallerCancelsTheRequest() = backendTest {
        val gate = Gate()
        val httpClient = OkHttpClient()
        FakeServer {
            gate.await()
            Fixture.response(202, "{}")
        }.use { server ->
            val client = server.client(httpClient = httpClient)

            val thrown = AtomicReference<Throwable?>()
            val call = launch(Dispatchers.IO) {
                try {
                    client.startEmailSignIn("a@b.co", null)
                } catch (error: Throwable) {
                    thrown.set(error)
                    throw error
                }
            }
            val sent = waitUntil { server.requests.isNotEmpty() }
            call.cancelAndJoin()
            val released = waitUntil { httpClient.dispatcher.runningCallsCount() == 0 }
            gate.open()

            assertTrue(sent)
            assertTrue(thrown.get().toString(), thrown.get() is CancellationException)
            assertTrue(released)
        }
    }

    @Test
    fun oversizedResponsesAreRejected() = backendTest {
        val huge = " ".repeat(300_000)
        FakeServer { Fixture.response(202, huge) }.use { server ->
            assertEquals(BackendError.InvalidResponse, backendError { server.client().startEmailSignIn("a@b.co", null) })
        }
    }

    @Test
    fun aResponseAtTheLimitIsRead() = backendTest {
        val document = """{"codeLength":8}"""
        val padded = document + " ".repeat(BackendHttp.MAXIMUM_RESPONSE_BYTES - document.length)
        FakeServer { Fixture.response(202, padded) }.use { server ->
            assertEquals(8, server.client().startEmailSignIn("a@b.co", null).codeLength)
        }
    }

    @Test
    fun malformedBodiesAreInvalidResponses() = backendTest {
        val bodies = listOf("{", "", "[]", "null", """{"accessToken":1}""", "\u0000ÿ")
        for (body in bodies) {
            FakeServer { Fixture.response(200, body) }.use { server ->
                val error = backendError { server.client().verifyEmailCode("a@b.co", "123456") }

                assertEquals(body, BackendError.InvalidResponse, error)
            }
        }
    }

    @Test
    fun wrongTypesInADeliveryAreInvalidResponses() = backendTest {
        FakeServer { Fixture.response(202, """{"resendAfterSeconds":"soon"}""") }.use { server ->
            assertEquals(BackendError.InvalidResponse, backendError { server.client().startEmailSignIn("a@b.co", null) })
        }
    }
}
