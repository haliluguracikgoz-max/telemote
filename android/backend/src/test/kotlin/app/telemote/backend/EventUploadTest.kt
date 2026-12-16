package app.telemote.backend

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shared values for the usage event and diagnostics upload tests. */
internal object TelemetryFixture {
    val client = TelemetryClient(
        platform = "android",
        appVersion = "1.2.3",
        build = "45",
        osVersion = "17",
        environment = TelemetryClient.Environment.Beta,
        locale = "tr-TR",
    )
    val pairing = AnalyticsEvent(
        name = "pairing_succeeded",
        at = Fixture.now,
        properties = mapOf(
            "brand" to AnalyticsEvent.Value.StringValue("samsung"),
            "duration_ms" to AnalyticsEvent.Value.IntValue(2350),
        ),
    )
    val failure = AnalyticsEvent(
        name = "command_failed",
        at = Fixture.now.minusSeconds(60),
        properties = mapOf(
            "brand" to AnalyticsEvent.Value.StringValue("lg"),
            "reason" to AnalyticsEvent.Value.StringValue("timed_out"),
            "retried" to AnalyticsEvent.Value.BoolValue(true),
            "ratio" to AnalyticsEvent.Value.DoubleValue(0.25),
        ),
    )
    val completed = AnalyticsEvent(name = "onboarding_completed", at = Fixture.now.minusSeconds(3_600))

    /** A diagnostics payload, shortened. */
    const val PAYLOAD = """{"timeStampBegin":"2027-01-14","crashDiagnostics":[{"exceptionType":1}]}"""

    /** A `202` answer to `POST /v1/events`. */
    fun counts(accepted: Int, rejected: Int): MockResponse =
        Fixture.response(202, """{"accepted":$accepted,"rejected":$rejected}""")

    /** A client with a stored session whose access token is `access-1`. */
    fun signedInClient(server: FakeServer): BackendClient = server.client(InMemoryTokenStore(Fixture.session()))

    /** A request body as a JSON object. */
    fun body(request: RecordedRequest): JsonObject = Json.parseToJsonElement(request.text).jsonObject

    /** The `client` object of a request body, as a map of strings. */
    fun clientFields(request: RecordedRequest): Map<String, String> =
        body(request).getValue("client").jsonObject.mapValues { it.value.jsonPrimitive.content }
}

class EventUploadTest {
    private val sample = TelemetryFixture

    @Test
    fun eventsSendTheDocumentedRequest() = backendTest {
        FakeServer { sample.counts(accepted = 2, rejected = 1) }.use { server ->
            val events = listOf(sample.pairing, sample.failure, sample.completed)

            val result = sample.signedInClient(server).sendEvents(sample.client, events)

            assertEquals(EventBatchResult(accepted = 2, rejected = 1), result)
            val request = server.requests.single()
            assertEquals("POST", request.method)
            assertEquals(server.url("/v1/events"), request.url.toString())
            assertEquals("Bearer access-1", request.headers["Authorization"])
            assertEquals("application/json", request.headers["Content-Type"])
            val expectedClient = mapOf(
                "platform" to "android",
                "appVersion" to "1.2.3",
                "build" to "45",
                "osVersion" to "17",
                "environment" to "beta",
                "locale" to "tr-TR",
            )
            assertEquals(expectedClient, sample.clientFields(request))
            val sent = sample.body(request).getValue("events").jsonArray
            assertEquals(events, AnalyticsEvent.decode(sent.toString()))
            val times = sent.map { it.jsonObject.getValue("at").jsonPrimitive.content }
            assertEquals(listOf("2027-01-15T08:00:00Z", "2027-01-15T07:59:00Z", "2027-01-15T07:00:00Z"), times)
            assertEquals(setOf("name", "at"), sent[2].jsonObject.keys)
        }
    }

    @Test
    fun absentClientFieldsAreLeftOut() = backendTest {
        FakeServer { sample.counts(accepted = 1, rejected = 0) }.use { server ->
            val bare = TelemetryClient(platform = "android", appVersion = "1.2.3")

            sample.signedInClient(server).sendEvents(bare, listOf(sample.pairing))

            assertEquals(mapOf("platform" to "android", "appVersion" to "1.2.3"), sample.clientFields(server.requests.single()))
        }
    }

    @Test
    fun theClientNamesThisBuild() = backendTest {
        FakeServer { Fixture.response(204) }.use { server ->
            val telemetry = server.client().telemetryClient(osVersion = "17", environment = TelemetryClient.Environment.Production, locale = "fr")

            val expected = TelemetryClient(
                platform = "android",
                appVersion = "1.2.3",
                build = "45",
                osVersion = "17",
                environment = TelemetryClient.Environment.Production,
                locale = "fr",
            )
            assertEquals(expected, telemetry)
            assertEquals(listOf("production", "beta", "development"), TelemetryClient.Environment.entries.map { it.wireName })
        }
    }

    @Test
    fun anEmptyBatchSendsNothing() = backendTest {
        FakeServer { sample.counts(accepted = 0, rejected = 0) }.use { server ->
            val result = sample.signedInClient(server).sendEvents(sample.client, emptyList())

            assertEquals(EventBatchResult(accepted = 0, rejected = 0), result)
            assertTrue(server.requests.isEmpty())
        }
    }

    @Test
    fun aFullBatchIsSent() = backendTest {
        FakeServer { sample.counts(accepted = 100, rejected = 0) }.use { server ->
            val events = List(BackendClient.MAXIMUM_EVENTS_PER_BATCH) { sample.failure }

            val result = sample.signedInClient(server).sendEvents(sample.client, events)

            assertEquals(EventBatchResult(accepted = 100, rejected = 0), result)
            assertEquals(1, server.requests.size)
        }
    }

    @Test
    fun batchesOverTheLimitsAreNotSent() = backendTest {
        FakeServer { sample.counts(accepted = 0, rejected = 0) }.use { server ->
            val client = sample.signedInClient(server)
            val tooMany = List(BackendClient.MAXIMUM_EVENTS_PER_BATCH + 1) { sample.pairing }
            val longText = AnalyticsEvent.Value.StringValue("a".repeat(300_000))
            val tooLarge = listOf(AnalyticsEvent(name = "demo_started", at = Fixture.now, properties = mapOf("text" to longText)))

            for (events in listOf(tooMany, tooLarge)) {
                assertEquals(BackendError.PayloadTooLarge, backendError { client.sendEvents(sample.client, events) })
            }
            assertTrue(server.requests.isEmpty())
        }
    }

    @Test
    fun aMalformedBatchIsDoneWithEveryEventRejected() = backendTest {
        FakeServer { Fixture.errorResponse(400, "invalid_request") }.use { server ->
            val result = sample.signedInClient(server).sendEvents(sample.client, listOf(sample.pairing, sample.completed))

            assertEquals(EventBatchResult(accepted = 0, rejected = 2), result)
        }
    }

    @Test
    fun unreadableCountsAreAnInvalidResponse() = backendTest {
        for (body in listOf("""{"accepted":"all"}""", """{"accepted":1}""", "", "[]")) {
            FakeServer { Fixture.response(202, body) }.use { server ->
                val error = backendError { sample.signedInClient(server).sendEvents(sample.client, listOf(sample.pairing)) }

                assertEquals(body, BackendError.InvalidResponse, error)
            }
        }
    }

    @Test
    fun eventsKeepTheirWireFormWhenStored() {
        val events = listOf(sample.pairing, sample.failure, sample.completed)

        assertEquals(events, AnalyticsEvent.decode(AnalyticsEvent.encode(events)))
        val fractional = AnalyticsEvent.decode("""[{"name":"demo_started","at":"2027-01-15T08:00:00.250Z"}]""").single()
        assertEquals(Fixture.now.plusMillis(250), fractional.at)
        assertTrue(fractional.properties.isEmpty())
        // An entry that is not an event is left out; the rest are kept.
        val mixed = """[{"name":"demo_started","at":"yesterday"},{"at":"2027-01-15T08:00:00Z"},42,""" +
            """{"name":"demo_started","at":"2027-01-15T08:00:00Z","properties":{"a":null,"b":[1],"c":7}}]"""
        val kept = AnalyticsEvent.decode(mixed).single()
        assertEquals(mapOf("c" to AnalyticsEvent.Value.IntValue(7)), kept.properties)
        assertEquals(emptyList<AnalyticsEvent>(), AnalyticsEvent.decode("garbage"))
        // Times are kept in whole seconds, as they are sent.
        val precise = AnalyticsEvent(name = "demo_started", at = Fixture.now.plusMillis(999))
        assertEquals(Fixture.now, AnalyticsEvent.decode(AnalyticsEvent.encode(listOf(precise))).single().at)
    }

    @Test
    fun nonFiniteNumbersAreSentAsNull() {
        for (value in listOf(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN)) {
            val event = AnalyticsEvent(
                name = "demo_started",
                at = Fixture.now,
                properties = mapOf("ratio" to AnalyticsEvent.Value.DoubleValue(value)),
            )

            assertTrue(AnalyticsEvent.encode(listOf(event)).contains(""""ratio":null"""))
        }
    }
}
