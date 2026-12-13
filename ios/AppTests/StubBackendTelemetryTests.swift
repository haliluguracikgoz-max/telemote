import Foundation
import Testing
import Transport

@testable import Telemote

/// The DEBUG stub answers `POST /v1/events` and `POST /v1/diagnostics` as docs/API.md describes, so
/// the UI tests' usage events leave the queue.
@Suite("Stub backend: usage events and diagnostics")
struct StubBackendTelemetryTests {
    private let client: [String: Any] = ["platform": "ios", "appVersion": "1.0.0"]

    @Test func acceptsEventsFromASignedInClient() async throws {
        let backend = StubBackend(signedInEmail: "tester@example.com")
        let token = try #require(backend.seed?.accessToken)
        let events: [[String: Any]] = [
            ["name": "demo_started", "at": "2026-12-13T10:00:00Z", "properties": [String: Any]()],
            ["name": "paywall_shown", "at": "2026-12-13T10:01:00Z", "properties": ["reason": "banner"]],
            ["at": "2026-12-13T10:02:00Z"],
        ]
        let response = try await backend.send(post("/v1/events", token: token, ["client": client, "events": events]))
        #expect(response.status == 202)
        let counts = try #require(try JSONSerialization.jsonObject(with: response.body) as? [String: Int])
        #expect(counts == ["accepted": 2, "rejected": 1])
        #expect(await backend.receivedEventNames == ["demo_started", "paywall_shown"])
    }

    @Test func storesAMetricKitPayload() async throws {
        let backend = StubBackend(signedInEmail: "tester@example.com")
        let token = try #require(backend.seed?.accessToken)
        let body: [String: Any] = ["client": client, "kind": "metrickit_metric", "payload": ["appVersion": "1.0"]]
        let response = try await backend.send(post("/v1/diagnostics", token: token, body))
        #expect(response.status == 204)
        #expect(await backend.receivedDiagnosticKinds == ["metrickit_metric"])
    }

    @Test func refusesWhatDocsAPIRefuses() async throws {
        let backend = StubBackend(signedInEmail: "tester@example.com")
        let token = try #require(backend.seed?.accessToken)
        let empty: [String: Any] = ["client": client, "events": [[String: Any]]()]
        let noSession = try await backend.send(post("/v1/events", token: nil, empty))
        #expect(noSession.status == 401)
        let noEvents = try await backend.send(post("/v1/events", token: token, ["client": client]))
        #expect(noEvents.status == 400)
        let unknownKind: [String: Any] = ["client": client, "kind": "crash", "payload": ["a": 1]]
        #expect(try await backend.send(post("/v1/diagnostics", token: token, unknownKind)).status == 400)
        let notAnObject: [String: Any] = ["client": client, "kind": "metrickit_metric", "payload": [1]]
        #expect(try await backend.send(post("/v1/diagnostics", token: token, notAnObject)).status == 400)
        #expect(await backend.receivedEventNames.isEmpty)
        #expect(await backend.receivedDiagnosticKinds.isEmpty)
    }

    private func post(_ path: String, token: String?, _ body: [String: Any]) throws -> HTTPRequest {
        let url = try #require(URL(string: "https://stub.telemote.invalid" + path))
        var request = HTTPRequest(method: .post, url: url, headers: ["Content-Type": "application/json"])
        if let token {
            request.headers["Authorization"] = "Bearer \(token)"
        }
        request.body = try JSONSerialization.data(withJSONObject: body)
        return request
    }
}
