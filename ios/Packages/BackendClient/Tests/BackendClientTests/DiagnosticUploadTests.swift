import Foundation
import Testing
import Transport
import TransportTesting

@testable import BackendClient

/// A `POST /v1/diagnostics` body without its payload.
private struct DiagnosticsBody: Decodable {
    let client: [String: String]
    let kind: String
}

/// MetricKit uploads, and the failures both upload endpoints share.
@Suite struct DiagnosticUploadTests {
    typealias Sample = TelemetryFixture

    @Test func diagnosticsSendThePayloadAsItIs() async throws {
        let http = FakeHTTPClient { _ in HTTPResponse(status: 204) }
        let client = Sample.signedInClient(http)

        let delivery = try await client.sendDiagnostics(
            client: Sample.client,
            kind: .metricKitDiagnostic,
            payload: Sample.payload
        )

        #expect(delivery == .stored)
        #expect(http.requests.count == 1)
        let request = try #require(http.requests.first)
        #expect(request.method == .post)
        #expect(request.url.absoluteString == "https://api.example.test/v1/diagnostics")
        #expect(request.headers["Authorization"] == "Bearer access-1")
        #expect(request.headers["Content-Type"] == "application/json")
        let data = try #require(request.body)
        let body = try JSONDecoder().decode(DiagnosticsBody.self, from: data)
        #expect(body.kind == "metrickit_diagnostic")
        let expectedClient = [
            "platform": "ios",
            "appVersion": "1.2.3",
            "build": "45",
            "osVersion": "26.1",
            "environment": "beta",
        ]
        #expect(body.client == expectedClient)
        let tail = Data(#""payload":"#.utf8) + Sample.payload + Data("}".utf8)
        #expect(data.suffix(tail.count) == tail)
    }

    @Test func eachKindIsSentByItsWireName() async throws {
        #expect(DiagnosticKind.allCases.map(\.rawValue) == ["metrickit_diagnostic", "metrickit_metric"])
        let http = FakeHTTPClient { _ in HTTPResponse(status: 204) }
        let client = Sample.signedInClient(http)

        _ = try await client.sendDiagnostics(client: Sample.client, kind: .metricKitMetric, payload: Sample.payload)

        let data = try #require(http.requests.first?.body)
        #expect(try JSONDecoder().decode(DiagnosticsBody.self, from: data).kind == "metrickit_metric")
    }

    static let notObjects = [
        "", " ", "{}", "[]", #"[{"a":1}]"#, #""text""#, "42", "null", #"{"a":"#, #"{"a":1},"b":2"#,
    ]

    @Test(arguments: DiagnosticUploadTests.notObjects)
    func aPayloadThatIsNotAnObjectIsRefusedWithoutSending(text: String) async throws {
        let http = FakeHTTPClient { _ in HTTPResponse(status: 204) }
        let client = Sample.signedInClient(http)

        let delivery = try await client.sendDiagnostics(
            client: Sample.client,
            kind: .metricKitDiagnostic,
            payload: Data(text.utf8)
        )

        #expect(delivery == .refused)
        #expect(http.requests.isEmpty)
    }

    @Test func aPayloadTheServerRefusesIsDone() async throws {
        let http = FakeHTTPClient { _ in Fixture.errorResponse(400, "invalid_request") }
        let client = Sample.signedInClient(http)

        let delivery = try await client.sendDiagnostics(
            client: Sample.client,
            kind: .metricKitMetric,
            payload: Sample.payload
        )

        #expect(delivery == .refused)
    }

    @Test func anOversizedPayloadIsNotSent() async throws {
        let http = FakeHTTPClient { _ in HTTPResponse(status: 204) }
        let client = Sample.signedInClient(http)
        let huge = Data(#"{"text":""#.utf8) + Data(repeating: 0x61, count: 1024 * 1024) + Data(#""}"#.utf8)

        await #expect(throws: BackendError.payloadTooLarge) {
            try await client.sendDiagnostics(client: Sample.client, kind: .metricKitDiagnostic, payload: huge)
        }
        #expect(http.requests.isEmpty)
    }

    // MARK: - Failures of both endpoints

    static let limited = Fixture.errorResponse(429, "rate_limited", headers: ["retry-after": "120"])
    static let failures: [(HTTPResponse, BackendError)] = [
        (Fixture.errorResponse(413, "invalid_request"), .payloadTooLarge),
        (limited, .rateLimited(retryAfterSeconds: 120)),
        (Fixture.errorResponse(500, "internal_error"), .server(status: 500)),
        (HTTPResponse(status: 502, body: Data("<html>bad gateway</html>".utf8)), .server(status: 502)),
    ]

    @Test(arguments: DiagnosticUploadTests.failures)
    func failedUploadsThrowTypedErrors(response: HTTPResponse, expected: BackendError) async throws {
        let client = Sample.signedInClient(FakeHTTPClient { _ in response })

        await #expect(throws: expected) {
            try await client.sendEvents(client: Sample.client, events: [Sample.pairing])
        }
        await #expect(throws: expected) {
            try await client.sendDiagnostics(client: Sample.client, kind: .metricKitDiagnostic, payload: Sample.payload)
        }
    }

    @Test func lostConnectionsAreRetryable() async throws {
        let client = Sample.signedInClient(FakeHTTPClient { _ in throw TransportError.timedOut })

        await #expect(throws: BackendError.offline) {
            try await client.sendEvents(client: Sample.client, events: [Sample.pairing])
        }
        await #expect(throws: BackendError.offline) {
            try await client.sendDiagnostics(client: Sample.client, kind: .metricKitMetric, payload: Sample.payload)
        }
        #expect(BackendError.offline.isRetryable)
    }

    @Test func anUnauthorizedUploadIsSentAgainAfterOneRefresh() async throws {
        let http = FakeHTTPClient { request in
            switch request.url.path {
            case "/v1/events", "/v1/diagnostics":
                guard request.headers["Authorization"] == "Bearer access-2" else {
                    return Fixture.errorResponse(401, "unauthorized")
                }
                if request.url.path == "/v1/events" {
                    return Sample.counts(accepted: 1, rejected: 0)
                }
                return HTTPResponse(status: 204)
            case "/v1/auth/refresh":
                return Fixture.sessionResponse(access: "access-2", refresh: "refresh-2")
            default:
                return HTTPResponse(status: 404)
            }
        }
        let store = InMemoryTokenStore(Fixture.session())
        let client = Fixture.client(http: http, store: store)

        let result = try await client.sendEvents(client: Sample.client, events: [Sample.pairing])
        let delivery = try await client.sendDiagnostics(
            client: Sample.client,
            kind: .metricKitMetric,
            payload: Sample.payload
        )

        #expect(result == EventBatchResult(accepted: 1, rejected: 0))
        #expect(delivery == .stored)
        let sent = http.sentRequests(to: "/v1/events")
        #expect(sent.map { $0.headers["Authorization"] } == ["Bearer access-1", "Bearer access-2"])
        #expect(sent.first?.body == sent.last?.body)
        #expect(http.sentRequests(to: "/v1/diagnostics").count == 1)
        #expect(http.sentRequests(to: "/v1/auth/refresh").count == 1)
        #expect(try store.load()?.accessToken == "access-2")
    }

    @Test func aSecondUnauthorizedAnswerEndsTheSession() async throws {
        let http = FakeHTTPClient { request in
            request.url.path == "/v1/auth/refresh"
                ? Fixture.sessionResponse(access: "access-2", refresh: "refresh-2")
                : Fixture.errorResponse(401, "unauthorized")
        }
        let store = InMemoryTokenStore(Fixture.session())
        let client = Fixture.client(http: http, store: store)

        await #expect(throws: BackendError.sessionExpired) {
            try await client.sendDiagnostics(client: Sample.client, kind: .metricKitDiagnostic, payload: Sample.payload)
        }

        #expect(http.sentRequests(to: "/v1/diagnostics").count == 2)
        #expect(try store.load() == nil)
    }

    @Test func withoutASessionNothingIsSent() async throws {
        let http = FakeHTTPClient { _ in Sample.counts(accepted: 1, rejected: 0) }
        let client = Fixture.client(http: http)

        await #expect(throws: BackendError.notSignedIn) {
            try await client.sendEvents(client: Sample.client, events: [Sample.pairing])
        }
        await #expect(throws: BackendError.notSignedIn) {
            try await client.sendDiagnostics(client: Sample.client, kind: .metricKitDiagnostic, payload: Sample.payload)
        }
        #expect(http.requests.isEmpty)
    }
}
