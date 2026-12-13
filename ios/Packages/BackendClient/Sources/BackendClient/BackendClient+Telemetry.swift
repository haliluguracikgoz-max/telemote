import Foundation
import Transport

/// Consented usage events and MetricKit diagnostics (ADR 0004, docs/API.md "Analytics and
/// diagnostics"). The app calls these only while the user shares usage and diagnostics. Neither
/// the events, the payloads nor the answers are logged.
extension BackendClient {
    /// The most events one `sendEvents` call may carry; the server refuses longer batches.
    public static let maximumEventsPerBatch = 100
    /// Larger request bodies are refused with `413` (docs/API.md), so they are not sent.
    static let maximumEventsBodyBytes = 256 * 1024
    static let maximumDiagnosticBodyBytes = 1024 * 1024

    /// The `client` object for this build: platform, version and build from the configuration, and
    /// what only the app knows.
    public nonisolated func telemetryClient(
        osVersion: String?,
        environment: TelemetryClient.Environment?,
        locale: String?
    ) -> TelemetryClient {
        TelemetryClient(
            platform: configuration.platform,
            appVersion: configuration.appVersion,
            build: configuration.build,
            osVersion: osVersion,
            environment: environment,
            locale: locale
        )
    }

    /// Sends usage events (`POST /v1/events`), at most `maximumEventsPerBatch`.
    ///
    /// - Returns: what the server did with the batch, which is done either way: a `400` (a
    ///   malformed batch) comes back as every event rejected. An empty list sends nothing.
    /// - Throws:
    ///   - `payloadTooLarge` (more than `maximumEventsPerBatch` events or over 256 KiB, then
    ///     nothing is sent; or a `413`) and `invalidResponse` (a `202` whose counts cannot be
    ///     read): the batch is done, drop it.
    ///   - `rateLimited`, `server` (5xx), `offline` and `cancelled` (`isRetryable`): keep the batch
    ///     and retry later, after `retryAfterSeconds` for `rateLimited`.
    ///   - `notSignedIn` and `sessionExpired`: there is no session to send with. A `401` first
    ///     refreshes the session and retries once.
    public func sendEvents(client: TelemetryClient, events: [AnalyticsEvent]) async throws -> EventBatchResult {
        guard !events.isEmpty else { return EventBatchResult(accepted: 0, rejected: 0) }
        guard events.count <= Self.maximumEventsPerBatch else { throw BackendError.payloadTooLarge }
        let request = Wire.EventsRequest(client: Wire.TelemetryClientInfo(client, includesLocale: true), events: events)
        let body = try WireCoding.encode(request)
        guard body.count <= Self.maximumEventsBodyBytes else { throw BackendError.payloadTooLarge }
        let response = try await sendAuthorized(.post, "/v1/events", body: body)
        if response.status == 400 {
            return EventBatchResult(accepted: 0, rejected: events.count)
        }
        guard Self.isSuccess(response) else { throw Self.error(for: response) }
        let counts = try WireCoding.decode(Wire.EventsResponse.self, from: response.body)
        return EventBatchResult(accepted: max(0, counts.accepted), rejected: max(0, counts.rejected))
    }

    /// Sends one MetricKit payload (`POST /v1/diagnostics`): its `jsonRepresentation()` as it is,
    /// after the app removed anything personal from the exception messages. The app's language is
    /// not sent with it.
    ///
    /// - Returns: `.stored`, or `.refused` for a `400` or for a payload that is not a JSON object
    ///   with at least one member (then nothing is sent). The payload is done either way.
    /// - Throws: as `sendEvents`, with `payloadTooLarge` over 1 MiB (then nothing is sent).
    public func sendDiagnostics(
        client: TelemetryClient,
        kind: DiagnosticKind,
        payload: Data
    ) async throws -> DiagnosticDelivery {
        var body = Data(#"{"client":"#.utf8)
        body.append(try WireCoding.encode(Wire.TelemetryClientInfo(client, includesLocale: false)))
        body.append(Data(#","kind":""#.utf8))
        body.append(Data(kind.rawValue.utf8))
        body.append(Data(#"","payload":"#.utf8))
        body.append(payload)
        body.append(Data("}".utf8))
        guard body.count <= Self.maximumDiagnosticBodyBytes else { throw BackendError.payloadTooLarge }
        guard Self.isNonEmptyJSONObject(payload) else { return .refused }
        let response = try await sendAuthorized(.post, "/v1/diagnostics", body: body)
        if response.status == 400 {
            return .refused
        }
        guard Self.isSuccess(response) else { throw Self.error(for: response) }
        return .stored
    }

    /// True when `data` is a JSON object with at least one member.
    static func isNonEmptyJSONObject(_ data: Data) -> Bool {
        guard let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return false }
        return !object.isEmpty
    }
}

extension Wire {
    /// The `client` object; absent values are left out.
    struct TelemetryClientInfo: Encodable {
        let platform: String
        let appVersion: String
        let build: String?
        let osVersion: String?
        let environment: String?
        let locale: String?

        init(_ client: TelemetryClient, includesLocale: Bool) {
            platform = client.platform
            appVersion = client.appVersion
            build = client.build
            osVersion = client.osVersion
            environment = client.environment?.rawValue
            locale = includesLocale ? client.locale : nil
        }
    }

    struct EventsRequest: Encodable {
        let client: TelemetryClientInfo
        let events: [AnalyticsEvent]
    }

    struct EventsResponse: Decodable {
        let accepted: Int
        let rejected: Int
    }
}
