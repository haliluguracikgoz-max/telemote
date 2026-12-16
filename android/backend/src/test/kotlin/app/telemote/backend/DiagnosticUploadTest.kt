package app.telemote.backend

import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Diagnostics uploads, and the failures both upload endpoints share. */
class DiagnosticUploadTest {
    private val sample = TelemetryFixture
    private val payload = TelemetryFixture.PAYLOAD.encodeToByteArray()

    @Test
    fun diagnosticsSendThePayloadAsItIs() = backendTest {
        FakeServer { Fixture.response(204) }.use { server ->
            val delivery = sample.signedInClient(server).sendDiagnostics(sample.client, DiagnosticKind.MetricKitDiagnostic, payload)

            assertEquals(DiagnosticDelivery.Stored, delivery)
            val request = server.requests.single()
            assertEquals("POST", request.method)
            assertEquals(server.url("/v1/diagnostics"), request.url.toString())
            assertEquals("Bearer access-1", request.headers["Authorization"])
            assertEquals("application/json", request.headers["Content-Type"])
            assertEquals("metrickit_diagnostic", sample.body(request).getValue("kind").jsonPrimitive.content)
            val expectedClient = mapOf(
                "platform" to "android",
                "appVersion" to "1.2.3",
                "build" to "45",
                "osVersion" to "17",
                "environment" to "beta",
            )
            assertEquals(expectedClient, sample.clientFields(request))
            assertTrue(request.text.endsWith(""""payload":${TelemetryFixture.PAYLOAD}}"""))
        }
    }

    @Test
    fun eachKindIsSentByItsWireName() = backendTest {
        assertEquals(listOf("metrickit_diagnostic", "metrickit_metric"), DiagnosticKind.entries.map { it.wireName })
        FakeServer { Fixture.response(204) }.use { server ->
            sample.signedInClient(server).sendDiagnostics(sample.client, DiagnosticKind.MetricKitMetric, payload)

            assertEquals("metrickit_metric", sample.body(server.requests.single()).getValue("kind").jsonPrimitive.content)
        }
    }

    @Test
    fun aPayloadThatIsNotAnObjectIsRefusedWithoutSending() = backendTest {
        val notObjects = listOf("", " ", "{}", "[]", """[{"a":1}]""", "\"text\"", "42", "null", """{"a":""", """{"a":1},"b":2""")
        FakeServer { Fixture.response(204) }.use { server ->
            val client = sample.signedInClient(server)

            for (text in notObjects) {
                val delivery = client.sendDiagnostics(sample.client, DiagnosticKind.MetricKitDiagnostic, text.encodeToByteArray())

                assertEquals(text, DiagnosticDelivery.Refused, delivery)
            }
            val notText = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x7B, 0x7D)
            assertEquals(DiagnosticDelivery.Refused, client.sendDiagnostics(sample.client, DiagnosticKind.MetricKitMetric, notText))
            assertTrue(server.requests.isEmpty())
        }
    }

    @Test
    fun aPayloadTheServerRefusesIsDone() = backendTest {
        FakeServer { Fixture.errorResponse(400, "invalid_request") }.use { server ->
            val delivery = sample.signedInClient(server).sendDiagnostics(sample.client, DiagnosticKind.MetricKitMetric, payload)

            assertEquals(DiagnosticDelivery.Refused, delivery)
        }
    }

    @Test
    fun anOversizedPayloadIsNotSent() = backendTest {
        FakeServer { Fixture.response(204) }.use { server ->
            val huge = """{"text":"${"a".repeat(1024 * 1024)}"}""".encodeToByteArray()

            val error = backendError {
                sample.signedInClient(server).sendDiagnostics(sample.client, DiagnosticKind.MetricKitDiagnostic, huge)
            }

            assertEquals(BackendError.PayloadTooLarge, error)
            assertTrue(server.requests.isEmpty())
        }
    }

    // Failures of both endpoints

    @Test
    fun failedUploadsThrowTypedErrors() = backendTest {
        val failures = listOf(
            Fixture.errorResponse(413, "invalid_request") to BackendError.PayloadTooLarge,
            Fixture.errorResponse(429, "rate_limited", headers = mapOf("Retry-After" to "120")) to
                BackendError.RateLimited(retryAfterSeconds = 120),
            Fixture.errorResponse(500, "internal_error") to BackendError.Server(status = 500),
            Fixture.response(502, "<html>bad gateway</html>") to BackendError.Server(status = 502),
        )
        for ((response, expected) in failures) {
            FakeServer { response }.use { server ->
                val client = sample.signedInClient(server)

                assertEquals(expected, backendError { client.sendEvents(sample.client, listOf(sample.pairing)) })
                assertEquals(
                    expected,
                    backendError { client.sendDiagnostics(sample.client, DiagnosticKind.MetricKitDiagnostic, payload) },
                )
            }
        }
    }

    @Test
    fun lostConnectionsAreRetryable() = backendTest {
        val closed = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
        FakeServer { closed }.use { server ->
            val client = sample.signedInClient(server)

            assertEquals(BackendError.Offline, backendError { client.sendEvents(sample.client, listOf(sample.pairing)) })
            assertEquals(
                BackendError.Offline,
                backendError { client.sendDiagnostics(sample.client, DiagnosticKind.MetricKitMetric, payload) },
            )
            assertTrue(BackendError.Offline.isRetryable)
        }
    }

    @Test
    fun anUnauthorizedUploadIsSentAgainAfterOneRefresh() = backendTest {
        val store = InMemoryTokenStore(Fixture.session())
        FakeServer { request ->
            when (request.url.encodedPath) {
                "/v1/events", "/v1/diagnostics" ->
                    when {
                        request.headers["Authorization"] != "Bearer access-2" -> Fixture.errorResponse(401, "unauthorized")
                        request.url.encodedPath == "/v1/events" -> sample.counts(accepted = 1, rejected = 0)
                        else -> Fixture.response(204)
                    }
                "/v1/auth/refresh" -> Fixture.sessionResponse("access-2", "refresh-2")
                else -> Fixture.response(404)
            }
        }.use { server ->
            val client = server.client(store)

            val result = client.sendEvents(sample.client, listOf(sample.pairing))
            val delivery = client.sendDiagnostics(sample.client, DiagnosticKind.MetricKitMetric, payload)

            assertEquals(EventBatchResult(accepted = 1, rejected = 0), result)
            assertEquals(DiagnosticDelivery.Stored, delivery)
            val sent = server.sentRequests("/v1/events")
            assertEquals(listOf("Bearer access-1", "Bearer access-2"), sent.map { it.headers["Authorization"] })
            assertEquals(sent.first().body, sent.last().body)
            assertEquals(1, server.sentRequests("/v1/diagnostics").size)
            assertEquals(1, server.sentRequests("/v1/auth/refresh").size)
            assertEquals("access-2", store.load()?.accessToken)
        }
    }

    @Test
    fun aSecondUnauthorizedAnswerEndsTheSession() = backendTest {
        val store = InMemoryTokenStore(Fixture.session())
        FakeServer { request ->
            if (request.url.encodedPath == "/v1/auth/refresh") {
                Fixture.sessionResponse("access-2", "refresh-2")
            } else {
                Fixture.errorResponse(401, "unauthorized")
            }
        }.use { server ->
            val error = backendError {
                server.client(store).sendDiagnostics(sample.client, DiagnosticKind.MetricKitDiagnostic, payload)
            }

            assertEquals(BackendError.SessionExpired, error)
            assertEquals(2, server.sentRequests("/v1/diagnostics").size)
            assertEquals(null, store.load())
        }
    }

    @Test
    fun withoutASessionNothingIsSent() = backendTest {
        FakeServer { sample.counts(accepted = 1, rejected = 0) }.use { server ->
            val client = server.client()

            assertEquals(BackendError.NotSignedIn, backendError { client.sendEvents(sample.client, listOf(sample.pairing)) })
            assertEquals(
                BackendError.NotSignedIn,
                backendError { client.sendDiagnostics(sample.client, DiagnosticKind.MetricKitDiagnostic, payload) },
            )
            assertTrue(server.requests.isEmpty())
        }
    }
}
