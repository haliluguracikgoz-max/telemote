import Foundation
import Testing
import Transport
import TransportTesting

@testable import BackendClient

/// Shared values for the usage event and diagnostics upload tests.
enum TelemetryFixture {
    static let client = TelemetryClient(
        platform: "ios",
        appVersion: "1.2.3",
        build: "45",
        osVersion: "26.1",
        environment: .beta,
        locale: "tr-TR"
    )
    static let pairing = AnalyticsEvent(
        name: "pairing_succeeded",
        at: Fixture.now,
        properties: ["brand": .string("samsung"), "duration_ms": .int(2350)]
    )
    static let failure = AnalyticsEvent(
        name: "command_failed",
        at: Fixture.now.addingTimeInterval(-60),
        properties: [
            "brand": .string("lg"),
            "reason": .string("timed_out"),
            "retried": .bool(true),
            "ratio": .double(0.25),
        ]
    )
    static let completed = AnalyticsEvent(name: "onboarding_completed", at: Fixture.now.addingTimeInterval(-3_600))
    /// A MetricKit payload as `jsonRepresentation()` gives it, shortened.
    static let payload = Data(#"{"timeStampBegin":"2027-01-14","crashDiagnostics":[{"exceptionType":1}]}"#.utf8)

    /// A `202` answer to `POST /v1/events`.
    static func counts(accepted: Int, rejected: Int) -> HTTPResponse {
        HTTPResponse(status: 202, body: Data(#"{"accepted":\#(accepted),"rejected":\#(rejected)}"#.utf8))
    }

    /// A client with a stored session whose access token is `access-1`.
    static func signedInClient(_ http: FakeHTTPClient) -> BackendClient {
        Fixture.client(http: http, store: InMemoryTokenStore(Fixture.session()))
    }
}

/// A `POST /v1/events` body, read back.
private struct EventsBody: Decodable {
    let client: [String: String]
    let events: [AnalyticsEvent]
}

/// The times of the events in a `POST /v1/events` body, as sent.
private struct EventTimes: Decodable {
    struct Event: Decodable {
        let at: String
    }

    let events: [Event]
}

@Suite struct EventUploadTests {
    typealias Sample = TelemetryFixture

    @Test func eventsSendTheDocumentedRequest() async throws {
        let http = FakeHTTPClient { _ in Sample.counts(accepted: 2, rejected: 1) }
        let client = Sample.signedInClient(http)
        let events = [Sample.pairing, Sample.failure, Sample.completed]

        let result = try await client.sendEvents(client: Sample.client, events: events)

        #expect(result == EventBatchResult(accepted: 2, rejected: 1))
        #expect(http.requests.count == 1)
        let request = try #require(http.requests.first)
        #expect(request.method == .post)
        #expect(request.url.absoluteString == "https://api.example.test/v1/events")
        #expect(request.headers["Authorization"] == "Bearer access-1")
        #expect(request.headers["Content-Type"] == "application/json")
        #expect(request.trust == .system)
        let data = try #require(request.body)
        let body = try JSONDecoder().decode(EventsBody.self, from: data)
        let expectedClient = [
            "platform": "ios",
            "appVersion": "1.2.3",
            "build": "45",
            "osVersion": "26.1",
            "environment": "beta",
            "locale": "tr-TR",
        ]
        #expect(body.client == expectedClient)
        #expect(body.events == events)
        let times = try JSONDecoder().decode(EventTimes.self, from: data).events.map(\.at)
        #expect(times == ["2027-01-15T08:00:00Z", "2027-01-15T07:59:00Z", "2027-01-15T07:00:00Z"])
    }

    @Test func absentClientFieldsAreLeftOut() async throws {
        let http = FakeHTTPClient { _ in Sample.counts(accepted: 1, rejected: 0) }
        let client = Sample.signedInClient(http)
        let bare = TelemetryClient(platform: "ios", appVersion: "1.2.3")

        _ = try await client.sendEvents(client: bare, events: [Sample.pairing])

        let data = try #require(http.requests.first?.body)
        let body = try JSONDecoder().decode(EventsBody.self, from: data)
        #expect(body.client == ["platform": "ios", "appVersion": "1.2.3"])
    }

    @Test func theClientNamesThisBuild() {
        let client = Fixture.client(http: FakeHTTPClient { _ in HTTPResponse(status: 204) })

        let telemetry = client.telemetryClient(osVersion: "26.1", environment: .production, locale: "fr")

        let expected = TelemetryClient(
            platform: "ios",
            appVersion: "1.2.3",
            build: "45",
            osVersion: "26.1",
            environment: .production,
            locale: "fr"
        )
        #expect(telemetry == expected)
    }

    @Test func anEmptyBatchSendsNothing() async throws {
        let http = FakeHTTPClient { _ in Sample.counts(accepted: 0, rejected: 0) }
        let client = Sample.signedInClient(http)

        let result = try await client.sendEvents(client: Sample.client, events: [])

        #expect(result == EventBatchResult(accepted: 0, rejected: 0))
        #expect(http.requests.isEmpty)
    }

    @Test func aFullBatchIsSent() async throws {
        let http = FakeHTTPClient { _ in Sample.counts(accepted: 100, rejected: 0) }
        let client = Sample.signedInClient(http)
        let events = Array(repeating: Sample.failure, count: BackendClient.maximumEventsPerBatch)

        let result = try await client.sendEvents(client: Sample.client, events: events)

        #expect(result == EventBatchResult(accepted: 100, rejected: 0))
        #expect(http.requests.count == 1)
    }

    @Test func batchesOverTheLimitsAreNotSent() async throws {
        let http = FakeHTTPClient { _ in Sample.counts(accepted: 0, rejected: 0) }
        let client = Sample.signedInClient(http)
        let tooMany = Array(repeating: Sample.pairing, count: BackendClient.maximumEventsPerBatch + 1)
        let longText = AnalyticsEvent.Value.string(String(repeating: "a", count: 300_000))
        let tooLarge = [AnalyticsEvent(name: "demo_started", at: Fixture.now, properties: ["text": longText])]

        for events in [tooMany, tooLarge] {
            await #expect(throws: BackendError.payloadTooLarge) {
                try await client.sendEvents(client: Sample.client, events: events)
            }
        }
        #expect(http.requests.isEmpty)
    }

    @Test func aMalformedBatchIsDoneWithEveryEventRejected() async throws {
        let http = FakeHTTPClient { _ in Fixture.errorResponse(400, "invalid_request") }
        let client = Sample.signedInClient(http)

        let result = try await client.sendEvents(client: Sample.client, events: [Sample.pairing, Sample.completed])

        #expect(result == EventBatchResult(accepted: 0, rejected: 2))
    }

    @Test func unreadableCountsAreAnInvalidResponse() async throws {
        let http = FakeHTTPClient { _ in HTTPResponse(status: 202, body: Data(#"{"accepted":"all"}"#.utf8)) }
        let client = Sample.signedInClient(http)

        await #expect(throws: BackendError.invalidResponse) {
            try await client.sendEvents(client: Sample.client, events: [Sample.pairing])
        }
    }

    @Test func eventsKeepTheirWireFormWhenStored() throws {
        let events = [Sample.pairing, Sample.failure, Sample.completed]

        let data = try JSONEncoder().encode(events)

        #expect(try JSONDecoder().decode([AnalyticsEvent].self, from: data) == events)
        let fractional = Data(#"{"name":"demo_started","at":"2027-01-15T08:00:00.250Z"}"#.utf8)
        let event = try JSONDecoder().decode(AnalyticsEvent.self, from: fractional)
        #expect(abs(event.at.timeIntervalSince(Fixture.now) - 0.25) < 0.001)
        #expect(event.properties.isEmpty)
        let undated = Data(#"{"name":"demo_started","at":"yesterday"}"#.utf8)
        #expect(throws: DecodingError.self) {
            try JSONDecoder().decode(AnalyticsEvent.self, from: undated)
        }
    }

    @Test func nonFiniteNumbersAreSentAsNull() throws {
        let event = AnalyticsEvent(name: "demo_started", at: Fixture.now, properties: ["ratio": .double(.infinity)])

        let data = try JSONEncoder().encode(event)

        #expect(String(data: data, encoding: .utf8)?.contains(#""ratio":null"#) == true)
    }
}
